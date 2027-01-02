package app.hyprtrack

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import mobile.Host
import mobile.Mobile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LiveReportTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.tracker

    private val january = LocalDate.of(2026, 1, 1)
    private val utc = ZoneId.of("UTC")

    private fun yearPage(q: JSONObject, offerAt: Int? = 0): JSONObject {
        val cursor = q.getInt("cursor")
        val count = LocalDate.parse(q.getString("through")).dayOfYear
        val next = minOf(cursor + 16, count)
        val compact = q.getString("kind") == "wrapped"
        val days = JSONArray()
        for (i in cursor until next) {
            val rx = when (i) { 0 -> 30L; 16 -> 5_000_000_000L; else -> 0L }
            val tx = if (i == 32) 20L else 0L
            val traffic = JSONObject()
            if (!compact && rx + tx > 0) traffic.put("writer", JSONArray().put(rx).put(tx))
            days.put(JSONObject().put("date", january.plusDays(i.toLong()).toString())
                .put("ms", MINUTE).put("hours", JSONArray(List(24) { if (it == 0) MINUTE else 0L }))
                .put("apps", JSONObject().put("writer", MINUTE)).put("longest", MINUTE)
                .put("available", true).put("detail", true).put("switches", 0)
                .put("traffic", traffic).put("rx", rx).put("tx", tx).put("network", rx + tx > 0 || i == 17))
        }
        val page = JSONObject().put("v", 1).put("now", System.currentTimeMillis()).put("zone", utc.id)
            .put("days", days).put("more", next < count).put("next", next)
            .put("labels", JSONObject().put("writer", if (compact) "writer" else "Writing desk"))
        if (compact || cursor == offerAt && next < count) page.put("wrappedTotals", true)
        return page
    }

    @Test fun onlyWrappedUsesAdvertisedYearTotalsAndKeepsCombinedDays() = runBlocking {
        val phone = List(34) { i ->
            val date = january.plusDays(i.toLong())
            val start = date.start(utc)
            val traffic = if (i == 16 || i == 18) mapOf("notes" to Transfer(7, 3)) else emptyMap()
            Day(date, traffic = traffic, networks = if (traffic.isEmpty()) 0 else 1, zoneId = utc.id)
                .withSessions(listOf(AppSession("notes", start, start + MINUTE)))
        }
        val calls = mutableListOf<Pair<String, Int>>()
        val pages = mutableMapOf<String, JSONObject>()
        suspend fun read(wrapped: Boolean, count: Int = 34, offerAt: Int? = 0, cached: Boolean = false): LiveReport {
            calls.clear()
            if (!cached) pages.clear()
            val through = phone[count - 1].date
            return loadPeer(january, through, phone.takeIf { count == 34 }, pages, utc, wrapped) { q ->
                val kind = q.getString("kind")
                val cursor = q.getInt("cursor")
                assertEquals(1, q.getInt("v"))
                assertEquals(utc.id, q.getString("zone"))
                if (kind == "intervals") {
                    val first = LocalDate.parse(q.getString("from"))
                    assertEquals(0, cursor)
                    assertEquals(first.plusDays(16).toString(), q.getString("through"))
                    val spans = JSONArray()
                    repeat(17) {
                        val start = first.plusDays(it.toLong()).start(utc)
                        spans.put(JSONArray().put(start).put(start + MINUTE))
                    }
                    return@loadPeer JSONObject().put("v", 1).put("now", System.currentTimeMillis()).put("detail", true)
                        .put("intervals", spans).put("more", false).put("next", 17)
                }
                calls += kind to cursor
                assertEquals(january.toString(), q.getString("from"))
                assertEquals(through.toString(), q.getString("through"))
                val tag = "$kind-$cursor"
                assertEquals(if (cached) tag else "", q.getString("tag"))
                if (cached) JSONObject().put("v", 1).put("now", System.currentTimeMillis()).put("unchanged", true)
                else yearPage(q, offerAt).put("tag", tag)
            }
        }
        read(wrapped = true, count = 1)
        assertEquals(listOf("day" to 0), calls)
        read(wrapped = true, count = 31)
        assertEquals(listOf("summary" to 0, "summary" to 16), calls)
        val full = read(wrapped = false)
        val year = listOf("year" to 0, "year" to 16, "year" to 32)
        assertEquals(year, calls)
        assertEquals(Transfer(5_000_000_000L, 0), full.desktop[16].traffic["desktop:writer"])
        assertEquals(full, read(wrapped = true, offerAt = null))
        assertEquals(year, calls)
        assertEquals(full, read(wrapped = true, offerAt = 16))
        assertEquals(year, calls)
        val compact = read(wrapped = true)
        assertEquals(listOf("year" to 0, "wrapped" to 16, "wrapped" to 32), calls)
        assertEquals(compact, read(wrapped = true, cached = true))
        assertEquals(full.labels, compact.labels)
        assertEquals("Writing desk", compact.labels["desktop:writer"])
        assertEquals(full.desktop.first(), compact.desktop.first())
        assertEquals(4, compact.desktop[17].networks)
        assertEquals(0, compact.desktop[18].networks)
        assertTrue(compact.desktop.slice(17..18).all { it.traffic.isEmpty() })
        assertEquals(Transfer(5_000_000_030L, 20), Report(compact.desktop).bytes)
        assertEquals(Overlap(34 * MINUTE, 34 * MINUTE, 34 * MINUTE, 34 * MINUTE), compact.overlap)
        assertEquals(full.series, compact.series)
        val story = YearStory(Report(compact.days), 2026, compact.labels, overlap = compact.overlap, series = compact.series)
        assertEquals(Transfer(5_000_000_044L, 26), story.report.bytes)
        assertEquals(4, story.networkDays)
        assertEquals(Report(full.days).apps, story.report.apps)
        fun transfers(report: LiveReport) = report.days.map { it.traffic.values.fold(Transfer(), Transfer::plus) }
        assertEquals(transfers(full), transfers(compact))
    }

    @Test fun malformedWrappedPagesFailWithoutRetryingYear() = runBlocking {
        suspend fun reject(change: (JSONObject, JSONObject) -> Unit) {
            val calls = mutableListOf<Pair<String, Int>>()
            val failure = runCatching {
                loadPeer(january, january.plusDays(33), null, mutableMapOf(), utc, wrapped = true) { q ->
                    calls += q.getString("kind") to q.getInt("cursor")
                    val page = yearPage(q)
                    if (q.getInt("cursor") == 16) change(page, page.getJSONArray("days").getJSONObject(0))
                    page
                }
            }.exceptionOrNull()
            assertEquals(listOf("year" to 0, "wrapped" to 16), calls)
            assertTrue(failure is IllegalArgumentException || failure is org.json.JSONException)
        }
        reject { page, _ -> page.remove("wrappedTotals") }
        reject { page, _ -> page.put("wrappedTotals", false) }
        reject { page, _ -> page.put("wrappedTotals", "true") }
        reject { page, _ -> page.put("v", 2) }
        reject { page, _ -> page.put("zone", "Asia/Kolkata") }
        reject { page, _ -> page.put("next", 31) }
        reject { _, day -> day.put("network", false) }
        reject { _, day -> day.remove("available") }
        reject { _, day -> day.remove("hours") }
        reject { _, day -> day.remove("tx") }
        reject { _, day -> day.put("rx", -1) }
        reject { _, day -> day.put("tx", (1L shl 49) + 1) }
        reject { _, day -> day.put("rx", 0.5) }
        reject { _, day -> day.getJSONObject("traffic").put("writer", JSONArray().put(1).put(2)) }
        reject { _, day -> day.put("ms", MINUTE + 1) }
    }

    @Test fun longRangeChecksEachWindowAcrossMidnightAndTheClockChange() {
        val zone = ZoneId.of("America/New_York")
        val from = LocalDate.of(2026, 10, 16)
        val phone = List(34) { i ->
            val date = from.plusDays(i.toLong())
            val next = date.plusDays(1).start(zone)
            Day(date, zoneId = zone.id).withSessions(listOf(
                AppSession("notes", date.start(zone), date.start(zone) + MINUTE),
                AppSession("notes", next - MINUTE, next)
            ))
        }
        val calls = mutableListOf<Pair<LocalDate, Int>>()
        fun fetch(corrupt: Boolean) = runBlocking {
            loadPeer(from, phone.last().date, phone, mutableMapOf(), zone) { q ->
                val result = JSONObject().put("v", 1).put("now", System.currentTimeMillis())
                val cursor = q.getInt("cursor")
                if (q.getString("kind") == "year") {
                    val window = phone.drop(cursor).take(31)
                    val days = JSONArray()
                    for (day in window) days.put(JSONObject().put("date", day.date.toString())
                        .put("apps", JSONObject().put("writer", day.total)).put("ms", day.total)
                        .put("hours", JSONArray(day.hours)).put("longest", MINUTE)
                        .put("detail", true).put("traffic", JSONObject()))
                    val next = cursor + window.size
                    result.put("zone", zone.id).put("days", days).put("next", next).put("more", next < phone.size)
                } else {
                    assertEquals("intervals", q.getString("kind"))
                    val first = LocalDate.parse(q.getString("from"))
                    val last = LocalDate.parse(q.getString("through"))
                    calls += first to cursor
                    assertEquals(first.plusDays(16), last)
                    val pairs = JSONArray()
                    if (cursor == 0) {
                        val edge = first.start(zone)
                        val low = if (corrupt && first != from) edge - 1 else edge
                        pairs.put(JSONArray().put(low).put(edge + MINUTE))
                    } else {
                        assertEquals(1, cursor)
                        for (i in 1L..17L) {
                            val edge = first.plusDays(i).start(zone)
                            pairs.put(JSONArray().put(edge - MINUTE).put(if (i == 17L) edge else edge + MINUTE))
                        }
                    }
                    result.put("detail", true).put("intervals", pairs)
                        .put("next", cursor + pairs.length()).put("more", cursor == 0)
                }
            }
        }
        val report = fetch(false)
        val second = from.plusDays(17)
        assertEquals(listOf(from to 0, from to 1, second to 0, second to 1), calls)
        assertEquals(List(34) { Overlap(2*MINUTE, 2*MINUTE, 2*MINUTE, 2*MINUTE) }, report.series)
        assertEquals(68 * MINUTE, report.overlap?.combined)
        val bad = fetch(true)
        assertNull(bad.series)
        assertNull(bad.overlap?.combined)
        assertEquals(68 * MINUTE, bad.overlap?.desktop)
    }

    @Test fun liveCheckpointRechecksOnlyTodayAndRejectsOlderGaps() = runBlocking {
        val today = LocalDate.now(utc)
        val yesterday = today.minusDays(1)
        val phone = listOf(yesterday, today).map {
            val start = it.start(utc)
            Day(it, zoneId = utc.id).withSessions(listOf(AppSession("study", start, start + MINUTE)))
        }
        fun row(date: LocalDate, ms: Long) = JSONObject().put("date", date.toString())
            .put("ms", ms).put("hours", JSONArray(List(24) { if (it == 0) ms else 0L }))
            .put("apps", JSONObject().put("read", ms)).put("longest", ms)
            .put("detail", true).put("traffic", JSONObject()).put("network", false)
        for (gap in listOf(false, true)) {
            val calls = mutableListOf<String>()
            val report = loadPeer(yesterday, today, phone, mutableMapOf(), utc) { q ->
                val first = LocalDate.parse(q.getString("from"))
                val kind = q.getString("kind")
                calls.add(kind)
                val reply = JSONObject().put("v", 1).put("now", System.currentTimeMillis())
                    .put("more", false).put("zone", utc.id)
                when (kind) {
                    "summary" -> reply.put("days", JSONArray().put(row(yesterday, MINUTE)).put(row(today, MINUTE)))
                    "day" -> {
                        assertEquals(today, first)
                        reply.put("days", JSONArray().put(row(today, 2 * MINUTE)))
                    }
                    else -> {
                        val spans = JSONArray()
                        if (first == yesterday && !gap) spans.put(JSONArray().put(first.start(utc)).put(first.start(utc) + MINUTE))
                        spans.put(JSONArray().put(today.start(utc)).put(today.start(utc) + 2 * MINUTE))
                        reply.put("detail", true).put("next", spans.length()).put("intervals", spans)
                    }
                }
            }
            assertEquals(listOf("summary", "intervals", "day", "intervals"), calls)
            if (gap) assertNull(report.overlap?.combined)
            else assertEquals(Overlap(2 * MINUTE, 3 * MINUTE, 2 * MINUTE, 3 * MINUTE), report.overlap)
        }
    }

    @Test fun incompletePagesAndClockDriftKeepOnlyDeviceTotals() {
        val zone = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 1, 3)
        val start = date.start(zone)
        val local = Day(date, zoneId = zone.id).withSessions(listOf(
            AppSession("study", start, start + 15 * MINUTE)
        ))
        val hours = List(24) { if (it == 0) 20 * MINUTE else 0L }
        val row = JSONObject().put("date", date.toString()).put("ms", 20 * MINUTE).put("hours", JSONArray(hours))
            .put("apps", JSONObject().put("read", 20 * MINUTE)).put("longest", 10 * MINUTE)
            .put("detail", true).put("traffic", JSONObject()).put("network", false)
        fun fetch(jump: Long = 0, last: Int = 2, repeatPage: Boolean = false) = runBlocking {
            loadPeer(date, date, listOf(local), mutableMapOf(), zone) { q ->
                val reply = JSONObject().put("v", 1).put("now", System.currentTimeMillis() + jump)
                if (q.getString("kind") == "day") {
                    reply.put("days", JSONArray().put(row)).put("more", false).put("zone", zone.id)
                } else {
                    check(q.getString("kind") == "intervals" && jump == 0L)
                    val page = q.getInt("cursor")
                    check(page in 0..1)
                    val at = if (page == 0 || repeatPage) start else start + 20 * MINUTE
                    reply.put("detail", true).put("more", page == 0).put("next", if (page == 0) 1 else last)
                        .put("intervals", JSONArray().put(JSONArray().put(at).put(at + 10 * MINUTE)))
                }
            }
        }
        val partial = runBlocking {
            loadPeer(date.minusDays(1), date, listOf(local), mutableMapOf(), zone) { q ->
                val response = JSONObject().put("v", 1).put("now", System.currentTimeMillis()).put("more", false)
                if (q.getString("kind") == "summary") {
                    val previous = JSONObject(row.toString()).put("date", date.minusDays(1).toString())
                    response.put("zone", zone.id).put("days", JSONArray().put(previous).put(row))
                } else {
                    assertEquals(date.toString(), q.getString("from"))
                    response.put("detail", true).put("next", 1)
                        .put("intervals", JSONArray().put(JSONArray().put(start).put(start + 20 * MINUTE)))
                }
            }
        }
        assertEquals(MatchedDays(1, DeviceSplit(0, 15 * MINUTE, 5 * MINUTE)), partial.matched)
        assertEquals(40 * MINUTE, partial.overlap?.desktop)
        val key = SnapshotKey("sample", true, date.minusDays(1), date, zone)
        val bytes = encodeSnapshots(mapOf(key to ReportSnapshot(partial, 1000, 7)))
        val saved = requireNotNull(decodeSnapshots(bytes, 1001)[key])
        assertEquals(-1L, saved.connection)
        assertEquals(partial.matched, saved.report.matched)
        assertNull(saved.report.phone?.single()?.sessions)
        assertTrue(decodeSnapshots(bytes, 1001 + SNAPSHOT_TTL).isEmpty())
        val exact = fetch()
        assertEquals(Overlap(15 * MINUTE, 20 * MINUTE, 10 * MINUTE, 25 * MINUTE), exact.overlap)
        assertEquals(listOf(local), exact.phone)
        for (report in listOf(fetch(jump = 10000), fetch(last = 1), fetch(repeatPage = true))) {
            assertEquals(Overlap(15 * MINUTE, 20 * MINUTE, null, null), report.overlap)
            assertEquals(listOf(local), report.phone)
            assertNull(report.series)
        }
    }

    @Test fun activeConnectionAndDisposal() {
        check(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        check(!app.hasUsageAccess())
        check(Connect.state.value.devices.isEmpty())
        ui.waitUntil(15000) { app.state.value.ready }
        runBlocking { app.erase(reset = true).join() }
        app.prefs.edit().putBoolean("setupComplete",true).apply()
        SyntheticHistory.seed(app, 1)
        runBlocking { app.refresh(force = true) }
        val today = app.state.value.today
        val local = runBlocking { app.range(today,today) }.single()
        val first = requireNotNull(local.sessions).first()
        val time = first.duration + 3 * MINUTE
        val marker = "SyntheticRemoteOnly"
        val label = AtomicReference(marker)
        val timelineReads = AtomicInteger()
        val sessionMarker = "OnlyInTheTimeline"
        val hours = MutableList(24) { 0L }.apply { this[7] = time }
        val row = JSONObject().put("date",today.toString()).put("ms",time).put("hours", JSONArray(hours))
            .put("apps",JSONObject().put(marker,time)).put("longest",time).put("detail",true)
            .put("traffic",JSONObject()).put("network",false)
        val memory = object : Host {
            override fun load() = byteArrayOf()
            override fun save(data: ByteArray) {}
            override fun changed() {}
            override fun query(request: String): String {
                val reply = JSONObject().put("v",1).put("now",System.currentTimeMillis()).put("more",false)
                val query = JSONObject(request)
                if (query.getString("kind") == "timeline") {
                    check(query.getString("from") == today.toString() && query.getString("through") == today.toString())
                    timelineReads.incrementAndGet()
                    val cursor = query.getInt("cursor")
                    check(cursor == 0 || cursor == 1)
                    val a = if (cursor == 0) first.start else first.end
                    val b = if (cursor == 0) first.end else first.start + time
                    val key = if (cursor == 0) marker else sessionMarker
                    return reply.put("detail",true).put("next",cursor+1).put("more",cursor == 0)
                        .put("intervals", JSONArray().put(JSONArray().put(a).put(b).put(key))).toString()
                }
                return if (query.getString("kind") == "intervals")
                    reply.put("detail",true).put("next",1).put("intervals", JSONArray().put(
                        JSONArray().put(first.start).put(first.start + time))).toString()
                else reply.put("zone",ZoneId.systemDefault().id).put("labels", JSONObject().put(marker, label.get()))
                    .put("days",JSONArray().put(row)).toString()
            }
        }
        val server = Mobile.open(memory, "Test laptop", true)
        fun rpc(q: JSONObject) = JSONObject(server.command(q.toString()))
        fun shown(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        fun select(label: String) {
            ui.waitUntil(15000) { shown(label) }
            ui.onNodeWithText(label).performClick()
        }
        try {
            runBlocking {
                check(Connect.change(operation("mode").put("mode","local")))
                rpc(operation("mode").put("mode","local"))
                val invite = rpc(operation("invite")).getString("qr")
                val joining = async(Dispatchers.IO) { Connect.change(operation("pair").put("qr",invite)) }
                val phoneId = withTimeout(12000L) {
                    var offers = rpc(operation("status")).getJSONArray("pending")
                    while (offers.length() == 0) {
                        delay(50)
                        offers = rpc(operation("status")).getJSONArray("pending")
                    }
                    offers.getJSONObject(0).getString("id")
                }
                rpc(operation("accept",phoneId))
                check(joining.await())
                val body = JSONObject().put("v",1).put("kind","day").put("zone",ZoneId.systemDefault().id)
                    .put("from",today.toString()).put("through",today.toString()).toString()
                val q = operation("query", phoneId).put("request",body)
                val baseline = rpc(q)
                check(baseline.getJSONArray("days").getJSONObject(0).getLong("ms") == local.total)
                val tagged = JSONObject(body).put("tag","")
                val firstPage = rpc(operation("query",phoneId).put("request",tagged.toString()))
                tagged.put("tag",firstPage.getString("tag"))
                val repeatPage = rpc(operation("query",phoneId).put("request",tagged.toString()))
                check(repeatPage.getBoolean("unchanged") && !repeatPage.has("days") && repeatPage.toString().length < 100)
                val cpu = Process.getElapsedCpuTime()
                val times = List(21) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    check(rpc(q).has("days"))
                    TimeUnit.NANOSECONDS.toMicros(SystemClock.elapsedRealtimeNanos() - start)
                }.sorted()
                val used = Process.getElapsedCpuTime() - cpu
                Log.i("HTMetrics", "paired_calls=21 median_us=" + times[10] + " p95_us=" + times[19] +
                    " json_bytes=" + baseline.toString().toByteArray().size + " cpu_ms=" + used + " pss_kib=" + Debug.getPss())
            }
            select("Test laptop")
            ui.waitUntil(15000) { shown(marker) }
            // The phone has no Usage Access. A desktop refresh still needs to
            // reach the peer even though the local import timestamp cannot move.
            val stamp = app.state.value.updated
            val newLabel = marker + "AfterRefresh"
            label.set(newLabel)
            ui.waitUntil(15000) { ui.onAllNodesWithContentDescription("Refresh report").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("Refresh report").performClick()
            ui.waitUntil(15000) { shown(newLabel) && !shown(marker) }
            assertFalse(app.hasUsageAccess())
            assertEquals(stamp, app.state.value.updated)
            assertEquals(0, timelineReads.get())
            ui.onNodeWithText("All apps").performScrollTo().performClick()
            ui.onNodeWithTag("tab-$TODAY").assertIsSelected()
            select("Timeline")
            ui.waitUntil(15000) { timelineReads.get() >= 2 }
            val list = ui.onNode(hasScrollToIndexAction() and
                SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
            list.performScrollToIndex(1)
            ui.waitUntil(15000) {
                ui.onAllNodesWithContentDescription("Filter sessions by hour").fetchSemanticsNodes().isNotEmpty()
            }
            list.performScrollToNode(hasText(sessionMarker))
            select(sessionMarker)
            ui.waitUntil(15000) { shown("Total usage") }
            ui.onNodeWithContentDescription("Back to report").performClick()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNode(hasText("Test laptop") and hasClickAction()).assertIsSelected()
            select("Combined")
            ui.waitUntil(15000) { shown("Combined screen time") }
            ui.onNodeWithText(duration(local.total + 3 * MINUTE)).assertExists()
            list.performScrollToNode(hasTestTag("combined-chart"))
            val chart = ui.onNodeWithTag("combined-chart").assertIsDisplayed()
            chart.performSemanticsAction(SemanticsActions.SetProgress) { it(7f) }
            chart.assertIsSelected()
            val reads = timelineReads.get()
            list.performScrollToNode(hasTestTag("combined-app-phone-0"))
            val leader = ui.onNodeWithTag("combined-app-phone-0").performScrollTo()
            val top = leader.getUnclippedBoundsInRoot().top
            leader.performClick()
            val combined = ui.onNode(hasText("Combined") and hasClickAction())
            combined.assertIsSelected()
            ui.onNodeWithText("This phone · Read only").assertExists()
            ui.onNodeWithText("Add limit").assertDoesNotExist()
            val firstApp = Report(listOf(local)).apps.first().second
            val share = hasText("${percent(firstApp, local.total)} of screen time", substring = true)
            list.performScrollToNode(share)
            ui.onNode(share).assertIsDisplayed()
            assertEquals("A phone app must not fetch a desktop timeline", reads, timelineReads.get())
            ui.onNodeWithContentDescription("Back to report").performClick()
            combined.assertIsSelected()
            assertEquals(top.value, leader.assertIsDisplayed().getUnclippedBoundsInRoot().top.value, 1f)
            list.performScrollToNode(hasTestTag("combined-chart"))
            chart.assertIsSelected()
            ui.onNodeWithText(hourWindow(7)).assertExists()

            list.performScrollToNode(hasText("All apps"))
            ui.onNodeWithText("All apps").performScrollTo().performClick()
            combined.assertIsSelected()
            ui.onNodeWithTag("tab-$TODAY").assertIsSelected()
            val search = ui.onNode(hasSetTextAction())
            search.performTextInput(marker)
            search.performImeAction()
            val desktopRow = hasText(newLabel) and hasText("Desktop ·", substring = true) and hasClickAction()
            list.performScrollToNode(desktopRow)
            ui.onNode(desktopRow).performScrollTo().performClick()
            combined.assertIsSelected()
            ui.onNodeWithText("Desktop · Read only").assertExists()
            // The selected source remains above the detail header, which repeats the desktop name.
            ui.onAllNodesWithText("Test laptop").assertCountEquals(2)
            ui.onNodeWithText("Add limit").assertDoesNotExist()
            ui.onNodeWithContentDescription("Back to report").performClick()
            combined.assertIsSelected()
            ui.onNode(desktopRow).assertIsDisplayed()
            list.performScrollToIndex(0)
            search.assertTextContains(marker)
            ui.onNodeWithText(ReportRange(today, today).label).assertExists()

            ui.onNodeWithTag("tab-$INSIGHTS").performClick()
            list.performScrollToNode(hasContentDescription("Both by hour"))
            ui.onNodeWithContentDescription("Both by hour").assertIsDisplayed()
            ui.onNode(hasText("Phone only") and hasClickAction()).performClick()
            ui.onNodeWithContentDescription("Phone only by hour").assertExists()
            ui.onNodeWithTag("tab-$TODAY").performClick()
            list.performScrollToNode(hasTestTag("combined-chart"))
            rpc(operation("disconnect","*"))
            ui.waitUntil(15000) { ui.onAllNodesWithText("Offline ·", substring = true).fetchSemanticsNodes().isNotEmpty() }
            combined.assertIsSelected()
            // A compact viewport can recycle the chart while the status row changes.
            list.performScrollToIndex(0)
            ui.onNodeWithTag("combined-total").assertTextEquals(duration(local.total + 3 * MINUTE))
            list.performScrollToNode(hasTestTag("combined-chart"))
            ui.onNodeWithTag("combined-chart").assertIsDisplayed()
            // Remote loss is indistinguishable from going out of range.
            // Removing the pairing on this device must evict its snapshot.
            runBlocking { check(Connect.change(operation("revoke","*"))) }
            ui.waitUntil(15000) { !shown(newLabel) && !shown(marker) && shown("Desktop disconnected. Showing this phone.") }
            ui.onNodeWithTag("combined-total").assertDoesNotExist()
            ui.onNodeWithTag("combined-chart").assertDoesNotExist()
            ui.onNodeWithText("Combined").assertDoesNotExist()
            assertTrue(app.state.value.days.none { marker in it.apps })
            val settings = PairStorage(app.noBackupFilesDir).read()
            assertFalse(String(settings).contains(marker))
            assertFalse(String(settings).contains(sessionMarker))
            val dirs = listOf(app.filesDir, app.cacheDir, app.noBackupFilesDir,
                app.dataDir.resolve("shared_prefs"), app.dataDir.resolve("databases"))
            for (dir in dirs) for (file in dir.walk().filter { it.isFile && it.length() <= 8*1024*1024 }) {
                val contents = file.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse("Remote label retained in " + file.name, contents.contains(marker) || contents.contains(sessionMarker))
            }
        } finally {
            server.close()
            runBlocking { app.disconnectAll(); app.erase(reset = true).join() }
        }
    }
}
