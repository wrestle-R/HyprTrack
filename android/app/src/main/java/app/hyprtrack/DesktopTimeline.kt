package app.hyprtrack

import androidx.compose.runtime.*
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*
import org.json.JSONObject

// Only exists inside an active remote report. Never use a saved state handle,
// Room, shared preferences or a widget to retain any of these values.
internal data class DesktopSource(
    val peer: String, val days: List<Day>, val phone: List<Day>?, val manualRefresh: Int,
    val name: String = ""
)
internal val LocalDesktopSource = compositionLocalOf<DesktopSource?> { null }

internal data class TimelineDetail(
    val day: Day? = null,
    val labels: Map<String, String> = emptyMap(),
    val note: String? = null,
    val loading: Boolean = false,
    val desktop: Day? = null,
    val chartDay: Day? = day
)

// App rows keep both sessions. The chart measures elapsed time, so its
// hourly buckets must agree with the verified overlap for this date.
internal fun TimelineDetail.withPhone(phone: Day?, expected: Overlap?): TimelineDetail {
    val remote = checkNotNull(day)
    val merged = mergeDesktopDay(remote, phone, includeSessions = true)
    fun display(chart: Day?, message: String?) =
        copy(day = merged, desktop = remote, chartDay = chart, note = message)
    val localRows = phone?.sessions
    val remoteRows = remote.sessions
    if (phone == null || localRows == null) {
        return display(remote, note ?: if (remoteRows != null) "Only desktop sessions are available." else null)
    }
    if (remoteRows == null) return display(phone, "Only phone sessions are available.")
    val bins = if (expected?.simultaneous == null) null else combinedSeries(
        listOf(phone), listOf(remote), localRows.map { Span(it.start, it.end) },
        remoteRows.map { Span(it.start, it.end) }, ZoneId.of(remote.zoneId), remote.date, remote.date
    )
    if (bins == null || expected?.verifiedSplit(1, bins) == null) {
        return display(null, "Showing individual sessions. Shared time couldn’t be verified for this day.")
    }
    val combined = merged.copy(hours = bins.map { requireNotNull(it.combined) })
    return display(combined, "The chart counts shared time once. Sessions are listed by device.")
}

// App percentages, session counts and averages use just the app's device.
// An inspected timeline can contain an app below the summary's top 12.
internal fun DesktopSource.appDays(id: String, range: ReportRange, timeline: TimelineDetail?): List<Day> {
    val remote = id.startsWith("desktop:")
    val source = if (remote) days else phone.orEmpty()
    val detail = timeline?.desktop.takeIf { remote && id != "desktop:#other" }
    return source.filter { it.date in range.from..range.through }.map {
        if (detail != null && detail.date == it.date) detail else it
    }
}

internal fun desktopId(raw: String): String {
    require(raw.length in 1..512 && raw.isNotBlank())
    return "desktop:$raw"
}

internal fun desktopLabel(raw: String, labels: JSONObject?): String {
    if (raw == "#other") return "Other desktop apps"
    return (labels?.optString(raw, raw) ?: raw).filterNot { it.isISOControl() }.trim().take(96)
        .ifBlank { "Desktop app" }
}

// A day can contain activity from both devices at once. Keep the two app
// histories distinct. Only overlapOf may deduplicate screen time.
internal fun mergeDesktopDay(desktop: Day, phone: Day?, includeSessions: Boolean): Day {
    if (phone == null) return desktop
    val sessions = if (!includeSessions || phone.sessions == null && desktop.sessions == null) null
        else (phone.sessions.orEmpty() + desktop.sessions.orEmpty()).sortedBy { it.start }
    return phone.copy(
        apps = phone.apps + desktop.apps,
        traffic = phone.traffic + desktop.traffic,
        networks = phone.networks or desktop.networks,
        hours = List(24) { phone.hours[it] + desktop.hours[it] },
        longest = maxOf(phone.longest, desktop.longest),
        switches = phone.switches + desktop.switches,
        sessionCounts = phone.sessionCounts + desktop.sessionCounts,
        appHours = phone.appHours + desktop.appHours,
        detailed = false, sessions = sessions, networkHistory = null
    )
}

private const val MAX_PAGES = 32
private const val PAGE_SIZE = 1024

// Fetch just the chosen day. Reject gaps in pagination, overlapping rows,
// implausible identifiers and off-day intervals before displaying any result.
internal suspend fun readTimeline(
    summary: Day,
    fetch: suspend (JSONObject) -> JSONObject
): TimelineDetail {
    if (!summary.detailed) return TimelineDetail(summary)
    val date = summary.date
    val zone = ZoneId.of(summary.zoneId)
    val end = date.plusDays(1).start(zone)
    var last = date.start(zone)
    val labels = mutableMapOf<String, String>()
    val sessions = mutableListOf<AppSession>()
    repeat(MAX_PAGES) {
        currentCoroutineContext().ensureActive()
        val query = JSONObject().put("v", 1).put("kind", "timeline").put("zone", zone.id)
            .put("from", date.toString()).put("through", date.toString()).put("cursor", sessions.size)
        val page = fetch(query)
        if (!page.getBoolean("detail")) return TimelineDetail(summary)
        val part = page.getJSONArray("intervals")
        val names = page.optJSONObject("labels")
        require(part.length() <= PAGE_SIZE)
        for (index in 0 until part.length()) {
            val row = part.getJSONArray(index)
            require(row.length() == 3)
            val start = row.getLong(0)
            val stop = row.getLong(1)
            require(start >= last && stop > start && stop <= end)
            val raw = row.get(2) as String
            val id = desktopId(raw)
            labels.getOrPut(id) { desktopLabel(raw, names) }
            sessions += AppSession(id, start, stop)
            last = stop
        }
        require(page.getInt("next") == sessions.size)
        if (!page.getBoolean("more")) {
            // The live desktop can advance while the user opens a timeline.
            // Use a single internally consistent set of intervals for this view.
            val detailed = summary.withSessions(sessions)
            return TimelineDetail(detailed, labels)
        }
        require(part.length() > 0)
    }
    return TimelineDetail(summary, note = "Too many sessions to display this day. Showing totals only.")
}

@Composable internal fun selectedTimeline(date: LocalDate): TimelineDetail? {
    val source = LocalDesktopSource.current ?: return null
    val desktop = source.days.firstOrNull { it.date == date } ?: return null
    // A stored travel day may have a different midnight. Never place its
    // sessions on the current desktop clock without reliable day boundaries.
    val local = source.phone?.firstOrNull { it.date == date }
        ?.takeIf { ZoneId.of(it.zoneId).rules == ZoneId.of(desktop.zoneId).rules }
    val series = LocalCombinedSeries.current
    val expected = if (source.days.size == 1) LocalOverlap.current
        else series?.getOrNull(source.days.indexOfFirst { it.date == date })
    return key(source.peer, date, source.phone != null) {
        var detail by remember(expected, desktop, local) { mutableStateOf(TimelineDetail(loading = true)) }
        LaunchedEffect(desktop, local, expected, source.manualRefresh) {
            detail = try {
                withContext(Dispatchers.Default) {
                    val result = readTimeline(desktop) { request -> Connect.query(source.peer, request) }
                    if (source.phone == null) result.copy(desktop = result.day)
                    else result.withPhone(local, expected)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TimelineDetail(note = "Couldn't read desktop sessions. Refresh the report to try again.")
            }
        }
        detail
    }
}
