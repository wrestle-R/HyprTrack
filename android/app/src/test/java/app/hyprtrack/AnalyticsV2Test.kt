package app.hyprtrack

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AnalyticsV2Test {
    private val date = LocalDate.of(2026, 1, 15)
    private val zone = ZoneId.of("Asia/Kolkata")
    private val start = date.start(zone)
    private fun t(min: Int) = start + min * MINUTE
    private fun e(min: Int, change: Change, id: String = "app", activity: String = "") =
        Event(t(min), change, id, activity)

    @Test fun wakeDetailsFollowTheSameBoundariesAsTheSavedCounts() {
        val events = listOf(e(-3, Change.WAKE), e(0, Change.WAKE), e(1, Change.SLEEP),
            e(3, Change.WAKE), e(4, Change.WAKE), e(5, Change.SHUTDOWN), e(6, Change.WAKE),
            e(7, Change.STARTUP), e(62, Change.WAKE), e(63, Change.SLEEP), e(65, Change.WAKE))
        val times = mutableListOf<Long>()
        val day = usage(date, zone, t(65), events.asSequence()) { times.add(it) }
        assertEquals(listOf(t(3), t(62)), times)
        assertEquals(times.size, day.pickups)
        assertEquals(day, usage(date, zone, t(65), events.asSequence()))
        times.clear()
        val afterErase = usage(date, zone, t(65), events.asSequence(), t(7)) { times.add(it) }
        assertEquals(listOf(t(62)), times)
        assertEquals(times.size, afterErase.pickups)
    }

    @Test fun screenAndLockAreSeparateAndMissingEvidenceIsNotZero() {
        val day = usage(date, zone, t(90), sequenceOf(
            e(-5, Change.SLEEP), e(-4, Change.GUARD),
            e(1, Change.WAKE), e(2, Change.WAKE), e(3, Change.SLEEP),
            e(58, Change.WAKE), e(59, Change.OPEN), e(60, Change.HIDDEN), e(61, Change.HIDDEN),
            e(70, Change.GUARD), e(71, Change.SLEEP)))
        assertEquals(2, day.pickups)
        assertEquals(1, day.unlocks)
        assertEquals(2, day.pickupHours!![0])
        assertEquals(1, day.unlockHours!![1])
        assertEquals(10 * MINUTE, day.total)
        assertEquals(start, day.coverageFrom)
        assertEquals(t(90), day.coverageThrough)
        val missing = usage(date, zone, t(20), sequenceOf(e(7, Change.OPEN)))
        assertEquals(t(7), missing.coverageFrom)
        assertNull(missing.pickups)
        assertNull(missing.unlocks)
        assertNull(Report(listOf(missing)).wifi)
        assertNull(usage(date, zone, t(1), emptySequence()).sessions)
    }

    @Test fun closingTheMostRecentSplitWindowRestoresOnlyStillResumedOwners() {
        val day = usage(date, zone, t(45), sequenceOf(
            e(0, Change.OPEN, "reader", "main"), e(10, Change.OPEN, "maps"),
            e(11, Change.OPEN, "maps", "directions"), e(12, Change.CLOSE, "maps", "directions"),
            e(20, Change.CLOSE, "maps"), e(23, Change.CLOSE, "reader", "main"),
            e(30, Change.OPEN, "video"), e(31, Change.CLOSE, "video"), e(32, Change.OPEN, "reader")))
        assertEquals(37 * MINUTE, day.total)
        assertEquals(26 * MINUTE, day.apps["reader"])
        assertEquals(3, day.sessionCounts["reader"])
        assertEquals(1, day.sessionCounts["maps"])
        assertEquals(1 * MINUTE, day.apps["video"])
        assertEquals(3, day.switches)
        assertEquals(day.total, day.sessions!!.sumOf { it.duration })
        assertEquals(day.apps, day.appHours.mapValues { it.value.sum() })
    }

    @Test fun shutdownAndAnUnpairedStartupNeverBridgeMissingTime() {
        val day = usage(date, zone, t(65), sequenceOf(
            e(0, Change.OPEN), e(2, Change.SHUTDOWN), e(3, Change.OPEN, "lost"),
            e(4, Change.STARTUP), e(8, Change.OPEN, "crashed"), e(50, Change.STARTUP),
            e(60, Change.OPEN, "restored")))
        assertEquals(mapOf("app" to 2 * MINUTE, "restored" to 5 * MINUTE), day.apps)
        assertEquals(0, day.switches)
        assertEquals(5 * MINUTE, day.longest)
    }

    @Test fun thirtyMinuteDstTransitionKeepsRealElapsedTimeAndClockHours() {
        val island = ZoneId.of("Australia/Lord_Howe")
        val spring = LocalDate.parse("2026-10-04")
        val result = usage(spring, island, spring.plusDays(1).start(island),
            sequenceOf(Event(spring.start(island), Change.OPEN, "reader")))
        assertEquals(1410 * MINUTE, result.total)
        assertEquals(30 * MINUTE, result.hours[2])
        assertEquals(60 * MINUTE, result.hours[3])
        assertEquals(result.hours, result.appHours["reader"])
    }

    @Test fun redactedIntervalsAndExcludedAppsDoNotReturnWhenSnapshotsGrow() {
        val day = usage(date, zone, t(100), sequenceOf(
            e(0, Change.OPEN, "notes"), e(40, Change.OPEN, "maps"), e(55, Change.OPEN, "notes")))
        val rules = listOf(Redaction(date.toString(), "notes", t(55), t(75)), Redaction("", "maps"))
        val once = day.redacted(rules)
        assertEquals(once, once.redacted(rules))
        assertEquals(65 * MINUTE, once.total)
        assertEquals(40 * MINUTE, once.hours[0])
        assertEquals(25 * MINUTE, once.hours[1])
        assertEquals(2, once.sessionCounts["notes"])
        assertFalse(once.apps.containsKey("maps"))
        val resumed = day.redacted(listOf(Redaction("", "notes", stop = t(65))))
        assertEquals(35 * MINUTE, resumed.apps["notes"])
        assertEquals(15 * MINUTE, resumed.apps["maps"])
    }

    @Test fun trafficIsMeasuredOnceAndCorrectedCountersReplaceEarlierEstimates() {
        fun snapshot(min: Int, rx: Long, tx: Long): NetworkDay {
            val wifi = mapOf("reader" to Transfer(rx, 0))
            val mobile = mapOf("reader" to Transfer(0, tx))
            return NetworkDay(3, mapOf("reader" to Transfer(rx, tx)), wifi, mobile, start, t(min))
        }
        val initial = Day(date).withNetwork(null, snapshot(30, 200L, 30L))
        val later = Day(date).withNetwork(initial, snapshot(61, 205L, 35L))
        assertEquals(Transfer(5L), later.networkHistory!!.last().wifi!!["reader"])
        assertEquals(Transfer(205L, 35L), Report(listOf(later)).bytes)
        assertEquals(Transfer(0L, 35L), Report(listOf(later)).mobile)
        assertEquals(later, Day(date).withNetwork(later, snapshot(61, 205L, 35L)))
        assertEquals(later, Day(date).withNetwork(later, null))
        val correction = Day(date).withNetwork(later, snapshot(95, 190L, 35L))
        assertEquals(Transfer(190L), correction.networkHistory!!.single().wifi!!["reader"])
        assertEquals(start, correction.networkHistory.single().start)
    }

    @Test fun rotatingWithinAnAppDoesNotInventAVisitButLockSeparatesSessions() {
        val day = usage(date, zone, t(20), sequenceOf(
            e(0, Change.OPEN), e(5, Change.CLOSE), e(5, Change.OPEN),
            e(8, Change.GUARD), e(8, Change.HIDDEN), e(8, Change.OPEN)))
        assertEquals(2, day.sessionCounts["app"])
        assertEquals(listOf(8 * MINUTE, 12 * MINUTE), day.sessions!!.map { it.duration })
    }
}
