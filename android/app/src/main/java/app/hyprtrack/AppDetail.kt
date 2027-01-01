package app.hyprtrack

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate

@Composable internal fun AppDetail(
    s: State, report: Report, range: ReportRange, id: String, tag: Classification?,
    remote: Boolean, wide: Boolean, networkFirst: Boolean, close: () -> Unit
) {
    val name = s.label(id)
    val desktop = id.startsWith("desktop:")
    val editable = !remote && !desktop && !id.startsWith('#')
    val device = if (desktop) LocalDesktopSource.current?.name?.takeIf { it.isNotBlank() } ?: "Desktop"
        else "This phone"
    val time = report.apps.firstOrNull { it.first == id }?.second
    val usageDays = report.days.count { it.hasUsageReading }
    val days = remember(report, id) { report.days.filter { id in it.apps || id in it.traffic } }
    val sessions = remember(report, id) {
        days.flatMap { day -> day.sessions.orEmpty().filter { it.id == id }.map { day to it } }
    }
    val counts = report.sessionCounts[id]
    val completeCounts = days.all { id !in it.apps || id in it.sessionCounts }
    val completeSessions = days.all { id !in it.apps || it.sessions != null }
    val sessionCount = if (completeCounts) counts?.toString() ?: "Unknown" else "Partial"
    val averageSession = if (completeCounts && counts != null && counts > 0 && time != null)
        duration(time / counts) else "Unknown"
    val longest = sessions.maxOfOrNull { it.second.duration }?.let(::duration) ?: "Unknown"
    val first = sessions.minByOrNull { it.second.start }
    val last = sessions.maxByOrNull { it.second.end }
    val classification = tag ?: Classification()
    val transfers: @Composable () -> Unit = { AppTransfers(report, id, range, desktop) }
    val controls: @Composable () -> Unit = {
        if (editable) AppControls(s, id, classification, days, close)
        else if (!remote) Panel { Note("Android grouped these transfers. Individual apps cannot be identified.") }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pinHeader = maxHeight >= 225.dp * LocalDensity.current.fontScale
        val header: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconButton(onClick = close) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to report")
                }
                Badge(if (remote) "#remote" else id, name)
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleLarge, color = ink, maxLines = if (pinHeader) 2 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    if (remote) {
                        if (desktop && device != "Desktop") {
                            Text(device, color = hint, style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (pinHeader) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                        }
                        Text(if (desktop) "Desktop · Read only" else "This phone · Read only",
                            color = accent, style = MaterialTheme.typography.labelLarge)
                    } else {
                        val local = if (name != id && !id.startsWith('#')) "This phone · $id" else "This phone"
                        Text(local, color = hint, style = MaterialTheme.typography.bodyMedium,
                            maxLines = if (pinHeader) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (pinHeader) header()
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 30.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    if (!pinHeader) {
                        header()
                        Gap(14)
                    }
                    val usage: @Composable () -> Unit = {
                        Panel {
                            Note(range.label)
                            Gap(12)
                            val usageTime = time?.let(::duration) ?: "No reading"
                            if (range.count == 1) PairOfMetrics("Total usage", usageTime, "Sessions", sessionCount)
                            else PairOfMetrics("Total usage", usageTime, "Daily average",
                                if (time != null && usageDays > 0) duration(time / usageDays) else "Unknown")
                            if (time != null && report.total > 0L) {
                                Gap(14)
                                Meter(fraction(time, report.total))
                                Gap(6)
                                val coverage = if (range.count > 1) " · $usageDays of ${range.count} days recorded" else ""
                                Note("${percent(time, report.total)} of screen time$coverage")
                            }
                            if (time == null) return@Panel
                            Rule()
                            if (range.count > 1) {
                                Metric("Sessions", sessionCount)
                                Gap(12)
                            }
                            PairOfMetrics("Average session", averageSession, "Longest session", longest)
                            if (first != null && last != null) {
                                Gap(12)
                                if (range.count == 1) {
                                    PairOfMetrics("First use", first.first.stamp(first.second.start),
                                        "Last use", last.first.stamp(last.second.end))
                                } else {
                                    Note("First recorded use")
                                    Text(first.first.stamp(first.second.start, true))
                                    Gap(10)
                                    Note("Last recorded use")
                                    Text(last.first.stamp(last.second.end, true))
                                }
                            }
                            if (!completeSessions || first == null) {
                                Gap(8)
                                Note("Only saved sessions can show start and end times or the longest visit.")
                            }
                        }
                    }
                    when {
                        networkFirst -> Split(wide, transfers, usage)
                        remote -> Split(wide, usage, transfers)
                        else -> Split(wide, usage, controls)
                    }
                }
                item {
                    Split(wide && !remote, {
                        if (time == null) return@Split
                        Panel {
                            Title("Hourly distribution", 20)
                            Gap(12)
                            val hours = report.appHours[id]
                            if (hours == null) Note("There is no hourly breakdown for this app.")
                            else {
                                SeriesChart(hourReadings(hours, report.days.singleOrNull()), "App usage by hour")
                                if (days.any { id in it.apps && id !in it.appHours }) Note("Some dates have daily totals only.")
                            }
                        }
                    }, {
                        if (!remote) {
                            if (networkFirst) controls() else transfers()
                        }
                    })
                }
                if (!id.startsWith('#') && (!remote || range.count > 1 && time != null)) item {
                    Panel {
                        Title("Usage trends", 20)
                        Gap(6)
                        // Short local selections still give enough context for a weekly
                        // and monthly view. Never widen a peer's requested date range.
                        val historyRange = if (!remote && range.count < 84)
                            ReportRange(range.through.minusDays(83), range.through) else range
                        val history = if (range == historyRange) report.days else observedDays(historyRange)
                        Note(historyRange.label)
                        if (history == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else CalendarTrend(historyRange, history, listOf(Interval.DAY, Interval.WEEK, Interval.MONTH),
                            "App usage over time") { day ->
                            day.apps[id] ?: 0L.takeIf { day.hasUsageReading && ARCHIVE !in day.apps &&
                                !(id.startsWith("desktop:") && "desktop:#other" in day.apps) }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun AppTransfers(report: Report, id: String, range: ReportRange, desktop: Boolean) {
    Panel {
        Title("Data usage", 20)
        Gap(8)
        val traffic = report.traffic.find { it.first == id }?.second
        if (traffic == null) Note("No transfers were reported for this app.")
        else {
            Title(formatBytes(traffic.total), 27, color = accent)
            Note(range.label)
            Gap(12)
            PairOfMetrics("Downloaded", formatBytes(traffic.rx), "Uploaded", formatBytes(traffic.tx))
            val wifi = report.days.mapNotNull { it.wifi?.get(id) }
            val mobile = report.days.mapNotNull { it.mobile?.get(id) }
            if (!desktop) {
                Gap(12)
                PairOfMetrics("Wi-Fi", if (wifi.isNotEmpty()) formatBytes(wifi.sumOf { it.total }) else "No reading",
                    "Mobile", if (mobile.isNotEmpty()) formatBytes(mobile.sumOf { it.total }) else "No reading")
            }
            Gap(8)
            Note("Historical counters. Network and per-app detail may cover different dates.")
        }
    }
}

@Composable private fun AppControls(
    s: State, id: String, tag: Classification, days: List<Day>, close: () -> Unit
) {
    val app = LocalContext.current.tracker
    var editCategory by remember { mutableStateOf(false) }
    var editLimit by remember { mutableStateOf(false) }
    Panel {
        ReportHeader("Category", "Edit category") { editCategory = true }
        Text(tag.category, color = ink)
        Note(tag.kind)
        Rule()
        if (id in s.excluded) {
            ReportHeader("Tracking off", "Include app") { app.setExcluded(id, false) }
            Note("Screen time will resume immediately. Data usage resumes tomorrow.")
        } else {
            ReportHeader("Daily limit", if (id in s.limits) "Edit limit" else "Add limit") { editLimit = true }
            val limit = s.limits[id]
            if (limit == null) Note("Get a reminder when you reach your limit.")
            else {
                val today = s.current.apps[id] ?: 0L
                Meter(fraction(today, limit * MINUTE))
                Gap(6)
                Note("${duration(today)} of ${duration(limit * MINUTE)} today")
            }
            Rule()
            AppHistoryActions(s.label(id), id, days.map { it.date }, onExclude = {
                app.setExcluded(id, true)
                close()
            }, onDelete = { date ->
                app.deleteApp(date, id)
                if (days.size == 1) close()
            })
        }
    }
    if (editCategory) CategoryEditor(id, tag) { editCategory = false }
    if (editLimit) LimitDialog(s, id) { editLimit = false }
}

@Composable internal fun AppHistoryActions(
    name: String, id: String, dates: List<LocalDate>, onExclude: () -> Unit, onDelete: (LocalDate) -> Unit
) {
    var exclude by remember(id) { mutableStateOf(false) }
    var delete by remember(id, dates) { mutableStateOf<LocalDate?>(null) }
    Note("Excluding this app stops tracking and permanently deletes its history, limit, goal and notification count on this phone.")
    RemovalAction("Exclude and delete local history…") { exclude = true }
    if (dates.size == 1) {
        val date = dates.single()
        RemovalAction("Delete app history for $date…") { delete = date }
    } else if (dates.size > 1) {
        ChooseValue("Choose a day to delete", "", dates.asReversed().map { it.toString() },
            "Delete a day of app history…", destructive = true) { delete = LocalDate.parse(it) }
    }
    if (exclude) ConfirmExclusion(name, id, { exclude = false }, onExclude)
    delete?.let { date ->
        val identity = if (name == id) name else "$name ($id)"
        HistoryConfirmation("Delete app history?",
            "Permanently delete activity, data usage and any notification count for $identity " +
                "on this phone for $date only. Tracking stays on for other dates.",
            "Delete history", { delete = null }) { onDelete(date) }
    }
}

@Composable private fun CategoryEditor(id: String, tag: Classification, close: () -> Unit) {
    val prefs = LocalContext.current.tracker.prefs
    var category by remember { mutableStateOf(tag.category.takeUnless { it == "Uncategorized" }.orEmpty()) }
    var kind by remember { mutableStateOf(tag.kind) }
    val suggestions = remember {
        (prefs.all.entries.mapNotNull { (key, value) -> (value as? String)?.takeIf { key.startsWith("category:") } } +
            listOf("Work", "Social", "Reading", "Music", "Games")).distinct().sorted()
    }
    fun save() {
        val edit = prefs.edit().putString("class:$id", kind)
        if (category.isBlank()) edit.remove("category:$id") else edit.putString("category:$id", category.trim())
        edit.apply()
        close()
    }
    AlertDialog(onDismissRequest = close, title = { Title("Edit category", 22) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(category, { category = it.take(50) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Category name") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }))
            Options(suggestions, category) { category = if (it == category) "" else it }
            Gap(8)
            Note("How do you use this app?")
            kindsOfUse.forEach { item ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(item == kind, role = Role.RadioButton) { kind = item },
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(item == kind, onClick = null)
                    Spacer(Modifier.width(10.dp))
                    Text(item)
                }
            }
        }
    }, confirmButton = { Button(onClick = { save() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}
