package app.hyprtrack

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import org.json.JSONObject

// Protocol v1 accepts at most one leap year (both dates inclusive).
private const val CONNECT_RANGE_DAYS = 366
private const val MAX_TRANSFER_BYTES = 1L shl 49

val LocalOverlap = compositionLocalOf<Overlap?> { null }
internal val LocalCombinedSeries = compositionLocalOf<List<Overlap>?> { null }

internal data class MatchedDays(val count: Int, val split: DeviceSplit)
internal val LocalMatched = compositionLocalOf<MatchedDays?> { null }

internal data class LiveReport(
    val days: List<Day>, val labels: Map<String, String>, val overlap: Overlap?,
    val desktop: List<Day> = days, val series: List<Overlap>? = null, val phone: List<Day>? = null,
    val matched: MatchedDays? = null
)

// JSONObject.getLong also accepts strings and truncates fractions.
private fun JSONObject.boundedCount(key: String, limit: Long): Long {
    val value = opt(key)
    require(value is Int || value is Long)
    return getLong(key).also { require(it in 0..limit) }
}

private fun JSONObject.desktopDay(date: LocalDate, zone: ZoneId, compact: Boolean): Day {
    require(getString("date") == date.toString())
    val apps = getJSONObject("apps")
    val traffic = getJSONObject("traffic")
    val hours = getJSONArray("hours")
    require(apps.length() <= 13 && traffic.length() <= 11 && hours.length() == 24)
    val limit = date.plusDays(1).start(zone) - date.start(zone)
    fun bounded(ms: Long) = ms.also { require(it in 0..limit) }
    val network = optBoolean("network")
    val transfers = if (compact) {
        require(traffic.length() == 0 && opt("network") is Boolean)
        require(opt("available") is Boolean && opt("detail") is Boolean)
        val total = Transfer(boundedCount("rx", MAX_TRANSFER_BYTES), boundedCount("tx", MAX_TRANSFER_BYTES))
        require(network || total.total == 0L)
        // Wrapped counts bytes by day. Keep measured zero distinct from missing coverage.
        if (total.total == 0L) emptyMap() else mapOf("desktop:#other" to total)
    } else traffic.keys().asSequence().associate {
        val bytes = traffic.getJSONArray(it)
        val rx = bytes.getLong(0)
        val tx = bytes.getLong(1)
        require(rx in 0..MAX_TRANSFER_BYTES && tx in 0..MAX_TRANSFER_BYTES)
        desktopId(it) to Transfer(rx, tx)
    }
    val day = Day(date,
        apps = apps.keys().asSequence().associate { desktopId(it) to bounded(apps.getLong(it)) },
        hours = List(24) { bounded(hours.getLong(it)) },
        longest = bounded(getLong("longest")),
        switches = if (compact) boundedCount("switches", Int.MAX_VALUE.toLong()).toInt()
            else optInt("switches").coerceAtLeast(0),
        detailed = optBoolean("detail") && optBoolean("available",true), zoneId = zone.id,
        networks = if (network) 4 else 0, traffic = transfers)
    require(day.total == bounded(getLong("ms")))
    return day
}

