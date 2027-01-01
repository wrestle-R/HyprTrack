package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class CombinedIntervalsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val date = LocalDate.of(2026, 1, 15)
    private val midnight = date.start(zone)
    private val hour = 60 * MINUTE
    private val zero = Overlap(0, 0, 0, 0)

    private fun day(date: LocalDate, zone: ZoneId, vararg spans: Span) =
        Day(date, zoneId = zone.id).withSessions(spans.map { AppSession("app", it.start, it.end) })

    @Test fun matchedDayAndNineAmSplitCountSharedTimeOnce() {
        fun span(hourOfDay: Int, startMinute: Int, minutes: Long): Span {
            val start = midnight + hourOfDay * hour + startMinute * MINUTE
            return Span(start, start + minutes * MINUTE)
        }
        val local = listOf(span(9, 0, 37), span(11, 0, 99), span(19, 0, 58))
        val other = listOf(span(9, 10, 45), span(11, 0, 439))
        val phone = day(date, zone, *local.toTypedArray())
        val desktop = day(date, zone, *other.toTypedArray())
        val bins = requireNotNull(combinedSeries(listOf(phone), listOf(desktop), local, other, zone, date, date))
        val shared = bins.sumOf { requireNotNull(it.simultaneous) }
        val total = bins.sumOf { requireNotNull(it.combined) }
        val report = Overlap(phone.total, desktop.total, shared, total)
        assertEquals(Overlap(194 * MINUTE, 484 * MINUTE, 126 * MINUTE, 552 * MINUTE), report)
        assertEquals(DeviceSplit(68 * MINUTE, 126 * MINUTE, 358 * MINUTE), report.verifiedSplit(1, bins))
        val selected = requireNotNull(bins[9].deviceSplit())
        assertEquals(DeviceSplit(10 * MINUTE, 27 * MINUTE, 18 * MINUTE), selected)
        assertEquals(55 * MINUTE, selected.total)
    }

    @Test fun onlyVerifiedOverlapCanBeDividedIntoThreeSegments() {
        assertNull(Overlap(30, 40, null, null).deviceSplit())
        assertNull(Overlap(30, 40, 10, null).deviceSplit())
        assertNull(Overlap(30, 40, 10, 70).deviceSplit())
        assertNull(Overlap(30, 40, 35, 35).deviceSplit())
        assertEquals(DeviceSplit(0, 0, 0), zero.deviceSplit())
        val period = Overlap(30, 40, 10, 60)
        assertNull(period.verifiedSplit(1, null))
        assertNull(period.verifiedSplit(1, listOf(period)))
        assertNull(period.verifiedSplit(2, listOf(period, zero.copy(simultaneous = null))))
        assertNull(period.verifiedSplit(2, listOf(Overlap(40, 30, 10, 60), zero)))
        assertEquals(DeviceSplit(20, 10, 30), period.verifiedSplit(2, listOf(period, zero)))
    }

    @Test fun duplicateUnorderedAndTouchingIntervalsCountEachMillisecondOnce() {
        val h = midnight + hour
        val phone = day(date, zone, Span(h - 20, h + 10)).copy(detailed = false)
        val desktop = day(date, zone, Span(h - 30, h - 20), Span(h - 5, h + 20)).copy(sessions = null)
        val local = listOf(Span(h, h + 10), Span(h - 20, h + 3), Span(h - 20, h + 3))
        val other = listOf(Span(h, h + 20), Span(h - 5, h), Span(h - 30, h - 20), Span(h, h + 10))
        val bins = combinedSeries(listOf(phone), listOf(desktop), local, other, zone, date, date)
        assertEquals(listOf(Overlap(20, 15, 5, 30), Overlap(10, 20, 10, 20)) + List(22) { zero }, bins)
    }

    @Test fun arbitraryOverlapsAgreeWithCountingIndividualMilliseconds() {
        val random = Random(2026)
        val boundary = midnight + hour
        fun spans() = List(random.nextInt(25)) {
            val start = boundary + random.nextInt(-80, 80)
            Span(start, start + random.nextInt(1, 20))
        }
        fun milliseconds(spans: List<Span>) = spans.flatMap { it.start until it.end }.toSet()
        fun reading(ms: Set<Long>) = Day(date, zoneId = zone.id)
            .withSessions(ms.sorted().map { AppSession("app", it, it + 1) })
        repeat(100) {
            val local = spans()
            val other = spans()
            val p = milliseconds(local)
            val d = milliseconds(other)
            val expected = List(2) { index ->
                fun count(ms: Set<Long>) = ms.count { (it < boundary) == (index == 0) }.toLong()
                Overlap(count(p), count(d), count(p intersect d), count(p union d))
            }
            val bins = combinedSeries(listOf(reading(p)), listOf(reading(d).copy(sessions = null)),
                local, other, zone, date, date)
            assertEquals(expected + List(22) { zero }, bins)
        }
    }

    @Test fun midnightSplitsContinuousIntervalsByLocalDate() {
        val tomorrow = date.plusDays(1)
        val boundary = tomorrow.start(zone)
        val local = listOf(Span(boundary - 30, boundary + 20))
        val other = listOf(Span(boundary - 20, boundary + 40))
        val phone = listOf(day(tomorrow, zone, Span(boundary, boundary + 20)),
            day(date, zone, Span(boundary - 30, boundary)))
        val desktop = listOf(day(date, zone, Span(boundary - 20, boundary)),
            day(tomorrow, zone, Span(boundary, boundary + 40)))
        assertEquals(listOf(Overlap(30, 20, 20, 30), Overlap(20, 40, 20, 40)),
            combinedSeries(phone, desktop, local, other, zone, date, tomorrow))
    }

    @Test fun matchingRangeTotalsCannotHideAConflictOnOneDay() {
        val tomorrow = date.plusDays(1)
        val first = Span(midnight, midnight + 30)
        val second = Span(tomorrow.start(zone), tomorrow.start(zone) + 30)
        val phone = listOf(day(date, zone, first), day(tomorrow, zone))
        val desktop = phone.map { it.copy(sessions = null) }
        assertNull(combinedSeries(phone, desktop, listOf(first), listOf(second), zone, date, tomorrow))
        assertNull(combinedSeries(phone, desktop, listOf(second), listOf(first), zone, date, tomorrow))
    }

    @Test fun onlyMeasuredInactivityIsZero() {
        val empty = day(date, zone)
        val desktop = empty.copy(sessions = null)
        fun series(p: Day, d: Day) =
            combinedSeries(listOf(p), listOf(d), emptyList(), emptyList(), zone, date, date)
        assertEquals(List(24) { zero }, series(empty, desktop))
        assertNull(series(empty.copy(sessions = null), desktop))
        assertNull(series(empty, desktop.copy(detailed = false)))
        assertNull(series(empty, desktop.copy(apps = mapOf("app" to 100))))
        assertNull(series(empty.copy(zoneId = "UTC"), desktop))
        assertNull(series(empty, desktop.copy(zoneId = "invalid")))
    }

    @Test fun inconsistentIntervalsOrSummariesCannotProduceOverlap() {
        val span = Span(midnight, midnight + 20)
        val phone = day(date, zone, span)
        val desktop = phone.copy(sessions = null)
        fun series(p: Day = phone, d: Day = desktop, local: Span = span, other: Span = span) =
            combinedSeries(listOf(p), listOf(d), listOf(local), listOf(other), zone, date, date)
        assertNull(series(local = Span(midnight + 20, midnight + 40)))
        assertNull(series(other = Span(midnight + hour, midnight + hour + 20)))
        assertNull(series(other = Span(Long.MIN_VALUE, Long.MAX_VALUE)))
        assertNull(series(p = phone.copy(coverageThrough = midnight + 10)))
        assertNull(series(p = phone.copy(sessions = listOf(AppSession("app", midnight, midnight)))))
        assertNull(series(d = desktop.copy(apps = mapOf("app" to 19))))
    }

    @Test fun repeatedClockHourPreservesElapsedTimeWithoutInventingSimultaneousUse() {
        val ny = ZoneId.of("America/New_York")
        val fall = LocalDate.of(2026, 11, 1)
        val first = fall.start(ny) + hour
        val a = Span(first, first + hour)
        val b = Span(first + hour, first + 2 * hour)
        val bins = combinedSeries(listOf(day(fall, ny, a)), listOf(day(fall, ny, b)),
            listOf(a), listOf(b), ny, fall, fall)
        assertEquals(List(24) { if (it == 1) Overlap(hour, hour, 0, 2 * hour) else zero }, bins)
    }

    @Test fun skippedAndPartialClockHoursKeepTheirWallClockLabels() {
        fun checkSpring(zone: ZoneId, date: LocalDate, minutes: Int) {
            val fullDay = Span(date.start(zone), date.plusDays(1).start(zone))
            val active = listOf(day(date, zone, fullDay))
            val bins = combinedSeries(active, active, listOf(fullDay), listOf(fullDay), zone, date, date)
            assertEquals(List(24) {
                val duration = if (it == 2) minutes * MINUTE else hour
                Overlap(duration, duration, duration, duration)
            }, bins)
        }
        checkSpring(ZoneId.of("America/New_York"), LocalDate.of(2026, 3, 8), 0)
        checkSpring(ZoneId.of("Australia/Lord_Howe"), LocalDate.of(2026, 10, 4), 30)
    }

    @Test fun rangeNeedsOneReadingPerDeviceForEachOfAtMost366Dates() {
        val days = List(367) { day(date.plusDays(it.toLong()), zone) }
        val year = days.take(366)
        fun series(p: List<Day>, d: List<Day>, through: LocalDate = year.last().date) =
            combinedSeries(p, d, emptyList(), emptyList(), zone, date, through)
        assertEquals(List(366) { zero }, series(year, year))
        assertNull(series(days, days, days.last().date))
        assertNull(series(year.drop(1), year))
        assertNull(series(year, year.drop(1) + year.last()))
        assertNull(series(emptyList(), emptyList(), date.minusDays(1)))
    }
}
