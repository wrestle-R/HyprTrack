package app.hyprtrack

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AnalyticsTest {
    val date = LocalDate.of(2026, 12, 31)
    val zone = ZoneId.of("Asia/Kolkata")
    val start = date.start(zone)
    fun event(minute: Int, kind: Change, app: String = "notes", screen: String = "") =
        Event(start + minute * MINUTE, kind, app, screen)

    @Test fun midnightHourChangesAndSplitScreenDoNotDuplicateTime() {
        val day = usage(date, zone, start + 100 * MINUTE, sequenceOf(
            event(-10, Change.OPEN), event(56, Change.OPEN, "maps"),
            event(57, Change.CLOSE), event(70, Change.LOCK), event(71, Change.OPEN),
            event(90, Change.UNLOCK), event(95, Change.OPEN)))
        assertEquals(75 * MINUTE, day.total)
        assertEquals(day.total, day.hours.sum())
        assertEquals(60 * MINUTE, day.hours[0])
        assertEquals(14 * MINUTE, day.apps["maps"])
        assertEquals(1, day.switches)
    }

    @Test fun repeatedActivityAndBoot() {
        val day = usage(date, zone, start + 15 * MINUTE, sequenceOf(
            event(0, Change.OPEN, screen="a"), event(2, Change.OPEN, screen="b"),
            event(3, Change.CLOSE, screen="a"), event(4, Change.RESET), event(14, Change.OPEN)))
        assertEquals(5 * MINUTE, day.total)
        assertEquals(4 * MINUTE, day.longest)
    }

    @Test fun daylightSavingHoursAreCombinedByClockLabel() {
        val ny = ZoneId.of("America/New_York")
        for ((day, length) in listOf("2026-03-08" to 23, "2026-11-01" to 25)) {
            val d = LocalDate.parse(day)
            val result = usage(d, ny, d.plusDays(1).start(ny), sequenceOf(Event(d.start(ny), Change.OPEN, "app")))
            assertEquals(length * 60 * MINUTE, result.hours.sum())
            assertEquals(result.total, result.hours.sum())
        }
    }

    @Test fun focusUsesMonotonicTimeAndRecoversAfterBoot() {
        val t = Timer(start,25*MINUTE,30*MINUTE,7)
        assertEquals(20*MINUTE,t.remaining(start-100*MINUTE,10*MINUTE,7))
        assertEquals(5*MINUTE,t.remaining(start+20*MINUTE,MINUTE,8))
        assertEquals(0L,t.remaining(start+26*MINUTE,MINUTE,8))
    }

    @Test fun annualReportDoesNotBridgeGaps() {
        val days = listOf(0L, 1L, 3L, 4L, 5L).map {
            Day(date.minusDays(it), mapOf("maps" to MINUTE), traffic=mapOf("maps" to Transfer(5, 9)))
        }
        val report = Report(days)
        assertEquals(3, report.streak)
        assertEquals(5 * MINUTE, report.total)
        assertEquals(Transfer(25,45), report.bytes)
        assertEquals(0, Report(emptyList()).streak)
    }
}
