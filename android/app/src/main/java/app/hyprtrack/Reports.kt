package app.hyprtrack

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable internal fun PairOfMetrics(first: String, value: String, second: String, other: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 205.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric(first, value)
                Metric(second, other)
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Metric(first, value, Modifier.weight(1f))
            Metric(second, other, Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ReportHeader(title: String, action: String, glyph: String? = null, onAction: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Title(title, 20, modifier = Modifier.padding(vertical = 12.dp))
        TextButton(onClick = onAction) {
            if (glyph != null) {
                Glyph(glyph, accent, 18)
                Spacer(Modifier.width(7.dp))
            }
            Text(action)
        }
    }
}

@Composable internal fun Rule() {
    Gap(14)
    HorizontalDivider(color = divider)
    Gap(14)
}

internal fun fraction(part: Long, total: Long) = part.toFloat() / total.coerceAtLeast(1L)
internal fun percent(part: Long, total: Long): String {
    if (total <= 0L) return "Unavailable"
    val share = part * 100.0 / total
    return when {
        part in 1 until total && share < 1 -> "<1%"
        part < total && share > 99 -> ">99%"
        else -> "${share.roundToInt()}%"
    }
}

@Composable private fun UsageComparison(
    s: State, range: ReportRange, total: Long, previous: Report?, priorNote: String?
) {
    if (previous == null) {
        Note(priorNote ?: "A comparison needs matching coverage in the previous period.")
        return
    }
    val cutoff = if (range.through == s.today) " at the same time of day" else ""
    Note("${changeSentence(total, previous.total, ::duration)} for ${range.previous.label}$cutoff.", color = accent)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun Overview(
    s: State, report: Report, range: ReportRange, previous: Report?, priorNote: String?,
    categories: Map<String, Classification>, remote: Boolean, wide: Boolean,
    inspect: (String) -> Unit, go: (String) -> Unit, plotHeight: Dp = 136.dp
) {
    val readings = report.days.count { it.hasUsageReading }
    val hourly = range.count == 1
    val parts = remember(report, range) {
        if (hourly) emptyList() else range.buckets(report.days,
            if (range.count > 62) Interval.MONTH else Interval.DAY)
    }
    var selected by remember { mutableIntStateOf(-1) }
    val points = remember(report, parts) {
        if (hourly) hourReadings(report.hours, report.days.singleOrNull()) else parts.map { part ->
            val days = part.days.filter { it.hasUsageReading }
            Reading(part.label, part.tick, days.takeIf { it.isNotEmpty() }?.sumOf { it.total },
                if (part.range.count > 1) "${days.size} of ${part.range.count} days recorded" else null)
        }
    }
    Split(wide, {
        Panel {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Note("Screen time", Modifier.padding(end = 12.dp))
                Note(range.label)
            }
            Gap(3)
            if (readings == 0) {
                Title("No readings", 26)
                Gap(6)
                Note("No screen time was recorded for these dates. Try another date range.")
            } else {
                Title(duration(report.total), 42)
                Gap(8)
                if (!hourly || report.hours.sum() > 0 || report.total == 0L)
                    SeriesChart(points, "Screen time by ${if (hourly) "hour" else if (range.count > 62) "month" else "day"}",
                        selectedIndex = selected, plotHeight = plotHeight) {
                        selected = it
                    }
                else Note("Hourly history is unavailable for this day.")
                if (range.count > 1) {
                    Gap(8)
                    Note("${duration(report.total / readings)} per recorded day · $readings of ${range.count} days")
                } else if (!remote && s.updated > 0 && range.through == s.today) Note("Updated at ${clock(s.updated)}")
                if (!remote) {
                    Gap(8)
                    UsageComparison(s, range, report.total, previous, priorNote)
                }
            }
        }
    }, {
        Panel {
            ReportHeader("Top apps", "All apps", APPS) { go(APPS) }
            val apps = remember(report, selected) {
                when {
                    selected < 0 -> report.apps
                    hourly -> report.appHours.map { (id, bins) -> id to bins[selected] }
                        .filter { it.second > 0 }.sortedByDescending { it.second }
                    else -> Report(parts[selected].days).apps
                }
            }
            val total = apps.sumOf { it.second }
            if (selected >= 0) Row(verticalAlignment = Alignment.CenterVertically) {
                Note(points[selected].label, Modifier.weight(1f), color = accent)
                TextButton(onClick = { selected = -1 }) { Text("Reset") }
            }
            if (apps.isEmpty()) Note(if (selected < 0) "No app activity for these dates."
                else "No app breakdown for this interval.")
            apps.take(5).forEach { (id, ms) ->
                val detail = if (remote) null else s.limits[id]?.let { "Daily limit · $it min" }
                    ?: categories[id]?.category?.takeUnless { it == "Uncategorized" }
                key(id) {
                    AppRow(s.label(id), if (remote) "#remote" else id, duration(ms),
                        fraction(ms, total), detail) { inspect(id) }
                }
            }
        }
    })
}

@Composable internal fun ActivityEntry(open: () -> Unit) {
    Panel {
        ReportHeader("Activity", "All apps", APPS, open)
        Note("Find installed or excluded apps and review your timeline.")
    }
}

@Composable internal fun DashboardStats(
    s: State, report: Report, range: ReportRange, categories: Map<String, Classification>,
    remote: Boolean, wide: Boolean, go: (String) -> Unit
) {
    val days = report.days.filter { it.hasUsageReading }
    val longest = days.maxOfOrNull { it.longest } ?: 0L
    val traffic = report.days.any { it.hasTraffic }
    prefVersion()
    val goal = LocalContext.current.tracker.prefs.getInt("goalMinutes", 0) * MINUTE
    Split(wide && days.isNotEmpty(), {
        if (days.isNotEmpty()) Panel {
            ReportHeader("Activity", "Insights") { go(INSIGHTS) }
            val single = !remote && range.count == 1
            val streak = if (single) {
                val dates = s.days.filter { it.total > 0 }.mapTo(mutableSetOf()) { it.date }
                var n = 0
                while (range.through.minusDays(n.toLong()) in dates) n++
                maxOf(report.streak, n)
            } else report.streak
            val openEnded = single && streak > 0 &&
                range.through.minusDays(streak.toLong()) !in s.days.map { it.date }
            val suffix = if (streak == 1) "day" else "days"
            PairOfMetrics("Apps used", report.apps.count { !it.first.startsWith('#') }.toString(),
                if (single) "Active streak" else "Longest streak", "$streak${if (openEnded) "+" else ""} $suffix")
            Gap(16)
            PairOfMetrics("Most active hour", if (report.hours.sum() > 0) hour(report.peak) else "Unknown",
                "Longest session", if (longest > 0) duration(longest) else "Unknown")
            if (!remote || report.pickups != null || report.unlocks != null) {
                Rule()
                PairOfMetrics("Unlocks", report.unlocks?.toString() ?: "Unknown",
                    "Pickups", report.pickups?.toString() ?: "Unknown")
                Gap(6)
                Note("Pickups use screen wakes as an estimate. Counts include only days with readings.")
            }
            if (!remote) {
                Rule()
                val classified = report.apps.any { (categories[it.first]?.kind ?: "Neutral") != "Neutral" }
                PairOfMetrics("Productive", if (classified) duration(report.classTime(categories, "Productive")) else "Unset",
                    "Entertainment", if (classified) duration(report.classTime(categories, "Entertainment")) else "Unset")
                Gap(6)
                Note(if (classified) "Only time in apps you classified is included."
                    else "Choose All apps above to classify how you use each app.")
            }
        }
    }, {
        Panel {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { go(FLOW) }
                .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Metric("Data transferred", if (traffic) formatBytes(report.bytes.total) else "Unavailable",
                    Modifier.weight(1f))
                Text("Dataflow", color = accent)
            }
            if (!remote) {
                Rule()
                ReportHeader("Daily goal", if (goal > 0) "Edit" else "Set goal") { go("Limits") }
                if (goal <= 0L) Note("Set a screen time goal and choose when to get a reminder.")
                else {
                    val complete = days.filter { it.completeUsage() }
                    if (range.count == 1 && days.isNotEmpty()) {
                        Meter(fraction(report.total, goal))
                        Gap(8)
                        Note("${duration(report.total)} of ${duration(goal)}" +
                            if (report.total > goal) " · ${duration(report.total - goal)} over" else "")
                    } else {
                        Note("${duration(goal)} a day")
                        if (complete.isNotEmpty()) {
                            val within = complete.count { it.total <= goal }
                            Gap(8)
                            Meter(within.toFloat() / complete.size)
                            Gap(8)
                            Note("Within goal on $within of ${complete.size} complete days.")
                        } else Note("No complete days in this range yet.")
                    }
                }
                if (s.focusEnabled) {
                    Rule()
                    ReportHeader("Focus", "Open") { go(FOCUS) }
                    Note(if (s.timer != null) "Session in progress" else "${duration(report.focused)} recorded in this period")
                }
            }
        }
    })
}

