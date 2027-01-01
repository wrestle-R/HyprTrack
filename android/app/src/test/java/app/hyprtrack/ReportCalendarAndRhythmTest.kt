package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class ReportCalendarAndRhythmTest {
    @Test fun earlierMonthIsVisibleForAnEarlySingleDayWithoutMovingTheSelection() {
        val newYear = LocalDate.of(2027, 1, 1)
        val first = ReportRange.selected(TODAY, newYear)
        assertEquals(LocalDate.of(2026, 12, 1), first.firstCalendarMonth)
        assertEquals(newYear, first.from)
        assertEquals(newYear, first.through)
        assertEquals(LocalDate.of(1970, 1, 1), ReportRange.selected(TODAY, LocalDate.of(1970, 1, 1)).firstCalendarMonth)
        val leap = LocalDate.of(2024, 2, 29)
        assertEquals(LocalDate.of(2024, 2, 1), ReportRange(leap, leap).firstCalendarMonth)
        assertEquals(LocalDate.of(2026, 12, 1), ReportRange.selected("Last 7 days", newYear).firstCalendarMonth)
    }

    @Test fun applyingTypedDatesRequiresAnOrderedRealRangeAndPreservesLeapDay() {
        val today = LocalDate.of(2024, 3, 1)
        val from = LocalDate.of(2024, 2, 29)
        val custom = ReportRange.custom("2024-02-29", "2024-03-01", today)
        assertEquals(ReportRange(from, today), custom)
        assertEquals(custom, ReportRange.selected("2024-02-29/2024-03-01", today))
        assertNull(ReportRange.custom("2024-03-01", "2024-02-29", today))
        assertNull(ReportRange.custom("2024-02-29", "2024-03-02", today))
        assertNull(ReportRange.custom("2023-02-29", "2024-02-29", today))
        assertNull(ReportRange.custom("1969-12-31", "2024-02-29", today))
        assertNull(ReportRange.custom("2024-02-29", "", today))
    }

    @Test fun unobservedQuietAndUpcomingHoursRemainDistinctInTheReportsOwnZone() {
        val monday = LocalDate.of(2026, 12, 28)
        for (zone in listOf(ZoneId.of("Pacific/Kiritimati"), ZoneId.of("America/Los_Angeles"), ZoneOffset.UTC)) {
            val at = monday.start(zone)
            val now = at + 135 * MINUTE
            val day = Day(monday, coverageFrom = at + 60 * MINUTE, coverageThrough = now,
                zoneId = zone.id, hours = List(24) { if (it == 2) 15 * MINUTE else 0L })
            val week = weeklyReadings(Report(listOf(day)), now)
            assertEquals(RhythmSlot(null, false), week[0])
            assertEquals(RhythmSlot(0L, false), week[1])
            assertEquals(RhythmSlot(15 * MINUTE, false), week[2])
            assertEquals(RhythmSlot(null, true), week[3])
            assertEquals(RhythmSlot(null, false), week[24])
            val hours = hourReadings(day.hours, day, now)
            assertNull(hours[0].amount)
            assertEquals(0L, hours[1].amount)
            assertEquals(15 * MINUTE, hours[2].amount)
            assertNull(hours[3].amount)
        }
    }

    @Test fun futureHourWithNoEndTimestampCannotCancelAnOlderMondayReading() {
        val date = LocalDate.of(2026, 12, 28)
        val now = date.start(ZoneOffset.UTC) + 45 * MINUTE
        val current = Day(date, sessions = emptyList(), zoneId = "UTC")
        val previous = Day(date.minusWeeks(1), zoneId = "UTC", coverageThrough = date.minusDays(6).start(ZoneOffset.UTC),
            hours = List(24) { if (it == 23) 10 * MINUTE else 0L })
        assertNull(hourReadings(current.hours, current, now)[23].amount)
        assertEquals(RhythmSlot(null, true), weeklyReadings(Report(listOf(current)), now)[23])
        assertEquals(RhythmSlot(10 * MINUTE, false), weeklyReadings(Report(listOf(previous, current)), now)[23])
    }
}
