package app.hyprtrack

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.background
import androidx.glance.color.ColorProvider as DayNight
import androidx.glance.layout.*
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DateStyle
import java.util.Locale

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

private enum class Kind(val title: String, val page: String) {
    Screen("Screen time", TODAY), Goal("Daily goal", "Limits"), Apps("Top apps", APPS),
    Week("Last 7 days", INSIGHTS), Focus("Focus", FOCUS), Pickups("Pickups", INSIGHTS),
    Network("Data today", FLOW)
}

private val kinds = mapOf(
    TodayWidget::class.java to Kind.Screen, GoalWidget::class.java to Kind.Goal,
    TopAppsWidget::class.java to Kind.Apps, WeekWidget::class.java to Kind.Week,
    FocusWidget::class.java to Kind.Focus, PickupsWidget::class.java to Kind.Pickups,
    NetworkWidget::class.java to Kind.Network
)

abstract class HomeWidget : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget get() = UsageWidget(kinds.getValue(javaClass))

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
    return kinds.keys.any { manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
}

private data class WidgetSettings(val theme: String?, val goal: Long, val breakEnd: Long, val fontScale: Float = 1f)
private fun Tracker.widgetSettings() = WidgetSettings(
    prefs.getString("theme", "system"), prefs.getInt("goalMinutes", 0) * MINUTE,
    prefs.getLong("breakUntil", 0L), resources.configuration.fontScale.coerceAtLeast(1f)
)

// Glance may reuse a running composition. Observe settings as well as Tracker.state so
// edits to a goal or a break update an already visible widget. No report goes to disk.
private val widgetSettings = MutableStateFlow(WidgetSettings("system", 0L, 0L))

fun updateWidgets(context: Context, snapshot: State) {
    val app = context.tracker
    val focus = ComponentName(app, FocusWidget::class.java)
    val enabled = if (snapshot.focusEnabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else if (app.resources.getBoolean(R.bool.focus_provider_enabled)) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    val pm = app.packageManager
    if (pm.getComponentEnabledSetting(focus) != enabled) {
        pm.setComponentEnabledSetting(focus, enabled, PackageManager.DONT_KILL_APP)
    }
    widgetSettings.value = app.widgetSettings()
    val manager = AppWidgetManager.getInstance(app)
    val glance = GlanceAppWidgetManager(app)
    for ((receiver, kind) in kinds) {
        val ids = manager.getAppWidgetIds(ComponentName(app, receiver))
        if (ids.isEmpty()) continue
        app.scope.launch {
            for (id in ids) {
                try {
                    UsageWidget(kind).update(app, glance.getGlanceIdBy(id))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IllegalArgumentException) {
                    // The launcher may have removed this instance after the ID lookup.
                }
            }
        }
    }
}

private class UsageWidget(private val kind: Kind) : GlanceAppWidget() {
    override val stateDefinition = null
    override val sizeMode = SizeMode.Responsive(setOf(
        DpSize(110.dp, 76.dp), DpSize(140.dp, 110.dp), DpSize(220.dp, 90.dp),
        DpSize(140.dp, 164.dp), DpSize(280.dp, 76.dp),
        DpSize(220.dp, 136.dp), DpSize(280.dp, 190.dp)
    ))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.tracker
        if (!app.state.value.ready) app.refresh()
        widgetSettings.value = app.widgetSettings()
        provideContent {
            val state by app.state.collectAsState()
            val settings by widgetSettings.collectAsState()
            GlanceTheme { WidgetFace(kind, state, settings) }
        }
    }
}

private data class Palette(
    val paper: ColorProvider, val text: ColorProvider, val secondary: ColorProvider,
    val highlight: ColorProvider, val track: ColorProvider
)

@Composable private fun palette(theme: String?): Palette {
    if (Build.VERSION.SDK_INT >= 31 && theme == "dynamic") {
        val c = GlanceTheme.colors
        return Palette(c.widgetBackground, c.onSurface, c.onSurfaceVariant, c.primary, c.surfaceVariant)
    }
    fun tone(day: Long, night: Long) = when (theme) {
        "light" -> ColorProvider(Color(day))
        "dark", "amoled" -> ColorProvider(Color(night))
        else -> DayNight(Color(day), Color(night))
    }
    if (theme == "original") return Palette(
        tone(0xffffffff, 0xff171717), tone(0xff111827, 0xffe8e8e8), tone(0xff545b67, 0xffb2b2b2),
        tone(0xffa44714, 0xffe99359), tone(0xffe6e6eb, 0xff383838)
    )
    return Palette(
        if (theme == "amoled") ColorProvider(Color.Black) else tone(0xfffafafc, 0xff191a1e),
        tone(0xff151b29, 0xfff6f6f7), tone(0xff565e70, 0xffbabcc7),
        tone(0xffb84407, 0xffffa371), tone(0xffe6e6eb, 0xff373840)
    )
}

