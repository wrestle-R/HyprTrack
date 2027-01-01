package app.hyprtrack

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch

private val trafficSorts = listOf("Total", "Downloaded", "Uploaded", "Name")

internal class FlowFilters(private val prefs: SharedPreferences) {
    var query by mutableStateOf("")
    var source by mutableStateOf("All")
    var direction by mutableStateOf("Total")
    val grouping = mutableStateOf<Interval?>(null)
    var order by mutableStateOf(prefs.getString("flowSort", null)?.takeIf { it in trafficSorts } ?: "Total")
    fun sortBy(value: String) {
        order = value
        prefs.edit().putString("flowSort", value).apply()
    }
}

@Composable internal fun observedDays(range: ReportRange): List<Day>? {
    val app = LocalContext.current.tracker
    return key(range) {
        val stream = remember(app, range) { app.observeRange(range.from, range.through).catch { emit(emptyList()) } }
        val result by stream.collectAsStateWithLifecycle(initialValue = null, context = Dispatchers.Main.immediate)
        result
    }
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.dataflow(
    s: State, report: Report, range: ReportRange, past: List<Day>?, filter: FlowFilters,
    remote: Boolean, wide: Boolean, inspect: (String) -> Unit
) {
    val recorded = report.days.filter { it.hasTraffic }
    // Desktop totals have no transport breakdown. Even in a merged day these
    // fields and the last-reading timestamp belong to Android alone.
    val sources = if (remote) listOf("All") else listOfNotNull("All",
        "Wi-Fi".takeIf { report.wifi != null }, "Mobile".takeIf { report.mobile != null })
    val source = filter.source.takeIf { it in sources } ?: "All"
    item {
        val devices = LocalDesktopSource.current
        val combined = devices?.phone != null
        val phoneDays = devices?.phone?.count { it.hasTraffic } ?: 0
        val desktopDays = devices?.days?.count { it.hasTraffic } ?: 0
        val fewerDays = minOf(phoneDays, desktopDays)
        val partial = combined && recorded.isNotEmpty() && fewerDays < range.count
        val showTrend = !combined || range.count > 1
        Split(wide && showTrend, {
            Panel {
                Note(if (partial) "Partial total" else "Total transferred")
                Gap(4)
                Title(if (recorded.isEmpty()) "Unavailable" else formatBytes(report.bytes.total), 37)
                Note(range.label)
                if (recorded.isNotEmpty()) {
                    Rule()
                    PairOfMetrics("Downloaded", formatBytes(report.bytes.rx), "Uploaded", formatBytes(report.bytes.tx))
                    if (combined) {
                        val desktop = report.traffic.sumOf { (id, bytes) ->
                            if (id.startsWith("desktop:")) bytes.total else 0L
                        }
                        Gap(14)
                        PairOfMetrics("Phone", if (phoneDays == 0) "No reading" else formatBytes(report.bytes.total - desktop),
                            "Desktop", if (desktopDays == 0) "No reading" else formatBytes(desktop))
                        Gap(8)
                        Note("Days with readings · Phone $phoneDays of ${range.count} · Desktop $desktopDays of ${range.count}")
                        return@Panel
                    }
                    if (report.wifi != null || report.mobile != null || !remote) {
                        Gap(14)
                        PairOfMetrics("Wi-Fi", report.wifi?.let { formatBytes(it.total) } ?: "No reading",
                            "Mobile", report.mobile?.let { formatBytes(it.total) } ?: "No reading")
                    }
                    Gap(14)
                    val earlier = past?.let { range.networkComparison(report.days, it, s.today) }
                    if (earlier != null) {
                        Note("${changeSentence(report.bytes.total, earlier, ::formatBytes)} for ${range.previous.label}.", color = accent)
                        Gap(6)
                    }
                    Note("${recorded.size} of ${range.count} days measured. " +
                        if (remote) "Device totals can arrive late. These are historical readings."
                        else "Android can delay these historical totals. Live speed is unavailable.")
                    val last = recorded.last()
                    last.networkThrough?.let { Note("Last reading · ${last.stamp(it, true)}") }
                } else {
                    Gap(8)
                    Note(if (combined) "Neither device reported data usage for these dates."
                        else if (remote) "The selected device did not supply data usage for these dates."
                        else "Android has no traffic counters for these dates.")
                }
            }
        }, {
            if (showTrend && recorded.isNotEmpty()) NetworkTrend(report, range, combined && fewerDays < recorded.size, filter)
            else if (!remote) NetworkGoal()
        })
    }
    if (!remote && recorded.isNotEmpty()) item { NetworkGoal() }
    if (recorded.isEmpty()) return

    val transfers = when (source) {
        "Mobile" -> recorded.mapNotNull { it.mobile }.combined().toList()
        "Wi-Fi" -> recorded.mapNotNull { it.wifi }.combined().toList()
        else -> report.traffic
    }
    val total = transfers.sumOf { it.second.total }
    val search = filter.query.trim()
    val apps = transfers.filter { (id, _) ->
        search.isBlank() || id.contains(search, true) || s.label(id).contains(search, true)
    }.sortedWith(compareByDescending<Pair<String, Transfer>> {
        when (filter.order) {
            "Downloaded" -> it.second.rx
            "Uploaded" -> it.second.tx
            "Name" -> 0L
            else -> it.second.total
        }
    }.thenBy { s.label(it.first).lowercase() }.thenBy { it.first })

    item {
        Column {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Title("Apps & services", 20, modifier = Modifier.padding(vertical = 12.dp))
                ChooseValue("Sort transfers by", filter.order, trafficSorts, "Sort · ${filter.order}", select = filter::sortBy)
            }
            SettingsSearch("Search transfers", filter.query) { filter.query = it }
            if (sources.size > 1) Options(sources, source) { filter.source = it }
            val archived = if (LocalDesktopSource.current?.phone != null) report.traffic.any { it.first == ARCHIVE }
                else recorded.any { !it.detailed }
            if (archived) Note("Some dates have only a total for archived apps.")
            if (apps.isEmpty()) Note(if (search.isBlank()) "No per-app readings here." else "No matching transfers.")
        }
    }
    items(apps) { (id, bytes) ->
        key(id) {
            val device = if (LocalDesktopSource.current?.phone == null) ""
                else if (id.startsWith("desktop:")) "Desktop · " else "Phone · "
            AppRow(s.label(id), if (remote) "#remote" else id, formatBytes(bytes.total), fraction(bytes.total, total),
                "${device}Down ${formatBytes(bytes.rx)} · Up ${formatBytes(bytes.tx)}") { inspect(id) }
        }
    }
    item { Note("Shared app identities and unidentified traffic are grouped separately.") }
}

