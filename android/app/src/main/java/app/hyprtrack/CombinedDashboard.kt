package app.hyprtrack

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected as isSelected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

// Peer identity is never inferred from the display name. Let the caller keep
// just its live selection, even if two connected computers have the same name.
@Composable internal fun DeviceTabs(
    phone: Boolean, both: Boolean, names: List<String>, selected: Int, choose: (Int, Boolean) -> Unit
) {
    if (names.isEmpty()) return
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 300.dp * scale
        val separateRows = maxWidth < 155.dp * scale
        val stack = maxWidth < 222.dp * scale || names.size > 1
        val labels = remember(names) {
            val count = names.groupingBy { it }.eachCount()
            names.mapIndexed { index, name -> if (count[name] == 1) name else "${index + 1} · $name" }
        }
        val labelSize = if (compact) 12.sp else 14.sp

        @Composable fun tab(label: String, active: Boolean, id: Int, combined: Boolean, width: Modifier) {
            // Keep the complete device label available even when two visible lines end in an ellipsis.
            val target = if (id >= 0 && (!combined || names.size > 1))
                width.semantics { contentDescription = label } else width
            ReportTab(label, active, compact, target) { choose(id, combined) }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(3.dp).selectableGroup()) {
            var menu by remember(names) { mutableStateOf(false) }
            val index = selected.takeIf { it in labels.indices }
            @Composable fun computer(width: Modifier) {
                if (labels.size == 1) {
                    tab(labels.first(), !phone && !both, 0, false, width)
                    return
                }
                val active = !phone && !both && index != null
                val label = if (index == null) "Choose desktop" else labels[index]
                Box(width) {
                    TextButton(onClick = { menu = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                            isSelected = active
                            contentDescription = label
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                        colors = ButtonDefaults.textButtonColors(
                            containerColor = if (active) sheet else Color.Transparent,
                            contentColor = if (active) accent else hint
                        ), shape = RoundedCornerShape(10.dp)) {
                        Text(label, Modifier.fillMaxWidth(), maxLines = 2,
                            fontSize = labelSize, lineHeight = if (compact) 15.sp else 18.sp,
                            textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        labels.forEachIndexed { id, name ->
                            DropdownMenuItem(
                                text = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.semantics {
                                    isSelected = id == index
                                    contentDescription = name
                                },
                                onClick = { menu = false; choose(id, false) }
                            )
                        }
                    }
                }
            }
            if (separateRows) {
                tab("This phone", phone, -1, false, Modifier.fillMaxWidth())
                computer(Modifier.fillMaxWidth())
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                tab("This phone", phone, -1, false, Modifier.weight(1f))
                computer(Modifier.weight(1f))
                if (!stack) tab("Combined", both, 0, true, Modifier.weight(1f))
            }
            if (stack && (labels.size == 1 || index != null)) {
                tab(if (labels.size == 1) "Combined" else "Phone + " + labels[requireNotNull(index)],
                    both, index ?: 0, true, Modifier.fillMaxWidth())
            }
        }
    }
}

private class Point(val label: String, val tick: String, amount: Overlap) {
    val split = requireNotNull(amount.deviceSplit())
}

private fun DeviceSplit.description() =
    "${duration(phoneOnly)} phone only, ${duration(both)} both, ${duration(desktopOnly)} desktop only"

private fun points(range: ReportRange, series: List<Overlap>): List<Point> {
    if (range.count == 1) return series.mapIndexed { h, a -> Point(hourWindow(h), hour(h), a) }
    if (range.count <= 31) return series.mapIndexed { i, a ->
        val day = range.from.plusDays(i.toLong())
        Point(day.shortName(), day.shortDate(), a)
    }
    val resolution = if (range.count <= 93) Interval.WEEK else Interval.MONTH
    var start = 0
    return range.buckets(emptyList(), resolution).map { bucket ->
        val group = series.subList(start, start + bucket.range.count)
        start += group.size
        Point(bucket.label, bucket.tick, Overlap(group.sumOf { it.phone }, group.sumOf { it.desktop },
            group.sumOf { requireNotNull(it.simultaneous) }, group.sumOf { requireNotNull(it.combined) }))
    }
}

internal data class DeviceColors(val phone: Color, val both: Color, val desktop: Color)

@Composable internal fun deviceColors() = DeviceColors(accent,
    if (sheet.luminance() < .35f) Color(0xffbaa7ff) else Color(0xff6745a7),
    MaterialTheme.colorScheme.secondary)

@Composable private fun DeviceMark(phone: Boolean, color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val unit = size.minDimension / 18f
        val stroke = Stroke(1.6f * unit, cap = StrokeCap.Round)
        if (phone) {
            drawRoundRect(color, Offset(4.25f*unit,unit), Size(9.5f*unit,16f*unit),CornerRadius(2f*unit),style=stroke)
            drawLine(color,Offset(8f*unit,14.5f*unit),Offset(10f*unit,14.5f*unit),1.4f*unit,StrokeCap.Round)
        } else {
            drawRoundRect(color,Offset(2f*unit,2.5f*unit),Size(14f*unit,10.5f*unit),CornerRadius(1.4f*unit),style=stroke)
            drawLine(color,Offset(unit,15.5f*unit),Offset(17f*unit,15.5f*unit),1.6f*unit,StrokeCap.Round)
        }
    }
}

