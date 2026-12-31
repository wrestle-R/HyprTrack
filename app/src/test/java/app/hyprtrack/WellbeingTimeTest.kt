package app.hyprtrack

import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class WellbeingTimeTest {
    private val night = ZonedDateTime.parse("2026-12-31T00:15:00+05:30[Asia/Kolkata]")

    @Test fun dailyScheduleUsesLocalTimeAndSkipsWeekends() {
        val sunday = ZonedDateTime.parse("2026-03-08T01:55:00-05:00[America/New_York]")
        val window = reminderWindow(sunday, 150, false, 0L)
        assertEquals("03:30", Instant.ofEpochMilli(window.next).atZone(sunday.zone).toLocalTime().toString())
        assertEquals(sunday.toLocalDate(), reminderWindow(sunday.plusMinutes(36), 150, false, 0).due)
        val friday = sunday.minusDays(2).plusHours(10)
        val next = reminderWindow(friday, 540, true, 0).next
        assertEquals(ZonedDateTime.parse("2026-03-09T09:00:00-04:00[America/New_York]"),
            Instant.ofEpochMilli(next).atZone(sunday.zone))
    }

    @Test fun lateReminderBelongsToItsOriginalDayAndExpiresAfterOneHour() {
        val minutes = 23 * 60 + 50
        assertEquals(LocalDate.of(2026, 12, 30), reminderWindow(night, minutes, false, 0).due)
        assertNull(reminderWindow(night.plusMinutes(35), minutes, false, 0).due)
        assertNull(reminderWindow(night, minutes, false, night.toInstant().toEpochMilli()).due)
    }

    @Test fun bedtimeClipsSessionsToTheWindowAndDistinguishesMissingFromZero() {
        val day = night.toLocalDate()
        val previous = day.minusDays(1)
        val zone = night.zone
        val midnight = day.start(zone)
        fun session(start: Int, end: Int) = AppSession("book", midnight + start * MINUTE, midnight + end * MINUTE)
        val days = listOf(
            Day(previous, sessions = listOf(session(-90, -50)),
                coverageFrom = previous.start(zone), coverageThrough = midnight, zoneId = zone.id),
            Day(day, sessions = listOf(session(0, 20), session(410, 490)),
                coverageFrom = midnight, coverageThrough = day.plusDays(1).start(zone), zoneId = zone.id)
        )
        val partial = bedtimeUsage(days, night, 23 * 60, 7 * 60)
        assertEquals(7, partial.size)
        assertEquals(BedtimeUsage(previous, 25 * MINUTE, true), partial.first())
        assertEquals(BedtimeUsage(previous.minusDays(1), 0L, true), partial[1])
        assertTrue(partial.drop(2).all { it.used == null })
        val morning = night.plusHours(9)
        assertEquals(BedtimeUsage(previous, 40 * MINUTE, false), bedtimeUsage(days, morning, 23 * 60, 7 * 60).first())
        assertEquals(BedtimeUsage(day, 30 * MINUTE, false), bedtimeUsage(days, morning, 0, 7 * 60).first())
        val summaries = days.map { it.copy(sessions = null) }
        assertTrue(bedtimeUsage(summaries, night, 0, 7 * 60).all { it.used == null })
    }

    @Test fun mobileWarningsUseDecimalMegabytesAndCanBeDisabled() {
        assertNull(dataWarning(799_999, 1))
        assertEquals(80, dataWarning(800_000, 1))
        assertEquals(100, dataWarning(1_000_000, 1))
        assertNull(dataWarning(Long.MAX_VALUE, 0))
        assertEquals(100, dataWarning(9_999_999_000_000, 9_999_999))
    }

    @Test fun everyFourthPomodoroGetsALongBreakAndLateDeliveryDoesNotExtendIt() {
        assertEquals(PomodoroBreak(1, 5 * MINUTE), pomodoroBreak(0, 5, 15, 0))
        assertEquals(PomodoroBreak(2, 4 * MINUTE), pomodoroBreak(1, 5, 15, MINUTE))
        assertEquals(PomodoroBreak(3, 0L), pomodoroBreak(2, 5, 15, 10 * MINUTE))
        assertEquals(PomodoroBreak(4, 15 * MINUTE), pomodoroBreak(3, 5, 15, 0))
        assertEquals(PomodoroBreak(1, 5 * MINUTE), pomodoroBreak(4, 5, 15, -500L))
        assertEquals(PomodoroBreak(4, 18 * MINUTE), pomodoroBreak(3, 5, 20, 2 * MINUTE))
    }
}
