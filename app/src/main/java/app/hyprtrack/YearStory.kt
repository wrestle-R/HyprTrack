package app.hyprtrack

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val plum = 0xff14121b.toInt()
internal val cream = 0xfffff9ea.toInt()
internal val orange = 0xffff784c.toInt()
internal val lemon = 0xffffe363.toInt()
internal val lime = 0xffdeff4c.toInt()
internal val aqua = 0xff49fddd.toInt()

internal enum class Chapter(val paper: Int, val ink: Int = plum) {
    COVER(orange), TIME(0xffa1efda.toInt()), AWARD(0xff291745.toInt(), cream),
    APPS(0xffff6948.toInt()), STREAK(0xff103029.toInt(), cream),
    CLOCK(0xffffa6a4.toInt()), FOCUS(0xffc4aeff.toInt()),
    TRAFFIC(0xff071f34.toInt(), cream), TICKET(0xff135d57.toInt(), cream),
    POSTER(0xff191821.toInt(), cream)
}

private val dayFormat = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
internal fun LocalDate.stamp() = format(dayFormat)
private fun span(days: List<Day>) = when (days.size) {
    0 -> ""
    1 -> days.first().date.stamp()
    else -> days.first().date.stamp() + " – " + days.last().date.stamp()
}

internal fun dayCount(n: Int) = if (n == 1) "1 day" else "$n days"

// Freeze one year for playback. Refreshing the dashboard shouldn't move the
// chapters or change the numbers between the story and its saved image.
internal class YearStory(val report: Report, val year: Int, labels: Map<String, String>) {
    val days = report.days.sortedBy { it.date }
    val active = days.filter { it.total > 0 }
    val focusDays = days.filter { it.focusMs > 0 }
    val networkDays = days.count { it.networks > 0 }
    val span = span(active.ifEmpty { focusDays })
    val busiest = active.maxByOrNull { it.total }
    val peakDay = busiest?.date?.stamp().orEmpty()
    val typical = active.map { it.total }.sorted().let {
        if (it.isEmpty()) 0 else (it[(it.size-1)/2] + it[it.size/2])/2
    }
    val streak = run {
        var start = 0
        var best = emptyList<Day>()
        for ((i, day) in active.withIndex()) {
            if (i > 0 && active[i-1].date.plusDays(1) != day.date) start = i
            if (i-start+1 > best.size) best = active.subList(start,i+1)
        }
        best
    }
    val streakSpan = span(streak)
    val apps = report.apps.take(5).map { (id,time) ->
        (labels[id] ?: id).replace(Regex("[\\r\\n\\t]+"), " ").take(80) to time
    }
    val top = apps.firstOrNull()?.first.orEmpty()
    val share = if (report.total>0) ((apps.first().second*100 + report.total/2)/report.total).toInt() else 0
    val amount = if (report.total < MINUTE) ((report.total + 500)/1000).coerceAtLeast(1)
                 else (report.total + MINUTE/2)/MINUTE
    val unit = (if (report.total < MINUTE) "second" else "minute") + if (amount == 1L) "" else "s"
    val chapters = buildList {
        add(Chapter.COVER)
        if (active.isNotEmpty()) {
            add(Chapter.TIME)
            add(Chapter.AWARD)
            if (apps.size > 1) add(Chapter.APPS)
            add(Chapter.STREAK)
            add(Chapter.CLOCK)
        }
        if (focusDays.isNotEmpty()) add(Chapter.FOCUS)
        if (report.bytes.total > 0) add(Chapter.TRAFFIC)
        if (active.isNotEmpty() || focusDays.isNotEmpty()) {
            add(Chapter.TICKET)
            add(Chapter.POSTER)
        }
    }
    val intro = when {
        busiest != null -> "Your busiest day was $peakDay."
        focusDays.isNotEmpty() -> "You finished focus sessions on ${dayCount(focusDays.size)}."
        else -> "No activity saved for $year yet."
    }
    val timeDetail = if (active.size == 1) "Recorded on $span."
        else "Your median day was ${duration(typical)}."
    val summary = buildList {
        if (active.isNotEmpty()) {
            add("Top app" to top)
            add("Active days" to active.size.toString())
            add("Median day" to duration(typical))
            add("Longest streak" to dayCount(streak.size))
        }
        if (focusDays.isNotEmpty()) {
            add("Focus time" to duration(report.focused))
            if (active.isEmpty()) add("Focus days" to focusDays.size.toString())
        }
        if (report.bytes.total > 0) add("Dataflow" to formatBytes(report.bytes.total))
    }
    fun describe(chapter: Chapter): String = when(chapter) {
        Chapter.COVER -> "HyprTrack Wrapped $year. $intro"
        Chapter.TIME -> "$amount $unit on screen across ${dayCount(active.size)}. $timeDetail"
        Chapter.AWARD -> "Most used app, $top. ${duration(apps.first().second)}, $share% of your screen time."
        Chapter.APPS -> apps.mapIndexed { i,(app,ms) -> "${i+1}. $app, ${duration(ms)}" }.joinToString(". ")
        Chapter.STREAK -> "Longest streak, ${dayCount(streak.size)} in a row, $streakSpan."
        Chapter.CLOCK -> "Peak hour, ${hour(report.peak)} to ${hour(report.peak+1)}, ${duration(report.hours[report.peak])} in total."
        Chapter.FOCUS -> "${duration(report.focused)} of focus across ${dayCount(focusDays.size)}."
        Chapter.TRAFFIC -> "${formatBytes(report.bytes.rx)} downloaded, ${formatBytes(report.bytes.tx)} uploaded over ${dayCount(networkDays)}."
        Chapter.TICKET, Chapter.POSTER -> "HyprTrack Wrapped $year. $span. ${duration(report.total)} on screen. " +
            summary.joinToString(". ") { (key,value) -> "$key, $value" }
    }
}