@Composable private fun DeviceName(phone: Boolean, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DeviceMark(phone, color)
        Text(if (phone) "Phone" else "Desktop", fontWeight = FontWeight.SemiBold, color = ink, fontSize = 15.sp)
    }
}

@Composable private fun DeviceTotal(phone: Boolean, report: Report, count: Int, color: Color, modifier: Modifier) {
    val recorded = report.days.count { it.hasUsageReading }
    Column(modifier.semantics(mergeDescendants = true) {}) {
        DeviceName(phone, color)
        Gap(3)
        Title(if (recorded > 0) duration(report.total) else "No reading", if (recorded > 0) 24 else 17)
        if (recorded in 1 until count) Note("$recorded of $count days")
    }
}

@Composable private fun PairSummary(
    range: ReportRange, split: DeviceSplit?, phone: Report, desktop: Report,
    alongside: List<Overlap>? = null, modifier: Modifier = Modifier
) {
    val palette = deviceColors()
    Panel(modifier) {
        Note(if (split != null) "Combined screen time" else "Screen time by device")
        Gap(4)
        if (split != null) {
            val total = split.total
            Title(duration(total), if (total >= 1000 * 60 * MINUTE) 36 else 42, modifier = Modifier.testTag("combined-total"))
            Gap(4)
            Note(when {
                split.both > 0L -> "Both device totals include ${duration(split.both)} of shared time. Combined counts it once."
                total > 0L -> "No time on both screens at once."
                else -> "Neither device recorded screen time."
            })
        } else {
            Title("Overlap unavailable", 22, modifier = Modifier.testTag("combined-incomplete"))
            Gap(5)
            Note(if (phone.days.none { it.hasUsageReading } || desktop.days.none { it.hasUsageReading })
                "Both devices need a reading for these dates. Try a different range."
                else "Only separate totals are reliable. Check both clocks or try a shorter range with session details.")
        }
        if (split != null && split.total > 0) {
            Gap(14)
            Canvas(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                .semantics { contentDescription = split.description() }) {
                val first = size.width * fraction(split.phoneOnly, split.total)
                val last = size.width * fraction(split.phoneOnly + split.both, split.total)
                drawRect(palette.phone, size = Size(first, size.height))
                drawRect(palette.both, Offset(first, 0f), Size(last-first, size.height))
                drawRect(palette.desktop, Offset(last, 0f), Size(size.width-last, size.height))
            }
            Gap(14)
        } else Rule()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            if (maxWidth < 232.dp * scale) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DeviceTotal(true, phone, range.count, palette.phone, Modifier.fillMaxWidth())
                    DeviceTotal(false, desktop, range.count, palette.desktop, Modifier.fillMaxWidth())
                }
            } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                DeviceTotal(true, phone, range.count, palette.phone, Modifier.weight(1f))
                VerticalDivider(color = divider)
                DeviceTotal(false, desktop, range.count, palette.desktop, Modifier.weight(1f))
            }
        }
        if (range.count > 1 && split != null) {
            Gap(12)
            Note("${duration(split.total / range.count)} per day · ${range.label}")
        }
        if (alongside != null && split != null) {
            Spacer(Modifier.weight(1f))
            Gap(16)
            HorizontalDivider(color = divider)
            Gap(12)
            val most = alongside.indices.maxBy { alongside[it].simultaneous ?: 0L }
            val amount = alongside[most].simultaneous ?: 0L
            if (amount > 0L) {
                val whenMost = if (range.count == 1) hourWindow(most) else range.from.plusDays(most.toLong()).shortName()
                Note("Most time together")
                Gap(3)
                Title("$whenMost · ${duration(amount)}", 18, palette.both)
            } else Note("There was no simultaneous use in this period.")
        }
    }
}

