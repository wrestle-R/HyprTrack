package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class CombinedStoryTest {
    private val jan = LocalDate.of(2026, 1, 1)
    private val zero = Overlap(0, 0, 0, 0)
    private val days = List(32) { i ->
        val apps = when (i) {
            29 -> mapOf("notes" to 5*MINUTE, "desktop:#other" to 5*MINUTE)
            30 -> mapOf("notes" to 40*MINUTE, "desktop:#other" to 40*MINUTE)
            31 -> mapOf("desktop:mail" to 12*MINUTE, "desktop:#other" to 43*MINUTE)
            else -> emptyMap()
        }
        Day(jan.plusDays(i.toLong()), apps, hours = List(24) { if (it == 9) apps.values.sum() else 0L })
    }
    private val series = List(29) { zero } + listOf(
        Overlap(5*MINUTE, 5*MINUTE, 5*MINUTE, 5*MINUTE),
        Overlap(40*MINUTE, 40*MINUTE, 40*MINUTE, 40*MINUTE),
        Overlap(0, 55*MINUTE, 0, 55*MINUTE)
    )
    private val total = Overlap(45*MINUTE, 100*MINUTE, 45*MINUTE, 100*MINUTE)
    private fun story(
        bins: List<Overlap>? = series, rows: List<Day> = days, overlap: Overlap? = total,
        through: LocalDate = jan.plusMonths(1)
    ) = YearStory(Report(rows), 2026, mapOf("notes" to "Notes", "desktop:mail" to "Mail"),
        classes = mapOf("notes" to "Productive"), overlap = overlap, remote = true,
        series = bins, through = through)

    @Test fun simultaneousMinutesCountOnceInCalendarFactsAndPosterButEachAppKeepsItsTime() {
        val year = story(rows = days.reversed())
        assertEquals(100*MINUTE, year.total)
        assertEquals("1 Feb", year.peakDay)
        assertEquals(40*MINUTE, year.typical)
        assertEquals(listOf(45*MINUTE, 55*MINUTE), year.months.take(2))
        assertEquals("February", monthName(year.peakMonth))
        assertEquals(listOf(5*MINUTE, 40*MINUTE, 55*MINUTE), year.records.map { it.total })
        assertEquals(year.records, year.streak)
        assertEquals("combined time", year.chartLabel)
        assertTrue(year.describe(Chapter.COVER).contains("55m of combined time"))
        assertTrue(year.describe(Chapter.MONTHS, 0).contains("45m"))
        assertTrue(year.describe(Chapter.TICKET).contains("Median day, 40m"))
        assertEquals("1 Feb", year.spotlight(hideApps = true).value)
        val hidden = year.describe(Chapter.POSTER, hideApps = true)
        assertEquals("Overlap counted once", year.chartNote)
        assertTrue(hidden.contains("The chart shows combined time"))
        assertFalse(hidden.contains("Notes"))
        assertEquals(listOf("Notes" to 45*MINUTE, "Mail" to 12*MINUTE), year.apps)
        assertEquals(31, year.share) // 45 of 145 device minutes, including unnamed desktop apps.
        assertEquals(45*MINUTE, year.productive)
        assertTrue(year.describe(Chapter.AWARD).contains("31% of device time"))
        assertTrue(year.describe(Chapter.DEVICES).contains("Phone 45m, desktop 1h 40m"))
        assertTrue(year.describe(Chapter.CLOCK).contains("summed device time"))
        assertTrue(year.metrics.any { it.detail == "2h 25m of summed device time" })
    }

    @Test fun missingOrMismatchedBinsNeverPartiallyDeduplicateTheCharts() {
        val invalid = listOf(
            story(null), story(series.dropLast(1)), story(series.reversed()),
            story(series.dropLast(1) + series.last().copy(simultaneous = null)),
            story(series.dropLast(1) + series.last().copy(combined = null)),
            story(series.dropLast(1) + Overlap(0, 55*MINUTE, MINUTE, 54*MINUTE)),
            story(series.dropLast(1) + Overlap(0, 55*MINUTE, 0, 54*MINUTE)),
            story(series.take(29) + Overlap(5*MINUTE, 5*MINUTE, 0, 10*MINUTE) + series.takeLast(2)),
            story(rows = listOf(days[1]) + days.drop(1)),
            story(through = jan.plusMonths(1).plusDays(1)),
            story(through = jan.plusMonths(1).plusYears(1))
        )
        for (year in invalid) {
            assertEquals(100*MINUTE, year.total) // The independently known annual union still stands.
            assertEquals(listOf(10*MINUTE, 80*MINUTE, 55*MINUTE), year.records.map { it.total })
            assertEquals("31 Jan", year.peakDay)
            assertEquals(55*MINUTE, year.typical)
            assertEquals(90*MINUTE, year.months[0])
            assertEquals("summed device time", year.chartLabel)
            assertTrue(year.describe(Chapter.MONTHS).contains("summed device time"))
            assertEquals("Each device counted separately", year.chartNote)
            assertTrue(year.describe(Chapter.POSTER).contains("The chart shows summed device time"))
        }
        val unknown = story(overlap = total.copy(simultaneous = null, combined = null))
        assertEquals(145*MINUTE, unknown.total)
        assertTrue(unknown.describe(Chapter.TIME).contains("Both totals added"))
        assertEquals("summed device time", unknown.chartLabel)
        assertEquals("screen time", story(overlap = null).chartLabel)
    }

    @Test fun twentyFourDatesAreDaysAndRhythmAveragesOnlyActiveDates() {
        val rows = List(24) { i ->
            val date = jan.plusDays(i.toLong())
            val minutes = when {
                i >= 10 -> 0L
                date.dayOfWeek.value <= 5 -> 10L
                else -> 20L
            }
            Day(date, mapOf("notes" to minutes*MINUTE, "desktop:mail" to minutes*MINUTE))
        }
        val bins = rows.map { day ->
            val ms = day.apps.getValue("notes")
            if (ms == 0L) zero else Overlap(ms, ms, 10*MINUTE, 2*ms - 10*MINUTE)
        }
        val totals = Overlap(130*MINUTE, 130*MINUTE, 100*MINUTE, 160*MINUTE)
        val year = story(bins, rows, totals, rows.last().date)
        assertEquals(10, year.active.size)
        assertEquals(10*MINUTE, year.rhythm?.weekday)
        assertEquals(30*MINUTE, year.rhythm?.weekend)
        assertEquals(30*MINUTE, year.rhythm?.byDay?.get(5))
        assertTrue(year.describe(Chapter.RHYTHM).contains("combined time"))
        assertFalse(Chapter.CLOCK in year.chapters)

        // The sums and the combined time on every date still agree, but the
        // device split on both weekend dates belongs to a different report.
        val stale = bins.toMutableList().apply {
            this[2] = Overlap(15*MINUTE, 25*MINUTE, 10*MINUTE, 30*MINUTE)
            this[3] = Overlap(25*MINUTE, 15*MINUTE, 10*MINUTE, 30*MINUTE)
        }
        val fallback = story(stale, rows, totals, rows.last().date)
        assertEquals(40*MINUTE, fallback.rhythm?.weekend)
        assertTrue(fallback.describe(Chapter.RHYTHM).contains("summed device time"))
    }

    @Test fun januaryFirstUsesVerifiedHourlyIntervalsForThePeakAndOneDailyTotal() {
        val zone = ZoneId.of("Asia/Kolkata")
        val nine = jan.start(zone) + 9*60*MINUTE
        val ten = nine + 60*MINUTE
        val phone = Day(jan, zoneId = zone.id).withSessions(listOf(AppSession("notes", nine, nine + 30*MINUTE)))
        val desktop = Day(jan, zoneId = zone.id).withSessions(listOf(
            AppSession("desktop:mail", nine, nine + 30*MINUTE),
            AppSession("desktop:mail", ten, ten + 45*MINUTE)
        ))
        fun spans(day: Day) = day.sessions.orEmpty().map { Span(it.start, it.end) }
        val bins = requireNotNull(combinedSeries(listOf(phone), listOf(desktop), spans(phone), spans(desktop), zone, jan, jan))
        val rows = listOf(mergeDesktopDay(desktop, phone, includeSessions = false))
        fun january(series: List<Overlap>) = story(series, rows, Overlap(30*MINUTE, 75*MINUTE, 30*MINUTE, 75*MINUTE), jan)
        val year = january(bins)
        assertEquals(75*MINUTE, year.records.single().total)
        assertEquals(75*MINUTE, year.months[0])
        assertEquals(75*MINUTE, year.typical)
        assertEquals(10, year.peakHour)
        assertEquals(30*MINUTE, year.hours[9])
        assertTrue(year.describe(Chapter.CLOCK).contains("10 AM to 11 AM"))
        assertTrue(year.describe(Chapter.CLOCK, 9).contains("combined time"))
        assertTrue(year.metrics.any { it.value == "10 AM" && it.detail == "45m of combined time" })
        for (bad in listOf(bins.take(23), bins.reversed(), listOf(requireNotNull(year.overlap)))) {
            val fallback = january(bad)
            assertEquals(105*MINUTE, fallback.records.single().total)
            assertEquals(9, fallback.peakHour)
            assertTrue(fallback.describe(Chapter.CLOCK).contains("summed device time"))
        }
    }
}