@Composable private fun SharedTime(range: ReportRange, total: Overlap, series: List<Overlap>?) {
    val shared = total.simultaneous
    if (shared == null || total.combined == null || series == null) {
        Title("Overlap unavailable", 20)
        Gap(8)
        Note("Choose a shorter range with detailed activity on both devices, or select one device above.")
        return
    }
    val modes = listOf("Phone only", "Both", "Desktop only")
    var mode by remember { mutableStateOf("Both") }
    val colors = deviceColors()
    val color = when (mode) {
        "Phone only" -> colors.phone
        "Desktop only" -> colors.desktop
        else -> colors.both
    }
    Title("Time by device", 21)
    Gap(4)
    Note(range.label)
    Options(modes, mode) { mode = it }
    Gap(12)
    key(mode) {
        val readings = remember(range, series, mode) {
            series.mapIndexed { i, point ->
                val value = point.simultaneous?.let {
                    when (mode) {
                        "Phone only" -> point.phone - it
                        "Desktop only" -> point.desktop - it
                        else -> it
                    }
                }
                if (range.count == 1) Reading(hourWindow(i), hour(i), value)
                else {
                    val date = range.from.plusDays(i.toLong())
                    Reading(date.shortName(), date.shortDate(), value)
                }
            }
        }
        SeriesChart(readings, "$mode by " + if (range.count == 1) "hour" else "day", color = color)
        Rule()
        PairOfMetrics(mode, duration(readings.sumOf { it.amount ?: 0L }), "Combined", duration(total.combined))
    }
}