internal suspend fun loadPeer(
    from: LocalDate, through: LocalDate, phone: List<Day>?, pages: MutableMap<String, JSONObject>,
    zone: ZoneId = ZoneId.systemDefault(), wrapped: Boolean = false, query: suspend (JSONObject) -> JSONObject
): LiveReport {
    val count = ChronoUnit.DAYS.between(from, through).toInt() + 1
    require(count in 1..CONNECT_RANGE_DAYS)
    var reliableClock = true
    suspend fun fetch(kind: String, cursor: Int, first: LocalDate = from, last: LocalDate = through): JSONObject {
        val request = JSONObject().put("kind", kind).put("v", 1).put("zone", zone.id)
            .put("from", first.toString()).put("through", last.toString()).put("cursor", cursor)
        val key = request.toString()
        val previous = pages[key]
        request.put("tag", previous?.optString("tag").orEmpty())
        val sent = System.currentTimeMillis()
        currentCoroutineContext().ensureActive()
        val answer = query(request)
        currentCoroutineContext().ensureActive()
        val received = System.currentTimeMillis()
        require(answer.getInt("v") == 1)
        if (received < sent || received - sent > 5000 ||
            answer.getLong("now") !in (sent - 2000)..(received + 2000)) reliableClock = false
        if (answer.optBoolean("unchanged")) return checkNotNull(previous)
        if (answer.has("tag") && (pages.size < 16 || previous != null)) pages[key] = answer
        return answer
    }
    val labels = mutableMapOf<String, String>()
    val rows = mutableListOf<Day>()
    var kind = when (count) { 1 -> "day"; in 2..31 -> "summary"; else -> "year" }
    while (rows.size < count) {
        val cursor = rows.size
        val compact = kind == "wrapped"
        val page = fetch(kind, cursor)
        require(page.getString("zone") == zone.id)
        if (compact) require(page.opt("wrappedTotals") == true)
        val days = page.getJSONArray("days")
        require(days.length() in 1..(count - rows.size))
        val names = page.optJSONObject("labels")
        repeat(days.length()) { i ->
            val row = days.getJSONObject(i).desktopDay(from.plusDays(rows.size.toLong()), zone, compact)
            rows.add(row)
            val ids = if (compact) row.apps.keys else row.apps.keys + row.traffic.keys
            for (app in ids) {
                val raw = app.removePrefix("desktop:")
                // The first page can name an app from traffic that later pages omit.
                if (compact && app in labels && (names == null || names.optString(raw, raw) == raw)) continue
                labels[app] = desktopLabel(raw, names)
            }
        }
        require(page.getBoolean("more") == (rows.size < count))
        if (rows.size < count || page.has("next")) require(page.getInt("next") == rows.size)
        if (wrapped && kind == "year" && cursor == 0 && rows.size < count) {
            val offer = page.opt("wrappedTotals")
            require(offer == null || offer is Boolean)
            if (offer == true) kind = "wrapped"
        }
    }
    if (phone == null) return LiveReport(rows, labels, null)
    val local = phone.associateBy { it.date }
    // Build the device totals only after any live-day recheck has finished.
    val unknown by lazy {
        val merged = rows.map { mergeDesktopDay(it, local[it.date], includeSessions = false) }
        LiveReport(merged, labels, Overlap(phone.sumOf { it.total }, rows.sumOf { it.total }, null, null),
            rows, phone = phone)
    }
    if (!reliableClock || phone.any { ZoneId.of(it.zoneId).rules != zone.rules }) return unknown
    val common = rows.filter { it.detailed && local[it.date]?.sessions != null }
    val partial = common.size != count
    if (common.isEmpty() || partial && (wrapped || count > 31)) return unknown
    // A v1 interval cursor is relative to the requested dates. Replaying a
    // full year for every 1,024 intervals repeatedly scans the same SQLite
    // rows. In the scale fixture 20 days fit a page. Balance longer ranges
    // across windows, then discard each window once its daily bins agree.
    val windows = if (count <= 31) 1 else (count + 19) / 20
    val series = ArrayList<Overlap>(if (count == 1) 24 else count)
    var requests = 0
    var remaining = 100_000
    // Cursors are relative to a continuous date range. Never bridge missing dates.
    val batches = if (!partial) List(windows) { window ->
        rows.subList(window * count / windows, (window + 1) * count / windows)
    } else common.withIndex().groupBy({ it.value.date.toEpochDay() - it.index }, { it.value }).values
    suspend fun intervals(first: LocalDate, last: LocalDate): List<Span>? {
        val start = first.start(zone)
        val end = last.plusDays(1).start(zone)
        val desktop = mutableListOf<Span>()
        do {
            if (++requests > 128) return null
            val page = fetch("intervals", desktop.size, first, last)
            if (!reliableClock || !page.getBoolean("detail")) return null
            val part = page.getJSONArray("intervals")
            if (part.length() > minOf(1024, remaining)) return null
            remaining -= part.length()
            val more = page.getBoolean("more")
            if (more && part.length() == 0) return null
            if (page.optInt("next", -1) != desktop.size + part.length()) return null
            repeat(part.length()) {
                val pair = part.getJSONArray(it)
                if (pair.length() != 2) return null
                val a = pair.getLong(0)
                val b = pair.getLong(1)
                if (a < start || b <= a || b > end) return null
                desktop += Span(a, b)
            }
            if (!more) break
        } while (true)
        return desktop
    }
    for (batch in batches) {
        val first = batch.first().date
        val last = batch.last().date
        val desktop = intervals(first, last) ?: return unknown
        val days = batch.map { local[it.date] ?: return unknown }
        val phoneSpans = days.flatMap { day -> day.sessions.orEmpty().map { Span(it.start, it.end) } }
        val verified = combinedSeries(days, batch, phoneSpans, desktop, zone, first, last)
        if (verified != null) {
            series.addAll(verified)
            continue
        }
        // A recorder checkpoint can land between the summary and the final
        // interval page. Re-read just today once and verify the entire batch.
        if (wrapped || count > 31 || last != through || last != LocalDate.now(zone)) return unknown
        val fresh = fetch("day", 0, last, last)
        val updated = fresh.getJSONArray("days")
        if (!reliableClock || fresh.getString("zone") != zone.id || fresh.getBoolean("more") ||
            updated.length() != 1 || fresh.optInt("next", 1) != 1) return unknown
        val today = updated.getJSONObject(0).desktopDay(last, zone, false)
        if (!today.detailed) return unknown
        val spans = intervals(last, last) ?: return unknown
        val cutoff = last.start(zone)
        val prior = desktop.filter { it.start < cutoff }.map { Span(it.start, minOf(it.end, cutoff)) }
        val checked = combinedSeries(days, batch.dropLast(1) + today, phoneSpans, prior + spans,
            zone, first, last) ?: return unknown
        rows[rows.lastIndex] = today
        for (app in today.apps.keys + today.traffic.keys) {
            val raw = app.removePrefix("desktop:")
            labels[app] = desktopLabel(raw, fresh.optJSONObject("labels"))
        }
        series.addAll(checked)
    }
    val together = series.sumOf { requireNotNull(it.simultaneous) }
    if (partial) {
        val split = DeviceSplit(series.sumOf { it.phone } - together, together, series.sumOf { it.desktop } - together)
        return unknown.copy(matched = MatchedDays(common.size, split))
    }
    val totals = requireNotNull(unknown.overlap)
    return unknown.copy(overlap = totals.copy(simultaneous = together,
        combined = totals.phone + totals.desktop - together), series = series)
}

