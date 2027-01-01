package app.hyprtrack

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

fun hour(h: Int) = "${if (h % 12 == 0) 12 else h % 12} ${if (h % 24 < 12) "AM" else "PM"}"
internal fun hourWindow(h: Int) = "${hour(h)} to ${hour(h + 1)}"

internal data class Reading(val label: String, val tick: String, val amount: Long?, val detail: String? = null)

@Composable internal fun Options(choices: List<String>, selected: String, choose: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in choices) {
            FilterChip(selected = selected == item, onClick = { choose(item) }, label = { Text(item) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ReportOptions(
    label: String, choices: List<String>, selected: String, choose: (String) -> Unit
) {
    Note(label)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { item ->
            FilterChip(selected = selected == item, onClick = { choose(item) },
                modifier = Modifier.semantics { contentDescription = "$label, $item" }, label = { Text(item) })
        }
    }
}

// Keep the gesture detector alive as the cursor moves. A vertical swipe belongs
// to the page, a horizontal drag or a tap inspects the nearest interval.
@Composable internal fun Modifier.inspect(
    columns: Int, rows: Int, index: Int, title: String, description: String, move: (Int) -> Unit
): Modifier {
    val onMove by rememberUpdatedState(move)
    val last = columns * rows - 1
    fun pick(at: Offset, bounds: IntSize) {
        val col = (at.x / bounds.width * columns).toInt().coerceIn(0, columns - 1)
        val row = (at.y / bounds.height * rows).toInt().coerceIn(0, rows - 1)
        onMove(row * columns + col)
    }
    var focused by remember { mutableStateOf(false) }
    val outline = ink
    val focus = Modifier.onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, outline) else Modifier)
    return then(focus).semantics {
        contentDescription = title
        stateDescription = description
        if (last > 0) {
            progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..last.toFloat(), last - 1)
            setProgress { onMove(it.roundToInt().coerceIn(0, last)); true }
        }
    }.onKeyEvent {
        if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
        val step = when (it.key) {
            Key.DirectionLeft -> -1
            Key.DirectionRight -> 1
            Key.DirectionUp -> if (index >= columns) -columns else return@onKeyEvent false
            Key.DirectionDown -> if (index + columns <= last) columns else return@onKeyEvent false
            else -> return@onKeyEvent false
        }
        onMove((index + step).coerceIn(0, last))
        true
    }.focusable().pointerInput(columns, rows) {
        detectTapGestures { pick(it, size) }
    }.pointerInput(columns, rows) {
        detectHorizontalDragGestures(onDragStart = { pick(it, size) }) { change, _ ->
            pick(change.position, size)
        }
    }
}

