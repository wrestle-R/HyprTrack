package app.hyprtrack

import androidx.compose.ui.res.stringResource
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId

private val appSorts = listOf("Screen time", "Sessions", "Name", "Data usage")
private const val ANY_CATEGORY = "All categories"

internal class ActivityFilters(private val prefs: SharedPreferences) {
    var query by mutableStateOf("")
    var view by mutableStateOf("Apps")
    var category by mutableStateOf(ANY_CATEGORY)
    var kind by mutableStateOf("All types")
    var order by mutableStateOf(prefs.getString("appSort", null)?.takeIf { it in appSorts } ?: appSorts.first())
    var date by mutableStateOf<LocalDate?>(null)
    var hour by mutableStateOf<Int?>(null)
    fun sortBy(value: String) {
        order = value
        prefs.edit().putString("appSort", value).apply()
    }

    fun matches(s: State, id: String, classes: Map<String, Classification>): Boolean {
        val term = query.trim()
        val tag = classes[id] ?: Classification()
        return (category == ANY_CATEGORY || tag.category == category) &&
            (kind == "All types" || tag.kind == kind) &&
            (term.isEmpty() || s.label(id).contains(term, true) ||
                id.contains(term, true) || tag.category.contains(term, true))
    }
}

@Composable internal fun rememberCategories(
    report: Report, remote: Boolean, version: Int
): Map<String, Classification> {
    val prefs = LocalContext.current.tracker.prefs
    return remember(report, remote, version) {
        if (remote) emptyMap() else {
            // Include labels set for currently unused apps, so comparisons are
            // based on the same group of apps in both periods.
            val ids = (report.apps.map { it.first } + report.traffic.map { it.first } +
                prefs.all.keys.mapNotNull {
                    if (it.startsWith("category:") || it.startsWith("class:")) it.substringAfter(':') else null
                }).distinct()
            ids.associateWith { id ->
                val category = prefs.getString("category:$id", null)?.trim()?.takeIf { it.isNotEmpty() }
                val type = prefs.getString("class:$id", null)?.takeIf { it in kindsOfUse }
                Classification(category ?: "Uncategorized", type ?: "Neutral")
            }
        }
    }
}

@Composable internal fun ChooseValue(
    heading: String, active: String, options: List<String>, label: String = active,
    destructive: Boolean = false, select: (String) -> Unit
) {
    var dialogVisible by remember { mutableStateOf(false) }
    if (destructive) RemovalAction(label) { dialogVisible = true }
    else TextButton(onClick = { dialogVisible = true }) { Text(label) }
    if (dialogVisible) AlertDialog(
        onDismissRequest = { dialogVisible = false },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                item { Title(heading, 21); Gap(8) }
                items(options) { option ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) {
                        dialogVisible = false
                        select(option)
                    }.semantics { selected = active == option }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(active == option, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(option)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { dialogVisible = false }) { Text("Cancel") } }
    )
}

