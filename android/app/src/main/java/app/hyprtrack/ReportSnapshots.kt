package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

// Persist only dashboard summaries. Session timestamps, packet history, protocol
// pages and pairing material never enter this file.
internal const val SNAPSHOT_TTL = 7 * 86_400_000L

private fun Day.summary() = JSONObject()
    .put("date", date.toString()).put("zone", zoneId).put("apps", JSONObject(apps))
    .put("hours", JSONArray(hours)).put("longest", longest).put("switches", switches)
    .put("traffic", traffic.encodeTraffic()).put("networks", networks).put("focus", focusMs)
    .put("pickups", pickups).put("unlocks", unlocks).put("from", coverageFrom)
    .put("until", coverageThrough)

private fun JSONObject.summaryDay(): Day {
    val apps = getJSONObject("apps")
    val hours = getJSONArray("hours")
    val date = LocalDate.parse(getString("date"))
    val zone = getString("zone")
    return Day(date, zoneId = zone, detailed = false,
        apps = apps.keys().asSequence().associateWith { apps.getLong(it) },
        hours = List(24) { hours.getLong(it) }, switches = getInt("switches"), longest = getLong("longest"),
        traffic = getString("traffic").decodeTraffic(), networks = getInt("networks"), focusMs = getLong("focus"),
        pickups = if (has("pickups")) getInt("pickups") else null,
        unlocks = if (has("unlocks")) getInt("unlocks") else null,
        coverageFrom = if (has("from")) getLong("from") else null,
        coverageThrough = if (has("until")) getLong("until") else null)
}

private fun Overlap.bins() = JSONArray().put(phone).put(desktop).put(simultaneous).put(combined)
private fun JSONArray.overlap() = Overlap(getLong(0), getLong(1),
    if (isNull(2)) null else getLong(2), if (isNull(3)) null else getLong(3))

internal fun encodeSnapshots(reports: Map<SnapshotKey, ReportSnapshot>): ByteArray =
    JSONArray(reports.map { (key, saved) ->
        val report = saved.report
        JSONObject().put("peer", key.peer).put("zone", key.zone.id).put("at", saved.at)
            .put("desktop", JSONArray(report.desktop.map { it.summary() }))
            .put("phone", report.phone?.let { days -> JSONArray(days.map { it.summary() }) })
            .put("labels", JSONObject(report.labels))
            .put("overlap", report.overlap?.bins())
            .put("series", report.series?.let { values -> JSONArray(values.map { it.bins() }) })
            .put("matched", report.matched?.let { m ->
                JSONArray().put(m.count).put(m.split.phoneOnly).put(m.split.both).put(m.split.desktopOnly)
            })
    }).toString().toByteArray()

internal fun decodeSnapshots(bytes: ByteArray, now: Long): Map<SnapshotKey, ReportSnapshot> {
    if (bytes.isEmpty()) return emptyMap()
    val entries = JSONArray(bytes.decodeToString())
    require(entries.length() <= 6)
    return buildMap {
        repeat(entries.length()) { i ->
            val item = entries.getJSONObject(i)
            val at = item.getLong("at")
            if (now - at !in 0..SNAPSHOT_TTL) return@repeat
            fun days(array: JSONArray) = List(array.length()) { array.getJSONObject(it).summaryDay() }
            val desktop = days(item.getJSONArray("desktop"))
            val phone = item.optJSONArray("phone")?.let { days(it) }
            val local = phone.orEmpty().associateBy { it.date }
            val labels = item.getJSONObject("labels")
            val series = item.optJSONArray("series")?.let { a -> List(a.length()) { a.getJSONArray(it).overlap() } }
            val matched = item.optJSONArray("matched")?.let {
                MatchedDays(it.getInt(0), DeviceSplit(it.getLong(1), it.getLong(2), it.getLong(3)))
            }
            val key = SnapshotKey(item.getString("peer"), phone != null, desktop.first().date,
                desktop.last().date, ZoneId.of(item.getString("zone")))
            val report = LiveReport(desktop.map { mergeDesktopDay(it, local[it.date], false) },
                labels.keys().asSequence().associateWith { labels.getString(it) },
                item.optJSONArray("overlap")?.overlap(), desktop, series, phone, matched)
            put(key, ReportSnapshot(report, at, -1L))
        }
    }
}