// The ordinary Combined report only needs anonymous activity intervals.
// Ask for the app boundaries of this one day only on an explicit request.
@Composable private fun LongDesktopSessions(overlap: Overlap) {
    val source = LocalDesktopSource.current ?: return
    val phone = source.phone?.singleOrNull() ?: return
    val desktop = source.days.singleOrNull() ?: return
    if (overlap.simultaneous == null || phone.sessions == null || phone.coverageFrom == null ||
        phone.coverageThrough == null || !desktop.detailed || desktop.longest < 15 * MINUTE) return
    val app = LocalContext.current.tracker
    var expanded by remember(source.peer, phone.date) { mutableStateOf(false) }
    Rule()
    Text("Long desktop sessions", color = ink, style = MaterialTheme.typography.labelLarge)
    Gap(4)
    Note("Compare phone use during stretches of 15 minutes or more in one desktop app.")
    if (expanded) key(source, overlap) {
        var result by remember { mutableStateOf<DesktopBlocks?>(null) }
        var loading by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            result = try {
                withContext(Dispatchers.Default) {
                    val day = readTimeline(desktop) { request -> Connect.query(source.peer, request) }.day
                    if (day?.sessions == null) null
                    else desktopBlocks(phone, day, overlap, app.focusWakes(phone))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            loading = false
        }
        Gap(12)
        val totals = result
        when {
            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            totals == null -> Note("No matching sessions with full phone coverage. Refresh both reports or try another day.")
            else -> {
                val sessions = if (totals.count == 1) "1 session" else "${totals.count} sessions"
                PairOfMetrics("Phone use", duration(totals.phoneMs), sessions, duration(totals.desktopMs))
                Gap(8)
                Meter(fraction(totals.phoneMs, totals.desktopMs), deviceColors().both)
                Gap(6)
                val wakes = when (val n = totals.wakes) {
                    null -> "Wake times unavailable."
                    1 -> "The phone screen woke once."
                    else -> "Phone screen wakes · $n"
                }
                Note("${percent(totals.phoneMs, totals.desktopMs)} of that time was on both screens. $wakes")
            }
        }
    }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Hide comparison" else "Compare sessions")
    }
}

