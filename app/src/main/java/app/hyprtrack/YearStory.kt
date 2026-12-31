package app.hyprtrack

import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

internal val plum = 0xff14121b.toInt()
internal val cream = 0xfffff9ea.toInt()
internal val orange = 0xffff784c.toInt()
internal val lemon = 0xffffe363.toInt()
internal val lime = 0xffdeff4c.toInt()
internal val aqua = 0xff49fddd.toInt()

internal enum class Chapter(val paper: Int, val ink: Int = plum) {
    COVER(orange), TIME(0xffa1efda.toInt()), DEVICES(0xff302358.toInt(), cream),
    AWARD(0xff291745.toInt(), cream), APPS(0xffff6948.toInt()), MONTHS(lemon),
    STREAK(0xff103029.toInt(), cream), CLOCK(0xffffa6a4.toInt()), RHYTHM(0xff481f34.toInt(),cream),
    PICKUPS(0xffa6dbff.toInt()),
    MIX(0xff342035.toInt(), cream), FOCUS(0xffc4aeff.toInt()),
    TRAFFIC(0xff071f34.toInt(), cream), TICKET(0xff135d57.toInt(), cream),
    POSTER(0xff191821.toInt(), cream)
}

fun wrappedAvailable(s: State, preview: Boolean) =
    preview || (s.today.month == Month.DECEMBER && s.today.dayOfMonth >= 30)

private val dayFormat = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
internal fun LocalDate.stamp() = format(dayFormat)
private fun span(days: List<Day>) = when (days.size) {
    0 -> ""
    1 -> days.first().date.stamp()
    else -> days.first().date.stamp() + " – " + days.last().date.stamp()
}

internal fun dayCount(n: Int) = if (n == 1) "1 day" else "$n days"
internal fun monthName(index: Int) = Month.of(index+1).getDisplayName(TextStyle.FULL, Locale.ENGLISH)
internal fun prettyNumber(n: Long) = String.format(Locale.US, "%,d", n)
internal data class StoryMetric(val name: String, val value: String, val detail: String)
internal data class UsageRhythm(val weekday: Long, val weekend: Long, val byDay: List<Long?>)

