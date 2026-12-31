package app.hyprtrack

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.time.ZoneId

internal data class SavedDay(val day: Day, val focus: List<FocusRow>)

private fun Map<String, Transfer>.json() = JSONObject().also { obj ->
    for ((id, item) in this) obj.put(id, JSONArray().put(item.rx).put(item.tx))
}
internal fun Map<String, Transfer>.encodeTraffic() = json().toString()
internal fun String.decodeTraffic() = JSONObject(this).traffic()

private fun JSONObject.traffic(): Map<String, Transfer> = ids().associateWith { id ->
    val pair = getJSONArray(id)
    require(pair.length() == 2)
    val rx = pair.getLong(0)
    val tx = pair.getLong(1)
    require(rx in 0..MAX_BYTES && tx in 0..MAX_BYTES)
    Transfer(rx, tx)
}

private const val MAX_BYTES = 1_000_000_000_000_000L
private const val FORMAT = "hyprtrack.android/2"
private fun JSONObject.ids() = keys().asSequence().onEach { require(it.isNotBlank() && it.length <= 512) }
private fun JSONArray.longs(max: Long): List<Long> {
    require(length() == 24)
    return List(24) { getLong(it).also { n -> require(n in 0..max) } }
}
private fun JSONArray.records() = List(length()) { getJSONObject(it) }

private fun SavedDay.encode(): JSONObject = with(day) {
    val record = JSONObject()
        .put("date", date.toString()).put("zone", zoneId).put("apps", JSONObject(apps))
        .put("hours", JSONArray(hours)).put("switches", switches).put("longest", longest)
        .put("sessionCounts", JSONObject(sessionCounts))
        .put("appHours", JSONObject().also { obj -> appHours.forEach { (id, bins) -> obj.put(id, JSONArray(bins)) } })
        .put("pickups", pickups).put("unlocks", unlocks)
        .put("pickupHours", pickupHours?.let { JSONArray(it) })
        .put("unlockHours", unlockHours?.let { JSONArray(it) })
        .put("coverageFrom", coverageFrom).put("coverageThrough", coverageThrough)
        .put("networks", networks).put("traffic", traffic.json()).put("wifi", wifi?.json()).put("mobile", mobile?.json())
        .put("networkThrough", networkThrough)
        .put("focus", JSONArray(focus.map { JSONObject().put("start", it.start).put("ms", it.ms) }))
    sessions?.let { items ->
        record.put("sessions", JSONArray(items.map {
            JSONObject().put("id", it.id).put("start", it.start).put("end", it.end).put("break", it.breakBefore)
        }))
    }
    networkHistory?.let { samples ->
        record.put("samples", JSONArray(samples.map {
            JSONObject().put("start", it.start).put("end", it.end).put("wifi", it.wifi?.json()).put("mobile", it.mobile?.json())
        }))
    }
    record
}

