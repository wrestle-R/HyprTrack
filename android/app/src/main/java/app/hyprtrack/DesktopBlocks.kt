package app.hyprtrack

import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId

internal data class DesktopBlocks(val count: Int, val desktopMs: Long, val phoneMs: Long, val wakes: Int?)

// Both foreground timelines have one owner at a time. The union alone can't
// detect conflicting app assignments or a summary that lost an app.
private fun Day.foregroundSpans(): List<Span>? {
    val rows = sessions ?: return null
    if (rows.isEmpty()) return null
    val totals = mutableMapOf<String, Long>()
    var last = Long.MIN_VALUE
    val spans = rows.map {
        if (it.id.isBlank() || it.id == "desktop:#other" || it.start < last || it.start >= it.end) return null
        last = it.end
        totals[it.id] = (totals[it.id] ?: 0L) + it.duration
        Span(it.start, it.end)
    }
    return spans.takeIf { totals == apps }
}

private fun Day.coveredBlocks(from: Long, through: Long): List<Span> {
    val runs = mutableListOf<AppSession>()
    for (row in sessions.orEmpty()) {
        val last = runs.lastOrNull()
        if (!row.breakBefore && last != null && last.id == row.id && last.end == row.start) {
            runs[runs.lastIndex] = last.copy(end = row.end)
        } else runs.add(row)
    }
    // Check coverage after merging so a partly observed run can't become a
    // shorter block with an apparently complete phone reading.
    return runs.mapNotNull {
        if (it.duration >= 15 * MINUTE && it.start >= from && it.end <= through) Span(it.start, it.end)
        else null
    }
}

private fun Day.wakesInside(blocks: List<Span>, times: List<Long>, zone: ZoneId): Int? {
    val hours = pickupHours ?: return null
    if (pickups != null && pickups != times.size) return null
    val from = coverageFrom ?: return null
    val through = coverageThrough ?: return null
    val bins = MutableList(24) { 0 }
    var previous = Long.MIN_VALUE
    var index = 0
    var count = 0
    for (time in times) {
        if (time <= previous || time < from || time >= through) return null
        previous = time
        bins[Instant.ofEpochMilli(time).atZone(zone).hour]++
        while (index < blocks.size && blocks[index].end <= time) index++
        if (index < blocks.size && blocks[index].start <= time) count++
    }
    return count.takeIf { bins == hours }
}

internal fun desktopBlocks(
    phone: Day, desktop: Day, expected: Overlap, wakeTimes: List<Long>?
): DesktopBlocks? {
    val from = phone.coverageFrom ?: return null
    val through = phone.coverageThrough ?: return null
    val zone = try {
        ZoneId.of(phone.zoneId)
    } catch (_: DateTimeException) {
        return null
    }
    val local = phone.foregroundSpans() ?: return null
    val remote = desktop.foregroundSpans() ?: return null
    // The live timeline may have changed since Combined loaded. Reconcile
    // the entire day, including short sessions and time outside coverage.
    val hours = combinedSeries(listOf(phone), listOf(desktop), local, remote, zone, phone.date, phone.date)
        ?: return null
    val shared = hours.sumOf { it.simultaneous ?: return null }
    if (expected != Overlap(phone.total, desktop.total, shared, phone.total + desktop.total - shared)) return null

    val blocks = desktop.coveredBlocks(from, through)
    if (blocks.isEmpty()) return null
    val desktopMs = blocks.sumOf { it.end - it.start }
    val phoneMs = overlapOf(phone.total, desktopMs, local, blocks).simultaneous ?: return null
    return DesktopBlocks(blocks.size, desktopMs, phoneMs, wakeTimes?.let { phone.wakesInside(blocks, it, zone) })
}
