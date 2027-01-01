package app.hyprtrack

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** One launcher provider per purpose. Changing the size or look never needs another provider. */
internal enum class WidgetKind(
    val label: String, val short: String, val page: String, val provider: Class<out HomeWidget>,
    val columns: Int = 3,
) {
    Screen("Screen time", "Today", TODAY, TodayWidget::class.java),
    Goal("Daily goal", "Goal", "Limits", GoalWidget::class.java, 2),
    Apps("Top apps", "Top app", APPS, TopAppsWidget::class.java, 3),
    Week("Last 7 days", "7 days", INSIGHTS, WeekWidget::class.java, 4),
    Pickups("Pickups", "Pickups", INSIGHTS, PickupsWidget::class.java, 2),
    Network("Data today", "Data", FLOW, NetworkWidget::class.java),
    Focus("Focus", "Focus", FOCUS, FocusWidget::class.java);

    fun component(context: Context) = ComponentName(context, provider)

    companion object {
        fun find(context: Context, id: Int): WidgetKind? {
            val receiver = AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider ?: return null
            return entries.firstOrNull { it.component(context) == receiver }
        }
    }
}

internal data class WidgetLook(val theme: String = "app", val plain: Boolean = false, val opacity: Int = 100) {
    fun encoded() = listOf(theme, if (plain) "1" else "0", opacity).joinToString("/")

    companion object {
        const val MIN_OPACITY = 75
        fun decode(value: String?): WidgetLook {
            val parts = value?.split('/', limit = 3) ?: return WidgetLook()
            val theme = parts[0].takeIf { it in setOf("app", "light", "dark", "amoled", "dynamic") } ?: "app"
            val alpha = parts.getOrNull(2)?.toIntOrNull()?.coerceIn(MIN_OPACITY, 100) ?: 100
            return WidgetLook(theme, parts.getOrNull(1) == "1", alpha)
        }
    }
}

internal data class WidgetSettings(
    val theme: String, val goal: Long, val preset: Int, val timerEnd: Long, val breakEnd: Long,
    val now: Long, val fontScale: Float
)

internal val Tracker.widgetGoal get() = prefs.getInt("goalMinutes", 0) * MINUTE

internal fun Tracker.widgetSettings(): WidgetSettings {
    val now = System.currentTimeMillis()
    val timerLeft = timer()?.let { remaining(it) } ?: 0L
    val breakLeft = breakRemaining()
    return WidgetSettings(
        themeKey(), widgetGoal,
        prefs.getInt("focusMinutes", 25).coerceIn(1, 180),
        if (timerLeft > 0) now + timerLeft else 0L,
        if (breakLeft > 0) now + breakLeft else 0L,
        now, resources.configuration.fontScale
    )
}