private fun JSONObject.decodeDay(): SavedDay {
    val date = LocalDate.parse(getString("date"))
    require(date.year in 1970..9999)
    val zone = ZoneId.of(getString("zone"))
    val start = date.start(zone)
    val end = date.plusDays(1).start(zone)
    val length = end - start
    fun time(name: String) = if (has(name)) getLong(name).also { require(it in start..end) } else null
    fun counts(name: String) = optJSONArray(name)?.longs(1_000_000)?.map { it.toInt() }
    fun count(name: String, bins: List<Int>?): Int? {
        val total = if (has(name)) getInt(name) else bins?.sum() ?: return null
        require(total in 0..1_000_000 && (bins == null || bins.sum() == total))
        return total
    }

    val apps = getJSONObject("apps").run { ids().associateWith { getLong(it).also { ms -> require(ms in 0..length) } } }
    require(apps.values.sum() <= length)
    val hours = getJSONArray("hours").longs(length)
    require(hours.sum() <= length)
    val appHours = getJSONObject("appHours").run {
        ids().associateWith { id -> getJSONArray(id).longs(length).also { require(it.sum() == apps[id]) } }
    }
    val sessionCounts = getJSONObject("sessionCounts").run {
        ids().associateWith { id -> getInt(id).also { require(id in apps && it in 0..1_000_000) } }
    }
    var cursor = start
    val sessions = optJSONArray("sessions")?.records()?.map {
        val id = it.getString("id")
        val a = it.getLong("start")
        val b = it.getLong("end")
        require(id in apps && a >= cursor && b > a && b <= end)
        cursor = b
        AppSession(id, a, b, it.getBoolean("break"))
    }
    cursor = start
    val samples = optJSONArray("samples")?.records()?.map {
        val a = it.getLong("start")
        val b = it.getLong("end")
        require(a >= cursor && b > a && b <= end)
        cursor = b
        NetworkSample(a, b, it.optJSONObject("wifi")?.traffic(), it.optJSONObject("mobile")?.traffic())
    }
    val focus = getJSONArray("focus").records().map {
        val begin = it.getLong("start")
        val ms = it.getLong("ms")
        require(begin > 0 && ms in 1..180 * MINUTE)
        FocusRow(begin, date.toString(), ms)
    }
    val wake = counts("pickupHours")
    val unlock = counts("unlockHours")
    val wifi = optJSONObject("wifi")?.traffic()
    val mobile = optJSONObject("mobile")?.traffic()
    val traffic = getJSONObject("traffic").traffic()
    val networks = getInt("networks")
    require(networks in 0..3)
    if (wifi != null || mobile != null) {
        require((networks and 1 != 0) == (wifi != null) && (networks and 2 != 0) == (mobile != null))
        require(listOfNotNull(wifi, mobile).combined() == traffic)
    }
    val day = Day(date, apps, hours, getInt("switches"), getLong("longest"), traffic, networks,
        sessions = sessions, appHours = appHours, sessionCounts = sessionCounts, zoneId = zone.id,
        pickups = count("pickups", wake), pickupHours = wake,
        unlocks = count("unlocks", unlock), unlockHours = unlock,
        coverageFrom = time("coverageFrom"), coverageThrough = time("coverageThrough"),
        wifi = wifi, mobile = mobile, networkHistory = samples, networkThrough = time("networkThrough"))
    require(day.switches >= 0 && day.longest in 0..length)
    require((day.coverageFrom ?: start) <= (day.coverageThrough ?: end))
    if (sessions != null) {
        val actual = day.withSessions(sessions)
        require(actual.apps == apps && actual.hours == hours && actual.appHours == appHours &&
            actual.sessionCounts == sessionCounts && actual.switches == day.switches && actual.longest == day.longest)
    }
    return SavedDay(day, focus)
}

internal fun writeArchive(output: OutputStream, days: Sequence<SavedDay>) {
    val writer = output.bufferedWriter()
    writer.write("""{"format":"$FORMAT","days":[""")
    days.forEachIndexed { index, item ->
        if (index != 0) writer.write(",")
        writer.newLine()
        writer.write(item.encode().toString())
    }
    writer.write("]}")
    writer.flush()
}

// Read one day at a time. Bound each record (including pathological single
// strings), recursion and the number of nodes before materializing JSON.
private class ArchiveInput(input: InputStream) : FilterInputStream(input) {
    var bytes = 0
    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
        val n = super.read(buffer, off, len)
        if (n > 0) bytes += n
        require(bytes <= 8 * 1024 * 1024)
        return n
    }
}

internal fun readArchive(input: InputStream, consume: (SavedDay) -> Unit) {
    val source = ArchiveInput(input)
    val reader = JsonReader(source.reader())
    var nodes = 0
    fun value(depth: Int): Any {
        require(depth <= 8 && ++nodes <= 300_000)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val obj = JSONObject()
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(!obj.has(key))
                    obj.put(key, value(depth + 1))
                }
                reader.endObject()
                obj
            }
            JsonToken.BEGIN_ARRAY -> {
                val array = JSONArray()
                reader.beginArray()
                while (reader.hasNext()) array.put(value(depth + 1))
                reader.endArray()
                array
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextLong()
            JsonToken.BOOLEAN -> reader.nextBoolean()
            else -> error("Invalid archive field")
        }
    }
    reader.beginObject()
    require(reader.nextName() == "format" && reader.nextString() == FORMAT && reader.nextName() == "days")
    reader.beginArray()
    var days = 0
    while (reader.hasNext()) {
        require(++days <= 100_000)
        nodes = 0
        source.bytes = 0
        consume((value(0) as JSONObject).decodeDay())
    }
    reader.endArray()
    reader.endObject()
    require(reader.peek() == JsonToken.END_DOCUMENT)
}
