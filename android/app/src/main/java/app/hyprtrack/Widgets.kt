package app.hyprtrack

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.core.os.BundleCompat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.appwidget.*
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.layout.fillMaxSize
import androidx.glance.state.PreferencesGlanceStateDefinition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun pageIntent(context: Context, page: String) =
    Intent(context, MainActivity::class.java).putExtra("page", page)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

fun openPage(context: Context, page: String): PendingIntent =
    PendingIntent.getActivity(context, page.hashCode(), pageIntent(context, page),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

fun duration(ms: Long): String {
    val m = ms / MINUTE
    return when {
        ms in 1L until MINUTE -> "<1m"
        m < 60 -> "${m}m"
        m % 60 == 0L -> "${m / 60}h"
        else -> "${m / 60}h ${m % 60}m"
    }
}

fun clock(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("h:mm a"))

// Glance permits only one snapshot composition per widget ID. Keep just the
// lock between requests, never a cache of bitmaps or app names.
private val launcherPublication = Mutex()

private fun Bundle.isKeyguard() = getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY) and
    AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD != 0

internal fun Context.widgetHidden(id: Int) =
    id != AppWidgetManager.INVALID_APPWIDGET_ID && AppWidgetManager.getInstance(this)
        .getAppWidgetOptions(id).isKeyguard()

// AppOps can change between an import and the next host request. A granted
// permission must also wait for a fresh, allowed snapshot.
internal fun Tracker.widgetSnapshot(kind: WidgetKind, raw: State): State =
    if (kind != WidgetKind.Focus && raw.allowed && !widgetUsageAllowed()) raw.copy(allowed = false) else raw

abstract class HomeWidget : GlanceAppWidgetReceiver() {
    private val kind = WidgetKind.entries.first { it.provider == javaClass }
    override val glanceAppWidget: GlanceAppWidget get() = UsageWidget(kind)

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (BuildConfig.DEBUG) android.util.Log.i("HTWidgetHost", "Update count=" + appWidgetIds.size)
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // A launcher can discard its view while Glance still considers the
        // running composition current. Send a fresh copy even if nothing changed.
        WidgetPublisher(kind).send(context.tracker, appWidgetManager, appWidgetIds)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        context.tracker.reschedule()
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        context.tracker.reschedule()
    }
}

