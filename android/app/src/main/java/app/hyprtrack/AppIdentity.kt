@file:Suppress("DEPRECATION")
package app.hyprtrack

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.graphics.createBitmap

private const val NOTHING_HOME = "com.nothing.launcher"
private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
internal fun isPhonePackage(id: String) = id == "android" || id.length <= 255 && packagePattern.matches(id)

// Android may return the component class or package itself when the resource is missing.
internal fun appName(id: String, label: String?): String? = label?.trim()?.takeIf {
    it.isNotEmpty() && it != id && !it.startsWith("$id.")
}

internal fun fallbackName(id: String) = when (id) {
    NOTHING_HOME -> "Nothing Launcher"
    "android" -> "Android System"
    "com.android.systemui" -> "System UI"
    else -> id
}

internal enum class BadgeKind { HOME, SYSTEM, SHARED, ARCHIVE, DESKTOP, LETTERS }

internal fun badgeKind(id: String, home: Boolean = false) = when {
    id == "#remote" || id.startsWith("desktop:") -> BadgeKind.DESKTOP
    id == ARCHIVE -> BadgeKind.ARCHIVE
    id == "#shared" -> BadgeKind.SHARED
    id == "#other" || id == "android" || id == "com.android.systemui" -> BadgeKind.SYSTEM
    home || id == NOTHING_HOME -> BadgeKind.HOME
    else -> BadgeKind.LETTERS
}

internal fun badgeLetters(id: String, name: String): String {
    val text = if (name == id || name.isBlank()) id.substringAfterLast('.') else name
    val words = text.splitToSequence(' ', '_', '-').filter(String::isNotBlank).take(2).toList()
    fun String.initial() = take(Character.charCount(codePointAt(0)))
    val first = words.firstOrNull() ?: return "?"
    val firstLetter = first.initial()
    val second = words.getOrNull(1) ?: first.drop(firstLetter.length)
    return (firstLetter + second.takeIf { it.isNotEmpty() }?.initial().orEmpty()).uppercase()
}

// Both misses and successful lookups are bounded. Only background readers acquire this lock.
internal class PackageCache<T>(private val capacity: Int) {
    private val entries = LinkedHashMap<String, T?>(capacity, .75f, true)

    @Synchronized fun clear() = entries.clear()

    @Synchronized fun load(id: String, read: () -> T?): T? {
        if (!isPhonePackage(id)) return null
        if (entries.containsKey(id)) return entries[id]
        val result = try {
            read()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            // Profile restrictions, broken resources or a package being replaced.
            null
        }
        if (entries.size >= capacity) entries.remove(entries.keys.first())
        entries[id] = result
        return result
    }
}

private data class AppEntry(val name: String?, val icon: Int, val home: Boolean)

// One in-memory catalog per package/configuration generation. Never retain Drawables,
// ResolveInfos, usage records or activity contexts. All PackageManager work runs on IO.
internal class AppIdentities(private val context: Context) {
    private val entries = lazy { discover() }
    val installed: Map<String, String> by lazy { entries.value.mapValues { (id, entry) -> entry.name ?: fallbackName(id) } }
    private val names = PackageCache<String>(512)
    private val icons = PackageCache<Bitmap>(96) // At most 3.4 MiB of 96 x 96 ARGB pixels.
    val loaded get() = entries.isInitialized()

    private fun discover() = buildMap<String, AppEntry> {
        val pm = context.packageManager
        for (category in listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_HOME)) {
            val activities = try {
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
            } catch (_: RuntimeException) {
                continue
            }
            for (match in activities) {
                val activity = match.activityInfo ?: continue
                val id = activity.packageName ?: continue
                val existing = get(id)
                fun label(load: () -> CharSequence?): String? = try {
                    appName(id, load()?.toString())
                } catch (_: RuntimeException) {
                    null
                }
                val name = existing?.name ?: label { activity.applicationInfo?.loadLabel(pm) }
                    ?: label { match.loadLabel(pm) }
                val icon = existing?.icon?.takeIf { it != 0 } ?: activity.icon.takeIf { it != 0 }
                    ?: activity.applicationInfo?.icon ?: 0
                put(id, AppEntry(name, icon, category == Intent.CATEGORY_HOME))
            }
        }
    }

    // Usage can include visible services with no launchable activity. Keep these separate
    // from the Installed picker, and cap work even for a large imported archive.
    fun observed(days: List<Day>, installed: Map<String, String>): Map<String, String> {
        if (!loaded) return emptyMap()
        val ids = days.asReversed().asSequence().flatMap { it.apps.keys.asSequence() + it.traffic.keys.asSequence() }
            .filter { it !in installed && isPhonePackage(it) }.distinct().take(512)
        return buildMap {
            for (id in ids) {
                val name = names.load(id) {
                    val pm = context.packageManager
                    appName(id, pm.getApplicationInfo(id, 0).loadLabel(pm).toString())
                }
                if (name != null) put(id, name)
            }
        }
    }

    // UI may inspect the published category, but must never initialize the catalog.
    fun isHome(id: String) = loaded && entries.value[id]?.home == true

    fun clearLookups() {
        names.clear()
        icons.clear()
    }

    fun icon(id: String): Bitmap? = icons.load(id) {
        val pm = context.packageManager
        val resource = if (loaded) entries.value[id]?.icon else null
        val drawable = resource?.takeIf { it != 0 }?.let { pm.getDrawable(id, it, null) }
            ?: pm.getApplicationInfo(id, 0).takeIf { it.icon != 0 }?.loadIcon(pm)
            ?: return@load null
        // Let AdaptiveIconDrawable draw both layers through the system mask. A fresh
        // software bitmap is safe for Compose and the launcher's software Canvas.
        createBitmap(96, 96).also {
            drawable.setBounds(0, 0, it.width, it.height)
            drawable.draw(Canvas(it))
        }
    }
}