@Composable private fun DeviceKey(name: String, value: Long, color: Color, modifier: Modifier, inline: Boolean) {
    val label: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(9.dp).background(color, RoundedCornerShape(3.dp)))
            Text(name, color = hint, fontSize = 13.sp, lineHeight = 17.sp)
        }
    }
    val group = modifier.semantics(mergeDescendants = true) {}
    if (inline) Row(group, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        label()
        Title(duration(value), 17)
    } else Column(group) {
        label()
        Gap(2)
        Title(duration(value), 18)
    }
}

@Composable private fun TimeBreakdown(
    range: ReportRange, series: List<Overlap>, period: DeviceSplit, cursor: MutableIntState
) {
    val bins = remember(range,series) { points(range,series) }
    if (bins.isEmpty()) return
    val peak = bins.indices.maxBy { bins[it].split.total }
    val high = bins[peak].split.total.coerceAtLeast(1L)
    var selection by cursor
    val selected = selection in bins.indices
    val index = if (selected) selection else peak
    val point = bins[index]
    val focus = point.split
    val colors = deviceColors()
    val grid = divider
    val marker = ink
    val scale = LocalDensity.current.fontScale
    val detail = if (selected) focus else period
    val title = when {
        range.count == 1 -> "By hour"
        range.count <= 31 -> "By day"
        range.count <= 93 -> "By week"
        else -> "By month"
    }
    Panel {
        val interval = when {
            selected -> point.label
            period.total > 0L -> "Peak · ${point.label}"
            else -> null
        }
        @Composable fun reset() {
            TextButton(onClick = { selection = -1 }, modifier = Modifier.testTag("combined-reset")) { Text("Reset") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stack = maxWidth < 236.dp * scale
            Column {
                Row(Modifier.fillMaxWidth().heightIn(min = if (stack) 0.dp else 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title(title, 20)
                        if (!stack && interval != null) Note(interval)
                    }
                    if (!stack && selected) reset()
                    Title(duration(focus.total), 19)
                }
                if (stack && interval != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Note(interval, Modifier.weight(1f))
                    if (selected) reset()
                }
            }
        }
        Gap(12)
        val summary = "${point.label}, ${duration(focus.total)} total, ${focus.description()}"
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Leave room for all three values when the key stacks vertically.
            val plotHeight = (maxWidth / 2.65f).coerceIn(76.dp, 123.dp)
            val stacked = maxWidth < 284.dp * scale
            val inline = stacked && maxWidth >= 196.dp * scale
            val ticks = if (maxWidth < 245.dp * scale || range.count > 1) listOf(0, bins.lastIndex)
                else listOf(0, 6, 12, 18, 23)
            Column(Modifier.fillMaxWidth()) {
                Canvas(Modifier.fillMaxWidth().height(plotHeight).testTag("combined-chart")
                    .semantics { isSelected = selected }
                    .inspect(bins.size, 1, index, "Combined screen time ${title.lowercase()}", summary) { selection = it }) {
                    val step = size.width / bins.size
                    val width = minOf(step * .72f, 34.dp.toPx())
                    val maxHeight = size.height - 11.dp.toPx()
                    for (line in 0..2) {
                        val y = size.height - maxHeight * line/2f
                        drawLine(grid, Offset(0f,y), Offset(size.width,y), 1.dp.toPx())
                    }
                    bins.forEachIndexed { i, bin ->
                        val split = bin.split
                        val sum = split.total
                        val center = (i + .5f) * step
                        val left = center - width / 2f
                        val h = if (sum > 0L) maxOf(2.dp.toPx(), maxHeight * (sum.toFloat() / high)) else 0f
                        val y = size.height - h
                        if (h > 0f) {
                            val radius = CornerRadius(minOf(3.dp.toPx(), width/2f, h/2f))
                            var bottom = size.height
                            for (segment in 0..2) {
                                val time = when (segment) { 0 -> split.phoneOnly; 1 -> split.both; else -> split.desktopOnly }
                                if (time == 0L) continue
                                val color = when (segment) { 0 -> colors.phone; 1 -> colors.both; else -> colors.desktop }
                                val top = bottom - h * (time.toFloat() / sum)
                                clipRect(left,top,left+width,bottom) {
                                    drawRoundRect(color, Offset(left,y), Size(width,h), radius,
                                        alpha = if (!selected || i == index) 1f else .36f)
                                }
                                bottom = top
                            }
                        }
                        if (index == i && selected) {
                            // A pointer also marks empty intervals. The dot is reserved for the automatic peak.
                            val half = minOf(step * .45f, 5.dp.toPx())
                            drawPath(Path().apply {
                                moveTo(center - half, y - 10.dp.toPx())
                                lineTo(center + half, y - 10.dp.toPx())
                                lineTo(center, y - 2.dp.toPx())
                                close()
                            }, marker)
                        } else if (index == i && sum > 0L) {
                            drawCircle(marker, 2.4.dp.toPx(), Offset(center, y - 5.5.dp.toPx()))
                        }
                    }
                }
                Gap(6)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (i in ticks) Text(bins[i].tick, fontSize = 12.sp, color = hint)
                }
                Gap(14)
                Note(if (selected) "Time in this interval" else if (range.count == 1) "Day total" else "Period total")
                Gap(4)
                @Composable fun keys(width: Modifier) {
                    DeviceKey("Phone only", detail.phoneOnly, colors.phone, width, inline)
                    DeviceKey("Both", detail.both, colors.both, width, inline)
                    DeviceKey("Desktop only", detail.desktopOnly, colors.desktop, width, inline)
                }
                if (stacked) Column(verticalArrangement = Arrangement.spacedBy(5.dp)) { keys(Modifier.fillMaxWidth()) }
                else Row(Modifier.fillMaxWidth()) { keys(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable private fun Leaders(
    s: State, report: Report, phone: Boolean, color: Color, inspect: (String) -> Unit
) {
    val apps = remember(report) {
        report.apps.filter { (id, time) -> time > 0 && !id.startsWith('#') && id != "desktop:#other" }.take(3)
    }
    Column {
        DeviceName(phone, color)
        Gap(3)
        if (apps.isEmpty()) Note("No named apps for this period.")
        val device = if (phone) "phone" else "desktop"
        apps.forEachIndexed { index, (id, ms) ->
            key(id) {
                AppRow(s.label(id), id, duration(ms), fraction(ms,report.total),
                    modifier = Modifier.testTag("combined-app-$device-$index").semantics {
                        stateDescription = if (phone) "This phone · Read only" else "Desktop · Read only"
                    }, meterColor = color) { inspect(id) }
            }
        }
    }
}

@Composable private fun CombinedData(
    phone: Report, desktop: Report, periods: Int, go: (String) -> Unit
) {
    val n = phone.days.count { it.hasTraffic }
    val m = desktop.days.count { it.hasTraffic }
    if (n + m == 0) return
    Panel {
        Header("Dataflow", "Details") { go(FLOW) }
        if (n > 0 && m > 0) {
            Title(formatBytes(phone.bytes.total + desktop.bytes.total), 26)
            Note(if (n == periods && m == periods) "Transferred across both devices"
                else "Partial total for the days with readings")
            Gap(14)
        }
        PairOfMetrics("Phone", if (n == 0) "No reading" else formatBytes(phone.bytes.total),
            "Desktop", if (m == 0) "No reading" else formatBytes(desktop.bytes.total))
        if (n != m || n != periods) {
            Gap(8)
            Note("Days with readings · Phone $n of $periods · Desktop $m of $periods")
        }
    }
}

// The chart sets the minimum height on tablets, so scrubbing a bar or
// increasing the text size never leaves a hole below the adjacent summary.
@Composable private fun WideOverview(
    range: ReportRange, split: DeviceSplit, phone: Report, desktop: Report, series: List<Overlap>, selection: MutableIntState
) {
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        TimeBreakdown(range, series, split, selection)
        PairSummary(range, split, phone, desktop, series, Modifier.fillMaxHeight())
    }) { children, constraints ->
        val gap = 16.dp.roundToPx()
        val width = constraints.maxWidth - gap
        val first = (width * .435f).toInt()
        val chart = children[0].measure(Constraints.fixedWidth(width - first))
        val summary = children[1].measure(Constraints(minWidth = first, maxWidth = first, minHeight = chart.height))
        layout(constraints.maxWidth, maxOf(summary.height, chart.height)) {
            summary.placeRelative(0,0)
            chart.placeRelative(first+gap,0)
        }
    }
}

// All derived data is scoped to this live composition. Leaving the report removes
// the peer's chart, selection and rankings, including when the phone goes idle.
@Composable internal fun CombinedDashboard(
    s: State, range: ReportRange, source: DesktopSource, overlap: Overlap, series: List<Overlap>?,
    wide: Boolean, inspect: (String) -> Unit, go: (String) -> Unit,
    list: LazyListState = rememberLazyListState(),
    selection: MutableIntState = remember(range, source.peer, series != null) { mutableIntStateOf(-1) }
) {
    val phone = remember(source.phone) { Report(source.phone.orEmpty()) }
    val desktop = remember(source.days) { Report(source.days) }
    val colors = deviceColors()
    val split = remember(range, overlap, series, phone.total, desktop.total) {
        if (overlap.phone == phone.total && overlap.desktop == desktop.total)
            overlap.verifiedSplit(range.count, series) else null
    }
    val full = series != null && split != null
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (wide && full) {
            item { WideOverview(range, split, phone, desktop, series, selection) }
        } else {
            item { PairSummary(range, split, phone, desktop) }
            if (full) item { TimeBreakdown(range, series, split, selection) }
        }
        item {
            Panel {
                Header("Top apps", "All apps") { go(APPS) }
                Gap(7)
                val shared = split?.both
                if (shared != null && shared >= MINUTE && overlap.phone >= 5 * MINUTE) {
                    Note("Your desktop was active during ${percent(shared, overlap.phone)} of your phone time.")
                    Gap(14)
                }
                Split(wide, {
                    Leaders(s, phone, true, colors.phone, inspect)
                }, {
                    if (!wide) HorizontalDivider(color = divider)
                    Leaders(s, desktop, false, colors.desktop, inspect)
                })
            }
        }
        item { CombinedData(phone, desktop, range.count, go) }
    }
}