private data class Face(val colors: Palette, val width: Float, val height: Float) {
    val wide get() = width >= 210
    val tall get() = height >= 132
    val large get() = height >= 180
    val tiny get() = height < 55 || width < 86
    val caption get() = height >= 92 || (wide && height >= 86)
    val size get() = when {
        tiny -> 15
        width < 136 -> 18
        !wide -> 23
        large -> 32
        tall -> 27
        else -> 23
    }

    @Composable fun line(text: String, color: ColorProvider = colors.secondary, sp: Int = 12,
                         weight: FontWeight = FontWeight.Normal, modifier: GlanceModifier = GlanceModifier) {
        Text(text, modifier, style = TextStyle(color = color, fontSize = sp.sp, fontWeight = weight), maxLines = 1)
    }

    @Composable fun value(text: String) {
        line(text, colors.text, if (!wide && text.length > 7) 17 else size, FontWeight.Bold)
    }

    @Composable fun progress(ratio: Float) {
        LinearProgressIndicator(ratio.coerceIn(0f, 1f), GlanceModifier.fillMaxWidth().height(8.dp),
            colors.highlight, colors.track)
    }
}

@Composable private fun WidgetFace(kind: Kind, s: State, settings: WidgetSettings) {
    val context = LocalContext.current
    val size = LocalSize.current
    val scale = settings.fontScale
    val face = Face(palette(settings.theme), size.width.value / scale, size.height.value / scale)
    val host = LocalAppWidgetOptions.current.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY)
    val hidden = (host and AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD) != 0 ||
        (kind == Kind.Focus && !s.focusEnabled)
    val needsAccess = kind != Kind.Focus && !s.allowed
    val page = if (hidden || needsAccess) TODAY else kind.page
    val padding = when {
        face.large -> 15.dp
        face.tall -> 11.dp
        face.tiny -> 3.dp
        else -> 7.dp
    }
    Column(GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(22.dp)
        .background(face.colors.paper).clickable(actionStartActivity(pageIntent(context, page)))
        .padding(horizontal = if (face.wide) 16.dp else if (face.tiny) 5.dp else 10.dp, vertical = padding),
        verticalAlignment = Alignment.CenterVertically) {
        with(face) {
            when {
                hidden -> line("HyprTrack", colors.highlight, 15, FontWeight.Bold)
                !s.ready -> line("Open HyprTrack", colors.text, 14)
                needsAccess -> {
                    line(kind.title, colors.highlight, 13, FontWeight.Medium)
                    line("Set up", colors.text, 18, FontWeight.Bold)
                    if (caption) line("Usage Access")
                }
                else -> {
                    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val title = when {
                            kind == Kind.Focus && s.timer != null -> "Focus ends"
                            kind == Kind.Focus && settings.breakEnd > 0 -> "Break ends"
                            tiny && kind == Kind.Screen -> "Today"
                            tiny && kind == Kind.Week -> "7 days"
                            else -> kind.title
                        }
                        line(title, colors.highlight, if (tiny) 11 else 13, FontWeight.Bold, GlanceModifier.defaultWeight())
                        val stamp = if (kind == Kind.Network) s.current.networkThrough ?: 0 else s.updated
                        if (wide && kind != Kind.Focus && stamp > 0) line(clock(stamp))
                    }
                    if (tall) Spacer(GlanceModifier.height(5.dp))
                    Content(kind, s, settings)
                }
            }
        }
    }
}

