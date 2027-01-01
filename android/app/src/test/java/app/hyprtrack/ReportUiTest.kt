package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReportUiTest {
    private val today = LocalDate.of(2024, 3, 1)

    @Test fun timelineCountsEachMinuteOnceWithoutCollapsingAppSessions() {
        val day = Day(today, zoneId = "UTC")
        val at = today.start(ZoneId.of("UTC")) + 9 * 60 * MINUTE
        val phone = day.withSessions(listOf(AppSession("notes", at + 5 * MINUTE, at + 42 * MINUTE)))
        val desktop = day.withSessions(listOf(AppSession("desktop:studio", at + 11 * MINUTE, at + 60 * MINUTE)))
        val expected = Overlap(37 * MINUTE, 49 * MINUTE, 31 * MINUTE, 55 * MINUTE)
        val detail = TimelineDetail(desktop)
        val view = detail.withPhone(phone, expected)
        assertEquals(55 * MINUTE, requireNotNull(view.chartDay).hours[9])
        val merged = requireNotNull(view.day)
        assertEquals(2, merged.sessions!!.size)
        assertEquals(37 * MINUTE, merged.apps["notes"])
        assertEquals(49 * MINUTE, merged.apps["desktop:studio"])
        assertEquals(desktop, view.desktop)

        // A summary, a clock mismatch or activity that changed during pagination
        // cannot be used to infer how many minutes were shared.
        assertNull(detail.withPhone(phone, null).chartDay)
        assertNull(detail.withPhone(phone, expected.copy(simultaneous = null)).chartDay)
        assertNull(detail.withPhone(phone, expected.copy(desktop = 48 * MINUTE)).chartDay)
        val archived = TimelineDetail(desktop.copy(sessions = null, detailed = false)).withPhone(phone, null)
        assertEquals(phone, archived.chartDay)
        assertEquals("Only phone sessions are available.", archived.note)
        assertEquals(desktop, detail.withPhone(null, null).chartDay)
    }

    @Test fun pairedInsightsUseTheVerifiedTimelineAndSuppressUncertainClaims() {
        val todayRange = ReportRange(today, today)
        val quiet = Overlap(0L, 0L, 0L, 0L)
        val total = Overlap(20 * MINUTE, 15 * MINUTE, 10 * MINUTE, 25 * MINUTE)
        val bins = listOf(total) + List(23) { quiet }
        val facts = combinedFacts(todayRange, total, bins)
        assertTrue(facts.any { "50% of phone time" in it.text })
        assertTrue(facts.any { "25m between midnight" in it.text })
        assertTrue(combinedFacts(todayRange, total, null).isEmpty())
        assertTrue(combinedFacts(todayRange, total.copy(simultaneous = null), bins).isEmpty())
        assertTrue(combinedFacts(todayRange, total, List(24) { quiet }).isEmpty())
        val week = ReportRange.selected("Last 7 days", today)
        val summary = combinedFacts(week, total, List(6) { quiet } + total)
        assertTrue(summary.any { "1 of 7 days" in it.text })
        assertFalse(summary.any { "midnight" in it.text })
    }

    @Test fun appDetailKeepsTheSelectedDevicesDenominatorAndSessionList() {
        val range = ReportRange(today, today)
        val zone = ZoneId.of("UTC")
        val start = today.start(zone)
        val phone = Day(today, zoneId = zone.id).withSessions(listOf(
            AppSession("notes", start, start + 12 * MINUTE)
        ))
        val stored = Day(today, apps = mapOf("desktop:#other" to 17 * MINUTE), zoneId = zone.id)
        val live = stored.withSessions(listOf(AppSession("desktop:notes", start, start + 17 * MINUTE)))
        val source = DesktopSource("test", listOf(stored), listOf(phone, phone.copy(date = today.minusDays(1))), 0)
        val detail = TimelineDetail(day = mergeDesktopDay(live, phone, true), desktop = live)
        assertEquals(listOf(phone), source.appDays("notes", range, detail))
        assertEquals(listOf(live), source.appDays("desktop:notes", range, detail))
        assertEquals(listOf(stored), source.appDays("desktop:#other", range, detail))
        assertEquals(listOf(stored), source.appDays("desktop:notes", range, null))
    }

    @Test fun sharesRoundToTheNearestPercentWithoutLosingShortIntervals() {
        assertEquals("65%", percent(126, 194))
        assertEquals("0%", percent(0, 1000))
        assertEquals("<1%", percent(1, 1000))
        assertEquals(">99%", percent(999, 1000))
        assertEquals("100%", percent(1000, 1000))
        assertEquals("Unavailable", percent(0, 0))
    }

    @Test fun selectedAndPreviousDatesCoverEqualCalendarDaysAcrossLeapDay() {
        val week = ReportRange.selected("Last 7 days", today)
        assertEquals(LocalDate.of(2024, 2, 24), week.from)
        assertEquals(7, week.count)
        assertEquals(LocalDate.of(2024, 2, 17), week.previous.from)
        assertEquals(LocalDate.of(2024, 2, 23), week.previous.through)
        assertEquals(1, ReportRange.selected("This month", today).count)
        assertEquals(61, ReportRange.selected("This year", today).count)
        assertEquals(2, ReportRange.selected("2024-02-29/2024-03-01", today).count)
        assertEquals(ReportRange(today, today), ReportRange.selected("2024-03-02/2024-03-04", today))
        assertEquals(ReportRange(today, today), ReportRange.selected("2024-03-01/2024-02-28", today))
    }

    @Test fun billingCyclesUseTheMostRecentStartEvenAcrossYears() {
        val jan = LocalDate.of(2026, 1, 4)
        assertEquals(LocalDate.of(2025, 12, 28), ReportRange.cycle(jan, 28).from)
        assertEquals(1, ReportRange.cycle(jan, 4).count)
        assertEquals(3, ReportRange.cycle(today, 28).count)
    }

    @Test fun calendarBucketsPreserveMissingAndZeroUsageDays() {
        val range = ReportRange(today.minusDays(2), today.plusDays(3))
        val points = listOf(Day(today.minusDays(2), mapOf("notes" to MINUTE)), Day(today, sessions = emptyList()))
        val daily = range.buckets(points, Interval.DAY)
        assertEquals(6, daily.size)
        assertTrue(daily[1].days.isEmpty())
        assertTrue(daily[2].days.single().hasUsageReading)
        assertEquals(0L, daily[2].days.single().total)
        assertEquals(listOf(2, 4), range.buckets(points, Interval.MONTH).map { it.range.count })
        assertEquals(listOf(5, 1), range.buckets(points, Interval.WEEK).map { it.range.count })
    }

    @Test fun todayComparesToTheSameWallTimeAcrossDaylightSaving() {
        val zone = ZoneId.of("America/New_York")
        val spring = LocalDate.of(2026, 3, 8)
        val yesterday = spring.minusDays(1)
        val noon = spring.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val current = Day(spring, coverageFrom = spring.start(zone), coverageThrough = noon, zoneId = zone.id)
        val start = yesterday.start(zone)
        val previous = Day(yesterday, zoneId = zone.id, coverageFrom = start, coverageThrough = spring.start(zone),
            sessions = listOf(AppSession("notes", start + 11 * 60 * MINUTE, start + 13 * 60 * MINUTE),
                AppSession("reader", start + 14 * 60 * MINUTE, start + 15 * 60 * MINUTE)))
        val range = ReportRange(spring, spring)
        fun compare(day: Day) = range.previousUsage(listOf(current), listOf(day), spring)
        assertEquals(60 * MINUTE, compare(previous)?.total)
        assertNull(compare(previous.copy(sessions = null)))
        assertNull(compare(previous.copy(coverageFrom = start + MINUTE)))
        assertNull(compare(previous.copy(coverageThrough = start + 4 * 60 * MINUTE)))
        assertNull(range.previousUsage(listOf(current), emptyList(), spring))
    }

    @Test fun theChartDistinguishesMeasuredInactivityFromMissingHours() {
        val zone = ZoneId.of("UTC")
        val start = today.start(zone)
        val day = Day(today, zoneId = zone.id, coverageFrom = start + 90 * MINUTE,
            coverageThrough = start + 3 * 60 * MINUTE)
        val points = hourReadings(day.hours, day)
        assertNull(points[0].amount)
        assertEquals(0L, points[1].amount)
        assertEquals(0L, points[2].amount)
        assertNull(points[3].amount)
        assertNull(points[23].amount)
    }

    @Test fun appObservationsNeedDistinctLeadersAndReliableCounts() {
        val day = Day(today, apps = mapOf("notes" to 10 * MINUTE, "chat" to 4 * MINUTE),
            sessionCounts = mapOf("chat" to 4, "notes" to 1))
        fun facts(item: Day) = reportFacts(Report(listOf(item)), null, today, emptyMap()) { it }
        assertEquals("chat", facts(day).single().id)
        assertTrue(facts(day.copy(sessionCounts = mapOf("chat" to 4))).isEmpty())
        assertTrue(facts(day.copy(sessionCounts = mapOf("chat" to 4, "notes" to 4))).isEmpty())
        assertTrue(facts(day.copy(apps = mapOf("notes" to MINUTE, "chat" to MINUTE))).isEmpty())
    }

    @Test fun transferChangesNeedMatchingNetworksAndCompleteDays() {
        val zone = ZoneId.of("UTC")
        val date = today.minusDays(1)
        val range = ReportRange(date, date)
        fun measured(on: LocalDate) = Day(on, networks = 3, traffic = mapOf("notes" to Transfer(500, 200)),
            zoneId = zone.id, networkThrough = on.plusDays(1).start(zone))
        val now = measured(date)
        val prior = measured(date.minusDays(1))
        fun compare(day: Day) = range.networkComparison(listOf(now), listOf(day), today)
        assertEquals(700L, compare(prior))
        assertNull(compare(prior.copy(networks = 2)))
        assertNull(compare(prior.copy(networkThrough = null)))
        val noon = prior.date.start(zone) + 12 * 60 * MINUTE
        assertNull(compare(prior.copy(networkHistory = listOf(NetworkSample(noon, date.start(zone), null, null)))))
        assertNull(range.networkComparison(listOf(now), listOf(prior), date))
    }
}
