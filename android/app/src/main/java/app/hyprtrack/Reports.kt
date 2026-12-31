package app.hyprtrack

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.format.TextStyle
import java.util.Locale

fun hour(h: Int) = "${if (h%12==0) 12 else h%12} ${if(h%24 < 12) "AM" else "PM"}"

@Composable fun Bars(values: List<Long>, captions: Map<Int,String>, label: (Int) -> String,
                     formatter: (Long)->String = ::duration) {
    if (values.isEmpty()) return
    val high = values.max().coerceAtLeast(1)
    var touched by remember(values.size) { mutableIntStateOf(-1) }
    val selected = if (touched<0) values.indices.maxBy { values[it] } else touched
    val paint = accent
    val low = divider
    val summary = label(selected) + " · " + formatter(values[selected])
    Canvas(Modifier.fillMaxWidth().height(122.dp)
        .semantics {
            contentDescription = "Select an interval"
            stateDescription = summary
            progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(),0f..values.lastIndex.toFloat())
            setProgress { touched=it.toInt().coerceIn(values.indices); true }
        }
        .pointerInput(values.size) {
            detectTapGestures { p -> touched = (p.x / size.width * values.size).toInt().coerceIn(values.indices) }
        }) {
        val step = size.width/values.size
        val gap = (step*.23f).coerceAtMost(6.dp.toPx())
        for (line in 0..2) {
            val y = size.height * line / 2
            drawLine(low,Offset(0f,y),Offset(size.width,y),1f)
        }
        values.forEachIndexed { index, value ->
            val ratio = value.toFloat()/high
            val h = (size.height*ratio).coerceAtLeast(3.dp.toPx())
            val color = if (value==0L) low else if (index==selected) paint else paint.copy(alpha=.24f+.44f*ratio)
            drawRoundRect(color, Offset(step*index+gap/2,size.height-h), Size(step-gap,h),CornerRadius(4.dp.toPx()))
        }
    }
    Gap(6)
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) {
        captions.values.forEach { Text(it,color=hint,fontSize=12.sp) }
    }
    Gap(10)
    Note(if (high == 1L && values.all { it == 0L }) "No readings in this period"
        else if (touched<0) "Peak · $summary" else summary,color=accent)
}

@Composable fun UsageChart(report: Report) {
    val days = report.days
    if (days.size==1) Bars(report.hours, mapOf(0 to "12 AM",6 to "6 AM",12 to "Noon",18 to "6 PM",23 to "11 PM"),
        {hour(it)+" to "+hour(it+1)})
    else {
        val labels = if(days.size==7) days.indices.associateWith {days[it].date.dayOfWeek.getDisplayName(TextStyle.SHORT,Locale.getDefault())}
            else listOf(0,7,14,21,29).associateWith { days[it].date.dayOfMonth.toString() }
        Bars(days.map { it.total },labels,{days[it].date.shortName()})
    }
}

@Composable fun Overview(report: Report, state: State, count: Int) {
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Note("Screen time", Modifier.weight(1f))
            Note(state.today.shortName())
        }
        Title(duration(report.total),48)
        if(count>1) Note("${duration(report.total/count)} per calendar day · ${report.active} active days")
        else if (state.updated>0) Note("Updated at ${clock(state.updated)}")
        Gap(18)
        UsageChart(report)
    }
}

@Composable fun SummaryLinks(s: State, report: Report, go: (String)->Unit) {
    Panel {
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
            Metric("Dataflow", if(report.days.any { it.networks>0 }) formatBytes(report.bytes.total) else "No data",
                Modifier.weight(1f).clickable {go(FLOW)})
            VerticalDivider(Modifier.height(42.dp),color=divider)
            Metric("Focus", if (s.timer == null) duration(report.focused) else "In progress",
                Modifier.weight(1f).clickable {go(FOCUS)})
        }
    }
}