@Composable internal fun SeriesChart(
    points: List<Reading>, title: String = "Select an interval", format: (Long) -> String = ::duration,
    selectedIndex: Int? = null, color: Color = accent, plotHeight: Dp = 136.dp, onInspect: (Int) -> Unit = {}
) {
    if (points.isEmpty() || points.none { it.amount != null }) {
        Note("No readings for this period.")
        return
    }
    // Keep a daily series legible even for an entire year.
    var back by remember(points.size) { mutableIntStateOf(0) }
    val end = points.size - back * 31
    val start = (end - 31).coerceAtLeast(0)
    val slice = points.subList(start, end)
    if (points.size > 31) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { back++ }, enabled = start > 0) { Text("Earlier") }
            TextButton(onClick = { back-- }, enabled = back > 0) { Text("Later") }
        }
    }
    var localCursor by remember(points.size, back) { mutableIntStateOf(-1) }
    val cursor = if (selectedIndex == null) localCursor else
        if (selectedIndex in start until end) selectedIndex - start else -1
    val peak = slice.indices.maxBy { slice[it].amount ?: -1L }
    val chosen = if (cursor < 0) peak else cursor
    val reading = slice[chosen]
    val high = (slice[peak].amount ?: 0L).coerceAtLeast(1L)
    val summary = "${reading.label} · ${reading.amount?.let(format) ?: "No reading"}"
    val grid = divider
    val outline = ink
    Canvas(Modifier.fillMaxWidth().height(plotHeight).inspect(slice.size, 1, chosen, title, summary) {
        localCursor = it
        onInspect(start + it)
    }) {
        val width = size.width / slice.size
        val bar = minOf(width * .73f, 32.dp.toPx())
        val radius = CornerRadius(minOf(3.dp.toPx(), bar / 2))
        val marker = minOf(3.dp.toPx(), width / 2)
        val markerY = marker + 1.dp.toPx()
        val h = size.height - markerY - marker - 2.5.dp.toPx()
        for (line in 0..2) {
            val y = size.height - h * line / 2
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        slice.forEachIndexed { i, point ->
            val x = (i + .5f) * width
            val amount = point.amount
            if (chosen == i) drawRoundRect(color.copy(alpha = .09f), Offset(x - width / 2, 0f),
                Size(width, size.height), radius)
            if (amount != null) {
                val ratio = amount.toFloat() / high
                val height = if (amount == 0L) 2.dp.toPx() else maxOf(4.dp.toPx(), h * ratio)
                drawRoundRect(if (chosen == i) color else color.copy(alpha = .31f + .37f * ratio),
                    Offset(x - bar / 2, size.height - height), Size(bar, height), radius)
            }
            if (chosen == i) {
                drawCircle(outline, marker, Offset(x, markerY))
            }
        }
    }
    Gap(5)
    val ticks = listOf(0, slice.size / 2, slice.lastIndex).distinct()
    PlotTicks(slice.size, ticks.map { it to slice[it].tick })
    Gap(8)
    Note(if (cursor < 0 && (reading.amount ?: 0L) > 0) "Peak · $summary" else summary, color = color)
    reading.detail?.let { Note(it) }
}

// The left and right labels stay within the plot. The middle label follows
// the centre of its bin, including when the plot has an even number of bins.
@Composable private fun PlotTicks(count: Int, ticks: List<Pair<Int, String>>) {
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        ticks.forEach { (_, label) -> Text(label, color = hint, fontSize = 12.sp, lineHeight = 16.sp) }
    }) { children, constraints ->
        val width = constraints.maxWidth
        val labels = children.map { it.measure(Constraints(maxWidth = width / children.size)) }
        val height = labels.maxOf { it.height }
        layout(width, height) {
            labels.forEachIndexed { i, label ->
                val center = (ticks[i].first + .5f) * width / count
                val lower = if (i == 0) 0 else labels.first().width
                val upper = width - label.width - if (i == labels.lastIndex) 0 else labels.last().width
                label.place((center - label.width / 2f).roundToInt().coerceIn(lower, upper), 0)
            }
        }
    }
}

private fun Day.futureHour(hour: Int, now: Long): Boolean =
    date.atTime(hour, 0).atZone(ZoneId.of(zoneId)).toInstant().toEpochMilli() > now

internal fun hourReadings(hours: List<Long>, day: Day? = null, now: Long = System.currentTimeMillis()) =
    hours.mapIndexed { h, value ->
        val future = day != null && value == 0L && day.futureHour(h, now)
        Reading(hourWindow(h), hour(h), value.takeIf { !future && (day == null || day.includesHour(h)) },
            if (future) "This hour has not started yet." else null)
    }

