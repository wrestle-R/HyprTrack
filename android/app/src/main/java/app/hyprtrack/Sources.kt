@file:Suppress("DEPRECATION")
package app.hyprtrack

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageEventsQuery
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import java.time.LocalDate
import java.time.ZoneId

fun Context.hasUsageAccess(): Boolean = getSystemService(AppOpsManager::class.java)
    .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) ==
    AppOpsManager.MODE_ALLOWED

fun Context.appLabels(): Map<String, String> {
    val pm = packageManager
    val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
    return list.associate { it.activityInfo.packageName to it.loadLabel(pm).toString() }
}

// Android 15 can discard irrelevant records before sending events to the app.
// Older systems need the same selection on this side of the process boundary.
internal fun Context.trackingEvents(start: Long, end: Long, screenOnly: Boolean = false): UsageEvents? {
    val stats = getSystemService(UsageStatsManager::class.java)
    if (Build.VERSION.SDK_INT < 35) return stats.queryEvents(start, end)
    val query = UsageEventsQuery.Builder(start, end)
    if (screenOnly) {
        query.setEventTypes(
            UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.SCREEN_INTERACTIVE,
            UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP
        )
    } else {
        query.setEventTypes(
            UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.SCREEN_INTERACTIVE,
            UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP,
            UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED,
            UsageEvents.Event.KEYGUARD_SHOWN, UsageEvents.Event.KEYGUARD_HIDDEN
        )
    }
    return stats.queryEvents(query.build())
}

fun Context.readUsage(date: LocalDate, zone: ZoneId, end: Long, floor: Long): Day? =
    readEvents(date, zone, end, floor, null)

// Only requested while inspecting a live day. The stored hourly counts
// remain authoritative if Android has already dropped some of its events.
internal fun Context.readScreenWakes(day: Day, floor: Long): List<Long>? {
    val end = day.coverageThrough ?: return null
    if (day.pickups == null || day.pickupHours == null || day.sessions == null || !hasUsageAccess()) return null
    val times = mutableListOf<Long>()
    val reading = readEvents(day.date, ZoneId.of(day.zoneId), end, floor) { times.add(it) } ?: return null
    return times.takeIf {
        reading.pickups == day.pickups && reading.pickupHours == day.pickupHours && hasUsageAccess()
    }
}

private fun Context.readEvents(
    date: LocalDate, zone: ZoneId, end: Long, floor: Long, onWake: ((Long) -> Unit)?
): Day? {
    // Look back far enough to capture the owner and lock state at midnight.
    // No package name or activity from before an erase boundary is consulted.
    val start = maxOf(date.start(zone) - 24 * 60 * MINUTE, floor)
    if (start >= end) return null
    val screenOnly = onWake != null
    val data = trackingEvents(start, end, screenOnly) ?: return null
    return usage(date, zone, end, sequence {
        val item = UsageEvents.Event()
        while (data.getNextEvent(item)) {
            if (item.timeStamp < start) continue
            val change = when (item.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> Change.OPEN
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> Change.CLOSE
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> Change.SLEEP
                UsageEvents.Event.SCREEN_INTERACTIVE -> Change.WAKE
                UsageEvents.Event.KEYGUARD_SHOWN -> Change.GUARD
                UsageEvents.Event.KEYGUARD_HIDDEN -> Change.HIDDEN
                UsageEvents.Event.DEVICE_SHUTDOWN -> Change.SHUTDOWN
                UsageEvents.Event.DEVICE_STARTUP -> Change.STARTUP
                else -> continue
            }
            if (screenOnly) {
                when (change) {
                    Change.SLEEP, Change.WAKE, Change.SHUTDOWN, Change.STARTUP -> yield(Event(item.timeStamp, change))
                    else -> continue
                }
            } else yield(Event(item.timeStamp, change, item.packageName.orEmpty(), item.className.orEmpty()))
        }
    }, floor, onWake)
}

// Summary buckets cover one UID and state. Group the contributions once per
// transport. Never count a shared UID for each installed package behind it.
fun Context.readNetwork(start: Long, end: Long): NetworkDay? {
    if (end <= start) return null
    val ids = mutableMapOf<Int, String>()
    val stats = getSystemService(NetworkStatsManager::class.java)
    fun read(type: Int): Map<String, Transfer>? {
        val data = mutableMapOf<String, Transfer>()
        try {
            val query = stats.querySummary(type, null, start, end) ?: return null
            query.use {
                val b = NetworkStats.Bucket()
                while (it.getNextBucket(b)) {
                    if (b.rxBytes <= 0 && b.txBytes <= 0) continue
                    val key = ids.getOrPut(b.uid) {
                        val packages = packageManager.getPackagesForUid(b.uid)
                        packages?.singleOrNull() ?: if (packages.isNullOrEmpty()) "#other" else "#shared"
                    }
                    val item = Transfer(b.rxBytes.coerceAtLeast(0), b.txBytes.coerceAtLeast(0))
                    data[key] = (data[key] ?: Transfer()) + item
                }
            }
            return data
        } catch (_: SecurityException) {
            return null
        } catch (_: android.os.RemoteException) {
            return null
        } catch (_: RuntimeException) {
            // Some devices expose only one of these transports.
            return null
        }
    }
    val wifi = read(ConnectivityManager.TYPE_WIFI)
    val mobile = read(ConnectivityManager.TYPE_MOBILE)
    if (wifi == null && mobile == null) return null
    val mask = (if (wifi != null) 1 else 0) or (if (mobile != null) 2 else 0)
    return NetworkDay(mask, listOfNotNull(wifi, mobile).combined(), wifi, mobile, start, end)
}