internal data class WidgetApp(val id: String, val label: String, val time: String, val fraction: Float)
internal data class WidgetReading(
    val kind: WidgetKind,
    val value: String,
    val title: String = kind.label,
    val detail: String = "",
    val footer: String = "",
    val stamp: String = "",
    val stale: Boolean = false,
    val notice: Boolean = false,
    val bins: List<Long?> = emptyList(),
    val labels: List<String> = emptyList(),
    val fraction: Float? = null,
    val apps: List<WidgetApp> = emptyList(),
    val startMinutes: Int? = null,
    val end: Long = 0L,
    val open: String = kind.page
) {
    val description: String get() = buildList {
        if (notice) {
            if (title.isNotBlank()) add(title)
            add(value)
            if (detail.isNotBlank()) add(detail)
        } else when (kind) {
            WidgetKind.Screen -> {
                add("Screen time today, $value")
                // Without a goal, both visual layouts use the short peak note.
                if (detail != footer) add(detail)
            }
            WidgetKind.Goal -> {
                add("Daily screen time goal, $value used")
                add(footer)
                add(detail)
            }
            WidgetKind.Apps -> {
                add("Top apps by screen time today")
                apps.forEach { add("${it.label} ${it.time}") }
            }
            WidgetKind.Week -> {
                add("Screen time over the last 7 days, $value")
                add(detail.replace("daily avg", "daily average"))
                add(footer)
                if (bins.contains(null)) {
                    add(bins.lastOrNull()?.let { "Today " + duration(it) } ?: "Today unavailable")
                    val missing = labels.filterIndexed { i, _ -> bins[i] == null }
                    add("No reading for " + missing.joinToString(", "))
                }
            }
            WidgetKind.Pickups -> {
                add(if (value == "1") "1 pickup today" else "$value pickups today")
                if (detail != "Today") add(detail)
            }
            WidgetKind.Network -> {
                add("Data used today, $value")
                add(detail)
                add(footer)
                addAll(labels)
            }
            WidgetKind.Focus -> {
                add(if (end > 0) "$title at $value" else "Focus preset, $value")
                add("$detail today")
            }
        }
        bins.peakIndex()?.let { i ->
            val amount = requireNotNull(bins[i])
            val unit = when {
                kind != WidgetKind.Pickups -> duration(amount)
                amount == 1L -> "1 pickup"
                else -> "$amount pickups"
            }
            add("Peak ${labels.getOrNull(i) ?: hourLabel(i)}, $unit")
        }
        when {
            stale && stamp == "Refresh" -> add("Last reading may be out of date. Tap to refresh")
            stale -> add("Last reading $stamp")
            stamp.isNotBlank() -> add("Updated $stamp")
        }
    }.joinToString(". ")
}

internal fun hourLabel(hour: Int): String = java.time.LocalTime.of(hour, 0)
    .format(DateTimeFormatter.ofPattern("h a"))

internal fun List<Long?>.peakIndex() = indices.maxByOrNull { this[it] ?: 0L }?.takeIf { (this[it] ?: 0L) > 0 }

private fun List<Long?>.peakNote() = peakIndex()?.let { "Peak " + hourLabel(it) }.orEmpty()

