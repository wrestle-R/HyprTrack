package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class Classification(val category: String = "Uncategorized", val kind: String = "Neutral")
internal val kindsOfUse = listOf("Productive", "Entertainment", "Distracting", "Neutral")

internal data class Observation(val heading: String, val text: String, val id: String? = null)

internal fun changeSentence(value: Long, prior: Long, format: (Long) -> String): String {
    if (value == prior) return "Unchanged at ${format(value)}"
    val direction = if (value > prior) "more" else "less"
    val amount = abs(value - prior)
    val percent = if (prior == 0L) null else (amount * 100.0 / prior).roundToInt()
    val delta = if (percent == null || percent == 0) format(amount) else "$percent%"
    return "$delta $direction than ${format(prior)}"
}

internal fun Day.completeUsage() = (coverageFrom ?: Long.MAX_VALUE) <= date.start(ZoneId.of(zoneId)) &&
    (coverageThrough ?: 0L) >= date.plusDays(1).start(ZoneId.of(zoneId))

internal fun Report.classTime(categories: Map<String, Classification>, kind: String): Long =
    apps.sumOf { (id, ms) -> if (categories[id]?.kind == kind) ms else 0L }

private fun Report.averageFor(ids: Set<String>): Long? {
    var count = 0
    var time = 0L
    for (day in days) for ((id, ms) in day.apps) {
        if (id !in ids) continue
        count += day.sessionCounts[id] ?: return null
        time += ms
    }
    return if (count >= 5) time / count else null
}

private fun categoryChange(report: Report, previous: Report, categories: Map<String, Classification>): Observation? {
    val groups = categories.keys.filter { categories[it]?.category != "Uncategorized" }
        .groupBy { categories.getValue(it).category }
    return groups.mapNotNull { (name, apps) ->
        val ids = apps.toSet()
        val now = report.averageFor(ids) ?: return@mapNotNull null
        val then = previous.averageFor(ids) ?: return@mapNotNull null
        if (then < MINUTE || abs(now - then) < MINUTE) return@mapNotNull null
        abs(now - then) to Observation("$name sessions",
            "Sessions averaged ${duration(now)}, ${changeSentence(now, then, ::duration)} in the previous period.")
    }.maxByOrNull { it.first }?.second
}

internal fun reportFacts(
    report: Report, previous: Report?, today: LocalDate, categories: Map<String, Classification>,
    name: (String) -> String
): List<Observation> = buildList {
    val days = report.days
    val late = report.hours.take(5).sum()
    if (late > 0) {
        val nights = days.count { day -> day.hours.take(5).sum() > 0 }
        val span = if (days.size == 1) "" else " across $nights ${if (nights == 1) "night" else "nights"}"
        add(Observation("After midnight", "You logged ${duration(late)} between midnight and 5 AM$span."))
    }

    val ranked = report.apps.filterNot { it.first.startsWith('#') }
    val opens = report.sessionCounts.filterKeys { !it.startsWith('#') }.toList().sortedByDescending { it.second }
    val most = ranked.firstOrNull()
    val frequent = opens.firstOrNull()
    if (most != null && frequent != null && most.first != frequent.first && frequent.second >= 3 &&
        frequent.second > (opens.getOrNull(1)?.second ?: 0) && most.second > (ranked.getOrNull(1)?.second ?: 0) &&
        days.all { day -> day.apps.keys.all { it in day.sessionCounts } }) {
        add(Observation("Most sessions",
            "${name(frequent.first)} had the most sessions (${frequent.second}). You spent the most time in " +
                "${name(most.first)} (${duration(most.second)}).", frequent.first))
    }

    val productive = days.asSequence().flatMap { day ->
        day.sessions.orEmpty().asSequence().filter { categories[it.id]?.kind == "Productive" }.map { day to it }
    }.maxByOrNull { it.second.duration }
    if (productive != null) {
        val (day, session) = productive
        add(Observation("Productive time",
            "The longest recorded session in a productive app was ${duration(session.duration)} in ${name(session.id)}, " +
                "starting ${day.date.shortName()} at ${day.stamp(session.start)}.", session.id))
    }

    val full = days.filter { it.date < today && it.completeUsage() }
    val (weekend, weekdays) = full.partition { it.date.dayOfWeek.value >= 6 }
    if (weekend.size >= 2 && weekdays.size >= 3) {
        val weekends = weekend.sumOf { it.total } / weekend.size
        val workdays = weekdays.sumOf { it.total } / weekdays.size
        if (abs(weekends - workdays) >= 10 * MINUTE) {
            add(Observation("Weekends and weekdays", "Across ${full.size} complete days, you averaged " +
                "${duration(weekends)} on weekends and ${duration(workdays)} on weekdays."))
        }
    }

    if (previous != null) {
        categoryChange(report, previous, categories)?.let { add(it) }
        val old = previous.days.sumOf { it.switches }
        val switches = days.sumOf { it.switches }
        if (old >= 5 && abs(switches - old) >= 3 && (days + previous.days).all { it.sessions != null }) {
            add(Observation("Switching apps",
                "You switched apps $switches times, compared with $old in the previous period."))
        }
    }
}