@Composable internal fun CalendarTrend(
    range: ReportRange, days: List<Day>, units: List<Interval>, title: String,
    format: (Long) -> String = ::duration, grouping: MutableState<Interval?>? = null, read: (Day) -> Long?
) {
    var selection by (grouping ?: remember(range) { mutableStateOf<Interval?>(null) })
    val unit = selection ?: if (range.count > 62 && Interval.MONTH in units) Interval.MONTH else units.first()
    if (units.size > 1) {
        ReportOptions("Group by", units.map { it.label }, unit.label) { name ->
            selection = units.first { it.label == name }
        }
    }
    val buckets = remember(range, days, unit) { range.buckets(days, unit) }
    val points = buckets.map { part ->
        val values = part.days.mapNotNull(read)
        val partial = unit == Interval.MONTH && (part.range.count < part.range.from.lengthOfMonth() ||
            values.isNotEmpty() && values.size < part.range.count)
        Reading(if (partial) "Partial month · ${part.label}" else part.label, part.tick,
            values.takeIf { it.isNotEmpty() }?.sum(),
            if (values.isNotEmpty() && values.size < part.range.count)
                "Recorded on ${values.size} of ${part.range.count} days." else null)
    }
    key(unit) { SeriesChart(points, title, format) }
}

internal data class RhythmSlot(val amount: Long?, val upcoming: Boolean)

internal fun weeklyReadings(report: Report, now: Long): List<RhythmSlot> {
    val weeks = report.days.groupBy { it.date.dayOfWeek.value - 1 }
    return List(168) { i ->
        val dates = weeks[i / 24].orEmpty()
        val h = i % 24
        val measured = dates.filter { it.hours[h] > 0 || !it.futureHour(h, now) && it.includesHour(h) }
        val amount = measured.takeIf { it.isNotEmpty() }?.sumOf { it.hours[h] }
        RhythmSlot(amount, amount == null && dates.isNotEmpty() && dates.all { it.futureHour(h, now) })
    }
}

@Composable internal fun WeeklyRhythm(report: Report) {
    val names = DayOfWeek.values().map { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
    val slots = remember(report) { weeklyReadings(report, System.currentTimeMillis()) }
    val peak = slots.indices.maxBy { slots[it].amount ?: -1L }
    val high = (slots[peak].amount ?: 0L).coerceAtLeast(1L)
    var cursor by remember { mutableIntStateOf(-1) }
    val index = if (cursor < 0) peak else cursor
    val slot = slots[index]
    val value = slot.amount?.let(::duration) ?: if (slot.upcoming) "Upcoming" else "No reading"
    val detail = "${names[index / 24]}, ${hourWindow(index % 24)} · $value"
    val paint = accent
    val low = hint.copy(alpha = .4f)
    val outline = ink
    val line = with(LocalDensity.current) { maxOf(28.sp.roundToPx(), 30.dp.roundToPx()).toDp() }
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(end = 8.dp)) {
            for (name in names) Box(Modifier.height(line), contentAlignment = Alignment.CenterStart) {
                Text(name, color = hint, fontSize = 12.sp)
            }
        }
        Column(Modifier.weight(1f)) {
            Canvas(Modifier.fillMaxWidth().height(line * 7)
                .inspect(24, 7, index, "Activity by weekday and hour", detail) { cursor = it }) {
                val w = size.width / 24
                val h = size.height / 7
                val gap = minOf(w / 5, 2.dp.toPx())
                val corner = CornerRadius(gap)
                slots.forEachIndexed { i, slot ->
                    val value = slot.amount
                    val left = i % 24 * w + gap / 2
                    val top = i / 24 * h + gap
                    val strength = (value ?: 0L).toFloat() / high
                    val height = (h - gap * 2) * (.35f + .65f * strength)
                    if (value != null) drawRoundRect(if (value == 0L) low else paint.copy(alpha = .25f + .75f * strength),
                        Offset(left, top + (h - gap * 2 - height) / 2), Size(w - gap, height), corner)
                    if (index == i) drawRoundRect(outline, Offset(left, top), Size(w - gap, h - gap * 2),
                        corner, style = Stroke(1.5.dp.toPx()))
                }
            }
            PlotTicks(24, listOf(0 to "12 AM", 12 to "Noon", 23 to "11 PM"))
        }
    }
    Gap(8)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Note(detail, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, color = accent)
        if (cursor >= 0) TextButton(onClick = { cursor = -1 }) { Text("Reset") }
    }
    Note("Tap or drag to inspect an hour. Gray marks mean no activity. Blank cells have no reading or are still ahead.")
}
