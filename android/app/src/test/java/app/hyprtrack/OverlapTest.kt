package app.hyprtrack

import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDate
import java.time.ZoneId

class OverlapTest {
    @Test fun twoDevicesCountConcurrentMinutesOnce() {
        val result = overlapOf(198, 522, listOf(Span(450,648)), listOf(Span(0,522)))
        assertEquals(Overlap(198,522,72,648), result)
    }

    @Test fun repeatedWindowsAndBoundaries() {
        assertEquals(110L, unionDuration(listOf(Span(30,100),Span(1,40),Span(1,50),Span(100,111))))
        assertEquals(0L, overlapOf(2,1,listOf(Span(4,6)),listOf(Span(3,4))).simultaneous)
        assertNull(overlapOf(2,1,listOf(Span(4,6)),null).combined)
        assertNull(overlapOf(3,1,listOf(Span(4,6)),listOf(Span(3,4))).combined)
    }

    @Test fun differenceAcrossDstAndMidnight() {
        val zone = ZoneId.of("America/New_York")
        val date = LocalDate.of(2026,3,8)
        val a = date.start(zone)
        val b = date.plusDays(1).start(zone)
        val c = date.plusDays(2).start(zone)
        assertEquals(47 * 60 * MINUTE, unionDuration(listOf(Span(b-60000,c),Span(a,b))))
        assertEquals(MINUTE, overlapOf(b-a, c-b+MINUTE, listOf(Span(a,b)), listOf(Span(b-MINUTE,c))).simultaneous)
    }
}