@Composable private fun Face.Content(kind: Kind, s: State, settings: WidgetSettings) {
    val day = s.current
    val goal = settings.goal
    if (!day.hasUsageReading && (kind == Kind.Screen || kind == Kind.Apps || (kind == Kind.Goal && goal > 0))) {
        line("No reading", colors.text, 15, FontWeight.Medium)
        return
    }
    when (kind) {
        Kind.Screen -> {
            value(duration(day.total))
            if (tall && day.hours.any { it > 0L }) {
                val periods = day.hours.chunked(3).map { it.sum() }
                bars(periods, periods.indices.map { "${it * 3}:00" }, labels = false)
            }
            if (caption) line(if (wide && goal > 0) "Daily goal · ${duration(goal)}" else "Today")
        }
        Kind.Goal -> if (goal <= 0) {
            line("Set a goal", colors.text, if (wide) 22 else 16, FontWeight.Bold)
            if (caption) line("Tap to choose")
        } else {
            val ratio = day.total.toFloat() / goal
            value("${day.total * 100 / goal}%")
            progress(ratio)
            if (caption) line(when {
                day.total == goal -> "Goal reached"
                day.total > goal -> "${duration(day.total - goal)} over"
                else -> "${duration(goal - day.total)} left"
            })
            if (tall) line("${duration(day.total)} of ${duration(goal)}")
        }
        Kind.Apps -> {
            val apps = day.apps.entries.filter { !it.key.startsWith('#') && it.value > 0L }
                .sortedByDescending { it.value }.take(when {
                    !wide -> 1
                    large -> 4
                    tall -> 3
                    else -> 2
                })
            if (apps.isEmpty()) line("No apps yet", colors.text, 15)
            for ((id, ms) in apps) {
                if (wide) {
                    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        line(s.label(id), colors.text, 14, FontWeight.Medium, GlanceModifier.defaultWeight())
                        line(duration(ms))
                    }
                } else {
                    line(s.label(id), colors.text, 15, FontWeight.Bold)
                    if (!tiny) line(duration(ms))
                }
                if (tall || (!wide && caption)) progress(ms.toFloat() / day.total.coerceAtLeast(1))
            }
        }
        Kind.Week -> {
            val dates = (6L downTo 0L).map { s.today.minusDays(it) }
            val times = dates.map { date -> s.days.firstOrNull { it.date == date && it.hasUsageReading }?.total }
            val days = dates.map { it.dayOfWeek.getDisplayName(DateStyle.SHORT, Locale.getDefault()) }
            if (times.all { it == null }) line("No readings", colors.text, 15)
            else {
                if (tall) value(duration(times.filterNotNull().sum()))
                bars(times, days, labels = true)
                if (large) line("${times.count { it != null }} days recorded")
            }
        }
        Kind.Focus -> {
            val app = LocalContext.current.tracker
            val timer = s.timer
            val now = System.currentTimeMillis()
            val end = timer?.let { now + app.remaining(it) } ?: settings.breakEnd
            if (end > now) {
                value(clock(end))
                if (caption) line(if (timer == null) "Take a break" else "In progress")
                if (tall) line("Today · ${duration(day.focusMs)} completed")
            } else {
                value(duration(day.focusMs))
                if (caption) line(if (wide) "Today · Start a session" else "Today")
            }
        }
        Kind.Pickups -> {
            val count = day.pickups
            if (count == null) line("No count", colors.text, 16, FontWeight.Medium)
            else value(count.toString())
            if (tall) day.pickupHours?.let { hours ->
                val periods = hours.chunked(3).map { it.sum().toLong() }
                bars(periods, periods.indices.map { "${it * 3}:00" }, labels = false, counts = true)
            }
            if (caption) line(day.unlocks?.let { "$it unlocks" } ?: "Today")
        }
        Kind.Network -> {
            val wifi = day.wifi?.values?.sumOf { it.total }
            val mobile = day.mobile?.values?.sumOf { it.total }
            when {
                wifi == null && mobile == null -> line("No data", colors.text, 16, FontWeight.Medium)
                else -> {
                    val total = (wifi ?: 0) + (mobile ?: 0)
                    value(formatBytes(total))
                    if (tall && wifi != null && mobile != null && total > 0) progress(mobile.toFloat() / total)
                    if (caption) line(when {
                        wifi == null -> "Mobile only"
                        mobile == null -> "Wi-Fi only"
                        else -> "Mobile ${formatBytes(mobile)}"
                    })
                    if (tall && wifi != null && mobile != null) line("Wi-Fi ${formatBytes(wifi)}")
                }
            }
        }
    }
}

@Composable private fun Face.bars(values: List<Long?>, names: List<String>, labels: Boolean, counts: Boolean = false) {
    val peak = (values.filterNotNull().maxOrNull() ?: 0L).coerceAtLeast(1L)
    val maxHeight = if (large) 50 else if (tall) 28 else if (tiny) 15 else 19
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        values.forEachIndexed { index, ms ->
            val color = if (labels && index != values.lastIndex) colors.secondary else colors.highlight
            val name = names[index]
            val description = when {
                ms == null -> "No record"
                counts -> "$ms pickups"
                else -> duration(ms)
            }
            Column(GlanceModifier.defaultWeight().semantics { contentDescription = "$name, $description" },
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (ms == null) line("–") else {
                    val h = if (ms == 0L) 2 else (ms.toFloat() * maxHeight / peak).toInt().coerceAtLeast(4)
                    Box(GlanceModifier.width(if (wide) 13.dp else 7.dp).height(h.dp)
                        .background(if (ms == 0L) colors.track else color).cornerRadius(4.dp)) {}
                }
                if (labels && !tiny) line(if (wide) name else name.take(1), color, 11)
            }
        }
    }
}
