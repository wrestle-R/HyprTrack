package app.hyprtrack

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

internal val rangeOptions = listOf(
    TODAY, "Yesterday", "Last 7 days", "Last 30 days", "This month", "This year", "Custom date range"
)

internal data class ReportRange(val from: LocalDate, val through: LocalDate) {
    val count = ChronoUnit.DAYS.between(from, through).toInt() + 1
    val firstCalendarMonth: LocalDate get() {
        val month = from.withDayOfMonth(1)
        return if (from == through && from.dayOfMonth <= 7 && month > LocalDate.of(1970, 1, 1))
            month.minusMonths(1) else month
    }
    val previous get() = ReportRange(from.minusDays(count.toLong()), from.minusDays(1))
    val label: String get() {
        val date = DateTimeFormatter.ofPattern("d MMM yyyy")
        val start = if (from.year == through.year) DateTimeFormatter.ofPattern("d MMM") else date
        return if (count == 1) through.format(date) else "${from.format(start)} to ${through.format(date)}"
    }

    companion object {
        fun custom(from: String, through: String, today: LocalDate): ReportRange? {
            val start = from.reportDate() ?: return null
            val end = through.reportDate() ?: return null
            return if (start.year >= 1970 && start <= end && end <= today) ReportRange(start, end) else null
        }

        fun selected(key: String, today: LocalDate): ReportRange {
            val yesterday = today.minusDays(1)
            return when (key) {
                TODAY -> ReportRange(today, today)
                "Yesterday" -> ReportRange(yesterday, yesterday)
                "Last 7 days" -> ReportRange(today.minusDays(6), today)
                "Last 30 days" -> ReportRange(today.minusDays(29), today)
                "This month" -> ReportRange(today.withDayOfMonth(1), today)
                "This year" -> ReportRange(today.withDayOfYear(1), today)
                else -> key.indexOf('/').takeIf { it >= 0 }?.let { separator ->
                    custom(key.substring(0, separator), key.substring(separator + 1), today)
                } ?: ReportRange(today, today)
            }
        }

        fun cycle(today: LocalDate, billingDay: Int): ReportRange {
            val start = today.withDayOfMonth(billingDay.coerceIn(1, 28))
            return ReportRange(if (start > today) start.minusMonths(1) else start, today)
        }
    }
}

internal fun String.reportDate(): LocalDate? =
    if (length == 10) runCatching { LocalDate.parse(this) }.getOrNull() else null

internal val Day.hasUsageReading get() = coverageThrough != null || sessions != null || total > 0 ||
    pickups != null || unlocks != null

internal val Day.hasTraffic get() = networks != 0 || traffic.isNotEmpty() || wifi != null || mobile != null

// Bins outside the observed window must stay empty, especially later today.
internal fun Day.includesHour(hour: Int): Boolean {
    if (hours[hour] > 0L) return true
    if (!hasUsageReading) return false
    val zone = ZoneId.of(zoneId)
    val at = date.atTime(hour, 0)
    val from = at.atZone(zone).toInstant().toEpochMilli()
    val to = at.plusHours(1).atZone(zone).toInstant().toEpochMilli()
    return from < to && (coverageFrom ?: Long.MIN_VALUE) < to && (coverageThrough ?: Long.MAX_VALUE) > from
}

internal fun LocalDate.shortDate() = format(DateTimeFormatter.ofPattern("d MMM"))
fun LocalDate.shortName() = format(DateTimeFormatter.ofPattern("EEE, d MMM"))

internal fun Day.stamp(ms: Long, includeDay: Boolean = false): String {
    val pattern = if (includeDay) "d MMM yyyy, h:mm a" else "h:mm a"
    return Instant.ofEpochMilli(ms).atZone(ZoneId.of(zoneId)).format(DateTimeFormatter.ofPattern(pattern))
}

internal enum class Interval(val label: String) { DAY("Daily"), WEEK("Weekly"), MONTH("Monthly") }

internal data class Bucket(val range: ReportRange, val days: List<Day>) {
    val label get() = if (range.count == 1) range.from.shortName() else range.label
    val tick get() = range.from.shortDate()
}

// Empty buckets stay in the series. A missing reading is different from a measured zero.
internal fun ReportRange.buckets(days: List<Day>, unit: Interval): List<Bucket> {
    val byDate = days.associateBy { it.date }
    return buildList {
        var date = from
        while (date <= through) {
            val end = minOf(through, when (unit) {
                Interval.DAY -> date
                Interval.WEEK -> date.plusDays(7L - date.dayOfWeek.value)
                Interval.MONTH -> date.withDayOfMonth(date.lengthOfMonth())
            })
            val part = ReportRange(date, end)
            add(Bucket(part, (0 until part.count).mapNotNull { byDate[date.plusDays(it.toLong())] }))
            date = end.plusDays(1)
        }
    }
}

// A partial current day is compared to the same wall-clock cutoff in the earlier
// period. Sessions can be clipped exactly. A daily summary cannot be prorated.
internal fun ReportRange.previousUsage(current: List<Day>, previous: List<Day>, today: LocalDate): Report? {
    if (current.size != count || previous.size != count) return null
    val matched = ArrayList<Day>(count)
    for (i in 0 until count) {
        val now = current[i]
        val before = previous[i]
        if (now.date != from.plusDays(i.toLong()) || before.date != now.date.minusDays(count.toLong())) return null
        val zone = ZoneId.of(now.zoneId)
        val oldZone = ZoneId.of(before.zoneId)
        val end = now.coverageThrough ?: return null
        val priorEnd = before.coverageThrough ?: return null
        if ((now.coverageFrom ?: return null) > now.date.start(zone) ||
            (before.coverageFrom ?: return null) > before.date.start(oldZone)) return null
        if (end >= now.date.plusDays(1).start(zone)) {
            if (priorEnd < before.date.plusDays(1).start(oldZone)) return null
            matched += before
        } else {
            if (now.date != today) return null
            val cutoff = Instant.ofEpochMilli(end).atZone(zone).toLocalTime()
                .atDate(before.date).atZone(oldZone).toInstant().toEpochMilli()
            if (priorEnd < cutoff) return null
            val sessions = before.sessions ?: return null
            matched += before.withSessions(sessions.mapNotNull {
                if (it.start >= cutoff) null else it.copy(end = minOf(it.end, cutoff))
            })
        }
    }
    return Report(matched)
}

internal fun ReportRange.networkComparison(current: List<Day>, previous: List<Day>, today: LocalDate): Long? {
    if (through >= today || current.size != count || previous.size != count) return null
    if (current.zip(previous).any { (a, b) ->
            !a.hasTraffic || !b.hasTraffic || a.networks != b.networks ||
                a.date.minusDays(count.toLong()) != b.date ||
                (a.networkHistory?.firstOrNull()?.start ?: 0L) > a.date.start(ZoneId.of(a.zoneId)) ||
                (b.networkHistory?.firstOrNull()?.start ?: 0L) > b.date.start(ZoneId.of(b.zoneId)) ||
                (a.networkThrough ?: 0L) < a.date.plusDays(1).start(ZoneId.of(a.zoneId)) ||
                (b.networkThrough ?: 0L) < b.date.plusDays(1).start(ZoneId.of(b.zoneId))
        }) return null
    return previous.sumOf { day -> day.traffic.values.sumOf { it.total } }
}
