package app.hyprtrack

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

// The two device totals include shared time. A stack must count it only once.
internal data class DeviceSplit(val phoneOnly: Long, val both: Long, val desktopOnly: Long) {
    val total get() = phoneOnly + both + desktopOnly
}

internal fun Overlap.deviceSplit(): DeviceSplit? {
    val shared = simultaneous ?: return null
    if (shared !in 0..minOf(phone, desktop)) return null
    return DeviceSplit(phone - shared, shared, desktop - shared).takeIf { it.total == combined }
}

// A period total alone cannot validate the segments shown when a bar is selected.
internal fun Overlap.verifiedSplit(days: Int, series: List<Overlap>?): DeviceSplit? {
    val period = deviceSplit() ?: return null
    if (series == null || series.size != (if (days == 1) 24 else days)) return null
    var phoneOnly = 0L
    var both = 0L
    var desktopOnly = 0L
    for (bin in series) {
        val split = bin.deviceSplit() ?: return null
        phoneOnly += split.phoneOnly
        both += split.both
        desktopOnly += split.desktopOnly
    }
    return period.takeIf { it == DeviceSplit(phoneOnly, both, desktopOnly) }
}

// Walk forward in real time. A start inside an active span can extend its
// end, but cannot start a second copy of the same device's time.
private class ActivityCursor(spans: List<Span>) {
    private val sorted = spans.sortedBy { it.start }
    private var index = 0
    private var end = Long.MIN_VALUE
    var active = false
        private set

    fun advance(at: Long): Long {
        while (index < sorted.size && sorted[index].start <= at) {
            end = maxOf(end, sorted[index++].end)
        }
        active = end > at
        return if (active) end else sorted.getOrNull(index)?.start ?: Long.MAX_VALUE
    }
}

private fun Day.matches(totals: LongArray, length: Long): Boolean =
    apps.values.all { it in 0..length } && total == totals.sum() &&
        hours.size == 24 && hours.indices.all { hours[it] == totals[it] }

private fun exact(phone: Long, desktop: Long, both: Long) =
    Overlap(phone, desktop, both, phone + desktop - both)

private fun Day.recordedActivity(start: Long, end: Long): ActivityCursor? {
    val low = coverageFrom ?: start
    val high = coverageThrough ?: end
    if (low < start || high > end || low >= high) return null
    val readings = sessions ?: return null
    return ActivityCursor(readings.map {
        if (it.start < low || it.end > high || it.start >= it.end) return null
        Span(it.start, it.end)
    })
}

// Split on both the next wall hour and any earlier offset change. Compute
// intersections on the real timeline before folding repeated hours together.
private inline fun forEachClockHour(start: Long, end: Long, zone: ZoneId, visit: (Int, Long, Long) -> Unit) {
    var at = start
    val until = Instant.ofEpochMilli(end)
    while (at < end) {
        val instant = Instant.ofEpochMilli(at)
        val clock = instant.atZone(zone)
        val nextHour = clock.toLocalDateTime().truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant(clock.offset)
        val transition = zone.rules.nextTransition(instant)?.instant ?: until
        val stop = minOf(until, nextHour, transition).toEpochMilli()
        visit(clock.hour, at, stop)
        at = stop
    }
}

internal fun combinedSeries(
    phone: List<Day>, desktop: List<Day>, local: List<Span>, other: List<Span>,
    zone: ZoneId, from: LocalDate, through: LocalDate
): List<Overlap>? {
    val count = ChronoUnit.DAYS.between(from, through) + 1
    if (count !in 1..366 || phone.size != count.toInt() || desktop.size != count.toInt()) return null
    val starts = try {
        if (phone.any { ZoneId.of(it.zoneId).rules != zone.rules } ||
            desktop.any { !it.detailed || ZoneId.of(it.zoneId).rules != zone.rules }) return null
        LongArray(phone.size + 1) { from.plusDays(it.toLong()).start(zone) }
    } catch (_: DateTimeException) {
        return null
    } catch (_: ArithmeticException) {
        return null
    }
    fun outside(span: Span) = span.start < starts.first() || span.end > starts.last()
    if (local.any(::outside) || other.any(::outside)) return null

    val phoneDays = phone.associateBy { it.date }
    val desktopDays = desktop.associateBy { it.date }
    val phoneCursor = ActivityCursor(local)
    val desktopCursor = ActivityCursor(other)
    val result = ArrayList<Overlap>(phone.size)
    for (i in phone.indices) {
        val date = from.plusDays(i.toLong())
        val here = phoneDays[date] ?: return null
        val remote = desktopDays[date] ?: return null
        val start = starts[i]
        val end = starts[i + 1]
        val recorded = here.recordedActivity(start, end) ?: return null
        val phoneMs = LongArray(24)
        val desktopMs = LongArray(24)
        val bothMs = LongArray(24)
        forEachClockHour(start, end, zone) { hour, begin, stop ->
            var at = begin
            while (at < stop) {
                val boundary = minOf(phoneCursor.advance(at), desktopCursor.advance(at))
                val next = minOf(stop, boundary, recorded.advance(at))
                if (phoneCursor.active != recorded.active) return null
                val ms = next - at
                if (phoneCursor.active) phoneMs[hour] += ms
                if (desktopCursor.active) desktopMs[hour] += ms
                if (phoneCursor.active && desktopCursor.active) bothMs[hour] += ms
                at = next
            }
        }
        if (!here.matches(phoneMs, end - start) || !remote.matches(desktopMs, end - start)) return null
        if (count == 1L) return List(24) { exact(phoneMs[it], desktopMs[it], bothMs[it]) }
        result += exact(phoneMs.sum(), desktopMs.sum(), bothMs.sum())
    }
    return result
}