/** Only Tracker.state (phone data) is accepted by widget entry points. No report or bitmap is saved. */
internal fun readWidget(kind: WidgetKind, s: State, settings: WidgetSettings, hidden: Boolean = false): WidgetReading {
    fun status(value: String, hint: String = "", page: String = kind.page) =
        WidgetReading(kind, value, detail = hint, notice = true, open = page)
    if (hidden || (kind == WidgetKind.Focus && !s.focusEnabled))
        return WidgetReading(kind, "HyprTrack", title = "", notice = true, open = TODAY)
    if (!s.ready) return status("Open app", "Waiting for a reading", TODAY)
    if (kind != WidgetKind.Focus && !s.allowed) return status("Set up", "Allow Usage Access", TODAY)
    val day = s.current
    val now = settings.now
    val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
    if (s.today != today) return status("Refresh", "Tap for today’s report", TODAY)
    val at = if (kind == WidgetKind.Network) day.networkThrough ?: 0 else s.updated
    val stale = at > 0 && now - at > (if (kind == WidgetKind.Network) 120 else 65) * MINUTE || s.problem != null
    val stamp = when {
        at <= 0L -> if (stale) "Refresh" else ""
        Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate() != today ->
            Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM"))
        else -> clock(at)
    }
    val goal = settings.goal
    val total = day.total
    // Older daily snapshots may have bins without an explicit end of coverage.
    // Do not mark the hours after the import as measured zero.
    fun hourlyDay() = if (day.coverageThrough != null) day else
        day.copy(coverageThrough = s.updated.takeIf { it in 1..now } ?: now)
    if (kind == WidgetKind.Goal && goal <= 0) return status("Set goal", "Choose a daily target")
    if (kind in listOf(WidgetKind.Screen, WidgetKind.Goal, WidgetKind.Apps) && !day.hasUsageReading)
        return status("No reading", "Tap to refresh")
    val reading = when (kind) {
        WidgetKind.Screen -> {
            val observed = hourlyDay()
            val bins = if (day.detailed) day.hours.mapIndexed { i, v -> v.takeIf { observed.includesHour(i) } } else emptyList()
            val peak = bins.peakNote()
            WidgetReading(kind, duration(total), detail = if (goal > 0) "Goal " + duration(goal) else peak,
                footer = peak, bins = bins)
        }
        WidgetKind.Goal -> {
            val ratio = total.toFloat() / goal
            WidgetReading(kind, "${total * 100 / goal}%", detail = when {
                total > goal -> duration(total - goal) + " over"
                total < goal -> duration(goal - total) + " left"
                else -> "Goal reached"
            }, footer = duration(total) + " of " + duration(goal), fraction = ratio)
        }
        WidgetKind.Week -> {
            val dates = (6L downTo 0L).map { s.today.minusDays(it) }
            val bins = dates.map { d -> s.days.lastOrNull { it.date == d && it.hasUsageReading }?.total }
            val days = bins.filterNotNull()
            if (days.isEmpty()) return status("No readings", "Tap to refresh")
            val names = dates.map { it.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
            WidgetReading(kind, duration(days.sum()), detail = duration(days.sum() / days.size) + " daily avg",
                footer = if (days.size < 7) "${days.size} of 7 days recorded" else "Today " + duration(days.last()),
                bins = bins, labels = names)
        }
        WidgetKind.Apps -> {
            val eligible = day.apps.filter { (id, time) ->
                time > 0 && !id.startsWith('#') && !id.startsWith("desktop:") && id !in s.excluded
            }
            val phoneTime = eligible.values.sum()
            val top = eligible.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }
                .thenBy { s.label(it.key).lowercase() }.thenBy { it.key }).take(7).map { (id, time) ->
                WidgetApp(id, s.label(id).ifBlank { id }, duration(time), time.toFloat() / phoneTime)
            }
            if (top.isEmpty()) status("No apps", "No activity yet")
            else WidgetReading(kind, top.first().time, apps = top)
        }
        WidgetKind.Pickups -> {
            val count = day.pickups ?: return status("No count", "Pickups unavailable")
            val observed = hourlyDay()
            val bins = day.pickupHours?.mapIndexed { i, v ->
                v.toLong().takeIf { v > 0 || observed.includesHour(i) }
            }.orEmpty()
            WidgetReading(kind, count.toString(), detail = day.unlocks?.let { if (it == 1) "1 unlock" else "$it unlocks" }
                ?: "Today", footer = bins.peakNote(), bins = bins)
        }
        WidgetKind.Network -> {
            val wifi = day.wifi?.values?.fold(Transfer(), Transfer::plus)
            val mobile = day.mobile?.values?.fold(Transfer(), Transfer::plus)
            if (wifi == null && mobile == null) return status("No data", "No network reading")
            val sum = (wifi ?: Transfer()) + (mobile ?: Transfer())
            val share = if (wifi != null && mobile != null && sum.total > 0) wifi.total.toFloat() / sum.total else null
            WidgetReading(kind, formatBytes(sum.total), detail = when {
                mobile == null -> "Wi-Fi only"
                wifi == null -> "Mobile only"
                else -> "Wi-Fi " + formatBytes(wifi.total)
            }, footer = when {
                mobile == null -> "Mobile unavailable"
                wifi == null -> "Wi-Fi unavailable"
                else -> "Mobile " + formatBytes(mobile.total)
            },
                fraction = share, labels = listOf("Down " + formatBytes(sum.rx), "Up " + formatBytes(sum.tx)))
        }
        WidgetKind.Focus -> {
            val timer = settings.timerEnd > now
            val end = if (timer) settings.timerEnd else settings.breakEnd
            val done = duration(day.focusMs) + " completed"
            return if (end > now) WidgetReading(kind, clock(end), if (timer) "Focus ends" else "Break ends",
                detail = done, end = end)
            else WidgetReading(kind, duration(settings.preset * MINUTE), detail = done, startMinutes = settings.preset)
        }
    }
    return reading.copy(stamp = stamp, stale = stale)
}