@Composable internal fun NetworkTrend(
    report: Report, range: ReportRange, hasSingleDeviceDays: Boolean, filter: FlowFilters
) {
    val direction = filter.direction
    fun amount(transfer: Transfer) = when (direction) {
        "Down" -> transfer.rx
        "Up" -> transfer.tx
        else -> transfer.total
    }
    Panel {
        Title("Transfer history", 20)
        Gap(4)
        Note(range.label)
        if (hasSingleDeviceDays) Note("Some days include readings from only one device.")
        Gap(8)
        ReportOptions("Direction", listOf("Total", "Down", "Up"), direction) { filter.direction = it }
        if (range.count == 1) {
            val day = report.days.first()
            val intervals = day.networkHistory.orEmpty()
            if (intervals.isEmpty()) Note("This date has totals only. Choose a longer range to compare days.")
            else {
                val points = intervals.map { sample ->
                    val networks = listOfNotNull(sample.wifi, sample.mobile)
                    val bytes = networks.takeIf { it.isNotEmpty() }?.sumOf { map -> map.values.sumOf { amount(it) } }
                    Reading("${day.stamp(sample.start)} to ${day.stamp(sample.end)}", day.stamp(sample.start), bytes)
                }
                SeriesChart(points, "Transfer readings", ::formatBytes)
                Note("Each bar covers one measurement interval. Intervals can differ in length.")
            }
        } else CalendarTrend(range, report.days, listOf(Interval.DAY, Interval.MONTH),
            "Transfer history", ::formatBytes, filter.grouping) { day ->
            if (day.hasTraffic) day.traffic.values.sumOf { amount(it) } else null
        }
    }
}

@Composable private fun NetworkGoal() {
    val app = LocalContext.current.tracker
    prefVersion()
    val today = app.state.collectAsStateWithLifecycle(context = Dispatchers.Main.immediate).value.today
    val goal = app.prefs.getInt("dataGoalMB", 0) * 1_000_000L
    val cycle = ReportRange.cycle(today, app.prefs.getInt("billingDay", 1))
    val readings = if (goal > 0) observedDays(cycle)?.mapNotNull { it.mobile } else null
    var edit by remember { mutableStateOf(false) }
    Panel {
        ReportHeader("Mobile data goal", if (goal > 0) "Edit" else "Set goal") { edit = true }
        if (goal == 0L) Note("Choose a billing day and a monthly mobile data limit for this phone.")
        else {
            Note("Current cycle · ${cycle.label}")
            Gap(8)
            when {
                readings == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                readings.isEmpty() -> Note("No mobile data readings for this cycle. Your goal is ${formatBytes(goal)}.")
                else -> {
                    val total = readings.sumOf { map -> map.values.sumOf { it.total } }
                    val partial = readings.size < cycle.count
                    val prefix = if (partial) "At least " else ""
                    Title("$prefix${formatBytes(total)} of ${formatBytes(goal)}", 20)
                    Gap(8)
                    Meter(fraction(total, goal))
                    Gap(6)
                    Note(when {
                        total > goal -> "${formatBytes(total - goal)} over the goal."
                        total == goal -> "Goal reached."
                        partial -> "Mobile data available on ${readings.size} of ${cycle.count} days."
                        else -> "${formatBytes(goal - total)} remaining based on reported usage."
                    })
                }
            }
            Gap(8)
            Note(if (app.notificationsEnabled()) "Reminders at 80% and 100% of the goal."
                else "Enable notifications for reminders at 80% and 100%.")
        }
    }
    if (edit) GoalsDialog { edit = false }
}

@Composable internal fun GoalsDialog(close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Title("Goals and reminders", 21) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                GoalSettings()
                AlertOptions()
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } })
}