// Activity has a fixed set of destinations. Keep even the last one visible
// without a sideways swipe, and wrap in pairs for larger text.
@Composable internal fun ActivityViews(remote: Boolean, current: String, select: (String) -> Unit) {
    val choices = if (remote) listOf("Apps", "Timeline") else listOf("Apps", "Timeline", "Installed", "Excluded")
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 92.dp * choices.size * scale) {
            Options(choices, current, select)
            return@BoxWithConstraints
        }
        val columns = when {
            maxWidth >= 58.dp * scale * choices.size -> choices.size
            maxWidth >= 58.dp * scale * 2 -> 2
            else -> 1
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp).selectableGroup()) {
            for (row in choices.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (title in row) ReportTab(title, current == title, true, Modifier.weight(1f)) { select(title) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.applications(
    s: State, report: Report, range: ReportRange, classes: Map<String, Classification>,
    filters: ActivityFilters, remote: Boolean, inspect: (String) -> Unit, history: TimelineDetail?, combined: Overlap?
) {
    val f = filters
    val sorts = if (remote && (combined != null || report.sessionCounts.isEmpty())) appSorts - "Sessions" else appSorts
    val order = f.order.takeIf { it in sorts } ?: sorts.first()
    item {
        Column {
            SettingsSearch("Find an app", f.query) { f.query = it }
            Gap(4)
            ActivityViews(remote, f.view) { f.view = it }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (f.view != "Timeline") ChooseValue("Sort apps by", order, sorts, "Sort · $order", select = f::sortBy)
                if (!remote) ActivityFilterButton(classes, f)
            }
            Note(range.label)
        }
    }
    if (f.view == "Timeline") {
        timeline(s, report, f, classes, remote, inspect, history)
        return
    }
    val times = report.apps.toMap()
    val traffic = report.traffic.toMap()
    val ids = when (f.view) {
        "Installed" -> s.labels.keys - s.excluded
        "Excluded" -> s.excluded
        else -> times.keys
    }
    val apps = ids.filter { f.matches(s, it, classes) }.sortedWith(
        compareByDescending<String> {
            when (order) {
                "Sessions" -> report.sessionCounts[it]?.toLong() ?: -1L
                "Data usage" -> traffic[it]?.total ?: -1L
                "Name" -> 0L
                else -> times[it] ?: -1L
            }
        }.thenBy { s.label(it).lowercase() }.thenBy { it }
    )
    if (apps.isEmpty()) item {
        Note(when {
            f.query.isNotBlank() || f.kind != "All types" || f.category != ANY_CATEGORY -> "No apps match your search and filters."
            f.view == "Excluded" -> "No apps are excluded."
            f.view == "Installed" -> "No launchable apps found."
            else -> "No app activity for these dates. Try a different range."
        })
    }
    val sessionTotal = report.sessionCounts.values.sumOf { it.toLong() }
    items(apps) { id ->
        key(id) {
            val ms = times[id]
            val label = classes[id]
            val count = report.sessionCounts[id]
            val bytes = traffic[id]?.total
            val desktop = id.startsWith("desktop:")
            val source = if (desktop) "Desktop" else "Phone"
            val deviceTime = when {
                combined == null -> report.total
                desktop -> combined.desktop
                else -> combined.phone
            }
            val detail = listOfNotNull(
                if (combined != null) source else null,
                if (f.view == "Excluded") "Tracking off" else null,
                label?.category?.takeUnless { it == "Uncategorized" },
                label?.kind?.takeUnless { it == "Neutral" },
                if (ms != null && deviceTime > 0) "${percent(ms, deviceTime)} of screen time" else null,
                if (s.label(id) != id && !remote && f.view == "Installed") id else null
            ).joinToString(" · ").ifBlank { null }
            val value = when (order) {
                "Sessions" -> count?.let { "$it ${if (it == 1) "session" else "sessions"}" }
                "Data usage" -> bytes?.let(::formatBytes)
                else -> ms?.let(::duration)
            }
            val share = when (order) {
                "Data usage" -> fraction(bytes ?: 0L, report.bytes.total)
                "Sessions" -> fraction(count?.toLong() ?: 0L, sessionTotal)
                else -> fraction(ms ?: 0L, deviceTime)
            }
            AppRow(s.label(id), if (remote) "#remote" else id, value ?: "No reading", share.takeIf { value != null }, detail) { inspect(id) }
        }
    }
}

@Composable private fun ActivityFilterButton(classes: Map<String, Classification>, f: ActivityFilters) {
    val categories = (listOf(ANY_CATEGORY, "Uncategorized") + classes.values.map { it.category }.sorted()).distinct()
    var dialogVisible by remember { mutableStateOf(false) }
    val active = listOf(f.kind != "All types", f.category != ANY_CATEGORY).count { it }
    TextButton(onClick = { dialogVisible = true }) { Text(if (active > 0) "Filters ($active)" else "Filters") }
    if (dialogVisible) AlertDialog(onDismissRequest = { dialogVisible = false },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Title("Filter activity", 22)
                Gap()
                Note("Category")
                ChooseValue("Category", f.category, categories) { f.category = it }
                Note("Type of use")
                ChooseValue("Type of use", f.kind, listOf("All types") + kindsOfUse) { f.kind = it }
            }
        },
        confirmButton = { Button(onClick = { dialogVisible = false }) { Text("Done") } },
        dismissButton = { TextButton(onClick = {
            f.category = ANY_CATEGORY
            f.kind = "All types"
            dialogVisible = false
        }) { Text("Reset") } })
}