// Keep only completed, read-only reports. Never cache an
// invitation, protocol pages, Wrapped or an in-flight half of a comparison.
internal data class SnapshotKey(val peer: String, val both: Boolean, val from: LocalDate,
    val through: LocalDate, val zone: ZoneId)
internal data class ReportSnapshot(val report: LiveReport, val at: Long, val connection: Long)
internal object ReportCache {
    private val reports = linkedMapOf<SnapshotKey, ReportSnapshot>()
    var epoch by mutableIntStateOf(0)
        private set
    private val disk by lazy { PairStorage(Connect.app.noBackupFilesDir, "hyprtrack.reports.1") }
    private val io = Any()
    private var loaded = false
    private var allowed = emptySet<String>()
    private fun persist() = synchronized(io) {
        val copy = synchronized(this) { reports.toMap() }
        try {
            if (copy.isNotEmpty()) disk.write(encodeSnapshots(copy))
            else if (disk.exists()) disk.clear()
        } catch (_: Exception) {
            runCatching { disk.clear() }
        }
    }
    @Synchronized fun latest(peers: Set<String>, today: LocalDate, zone: ZoneId) =
        reports.keys.lastOrNull { it.peer in peers && it.through == today && it.zone == zone }
    @Synchronized fun read(key: SnapshotKey?) = key?.let { reports[it] }
        ?.takeIf { System.currentTimeMillis() - it.at in 0..SNAPSHOT_TTL }
    @Synchronized fun put(key: SnapshotKey?, value: ReportSnapshot, expected: Int) {
        if (key == null || expected != epoch || key.peer !in allowed) return
        reports.remove(key)
        reports[key] = value
        while (reports.size > 6) reports.remove(reports.keys.first())
        Connect.app.scope.launch { persist() }
    }
    // Called from the Connect and history IO workers. Always authorize against
    // the current pairing list before exposing anything restored from disk.
    fun retain(peers: Set<String>) = synchronized(io) {
        val now = System.currentTimeMillis()
        val restored = if (!loaded && peers.isNotEmpty()) runCatching {
            decodeSnapshots(disk.read(), now)
        }.getOrDefault(emptyMap()) else emptyMap()
        val dirty = synchronized(this) {
            val initial = !loaded
            loaded = true
            reports.putAll(restored)
            val revoked = !peers.containsAll(allowed)
            allowed = peers
            val removed = reports.entries.removeAll { it.key.peer !in peers || now - it.value.at !in 0..SNAPSHOT_TTL }
            if (removed || revoked) epoch++
            initial || removed
        }
        if (dirty) persist()
    }
    fun clear() = synchronized(io) {
        synchronized(this) { loaded = true; reports.clear(); epoch++ }
        persist()
    }
}

