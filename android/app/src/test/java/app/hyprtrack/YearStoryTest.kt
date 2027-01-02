package app.hyprtrack

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class YearStoryTest {
    private val jan = LocalDate.of(2026, 1, 1)
    private fun story(vararg days: Day) = YearStory(Report(days.toList()), 2026, mapOf("notes" to "Notes"))

    @Test fun posterCountsCompletedMinutesAcrossTheWholeReport() {
        for (seconds in listOf(30L, 59L, 60L)) {
            val ms = 1245 * MINUTE + seconds * 1000L
            val year = story(Day(jan, mapOf("notes" to ms)))
            assertEquals(ms, year.total)
            assertEquals(ms / MINUTE, year.amount)
            assertEquals(if (seconds == 60L) "20h 46m" else "20h 45m", duration(ms))
        }
        assertEquals(3L, story(Day(jan, mapOf("notes" to 100_000L)),
            Day(jan.plusDays(1), mapOf("notes" to 100_000L))).amount)
    }

    @Test fun emptyAndFocusOnlyHistoryNeverInventScreenTime() {
        assertEquals(listOf(Chapter.COVER), story().chapters)
        val day = Day(jan, focusMs = MINUTE)
        assertEquals(listOf(Chapter.COVER), story(day).chapters)
        val focus = YearStory(Report(listOf(day)), 2026, emptyMap(), focusEnabled = true)
        assertEquals(listOf(Chapter.COVER, Chapter.FOCUS, Chapter.TICKET, Chapter.POSTER), focus.chapters)
        assertEquals("1 Jan", focus.span)
        assertFalse(focus.describe(Chapter.POSTER).contains("on screen"))
    }

    @Test fun previewBypassesOnlyTheDecemberWindow() {
        for (today in listOf(jan, jan.plusDays(152), jan.withMonth(11).withDayOfMonth(30),
            jan.withMonth(12).withDayOfMonth(29), jan.plusYears(1))) {
            assertFalse(wrappedAvailable(State(today=today), preview=false))
            assertTrue(wrappedAvailable(State(today=today), preview=true))
        }
        for (day in 30..31) assertTrue(wrappedAvailable(State(today=LocalDate.of(2026,12,day)), false))
    }

    @Test fun focusOffRemovesHistoricalSessionsFromEverySceneAndPoster() {
        val year = story(Day(jan, mapOf("notes" to MINUTE), focusMs = 123 * MINUTE))
        assertFalse(Chapter.FOCUS in year.chapters)
        assertFalse(year.chapters.any { year.describe(it).contains("focus",ignoreCase=true) })
        assertFalse(year.metrics.any { it.name.contains("focus",ignoreCase=true) })
        assertFalse(Chapter.CLOCK in year.chapters)
        assertFalse(Chapter.PICKUPS in year.chapters)
        assertFalse(Chapter.MIX in year.chapters)
    }

    @Test fun hidingAppsReplacesTheHeadlineAndItsAccessibleDescription() {
        val year = story(Day(jan, mapOf("notes" to MINUTE)))
        assertEquals("Notes", year.spotlight(false).value)
        assertTrue(year.describe(Chapter.POSTER).contains("Notes"))
        assertEquals("1 Jan", year.spotlight(true).value)
        assertFalse(year.describe(Chapter.POSTER, hideApps = true).contains("notes",ignoreCase=true))
    }

    @Test fun monthTotalsCountEveryDayAndDoNotFillMissingPickupsOrClassifications() {
        val report = Report(listOf(
            Day(jan, mapOf("notes" to 5*MINUTE), pickups=2),
            Day(jan.plusDays(1), mapOf("video" to 4*MINUTE), pickups=0),
            Day(jan.plusMonths(1), mapOf("video" to 8*MINUTE)),
            Day(jan.plusMonths(2), mapOf("other" to 2*MINUTE), pickups=9)
        ))
        val year = YearStory(report,2026,emptyMap(),classes=mapOf("notes" to "Productive","video" to "Entertainment"))
        assertEquals("1 Feb",year.peakDay)
        assertEquals("January",monthName(year.peakMonth))
        assertTrue(year.describe(Chapter.MONTHS,1).contains("8m"))
        assertEquals(11,year.pickups)
        assertEquals(3,year.pickupDays.size)
        assertEquals(5*MINUTE,year.productive)
        assertEquals(17*MINUTE,year.classified)
        assertEquals(19*MINUTE,year.total)
        assertTrue(year.chapters.containsAll(listOf(Chapter.MIX,Chapter.MONTHS,Chapter.PICKUPS)))
    }

    @Test fun deviceTotalsDoNotMasqueradeAsCombinedTime() {
        val report=Report(listOf(Day(jan,mapOf("notes" to 50*MINUTE,"desktop:mail" to 70*MINUTE))))
        val labels=mapOf("desktop:mail" to "Mail")
        val known=YearStory(report,2026,labels,overlap=Overlap(50*MINUTE,70*MINUTE,20*MINUTE,100*MINUTE),remote=true)
        assertEquals(100L,known.amount)
        assertEquals("Mail",known.top)
        assertEquals(58,known.share)
        assertEquals("device time",known.usage)
        assertTrue(Chapter.DEVICES in known.chapters)
        assertTrue(known.describe(Chapter.DEVICES).contains("20m"))
        assertTrue(known.describe(Chapter.DEVICES).contains("40%"))
        assertTrue(known.describe(Chapter.POSTER).contains("100 minutes on either screen"))
        val partial=YearStory(report,2026,labels,overlap=Overlap(50*MINUTE,70*MINUTE,null,null),remote=true)
        assertTrue(partial.describe(Chapter.POSTER).contains("120 minutes of device time"))
        assertTrue(partial.describe(Chapter.DEVICES).contains("unavailable"))
        assertFalse(Chapter.DEVICES in YearStory(report,2026,labels,remote=true).chapters)
    }

    @Test fun weeklyRhythmRequiresBothGroupsAndUsesOnlyRecordedActiveDays() {
        val first = LocalDate.of(2026,1,5) // Monday
        val days = (0L..13L).filterNot { it % 7 == 4L }.map { i ->
            Day(first.plusDays(i), mapOf("notes" to (i%7+1)*MINUTE))
        }
        assertFalse(Chapter.RHYTHM in story(*days.take(6).toTypedArray()).chapters)
        val year = story(*days.toTypedArray())
        assertTrue(Chapter.RHYTHM in year.chapters)
        assertEquals(150_000L,year.rhythm?.weekday)
        assertEquals(390_000L,year.rhythm?.weekend)
        assertNull(year.rhythm?.byDay?.get(4))
        assertEquals(7*MINUTE,year.rhythm?.byDay?.get(6))
    }

    @Test fun chartsAreSelectableInBothOrientations() {
        for (stage in listOf(StoryStage(360f,480f),StoryStage(720f,270f))) {
            assertEquals(0,stage.barAt(Chapter.MONTHS,25f,132f))
            assertEquals(11,stage.barAt(Chapter.MONTHS,327f,132f))
            assertEquals(23,stage.barAt(Chapter.CLOCK,330f,132f))
            assertNull(stage.barAt(Chapter.CLOCK,200f,260f))
            assertNull(stage.barAt(Chapter.COVER,150f,132f))
        }
        val year = story(Day(jan, mapOf("notes" to MINUTE),hours=List(24) { if (it==23) MINUTE else 0L }))
        assertTrue(year.describe(Chapter.CLOCK).contains("11 PM to 12 AM"))
        assertTrue(year.describe(Chapter.CLOCK,0).contains("12 AM to 1 AM"))
    }

    @Test fun trafficOnlyCanBeSharedWithoutInventingAppsOrActivity() {
        val year=story(Day(jan,traffic=mapOf("#shared" to Transfer(20,10))))
        assertEquals(listOf(Chapter.COVER,Chapter.TRAFFIC,Chapter.TICKET,Chapter.POSTER),year.chapters)
        assertEquals("30 B",year.headline.first)
        assertEquals("1 Jan",year.span)
        assertFalse(year.describe(Chapter.POSTER).contains("focus",ignoreCase=true))
    }

    @Test fun aMissingDayBreaksAStreakButNotTheYear() {
        fun day(n:Long) = Day(jan.plusDays(n), mapOf("notes" to (n+1)*MINUTE))
        val year=story(day(8),day(0),day(7),day(6))
        assertEquals("7 Jan – 9 Jan", year.streakSpan)
        assertEquals(3,year.streak.size)
        assertEquals("1 Jan – 9 Jan",year.span)
        assertEquals("9 Jan",year.peakDay)
        assertEquals(450000L,year.typical)
        assertEquals("Notes",year.top)
        assertEquals(100,year.share)
        assertFalse(Chapter.APPS in year.chapters)
        assertFalse(Chapter.TRAFFIC in year.chapters)
    }

    @Test fun subMinuteTotalsAndSharedTrafficGetTheirOwnUnits() {
        val year=story(Day(jan, mapOf("notes" to 30000L,"mail" to 15000L),
            traffic=mapOf("#shared" to Transfer(3,5)),networks=1))
        assertEquals("seconds",year.unit)
        assertEquals(45L,year.amount)
        assertEquals(67,year.share)
        assertTrue(Chapter.TRAFFIC in year.chapters)
        assertTrue(Chapter.APPS in year.chapters)
    }
}