@Composable fun Insights(report: Report, wide: Boolean) {
    val day = report.days.size==1
    val switches = report.days.sumOf { it.switches }
    Split(wide, {
        Panel {
            Title(if(day) "Hourly rhythm" else "Busiest hours",22)
            Gap(5)
            Note(if (day) "Tap an hour to see your screen time." else "Screen time by time of day, added across the period.")
            Gap(20)
            Bars(report.hours,mapOf(0 to "Midnight",6 to "6 AM",12 to "Noon",18 to "6 PM",23 to "11 PM"),
                {hour(it)+" to "+hour(it+1)})
            Gap()
            HorizontalDivider(color=divider)
            Gap()
            Row {
                Metric("Longest stretch", duration(report.days.maxOf {it.longest}),Modifier.weight(1f))
                Metric("App switches", "$switches",Modifier.weight(1f))
            }
            Gap()
            Note("A switch counts when you change apps within five minutes while unlocked.")
        }
    }, {
        Panel {
            Title(if(day) "How you spent today" else "Weekly rhythm",21)
            Gap(14)
            if(!day) {
                val weekdays = List(7) { i ->
                    val entries = report.days.filter { it.date.dayOfWeek.value == i+1 }
                    List(24) { h -> entries.sumOf {it.hours[h]} }
                }
                val max = weekdays.maxOf { it.max() }.coerceAtLeast(1)
                val names = listOf("Mon","Tue","Wed","Thu","Fri","Sat","Sun")
                Row(Modifier.fillMaxWidth().padding(start=40.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                    listOf("12 AM","6 AM","Noon","6 PM").forEach {Text(it,Modifier.weight(1f),fontSize=11.sp,color=hint)}
                }
                weekdays.forEachIndexed { i, values ->
                    val peak = values.indices.maxBy { values[it] }
                    Row(Modifier.fillMaxWidth().height(26.dp).semantics(mergeDescendants=true) {
                        stateDescription = if (values.sum()==0L) "No screen time" else "Peak ${hour(peak)}, ${duration(values[peak])}"
                    },verticalAlignment=Alignment.CenterVertically) {
                        Text(names[i],Modifier.width(40.dp),fontSize=13.sp,color=hint)
                        values.forEach { value ->
                            Box(Modifier.weight(1f).padding(1.dp).height(19.dp)
                                .background(if(value==0L) divider else accent.copy(alpha=.18f+.82f*value/max),RoundedCornerShape(3.dp)))
                        }
                    }
                }
                Gap()
                Note("Darker bars carry more time. Hours are grouped by weekday.")
                Gap()
            }
            val top = report.apps.firstOrNull()
            if (top!=null) {
                val share = (100*top.second/report.total).toInt()
                Title("$share% in the top app",19)
                Gap(6);Meter(share/100f)
                Gap(6);Note("Open Apps from your summary to set a daily limit.")
            } else Note("You'll see trends after Android records some activity.")
            Gap(14)
            Row {
                Metric("Focus sessions",duration(report.focused),Modifier.weight(1f))
                Metric("Active days","${report.active} / ${report.days.size}",Modifier.weight(1f))
            }
        }
    })
}

fun LazyListScope.applications(s: State, report: Report, edit: (String)->Unit) {
    item { AppList(s,report,edit) }
}

@Composable private fun AppList(s: State, report: Report, edit: (String)->Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var count by remember(query,report.days.size) { mutableIntStateOf(20) }
    val apps = report.apps.filter { s.label(it.first).contains(query.trim(),true) || it.first.contains(query.trim(),true) }
    Panel {
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),label={ Text("Find an app") },singleLine=true,
            shape=RoundedCornerShape(14.dp))
        Gap()
        Note("Select an app for details and daily limits.")
        if (apps.isEmpty()) Note("No matching activity.")
        apps.take(count).forEach { (id,time) ->
            AppRow(s.label(id),id,duration(time),time.toFloat()/report.total,
                "${100*time/report.total}% of screen time") {edit(id)}
        }
        if (apps.size>count) TextButton(onClick={count+=20}) { Text("Show more apps") }
    }
}

fun LazyListScope.dataflow(s: State, report: Report) {
    val measured = report.days.count { it.networks!=0 }
    item {
        Panel {
            Note("Total transferred")
            Title(if (measured==0) "Unavailable" else formatBytes(report.bytes.total),38)
            if (measured>0) {
                Gap()
                Row {
                    Metric("Downloaded",formatBytes(report.bytes.rx),Modifier.weight(1f))
                    Metric("Uploaded",formatBytes(report.bytes.tx),Modifier.weight(1f))
                }
                Gap(16)
                if(report.days.size>1) {
                    val days = report.days
                    Bars(days.map {it.traffic.values.sumOf { t -> t.total }},
                        mapOf(0 to days.first().date.shortName(), days.lastIndex to days.last().date.shortName()),
                        {days[it].date.shortName()},::formatBytes)
                    Gap()
                }
            }
            val sources = report.days.fold(0) {m,d -> m or d.networks}
            Note(when (sources) {
                1 -> "Wi-Fi only."
                2 -> "Mobile data only."
                3 -> "Wi-Fi and mobile data where available."
                else -> "Android hasn't shared traffic counters on this device."
            } + if (measured>0) " $measured of ${report.days.size} days measured. Android can delay totals." else "")
        }
    }
    if(report.traffic.isEmpty()) item { Note("Transfers will appear here once Android reports them.") }
    else {
        item { Title("Apps & services",21) }
        items(report.traffic,key={ it.first }) { (id,t) ->
            AppRow(s.label(id),id,formatBytes(t.total),t.total.toFloat()/report.bytes.total.coerceAtLeast(1),
                "↓ ${formatBytes(t.rx)}    ↑ ${formatBytes(t.tx)}")
        }
    }
    item { Note("Shared identities and system traffic stay separate. No connection history or addresses are stored.") }
}