@Composable fun DeviceReport(s: State, from: LocalDate, through: LocalDate,
    content: @Composable (State,List<Day>,Boolean) -> Unit) {
    DeviceRange(s,from,through,null,content)
}

@Composable fun DeviceYear(s: State, year: Int, content: @Composable (State,Report,Boolean) -> Unit) {
    DeviceRange(s, LocalDate.of(year,1,1), minOf(s.today, LocalDate.of(year,12,31)),year) { source, rows, remote ->
        content(source, remember(rows) { Report(rows) }, remote)
    }
}

@Composable private fun DeviceRange(s: State, from: LocalDate, through: LocalDate, year: Int?,
    content: @Composable (State,List<Day>,Boolean) -> Unit) {
    val app = LocalContext.current.tracker
    val status by Connect.state.collectAsState(context = Dispatchers.Main.immediate)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val peers = status.devices.filter { (it.online || year == null) && !it.paused && status.mode != "off" }
    var selection by remember { mutableStateOf("") }
    var both by remember { mutableStateOf(false) }
    val selected = peers.firstOrNull { it.id == selection }
    var attempt by remember { mutableIntStateOf(0) }
    val epoch = ReportCache.epoch
    val zone = ZoneId.systemDefault()
    val cacheKey = if (selected != null && year == null && ChronoUnit.DAYS.between(from, through) < 31)
        SnapshotKey(selected.id, both, from, through, zone) else null
    Column(Modifier.fillMaxSize()) {
        if (peers.isNotEmpty()) {
            DeviceTabs(selected == null, selected != null && both, peers.map { it.name }, peers.indexOfFirst { it.id == selection }) { index, combine ->
                selection = peers.getOrNull(index)?.id.orEmpty()
                both = combine && selection.isNotEmpty()
            }
        }
        if (selection.isNotEmpty() && selected == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Note("Desktop disconnected. Showing this phone.", Modifier.weight(1f))
                TextButton(onClick = { selection = ""; both = false }) { Text("Dismiss") }
            }
        }
        if (!active && selected != null) return@Column
        if (selected != null && ChronoUnit.DAYS.between(from, through) >= CONNECT_RANGE_DAYS) {
            Note("Connected reports cover up to $CONNECT_RANGE_DAYS days. Choose a shorter range or tap This phone to keep these dates.",
                Modifier.padding(vertical = 12.dp))
            return@Column
        }
        key(from, through, selected?.id, both, zone, if (selected == null) 0 else epoch, attempt) {
            var phone by remember { mutableStateOf<List<Day>?>(null) }
            var failed by remember { mutableStateOf(false) }
            var snapshot by remember { mutableStateOf(ReportCache.read(cacheKey)) }
            var manualRefresh by remember { mutableIntStateOf(0) }
            // Keep the same slots across stop/resume. The effect alone owns
            // the range subscription and releases it while the app is hidden.
            LaunchedEffect(active) {
                if (!active || selected != null && !both) return@LaunchedEffect
                // Ledger does its reads on IO. Its first emission can resume
                // an unconfined Compose collector on the Room worker.
                withContext(Dispatchers.Main.immediate) {
                    try { app.observeRange(from, through).collect { phone = it } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                }
            }
            val rows = phone
            if (selected != null && selected.online && (!both || rows != null)) {
                val pages = remember { java.util.concurrent.ConcurrentHashMap<String, JSONObject>() }
                DisposableEffect(pages) { onDispose { pages.clear() } }
                LaunchedEffect(rows, selected.lastConnected, status.generation) {
                    // Honor a manual request on every range. A periodic refresh
                    // only affects current reports. Wrapped holds a snapshot.
                    app.reportRefreshes.filter { manual ->
                        year == null && (manual || through == s.today)
                    }.onStart {
                        val saved = snapshot
                        if (saved == null || saved.connection != selected.lastConnected ||
                            System.currentTimeMillis() - saved.at !in 0L until 60_000L) emit(false)
                    }.collectLatest { manual ->
                        try {
                            val report = withContext(Dispatchers.IO) {
                                loadPeer(from, through, rows, pages, wrapped = year != null) { request ->
                                    Connect.query(selected.id, request)
                                }
                            }
                            withContext(Dispatchers.Main.immediate) {
                                val completed = ReportSnapshot(report, System.currentTimeMillis(), selected.lastConnected)
                                ReportCache.put(cacheKey, completed, epoch)
                                snapshot = completed
                                if (manual) manualRefresh++
                                failed = false
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            pages.clear()
                            withContext(Dispatchers.Main.immediate) {
                                failed = true
                            }
                        }
                    }
                }
            }
            val saved = snapshot
            val result = saved?.report
            if (selected != null && saved != null && year == null) {
                val live = selected.online && !failed && selected.lastConnected == saved.connection
                val stamp = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                    java.text.DateFormat.SHORT).format(java.util.Date(saved.at))
                Note(if (live) "Live · $stamp" else "Offline · $stamp",
                    Modifier.padding(vertical = 4.dp), color = if (live) accent else hint)
            }
            when {
                selected != null && !selected.online && result == null -> Note("Offline · No saved report for these dates.")
                failed && result == null -> Column {
                    Note(if (selected == null) "Couldn’t read this range." else "Report unavailable. Check both devices and their clocks.")
                    TextButton(onClick = { attempt++ }) { Text("Try again") }
                }
                selected == null && rows != null -> content(s, rows, false)
                selected != null && result != null -> {
                    val source = s.copy(days = result.days, labels = if (both) s.labels + result.labels else result.labels,
                        limits = emptyMap(), timer = null, excluded = emptySet(), problem = null,
                        focusEnabled = both && s.focusEnabled)
                    // New Room rows can arrive while the peer is still replying.
                    // Swap both devices, labels and overlap as one completed read.
                    val details = remember(selected.id, selected.name, result, manualRefresh) {
                        DesktopSource(selected.id, result.desktop, result.phone, manualRefresh, selected.name)
                    }
                    CompositionLocalProvider(LocalOverlap provides result.overlap, LocalDesktopSource provides details,
                        LocalMatched provides result.matched, LocalCombinedSeries provides result.series) {
                        content(source, result.days, true)
                    }
                }
                year != null -> WrappedLoading(year)
                else -> ReportPending()
            }
        }
    }
}
