package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

// A validator covers the entire bounded page except its wall clock. A peer
// can reuse a matching result only while the same report is visible.
private fun JSONObject.tagged(request: JSONObject): String {
    if (!request.has("tag")) return toString()
    val clock = remove("now")
    val hash = java.security.MessageDigest.getInstance("SHA-256").digest(toString().toByteArray())
    val tag = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    if (request.optString("tag") == tag) {
        return JSONObject().put("v",1).put("now",clock).put("unchanged",true).toString()
    }
    return put("now",clock).put("tag",tag).toString()
}

private const val PAGE_BYTES = 96 * 1024

private fun sameDay(date: LocalDate, a: ZoneId, b: ZoneId) =
    date.start(a) == date.start(b) && date.plusDays(1).start(a) == date.plusDays(1).start(b)

// Different civil days can only be reconstructed from original intervals. Never
// shift a daily counter, network bucket or a compacted day into another zone.
private suspend fun Tracker.forZone(start: LocalDate, end: LocalDate, zone: ZoneId): Map<LocalDate, Day> {
    val home = ZoneId.systemDefault()
    val margin = if (zone.rules == home.rules) 0L else 2L
    val rows = range(start.minusDays(margin), end.plusDays(margin))
    val byDate = rows.associateBy { it.date }
    val result = linkedMapOf<LocalDate, Day>()
    for (i in 0..ChronoUnit.DAYS.between(start, end)) {
        val day = start.plusDays(i)
        val original = byDate[day]
        if (original != null && sameDay(day, ZoneId.of(original.zoneId), zone)) {
            result[day] = original
            continue
        }
        val low = day.start(zone)
        val high = day.plusDays(1).start(zone)
        val sources = rows.filter {
            val source = ZoneId.of(it.zoneId)
            it.date.start(source) < high && it.date.plusDays(1).start(source) > low
        }
        if (sources.isEmpty()) continue
        require(sources.all { it.sessions != null || it.total == 0L })
        val sessions = sources.flatMap { it.sessions.orEmpty() }.mapNotNull {
            val a = maxOf(low, it.start)
            val b = minOf(high, it.end)
            if (a < b) it.copy(start = a, end = b) else null
        }.sortedBy { it.start }
        val coverage = sources.mapNotNull { it.coverageThrough }.maxOrNull()
        if (sessions.isNotEmpty() || coverage != null && coverage > low)
            result[day] = Day(day, zoneId = zone.id, coverageThrough = coverage?.coerceAtMost(high))
                .withSessions(sessions)
    }
    return result
}

private fun Day.wire(s: State, labels: JSONObject): JSONObject {
    val used = JSONObject()
    val sent = JSONObject()
    fun name(id: String) {
        if (id != "#other") labels.put(id, s.label(id).take(96))
    }
    val ranked = apps.entries.sortedByDescending { it.value }
    for ((id, ms) in ranked.take(12)) {
        used.put(id, ms)
        name(id)
    }
    if (ranked.size > 12) used.put("#other", used.optLong("#other") + ranked.drop(12).sumOf { it.value })
    val flows = traffic.entries.sortedByDescending { it.value.total }
    val total = flows.fold(Transfer()) { sum, item -> sum + item.value }
    var other = Transfer()
    for ((i, item) in flows.withIndex()) {
        if (i >= 10 || item.key == "#other") other += item.value
        else {
            sent.put(item.key, JSONArray().put(item.value.rx).put(item.value.tx))
            name(item.key)
        }
    }
    if (other.total > 0) sent.put("#other", JSONArray().put(other.rx).put(other.tx))
    return JSONObject().put("date", date.toString()).put("ms", this.total).put("hours", JSONArray(hours))
        .put("apps", used).put("rx", total.rx).put("tx", total.tx).put("network", networks != 0)
        .put("traffic", sent).put("detail", sessions != null).put("available", hasUsageReading)
        .put("longest", longest).put("switches", switches).put("pickups", pickups).put("unlocks", unlocks)
        .apply { if (s.focusEnabled) put("focusMs", focusMs) }
}

internal suspend fun Tracker.phoneReport(q: JSONObject): String {
    require(q.getInt("v") == 1)
    val s = state.value
    check(s.ready && prefs.getBoolean("setupComplete", false))
    val kind = q.getString("kind")
    val from = LocalDate.parse(q.getString("from"))
    val through = LocalDate.parse(q.getString("through"))
    val zone = ZoneId.of(q.getString("zone"))
    val span = ChronoUnit.DAYS.between(from, through).toInt() + 1
    require(from.year in 1970..9999 && through.year in 1970..9999 && span in 1..366)
    val cursor = q.optInt("cursor", 0)
    require(cursor in 0..500_000)
    fun response() = JSONObject().put("v", 1).put("zone", zone.id).put("now", System.currentTimeMillis())
    if (kind == "intervals" || kind == "timeline") {
        val rows = forZone(from, through, zone)
        val complete = rows.size == span && rows.values.all { it.sessions != null }
        val samples = rows.values.asSequence().flatMap { it.sessions.orEmpty() }.drop(cursor)
            .take(1025).toList()
        var length = minOf(samples.size, 1024)
        while (true) {
            val labels = JSONObject()
            val spans = JSONArray()
            for (item in samples.take(length)) {
                val pair = JSONArray().put(item.start).put(item.end)
                if (kind == "timeline") {
                    pair.put(item.id)
                    labels.put(item.id, s.label(item.id).take(96))
                }
                spans.put(pair)
            }
            val text = response().put("detail", complete).put("intervals", spans).put("labels", labels)
                .put("more", length < samples.size).put("next", cursor + length).tagged(q)
            if (text.toByteArray().size <= PAGE_BYTES) return text
            require(length > 1)
            length /= 2
        }
    }
    require(cursor < span && when (kind) {
        "day" -> span == 1
        "summary" -> span <= 31
        "year" -> true
        else -> false
    })
    val start = from.plusDays(cursor.toLong())
    var count = minOf(span - cursor, 31)
    val rows = forZone(start, start.plusDays(count - 1L), zone)
    while (count > 0) {
        val labels = JSONObject()
        val days = JSONArray()
        repeat(count) {
            val date = start.plusDays(it.toLong())
            days.put((rows[date] ?: Day(date, detailed = false)).wire(s, labels))
        }
        val text = response().put("days", days).put("labels", labels)
            .put("more", cursor + count < span).put("next", cursor + count).tagged(q)
        if (text.toByteArray().size <= PAGE_BYTES) return text
        count /= 2
    }
    error("Report too large")
}