@Composable internal fun Insights(
    s: State, report: Report, range: ReportRange, previous: Report?, priorNote: String?,
    categories: Map<String, Classification>,
    remote: Boolean, wide: Boolean, inspect: (String) -> Unit
) {
    val combined = LocalOverlap.current
    val series = LocalCombinedSeries.current
    val facts = remember(report, previous, s.today, s.labels, categories, combined, series, range) {
        if (combined == null) reportFacts(report, previous, s.today, categories, s::label)
        else combinedFacts(range, combined, series)
    }
    val days = report.days.filter { it.hasUsageReading }
    Split(wide, {
        if (combined != null) Panel { SharedTime(range, combined, series) } else Panel {
            Title(if (range.count > 1) "Weekly rhythm" else "Hourly rhythm", 22)
            Gap(4)
            Note(range.label)
            Gap(14)
            when {
                days.isEmpty() || report.hours.sum() == 0L && report.total > 0L ->
                    Note("No hourly readings for these dates.")
                range.count > 1 -> WeeklyRhythm(report)
                else -> SeriesChart(hourReadings(report.hours, days.singleOrNull()), "Time by hour")
            }
            if (days.isNotEmpty()) {
                Rule()
                PairOfMetrics("Active days", "${report.active} of ${range.count}",
                    "App switches", days.sumOf { it.switches }.toString())
                Gap(6)
                if (!remote) Note("A switch counts when you change apps within five minutes while unlocked.")
                if (!remote && s.focusEnabled) {
                    Gap(16)
                    Metric("Focus time", duration(report.focused))
                }
            }
        }
    }, {
        Panel {
            Title("What stood out", 21)
            Gap(12)
            if (facts.isEmpty()) Note("There are too few recorded sessions to show a pattern for these dates.")
            facts.forEachIndexed { i, fact ->
                if (i > 0) Rule()
                Text(fact.heading, color = ink, style = MaterialTheme.typography.labelLarge)
                Gap(4)
                Note(fact.text)
                fact.id?.let { id ->
                    Text(s.label(id), color = accent, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { inspect(id) }
                            .padding(vertical = 14.dp))
                }
            }
            if (s.focusEnabled && combined != null && range.count == 1) LongDesktopSessions(combined)
            if (!remote && days.isNotEmpty()) {
                Rule()
                Text("Screen time", style = MaterialTheme.typography.labelLarge)
                Gap(4)
                UsageComparison(s, range, report.total, previous, priorNote)
            }
        }
    })
    if (report.pickups != null || report.unlocks != null) {
        Gap(14)
        Panel {
            val options = listOfNotNull("Pickups".takeIf { report.pickups != null },
                "Unlocks".takeIf { report.unlocks != null })
            var metric by remember(options) { mutableStateOf(options.first()) }
            Title(if (combined == null) "Screen events" else "Phone events", 21)
            Options(options, metric) { metric = it }
            val counts = days.mapNotNull { if (metric == "Pickups") it.pickupHours else it.unlockHours }
            if (counts.isNotEmpty()) {
                key(metric) {
                    SeriesChart(hourReadings(List(24) { h -> counts.sumOf { it[h].toLong() } }, days.singleOrNull()),
                        "$metric by hour", { it.toString() })
                }
                Note("${counts.size} of ${range.count} days measured. Pickups are estimated from screen wakes.")
            } else Note("No hourly breakdown is available.")
        }
    }
}