private fun LazyListScope.timeline(
    s: State, report: Report, f: ActivityFilters, categories: Map<String, Classification>,
    remote: Boolean, inspect: (String) -> Unit, history: TimelineDetail?
) {
    val dates = report.days.asReversed()
    if (dates.isEmpty()) {
        item { Note("No activity recorded for these dates.") }
        return
    }
    val day = dates.find { it.date == f.date } ?: dates.first()
    val zone = ZoneId.of(day.zoneId)
    val chart = if (remote) history?.chartDay else day
    val hour = f.hour.takeIf { chart != null }
    val sessions = day.sessions.orEmpty().asReversed().filter { session ->
        f.matches(s, session.id, categories) && (hour == null || session.inHour(day.date, zone, hour))
    }
    item {
        key(day.date) {
            Panel {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (dates.size > 1) ChooseValue("Timeline date", day.date.toString(),
                            dates.map { it.date.toString() }, day.date.shortName()) {
                            f.date = LocalDate.parse(it)
                            f.hour = null
                        }
                        else Title(day.date.shortName(), 19)
                    }
                    if (!remote) DeleteDayButton(day, hour)
                }
                history?.note?.let { Note(it) }
                if (history?.loading == true) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (chart != null && !day.sessions.isNullOrEmpty()) {
                    Gap(6)
                    SeriesChart(hourReadings(chart.hours, chart), "Filter sessions by hour", selectedIndex = hour ?: -1) {
                        f.hour = it
                    }
                    if (hour != null) TextButton(onClick = { f.hour = null }) { Text("Show all hours") }
                    else Note("Select an hour to filter the sessions below.")
                    Note("The chart shows all activity in ${day.zoneId}.")
                } else if (history?.note == null) Note(if (day.sessions == null) "Only a summary is available for this date."
                    else "No sessions on this date.")
            }
        }
    }
    if (sessions.isEmpty() && !day.sessions.isNullOrEmpty()) item { Note("No sessions match the selected filters.") }
    items(sessions) { session ->
        key(session.id, session.start, session.end) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 52.dp).clickable(role = Role.Button) { inspect(session.id) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Badge(if (remote) "#remote" else session.id)
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val stack = maxWidth < 160.dp * LocalDensity.current.fontScale
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.label(session.id), style = MaterialTheme.typography.labelLarge)
                                val device = if (!remote) "" else if (session.id.startsWith("desktop:")) "Desktop · " else "Phone · "
                                Note("$device${day.stamp(session.start)} to ${day.stamp(session.end)}")
                                if (stack) Text(duration(session.duration), color = accent)
                            }
                            if (!stack) Text(duration(session.duration), color = accent)
                        }
                    }
                }
                if (!remote) DeleteSessionButton(day, session, s.label(session.id))
            }
        }
    }
}

// Intersect time ranges rather than testing only the start hour. Calendar boundaries
// handle repeated and skipped hours during daylight saving changes.
private fun AppSession.inHour(date: LocalDate, zone: ZoneId, hour: Int): Boolean {
    val from = date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    val through = date.atTime(hour, 0).plusHours(1).atZone(zone).toInstant().toEpochMilli()
    return from < through && start < through && end > from
}

@Composable internal fun DeleteDayButton(day: Day, hour: Int?) {
    val app = LocalContext.current.tracker
    var confirm by remember(day.date) { mutableStateOf(false) }
    val label = stringResource(R.string.delete_day)
    TextButton(onClick = { confirm = true }) {
        Text(label, color = MaterialTheme.colorScheme.error)
    }
    if (confirm) {
        val date = day.date.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
        val scope = stringResource(R.string.delete_day_scope, duration(day.total))
        val selection = if (hour == null) "" else {
            val time = java.time.LocalTime.of(hour, 0).format(
                java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))
            "\n\n" + stringResource(R.string.delete_day_hour, time, duration(day.hours[hour]))
        }
        HistoryConfirmation(stringResource(R.string.delete_day_title, date), scope + selection,
            label, { confirm = false }) { app.deleteDay(day.date) }
    }
}

@Composable private fun DeleteSessionButton(day: Day, session: AppSession, name: String) {
    val app = LocalContext.current.tracker
    var confirm by remember { mutableStateOf(false) }
    IconButton(onClick = { confirm = true }) {
        Icon(Icons.Default.Delete, "Delete $name session at ${day.stamp(session.start, true)} on this phone",
            tint = MaterialTheme.colorScheme.error)
    }
    if (confirm) HistoryConfirmation("Delete session?",
        stringResource(R.string.delete_session_scope, name, day.stamp(session.start, true), day.stamp(session.end, true)),
        "Delete session", { confirm = false }) { app.deleteSession(day.date, session) }
}
