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
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

// Android can clear a provider's RemoteViews without changing its options or data.
// A running Glance session otherwise has no change to publish for that request.
private val launcherUpdates by lazy { WidgetKind.entries.associateWith { mutableIntStateOf(0) } }

abstract class HomeWidget : GlanceAppWidgetReceiver() {
    private val kind = WidgetKind.entries.first { it.provider == javaClass }
    override val glanceAppWidget: GlanceAppWidget get() = UsageWidget(kind)

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        launcherUpdates.getValue(kind).intValue++
        super.onUpdate(context, appWidgetManager, appWidgetIds)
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
    require(WidgetKind.find(this, id) == kind)
    val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(id)
    updateAppWidgetState(this, glanceId) { it[widgetLookKey] = look.encoded() }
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
    widgetChanges.value = app.widgetSettings()
    val glance = GlanceAppWidgetManager(app)
    for ((kind, ids) in installed) {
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
        if (!readings.value.ready) app.refresh()
        val number = GlanceAppWidgetManager(app).getAppWidgetId(id)
        val initialIcons = if (kind == WidgetKind.Apps) withContext(Dispatchers.IO) {
            app.widgetIcons(readWidget(kind, readings.value, app.widgetSettings()))
        } else emptyMap()
        provideContent {
            val size = LocalSize.current
            val options = LocalAppWidgetOptions.current
            val category = options.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY)
            val hidden = category and AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD != 0
            val look = WidgetLook.decode(currentState<Preferences?>()?.get(widgetLookKey))
            val raw by readings.collectAsState()
            val changes by widgetChanges.collectAsState()
            val settings = remember(changes,raw.timer) { app.widgetSettings() }
            val reading = remember(hidden, raw, settings) { readWidget(kind,raw,settings,hidden) }
            // A newly ranked app can enter the list while the same session is active.
            val ids = reading.apps.map { it.id }
            val icons by produceState(initialIcons, ids) {
                if (ids.isEmpty()) value = emptyMap()
                else if (ids.toSet() != initialIcons.keys || value !== initialIcons)
                    value = withContext(Dispatchers.IO) { app.widgetIcons(reading) }
            }
            val alternatives = if (Build.VERSION.SDK_INT >= 31) {
                BundleCompat.getParcelableArrayList(options, AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
                    ?.size?.coerceAtLeast(1) ?: 2
            } else 2
            // Avoid rerasterizing when the import time changes but the visible minute,
            // chart, timer and appearance are identical.
            val views = remember(size, reading, look, alternatives, icons, settings.theme,
                settings.fontScale, app.resources.configuration.uiMode, app.resources.configuration.densityDpi) {
                val w = size.width.value.takeIf { it > 0 } ?: (kind.columns * 84f - 16f)
                val h = size.height.value.takeIf { it > 0 } ?: 152f
                app.widgetViews(number, reading, look, settings, icons, w, h, alternatives)
            }
            // Reattach the cached layout on a launcher request without redrawing its bitmap.
            key(launcherUpdates.getValue(kind).intValue) {
                AndroidRemoteViews(views, GlanceModifier.fillMaxSize().appWidgetBackground())
            }
        }
    }
}

internal fun Context.widgetViews(
    id: Int, reading: WidgetReading, look: WidgetLook, settings: WidgetSettings,
    icons: Map<String,Bitmap>, w: Float, h: Float, alternatives: Int = 1
): RemoteViews {
    val art = WidgetArt(this, reading, look, settings, icons)
    val bitmap = art.bitmap(w,h,resources.displayMetrics.density,alternatives)
    if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
        return RemoteViews(packageName, R.layout.widget_pin).apply {
            setImageViewBitmap(R.id.widget_face, bitmap)
            setContentDescription(R.id.widget_face, reading.description)
        }
    }
    val route = pageIntent(this,reading.open).putExtra("fromWidget",reading.kind.name)
    val pending = PendingIntent.getActivity(this,id,route,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    return RemoteViews(packageName, R.layout.widget_face).apply {
        setImageViewBitmap(R.id.widget_face, bitmap)
        setContentDescription(R.id.widget_face,reading.description)
        setOnClickPendingIntent(R.id.widget_face,pending)
        val start = art.canStart(w,h)
        setViewVisibility(R.id.widget_play, if (start) View.VISIBLE else View.GONE)
        if (start) {
            setContentDescription(R.id.widget_play, "Start ${reading.startMinutes} minute focus session")
            setOnClickPendingIntent(R.id.widget_play,WidgetActions.start(this@widgetViews,id))
        }
    }
}
