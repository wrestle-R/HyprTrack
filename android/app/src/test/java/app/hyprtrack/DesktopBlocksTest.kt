package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class DesktopBlocksTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val date = LocalDate.of(2026, 1, 15)
    private fun t(minute: Int) = date.start(zone) + minute * MINUTE
    private fun session(start: Int, end: Int, id: String = "desktop:editor", split: Boolean = false) =
        AppSession(id, t(start), t(end), breakBefore = split)
    private fun day(vararg rows: AppSession) = Day(date, zoneId = zone.id).withSessions(rows.toList())
    private fun phone(vararg rows: AppSession) = day(*rows).copy(coverageFrom = t(0), coverageThrough = t(1440))
    private fun Day.withWakes(count: Int, hour: Int = 0) =
        copy(pickups = count, pickupHours = List(24) { if (it == hour) count else 0 })

    private val local = phone(session(10, 20, "mail"))
    private val desktop = day(session(5, 25))
    private val expected = Overlap(10 * MINUTE, 20 * MINUTE, 10 * MINUTE, 20 * MINUTE)

    @Test fun countsEachIntersectionAndWakeOnceAcrossTouchingBlocks() {
        val phone = phone(session(0, 12, "mail"), session(23, 29, "maps"),
            session(32, 49, "music"), session(50, 60, "mail")).withWakes(7)
        val remote = day(session(10, 17), session(17, 25), session(25, 45, "desktop:chat"), session(48, 53))
        val all = Overlap(45 * MINUTE, 40 * MINUTE, 25 * MINUTE, 60 * MINUTE)
        val wakes = listOf(t(10) - 1, t(10), t(17), t(25), t(45) - 1, t(45), t(50))
        assertEquals(DesktopBlocks(2, 35 * MINUTE, 21 * MINUTE, 4), desktopBlocks(phone, remote, all, wakes))
    }

    @Test fun aBreakAppChangeOrOneMillisecondGapStopsTheRun() {
        val remote = day(session(0, 10), session(10, 20, split = true), session(20, 30, "desktop:chat"),
            AppSession("desktop:chat", t(30) + 1, t(45)))
        val all = Overlap(10 * MINUTE, 45 * MINUTE - 1, 10 * MINUTE, 45 * MINUTE - 1)
        assertNull(desktopBlocks(local, remote, all, null))
    }

    @Test fun onlyWholeRunsWithinPhoneCoverageQualify() {
        val remote = day(session(0, 5), session(5, 20), session(20, 35, "desktop:chat"), session(40, 60))
        val phone = phone(session(5, 12, "mail"), session(26, 30, "maps"), session(54, 55, "mail"))
            .copy(coverageFrom = t(5), coverageThrough = t(55))
        val all = Overlap(12 * MINUTE, 55 * MINUTE, 12 * MINUTE, 55 * MINUTE)
        assertEquals(DesktopBlocks(1, 15 * MINUTE, 4 * MINUTE, null), desktopBlocks(phone, remote, all, null))
        assertNull(desktopBlocks(local.copy(coverageFrom = t(5) + 1), desktop, expected, null))
        assertNull(desktopBlocks(local.copy(coverageThrough = t(25) - 1), desktop, expected, null))
    }

    @Test fun measuredZeroNeedsActivityAndRecordedCoverage() {
        val phone = phone(session(25, 35, "mail")).withWakes(0)
            .copy(coverageFrom = t(5), coverageThrough = t(35), detailed = false)
        val all = Overlap(10 * MINUTE, 20 * MINUTE, 0, 30 * MINUTE)
        assertEquals(DesktopBlocks(1, 20 * MINUTE, 0, 0), desktopBlocks(phone, desktop, all, emptyList()))
        assertNull(desktopBlocks(phone.copy(coverageFrom = null), desktop, all, null))
        assertNull(desktopBlocks(phone.copy(coverageThrough = null), desktop, all, null))
        assertNull(desktopBlocks(phone(), desktop, Overlap(0, 20 * MINUTE, 0, 20 * MINUTE), null))
        assertNull(desktopBlocks(local, day(), Overlap(10 * MINUTE, 0, 0, 10 * MINUTE), null))
    }

    @Test fun shiftedShortSessionInvalidatesTheFullDayEvenWhenBothDeviceTotalsStillMatch() {
        val remote = day(session(0, 15), session(20, 25))
        assertNull(desktopBlocks(local, remote, expected, null))
        val all = Overlap(10 * MINUTE, 20 * MINUTE, 5 * MINUTE, 25 * MINUTE)
        assertEquals(DesktopBlocks(1, 15 * MINUTE, 5 * MINUTE, null), desktopBlocks(local, remote, all, null))
        for (bad in listOf(all.copy(simultaneous = null), all.copy(combined = null), all.copy(combined = 0),
            all.copy(phone = -1), all.copy(desktop = Long.MAX_VALUE))) {
            assertNull(desktopBlocks(local, remote, bad, null))
        }
    }

    @Test fun rejectsMissingConflictingOrMalformedIntervalsAndTotals() {
        for (bad in listOf(desktop.copy(detailed = false), desktop.copy(sessions = null),
            desktop.copy(sessions = listOf(session(5, 25), session(10, 15, "desktop:chat"))),
            desktop.copy(sessions = listOf(session(5, 25), session(26, 26))),
            desktop.copy(sessions = listOf(session(5, 25), session(28, 27))),
            desktop.copy(apps = mapOf("desktop:other" to 20 * MINUTE)),
            desktop.copy(hours = desktop.hours.reversed()), day(session(5, 25, "desktop:#other")))) {
            assertNull(desktopBlocks(local, bad, expected, null))
        }
        for (bad in listOf(local.copy(sessions = null), local.copy(hours = emptyList()),
            local.copy(coverageFrom = t(11)), local.copy(coverageThrough = t(1440) + 1),
            local.copy(sessions = listOf(session(10, 20, "mail"), session(10, 20, "mail"))))) {
            assertNull(desktopBlocks(bad, desktop, expected, null))
        }
    }

    @Test fun incompatibleClocksAndDatesCannotBeCompared() {
        assertNull(desktopBlocks(local.copy(zoneId = "bad/zone"), desktop, expected, null))
        assertNull(desktopBlocks(local, desktop.copy(zoneId = "bad/zone"), expected, null))
        assertNull(desktopBlocks(local, desktop.copy(zoneId = "UTC"), expected, null))
        assertNull(desktopBlocks(local, desktop.copy(date = date.plusDays(1)), expected, null))
        assertNull(desktopBlocks(local.copy(date = LocalDate.MAX), desktop.copy(date = LocalDate.MAX), expected, null))
    }

    @Test fun unreliableWakesOmitOnlyTheCount() {
        val phone = local.withWakes(2).copy(coverageFrom = t(5), coverageThrough = t(90))
        val times = listOf(t(5), t(24))
        val result = DesktopBlocks(1, 20 * MINUTE, 10 * MINUTE, null)
        assertEquals(result.copy(wakes = 2), desktopBlocks(phone, desktop, expected, times))
        for (bad in listOf(null, times.reversed(), listOf(t(5), t(5)), listOf(t(4), t(24)),
            listOf(t(5), t(60)), listOf(t(5), t(90)), times.take(1))) {
            assertEquals(result, desktopBlocks(phone, desktop, expected, bad))
        }
        assertEquals(result, desktopBlocks(phone.copy(pickupHours = null), desktop, expected, times))
        assertEquals(result, desktopBlocks(phone.copy(pickups = 3), desktop, expected, times))
    }

    @Test fun repeatedClockHourUsesElapsedMinutesAndCountsOnlyTheMatchingInstants() {
        val ny = ZoneId.of("America/New_York")
        val fall = LocalDate.of(2026, 11, 1)
        val start = fall.start(ny)
        fun at(min: Int) = start + min * MINUTE
        val day = Day(fall, zoneId = ny.id)
        val phone = day.withSessions(listOf(AppSession("mail", at(65), at(75)), AppSession("maps", at(125), at(135))))
            .copy(coverageFrom = start, coverageThrough = at(1500)).withWakes(3, hour = 1)
        val remote = day.withSessions(listOf(AppSession("desktop:editor", at(115), at(130))))
        val all = Overlap(20 * MINUTE, 15 * MINUTE, 5 * MINUTE, 30 * MINUTE)
        assertEquals(DesktopBlocks(1, 15 * MINUTE, 5 * MINUTE, 2),
            desktopBlocks(phone, remote, all, listOf(at(65), at(115), at(125))))
    }
}