// The per-device bins are additive. Only the interval union supplied by the live
// comparison can say how much time passed while either screen was in use.
internal class YearStory(
    val report: Report, val year: Int, labels: Map<String, String>,
    focusEnabled: Boolean = false, classes: Map<String, String> = emptyMap(),
    val overlap: Overlap? = null, remote: Boolean = false
) {
    val days = report.days.sortedBy { it.date }
    val active = days.filter { it.total > 0 }
    val focusDays = if (focusEnabled) days.filter { it.focusMs > 0 } else emptyList()
    val networkDays = days.count { it.traffic.values.any { transfer -> transfer.total > 0 } }
    val pickupDays = days.filter { it.pickups != null }
    val pickups = report.pickups
    val busiestPickup = pickupDays.maxByOrNull { it.pickups ?: 0 }
    val busiest = active.maxByOrNull { it.total }
    val peakDay = busiest?.date?.stamp().orEmpty()
    val source = when {
        overlap != null -> "Phone + desktop"
        remote -> "Desktop"
        else -> "Phone"
    }
    val usage = if (overlap == null) "screen time" else "device time"
    val peakAvailable = report.hours.any { it > 0 }
    val months = LongArray(12).also { bins ->
        active.forEach { bins[it.date.monthValue-1] += it.total }
    }.toList()
    val peakMonth = months.indices.maxBy { months[it] }
    val rhythm = run {
        val (weekdays,weekends) = active.partition { it.date.dayOfWeek.value <= 5 }
        if (weekdays.size < 3 || weekends.size < 3) null
        else {
            val groups = active.groupBy { it.date.dayOfWeek.value }
            fun average(days: List<Day>) = days.sumOf { it.total }/days.size
            UsageRhythm(average(weekdays), average(weekends), (1..7).map { groups[it]?.let(::average) })
        }
    }
    val overlapDetail = overlap?.run {
        if (simultaneous != null && phone > 0)
            "${(100.0*simultaneous/phone).roundToInt()}% of phone time overlapped."
        else "Shared minutes count once."
    }.orEmpty()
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
    val apps = report.apps.asSequence().filter { (id, ms) -> ms > 0 && !id.startsWith('#') }.take(5)
        .map { (id,time) ->
            (labels[id] ?: id.removePrefix("desktop:")).replace(Regex("[\\p{Cc}\\p{Cf}]+"), " ").trim().take(80) to time
        }.toList()
    val top = apps.firstOrNull()?.first.orEmpty()
    val share = if (report.total > 0 && apps.isNotEmpty())
        (100.0 * apps.first().second / report.total).roundToInt() else 0
    val mix = listOf("Productive", "Entertainment", "Distracting", "Neutral").mapNotNull { category ->
        val time = report.apps.sumOf { (id, ms) -> if (classes[id] == category) ms else 0L }
        if (time > 0) category to time else null
    }
    val classified = mix.sumOf { it.second }
    val productive = mix.firstOrNull { it.first == "Productive" }?.second ?: 0L
    val total = overlap?.combined ?: report.total
    val amount = if (total < MINUTE) ((total + 500)/1000).coerceAtLeast(if (total > 0) 1 else 0)
                 else (total + MINUTE/2)/MINUTE
    val unit = (if (total < MINUTE) "second" else "minute") + if (amount == 1L) "" else "s"
    val totalLabel = when {
        overlap == null -> "$unit on screen"
        overlap.combined != null -> "$unit on either screen"
        else -> "$unit of device time"
    }
    val hasTraffic = report.bytes.total > 0
    val records = when {
        active.isNotEmpty() -> active
        focusDays.isNotEmpty() -> focusDays
        hasTraffic -> days.filter { day -> day.traffic.values.any { it.total > 0 } }
        else -> pickupDays
    }
    val span = span(records)
    fun chartValue(day: Day) = when {
        active.isNotEmpty() -> day.total
        focusDays.isNotEmpty() -> day.focusMs
        hasTraffic -> day.traffic.values.sumOf { it.total }
        else -> day.pickups?.toLong() ?: 0L
    }
    fun formatChartValue(value: Long) = when {
        active.isNotEmpty() || focusDays.isNotEmpty() -> duration(value)
        hasTraffic -> formatBytes(value)
        else -> prettyNumber(value)
    }
    val chartLabel = when {
        active.isNotEmpty() -> usage
        focusDays.isNotEmpty() -> "focus time"
        hasTraffic -> "data use"
        else -> "phone pickups"
    }
    val headline = when {
        active.isNotEmpty() -> prettyNumber(amount) to totalLabel
        focusDays.isNotEmpty() -> duration(report.focused) to "in focus sessions"
        hasTraffic -> formatBytes(report.bytes.total) to "transferred"
        else -> prettyNumber(pickups?.toLong() ?: 0L) to "phone pickups"
    }
    val chapters = buildList {
        add(Chapter.COVER)
        if (active.isNotEmpty()) {
            add(Chapter.TIME)
            if (overlap != null) add(Chapter.DEVICES)
            if (apps.isNotEmpty()) add(Chapter.AWARD)
            if (apps.size > 1) add(Chapter.APPS)
            add(Chapter.MONTHS)
            add(Chapter.STREAK)
            if (peakAvailable) add(Chapter.CLOCK)
            if (rhythm != null) add(Chapter.RHYTHM)
        }
        if (pickups != null && (pickups > 0 || active.isNotEmpty())) add(Chapter.PICKUPS)
        if (classified > 0) add(Chapter.MIX)
        if (focusDays.isNotEmpty()) add(Chapter.FOCUS)
        if (hasTraffic) add(Chapter.TRAFFIC)
        if (size > 1) {
            add(Chapter.TICKET)
            add(Chapter.POSTER)
        }
    }
    val intro = when {
        busiest != null -> "Your busiest day was $peakDay."
        focusDays.isNotEmpty() -> "You finished focus sessions on ${dayCount(focusDays.size)}."
        hasTraffic -> "${formatBytes(report.bytes.total)} transferred in $year."
        (pickups ?: 0) > 0 -> "$pickups phone pickups in $year."
        else -> "No activity saved for $year yet."
    }
    val timeDetail = when {
        overlap?.combined != null -> "Time on both screens counts once."
        overlap != null -> "Overlap unavailable. Both totals added."
        active.size == 1 -> "Recorded on $span."
        else -> "Your median day was ${duration(typical)}."
    }
    val summary = buildList {
        if (active.isNotEmpty()) {
            if (apps.isNotEmpty()) add("Top app" to top)
            add("Busiest month" to monthName(peakMonth))
            add("Active days" to active.size.toString())
            add("Longest streak" to dayCount(streak.size))
            if (overlap != null) add("Simultaneous" to (overlap.simultaneous?.let(::duration) ?: "Unknown"))
            else add("Median day" to duration(typical))
        }
        if (pickups != null) add("Phone pickups" to prettyNumber(pickups.toLong()))
        if (productive > 0) add("Productive" to duration(productive))
        if (focusDays.isNotEmpty()) {
            add("Focus time" to duration(report.focused))
            if (active.isEmpty()) add("Focus days" to focusDays.size.toString())
        }
        if (hasTraffic) add("Dataflow" to formatBytes(report.bytes.total))
    }

    fun spotlight(hideApps: Boolean): StoryMetric = when {
        !hideApps && apps.isNotEmpty() -> StoryMetric("Most used app", top,
            "${duration(apps.first().second)}   ·   $share% of $usage")
        busiest != null -> StoryMetric("Busiest day", peakDay, "${duration(busiest.total)} of $usage")
        focusDays.isNotEmpty() -> focusDays.maxBy { it.focusMs }.let {
            StoryMetric("Best focus day", it.date.stamp(), duration(it.focusMs))
        }
        hasTraffic -> StoryMetric("Downloaded", formatBytes(report.bytes.rx), "${formatBytes(report.bytes.tx)} uploaded")
        else -> StoryMetric("Most pickups", busiestPickup?.date?.stamp().orEmpty(), "${busiestPickup?.pickups ?: 0} pickups")
    }
    val metrics: List<StoryMetric> get() = buildList {
        if (active.isNotEmpty()) {
            add(StoryMetric("Longest streak", dayCount(streak.size), streakSpan))
            if (peakAvailable) add(StoryMetric("Peak hour", hour(report.peak),
                "${duration(report.hours[report.peak])} of $usage"))
            else add(StoryMetric("Busiest month", monthName(peakMonth), duration(months[peakMonth])))
        } else {
            add(StoryMetric("First record", span(records.take(1)), "First recorded day"))
            add(StoryMetric("Daily average", formatChartValue(records.sumOf(::chartValue)/records.size.coerceAtLeast(1)), "On recorded days"))
        }
        add(when {
            overlap != null -> StoryMetric("Simultaneous", overlap.simultaneous?.let(::duration) ?: "Unknown",
                if (overlap.combined == null) "Missing intervals" else "Counted once in total")
            hasTraffic && (active.isNotEmpty() || focusDays.isNotEmpty()) -> StoryMetric("Dataflow", formatBytes(report.bytes.total),
                "↓ ${formatBytes(report.bytes.rx)}    ↑ ${formatBytes(report.bytes.tx)}")
            pickups != null -> StoryMetric("Phone pickups", prettyNumber(pickups.toLong()), "Across ${dayCount(pickupDays.size)}")
            productive > 0 -> StoryMetric("Productive", duration(productive), "In classified apps")
            focusDays.isNotEmpty() -> StoryMetric("Focus", duration(report.focused), "Completed sessions")
            active.isNotEmpty() -> StoryMetric("Median day", duration(typical), "Across active days")
            else -> StoryMetric("Uploaded", formatBytes(report.bytes.tx), "Across ${dayCount(networkDays)}")
        })
    }

    fun describe(chapter: Chapter, selection: Int? = null, hideApps: Boolean = false): String = when(chapter) {
        Chapter.COVER -> "HyprTrack Wrapped $year. $source. $intro" + (busiest?.let { " ${duration(it.total)} of $usage." } ?: "")
        Chapter.TIME -> "$amount $totalLabel across ${dayCount(active.size)}. $timeDetail"
        Chapter.DEVICES -> overlap?.run {
            "Phone ${duration(phone)}, desktop ${duration(desktop)}. " +
                if (combined != null && simultaneous != null)
                    "${duration(simultaneous)} on both at once. ${duration(combined)} combined. $overlapDetail"
                else "Some intervals are missing. Combined time and overlap are unavailable."
        }.orEmpty()
        Chapter.AWARD -> "Most used app, $top. ${duration(apps.first().second)}, $share% of $usage."
        Chapter.APPS -> apps.mapIndexed { i,(app,ms) -> "${i+1}. $app, ${duration(ms)}" }.joinToString(". ")
        Chapter.MONTHS -> (selection ?: peakMonth).let {
            (if (it == peakMonth) "Busiest month. " else "") + "${monthName(it)}, ${duration(months[it])} of recorded $usage."
        }
        Chapter.STREAK -> "Longest streak, ${dayCount(streak.size)} in a row, $streakSpan."
        Chapter.CLOCK -> (selection ?: report.peak).let {
            (if (it == report.peak) "Peak hour. " else "") + "${hour(it)} to ${hour(it+1)}, ${duration(report.hours[it])} of recorded $usage."
        }
        Chapter.RHYTHM -> rhythm?.let {
            "Average $usage per active day. Weekdays ${duration(it.weekday)}, weekends ${duration(it.weekend)}."
        }.orEmpty()
        Chapter.PICKUPS -> "$pickups phone pickups over ${dayCount(pickupDays.size)}." +
            (busiestPickup?.takeIf { (it.pickups ?: 0) > 0 }?.let { " Most on ${it.date.stamp()}, ${it.pickups}." } ?: "")
        Chapter.MIX -> "Time in classified apps. " + mix.joinToString(". ") { (name, ms) -> "$name, ${duration(ms)}" }
        Chapter.FOCUS -> if (focusDays.isEmpty()) "" else "${duration(report.focused)} of focus across ${dayCount(focusDays.size)}."
        Chapter.TRAFFIC -> "${formatBytes(report.bytes.rx)} downloaded, ${formatBytes(report.bytes.tx)} uploaded over ${dayCount(networkDays)}."
        Chapter.TICKET -> "HyprTrack Wrapped $year. $source. $span. ${headline.first} ${headline.second}. " +
            summary.joinToString(". ") { (key,value) -> "$key, $value" }
        Chapter.POSTER -> "HyprTrack Wrapped $year. $source. $span. ${headline.first} ${headline.second}. " +
            (listOf(spotlight(hideApps)) + metrics).joinToString(". ") { "${it.name}, ${it.value}, ${it.detail}" }
    }
}
