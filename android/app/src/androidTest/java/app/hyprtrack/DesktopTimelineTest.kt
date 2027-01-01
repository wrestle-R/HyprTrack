package app.hyprtrack

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DesktopTimelineTest {
    private val zone = ZoneId.of("America/New_York")
    private val day = Day(LocalDate.of(2026, 11, 1), zoneId = zone.id)
    private val start = day.date.start(zone)
    private fun page(a: Long, b: Long, next: Int, more: Boolean = false) =
        JSONObject().put("detail", true).put("more", more).put("next", next)
            .put("intervals", JSONArray().put(JSONArray().put(a).put(b).put("editor")))

    @Test fun repeatedHourAndOverlappingDevices() = runBlocking {
        val detail = readTimeline(day) { q ->
            assertEquals(day.date.toString(), q.getString("from"))
            assertEquals(day.date.toString(), q.getString("through"))
            assertEquals(zone.id, q.getString("zone"))
            when (q.getInt("cursor")) {
                0 -> page(start + 60 * MINUTE, start + 90 * MINUTE, 1, true)
                1 -> page(start + 120 * MINUTE, start + 135 * MINUTE, 2)
                else -> error("unexpected page")
            }
        }
        val desktop = requireNotNull(detail.day)
        assertEquals(45 * MINUTE, desktop.hours[1])
        assertEquals(2, desktop.sessionCounts["desktop:editor"])
        val local = day.withSessions(listOf(AppSession("editor", start + 80 * MINUTE, start + 92 * MINUTE)))
        val mix = mergeDesktopDay(desktop, local, true)
        assertEquals(listOf("desktop:editor","editor","desktop:editor"), mix.sessions!!.map { it.id })
        assertEquals(2, mix.apps.size)
        assertNull(mergeDesktopDay(desktop, local, false).sessions)
        val chart = detail.withPhone(local, Overlap(12 * MINUTE, 45 * MINUTE, 10 * MINUTE, 47 * MINUTE))
        assertEquals(47 * MINUTE, requireNotNull(chart.chartDay).hours[1])
        assertEquals(3, chart.day!!.sessions!!.size)
    }

    @Test fun sameAppNameAndIdOnTwoDevicesKeepTheirOwnUsageAndTransfers() {
        val remoteId = desktopId("editor")
        val phone = day.copy(networks = 1, traffic = mapOf("editor" to Transfer(24, 5)))
            .withSessions(listOf(AppSession("editor", start, start + 18 * MINUTE)))
        val desktop = day.copy(networks = 4, apps = mapOf(remoteId to 7 * MINUTE),
            traffic = mapOf(remoteId to Transfer(61, 12)))
        val source = DesktopSource("studio", listOf(desktop), listOf(phone), 0, "Studio laptop")
        val detail = desktop.withSessions(listOf(AppSession(remoteId, start, start + 9 * MINUTE)))
        val labels = mapOf("editor" to "Editor", remoteId to "Editor")
        val timeline = TimelineDetail(day = mergeDesktopDay(detail, phone, true), labels = labels, desktop = detail)
        val range = ReportRange(day.date, day.date)
        val localReport = Report(source.appDays("editor", range, timeline))
        val peerReport = Report(source.appDays(remoteId, range, timeline))
        assertEquals(listOf("editor" to 18 * MINUTE), localReport.apps)
        assertEquals(Transfer(24, 5), localReport.bytes)
        assertEquals(listOf(remoteId to 9 * MINUTE), peerReport.apps)
        assertEquals(Transfer(61, 12), peerReport.bytes)
        assertEquals(7 * MINUTE, Report(source.appDays(remoteId, range, null)).total)
    }

    @Test fun summariesAndIncompletePagesNeverInventSessions() = runBlocking {
        val archived = day.copy(detailed = false)
        assertNull(readTimeline(archived) { error("summary should not fetch") }.day?.sessions)
        val partial = readTimeline(day) { q ->
            if (q.getInt("cursor") == 0) page(start, start + MINUTE, 1, true)
            else JSONObject().put("detail", false)
        }
        assertNull(partial.day?.sessions)
        assertTrue(partial.labels.isEmpty())
    }

    @Test fun rejectsOverlapOutOfRangeAndStuckCursor() = runBlocking {
        for (bad in listOf(page(start-1, start, 1), page(start, start, 1),
            page(start, day.date.plusDays(1).start(zone) + 1, 1), page(start, start+1, 0, true))) {
            assertTrue(runCatching { readTimeline(day) { bad } }.exceptionOrNull() is IllegalArgumentException)
        }
        val overlap = runCatching { readTimeline(day) { q ->
            if (q.getInt("cursor") == 0) page(start, start + MINUTE, 1, true)
            else page(start + MINUTE - 1, start + 2 * MINUTE, 2)
        } }
        assertTrue(overlap.exceptionOrNull() is IllegalArgumentException)
    }
}