private class WidgetPublisher(private val kind: WidgetKind) {
    fun send(app: Tracker, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // A cold start still needs Glance's worker to load the phone history.
        if (!app.widgetState.value.ready) return
        app.scope.launch {
            val glance = GlanceAppWidgetManager(app)
            for (id in appWidgetIds) {
                try {
                    launcherPublication.withLock {
                        withTimeoutOrNull(4_000) {
                            publishCurrent(app, appWidgetManager, glance, id)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    // The normal Glance update is still scheduled. Launchers can
                    // remove a placement at any point during composition.
                    android.util.Log.w("GlanceAppWidget", "Launcher update interrupted: " + e.javaClass.simpleName)
                }
            }
        }
    }

    private suspend fun publishCurrent(
        app: Tracker, manager: AppWidgetManager, glance: GlanceAppWidgetManager, id: Int
    ) {
        if (WidgetKind.find(app, id) != kind) return
        val placement = glance.getGlanceIdBy(id)
        val options = manager.getAppWidgetOptions(id)
        val original = app.widgetState.value
        val allowed = app.widgetSnapshot(kind, original).allowed
        val look = app.widgetLook(id)
        val sizes = glance.getAppWidgetSizes(placement)
        val goal = app.widgetGoal
        val views = UsageWidget(kind).compose(app, placement, options)
        // An old render must never overwrite an edit, a new
        // reading or a switch to a lock screen host.
        if (WidgetKind.find(app, id) != kind || app.widgetLook(id) != look ||
            glance.getAppWidgetSizes(placement) != sizes) return
        val host = AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY
        if (manager.getAppWidgetOptions(id).getInt(host) != options.getInt(host) ||
            (kind.displaysGoal && app.widgetGoal != goal) ||
            app.widgetState.value !== original || app.widgetSnapshot(kind, original).allowed != allowed) return
        manager.updateAppWidget(id, views)
        if (BuildConfig.DEBUG) android.util.Log.i("HTWidgetHost", "Published id=$id")
    }
}

private val WidgetKind.displaysGoal get() = this == WidgetKind.Screen || this == WidgetKind.Goal

class TodayWidget : HomeWidget()
class GoalWidget : HomeWidget()
class TopAppsWidget : HomeWidget()
class WeekWidget : HomeWidget()
class FocusWidget : HomeWidget()
class PickupsWidget : HomeWidget()
class NetworkWidget : HomeWidget()

fun widgetsInstalled(context: Context): Boolean {
    val manager = AppWidgetManager.getInstance(context)
    return WidgetKind.entries.any { manager.getAppWidgetIds(it.component(context)).isNotEmpty() }
}

// Glance owns one preference file per placement and removes it on widget deletion.
// It contains the appearance string only. Never store an app list, image or report.
internal val widgetLookKey = stringPreferencesKey("look")

internal suspend fun Context.widgetLook(id: Int): WidgetLook {
    val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(id)
    return WidgetLook.decode(getAppWidgetState(this, PreferencesGlanceStateDefinition, glanceId)[widgetLookKey])
}

internal suspend fun Context.saveWidgetLook(kind: WidgetKind, id: Int, look: WidgetLook) {
    val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(id)
    launcherPublication.withLock {
        require(WidgetKind.find(this, id) == kind)
        updateAppWidgetState(this, glanceId) { it[widgetLookKey] = look.encoded() }
    }
    UsageWidget(kind).update(this, glanceId)
}

fun updateWidgets(context: Context, snapshot: State) {
    val app = context.tracker
    val focus = ComponentName(app, FocusWidget::class.java)
    val enabled = if (snapshot.focusEnabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else if (app.resources.getBoolean(R.bool.focus_provider_enabled)) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    val pm = app.packageManager
    if (pm.getComponentEnabledSetting(focus) != enabled)
        pm.setComponentEnabledSetting(focus, enabled, PackageManager.DONT_KILL_APP)
    val manager = AppWidgetManager.getInstance(app)
    val installed = WidgetKind.entries.associateWith { manager.getAppWidgetIds(it.component(app)) }
        .filterValues { it.isNotEmpty() }
    if (installed.isEmpty()) return
    val settings = app.widgetSettings()
    val previous = widgetChanges.getAndUpdate { settings }
    val goalChanged = (previous?.goal ?: 0L) != settings.goal
    val glance = GlanceAppWidgetManager(app)
    for ((kind, ids) in installed) {
        // A goal can change between binding two copies and Glance starting
        // its workers. Refresh both dials with their own saved appearance now.
        // Routine imports and unrelated widgets stay on the normal path.
        if (goalChanged && kind.displaysGoal) WidgetPublisher(kind).send(app, manager, ids)
        app.scope.launch {
            for (id in ids) {
                try {
                    UsageWidget(kind).update(app, glance.getGlanceIdBy(id))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IllegalArgumentException) {
                    // A launcher may remove a copy while the snapshot is being published.
                }
            }
        }
    }
}

// Glance can keep a session running across a goal, theme or break change.
private val widgetChanges = MutableStateFlow<WidgetSettings?>(null)

internal class UsageWidget(private val kind: WidgetKind) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.tracker
        val readings = app.widgetState
        val number = GlanceAppWidgetManager(app).getAppWidgetId(id)
        val hiddenAtStart = app.widgetHidden(number)
        if (!hiddenAtStart && !readings.value.ready) app.refresh()
        val initialIcons = if (!hiddenAtStart && kind == WidgetKind.Apps) withContext(Dispatchers.IO) {
            val state = app.widgetSnapshot(kind, readings.value)
            app.widgetIcons(readWidget(kind, state, app.widgetSettings(), app.widgetHidden(number)))
        } else emptyMap()
        provideContent {
            val size = LocalSize.current
            val options = LocalAppWidgetOptions.current
            // The Glance session may still hold the options from before a host switch.
            val hidden = options.isKeyguard() || app.widgetHidden(number)
            val look = WidgetLook.decode(currentState<Preferences?>()?.get(widgetLookKey))
            val raw by readings.collectAsState()
            val changes by widgetChanges.collectAsState()
            val settings = remember(changes, raw, options, look) { app.widgetSettings() }
            val visible = if (hidden) raw else app.widgetSnapshot(kind, raw)
            val reading = remember(hidden, visible, settings) { readWidget(kind, visible, settings, hidden) }
            // A newly ranked app can enter the list while the same session is active.
            val ids = reading.apps.map { it.id }
            val icons by produceState(initialIcons, ids) {
                if (ids.isEmpty()) value = emptyMap()
                else if (ids.toSet() != initialIcons.keys || value !== initialIcons)
                    value = withContext(Dispatchers.IO) { app.widgetIcons(reading) }
            }
            val alternatives = if (Build.VERSION.SDK_INT >= 31) {
                BundleCompat.getParcelableArrayList(options, AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
                    ?.size?.takeIf { it > 0 } ?: 2
            } else 2
            // Avoid rerasterizing when the import time changes but the visible minute,
            // chart, timer and appearance are identical.
            val views = remember(size, reading, look, alternatives, icons, settings.theme,
                settings.fontScale, app.resources.configuration.uiMode, app.resources.configuration.densityDpi,
                app.resources.configuration.layoutDirection) {
                val w = size.width.value.takeIf { it > 0 } ?: (kind.columns * 84f - 16f)
                val h = size.height.value.takeIf { it > 0 } ?: 152f
                app.widgetViews(number, reading, look, settings, icons, w, h, alternatives)
            }
            AndroidRemoteViews(views, GlanceModifier.fillMaxSize().appWidgetBackground())
        }
    }
}

internal fun Context.widgetViews(
    id: Int, reading: WidgetReading, look: WidgetLook, settings: WidgetSettings,
    icons: Map<String,Bitmap>, w: Float, h: Float, alternatives: Int = 1
): RemoteViews {
    val art = WidgetArt(this, reading, look, settings, icons, allowStart = id != AppWidgetManager.INVALID_APPWIDGET_ID)
    val bitmap = art.bitmap(w,h,resources.displayMetrics.density,alternatives)
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
        return RemoteViews(packageName, R.layout.widget_pin).apply {
            setImageViewBitmap(R.id.widget_face, bitmap)
            setContentDescription(R.id.widget_face, reading.description)
        }
    }
    val route = pageIntent(this,reading.open).setIdentifier("widget-$id-${reading.open}")
        .putExtra("fromWidget",reading.kind.name)
    val pending = PendingIntent.getActivity(this,id,route,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return RemoteViews(packageName, R.layout.widget_face).apply {
        setImageViewBitmap(R.id.widget_face, bitmap)
        setContentDescription(R.id.widget_face,reading.description)
        setOnClickPendingIntent(R.id.widget_face,pending)
        val start = art.canStart(w,h)
        setViewVisibility(R.id.widget_play, if (start) View.VISIBLE else View.GONE)
        if (start) {
            setContentDescription(R.id.widget_play, "Start ${reading.startMinutes} minute focus session")
            setOnClickPendingIntent(R.id.widget_play, WidgetActions.start(this@widgetViews, id,
                requireNotNull(reading.startMinutes)))
        } else {
            // A host can reapply this layout over the previous idle state.
            setContentDescription(R.id.widget_play, null)
            setOnClickPendingIntent(R.id.widget_play, null)
        }
    }
}
