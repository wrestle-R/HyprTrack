package app.hyprtrack

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class YearStoryTest {
    private val jan = LocalDate.of(2026, 1, 1)
    private fun story(vararg days: Day) = YearStory(Report(days.toList()), 2026, mapOf("notes" to "Notes"))

    @Test fun emptyAndFocusOnlyHistoryNeverInventScreenTime() {
        assertEquals(listOf(Chapter.COVER), story().chapters)
        val focus = story(Day(jan, focusMs = MINUTE))
        assertEquals(listOf(Chapter.COVER, Chapter.FOCUS, Chapter.TICKET, Chapter.POSTER), focus.chapters)
        assertEquals("1 Jan", focus.span)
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
