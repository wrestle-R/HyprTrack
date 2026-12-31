package app.hyprtrack

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

const val MINUTE = 60_000L

data class AppSession(
    val id: String, val start: Long, val end: Long, val breakBefore: Boolean = false
) {
    val duration get() = end - start
}

data class NetworkSample(
    val start: Long, val end: Long,
    val wifi: Map<String, Transfer>?, val mobile: Map<String, Transfer>?
)

data class Day(
    val date: LocalDate,
    val apps: Map<String, Long> = emptyMap(),
    val hours: List<Long> = List(24) { 0L },
    val switches: Int = 0,
    val longest: Long = 0,
    val traffic: Map<String, Transfer> = emptyMap(),
    val networks: Int = 0,
    val focusMs: Long = 0,
    val detailed: Boolean = true,
    val sessions: List<AppSession>? = null,
    val appHours: Map<String, List<Long>> = emptyMap(),
    val sessionCounts: Map<String, Int> = emptyMap(),
    val pickups: Int? = null,
    val unlocks: Int? = null,
    val pickupHours: List<Int>? = null,
    val unlockHours: List<Int>? = null,
    val coverageFrom: Long? = null,
    val coverageThrough: Long? = null,
    val wifi: Map<String, Transfer>? = null,
    val mobile: Map<String, Transfer>? = null,
    val networkHistory: List<NetworkSample>? = null,
    val networkThrough: Long? = null,
    val zoneId: String = ZoneId.systemDefault().id
) {
    val total get() = apps.values.sum()
}

data class Transfer(val rx: Long = 0, val tx: Long = 0) {
    val total get() = rx + tx
    operator fun plus(other: Transfer) = Transfer(rx + other.rx, tx + other.tx)
}

internal fun Iterable<Map<String, Transfer>>.combined() = buildMap<String, Transfer> {
    for (map in this@combined) for ((id, item) in map) put(id, (get(id) ?: Transfer()) + item)
}

private fun List<Day>.transport(read: (Day) -> Map<String, Transfer>?): Transfer? =
    mapNotNull(read).takeIf { it.isNotEmpty() }?.fold(Transfer()) { sum, map ->
        map.values.fold(sum, Transfer::plus)
    }

data class Report(val days: List<Day>) {
    val total = days.sumOf { it.total }
    val active = days.count { it.total > 0 }
    val focused = days.sumOf { it.focusMs }
    val hours = List(24) { h -> days.sumOf { it.hours[h] } }
    val apps = buildMap<String, Long> {
        days.forEach { day -> day.apps.forEach { (id, time) -> put(id, (get(id) ?: 0L) + time) } }
    }.toList().sortedByDescending { it.second }
    val traffic = days.map { it.traffic }.combined().toList().sortedByDescending { it.second.total }
    val bytes = traffic.fold(Transfer()) { acc, (_, item) -> acc + item }
    val peak = hours.indices.maxBy { hours[it] }
    val pickups = days.mapNotNull { it.pickups }.reduceOrNull(Int::plus)
    val unlocks = days.mapNotNull { it.unlocks }.reduceOrNull(Int::plus)
    val wifi = days.transport { it.wifi }
    val mobile = days.transport { it.mobile }
    val sessionCounts = buildMap<String, Int> {
        for (day in days) for ((id, count) in day.sessionCounts) put(id, (get(id) ?: 0) + count)
    }
    val appHours by lazy {
        val result = mutableMapOf<String, MutableList<Long>>()
        for (day in days) for ((id, bins) in day.appHours) {
            val target = result.getOrPut(id) { MutableList(24) { 0L } }
            bins.forEachIndexed { h, ms -> target[h] += ms }
        }
        result.toMap<String, List<Long>>()
    }
    val streak: Int get() {
        var last: LocalDate? = null
        var best = 0
        var run = 0
        for (day in days.filter { it.total > 0 }.sortedBy { it.date }) {
            run = if (last?.plusDays(1) == day.date) run + 1 else 1
            last = day.date
            best = maxOf(best, run)
        }
        return best
    }
}

enum class Change { OPEN, CLOSE, LOCK, UNLOCK, RESET, WAKE, SLEEP, GUARD, HIDDEN, SHUTDOWN, STARTUP }
data class Event(val time: Long, val change: Change, val id: String = "", val activity: String = "")

fun LocalDate.start(zone: ZoneId) = atStartOfDay(zone).toInstant().toEpochMilli()

// The same reducer is used when deleting intervals or clipping a replay.
internal fun Day.withSessions(intervals: List<AppSession>): Day {
    val zone = ZoneId.of(zoneId)
    val bins = mutableMapOf<String, MutableList<Long>>()
    val hours = MutableList(24) { 0L }
    var switches = 0
    var previous: AppSession? = null
    for (session in intervals) {
        val prior = previous
        if (!session.breakBefore && prior != null && prior.id != session.id &&
            session.start - prior.end <= 5 * MINUTE) switches++
        previous = session
        val app = bins.getOrPut(session.id) { MutableList(24) { 0L } }
        var cursor = session.start
        while (cursor < session.end) {
            val instant = Instant.ofEpochMilli(cursor)
            val local = instant.atZone(zone)
            val hourEnd = local.toLocalDateTime().truncatedTo(ChronoUnit.HOURS)
                .plusHours(1).toInstant(local.offset).toEpochMilli()
            // A half-hour offset change can also split a clock hour.
            val transition = zone.rules.nextTransition(instant)?.instant?.toEpochMilli() ?: Long.MAX_VALUE
            val next = minOf(session.end, hourEnd, transition)
            app[local.hour] += next - cursor
            hours[local.hour] += next - cursor
            cursor = next
        }
    }
    return copy(apps = bins.mapValues { it.value.sum() }, hours = hours, switches = switches,
        longest = intervals.maxOfOrNull { it.duration } ?: 0L, sessions = intervals,
        sessionCounts = intervals.groupingBy { it.id }.eachCount(), appHours = bins)
}

// Latest resumed activity owns the interval. A paused picture-in-picture window
// no longer owns time. Another still-resumed split window can regain ownership.
fun usage(date: LocalDate, zone: ZoneId, until: Long, events: Sequence<Event>, floor: Long = 0,
          onWake: ((Long) -> Unit)? = null): Day {
    val start = maxOf(date.start(zone), floor)
    val end = minOf(until, date.plusDays(1).start(zone))
    val active = linkedSetOf<Pair<String, String>>()
    val sessions = mutableListOf<AppSession>()
    val wakes = MutableList(24) { 0 }
    val unlocks = MutableList(24) { 0 }
    var interactive: Boolean? = null
    var guarded: Boolean? = null
    var screenEvents = false
    var guardEvents = false
    var stopped = false
    var locked = false
    var owner: String? = null
    var since = start
    var coverage: Long? = null
    var interrupted = false

    fun assign(next: String?, at: Long) {
        if (owner == next) return
        val id = owner
        if (id != null && since < at) {
            val last = sessions.lastOrNull()
            if (!interrupted && last?.id == id && last.end == since) {
                // A pause and resume at the same timestamp can just be a
                // transition between two activities in the same package.
                sessions[sessions.lastIndex] = last.copy(end = at)
            } else sessions += AppSession(id, since, at, interrupted)
            interrupted = false
        }
        owner = next
        since = maxOf(start, at)
    }

    fun count(at: Long, bins: MutableList<Int>) {
        if (at >= start) bins[Instant.ofEpochMilli(at).atZone(zone).hour]++
    }

    for (e in events) {
        if (e.time >= end) break
        if (e.time < floor) continue
        if (coverage == null) coverage = maxOf(start, e.time)
        if (stopped && e.change != Change.STARTUP) continue
        when (e.change) {
            Change.OPEN -> if (!locked && interactive != false && e.id.isNotBlank()) {
                val key = e.id to e.activity
                active.remove(key)
                active.add(key)
            }
            Change.CLOSE -> if (e.activity.isEmpty()) active.removeAll { it.first == e.id }
                else active.remove(e.id to e.activity)
            Change.WAKE -> {
                screenEvents = true
                if (interactive != true && e.time >= start) {
                    count(e.time, wakes)
                    onWake?.invoke(e.time)
                }
                interactive = true
            }
            Change.HIDDEN -> {
                guardEvents = true
                if (guarded != false) count(e.time, unlocks)
                guarded = false
            }
            Change.UNLOCK -> locked = false
            Change.SLEEP, Change.GUARD, Change.LOCK, Change.RESET, Change.SHUTDOWN, Change.STARTUP -> {
                // A startup without a recorded shutdown has no trustworthy end.
                if (e.change == Change.STARTUP) owner = null
                assign(null, e.time)
                active.clear()
                interrupted = true
                when (e.change) {
                    Change.SLEEP -> { screenEvents = true; interactive = false }
                    Change.GUARD -> { guardEvents = true; guarded = true }
                    Change.LOCK -> locked = true
                    else -> {
                        interactive = null
                        guarded = null
                        locked = false
                        stopped = e.change == Change.SHUTDOWN
                    }
                }
            }
        }
        if (!locked && interactive != false && guarded != true) assign(active.lastOrNull()?.first, e.time)
    }
    assign(null, end)
    return Day(date, zoneId = zone.id, coverageFrom = coverage, coverageThrough = coverage?.let { end },
        pickups = wakes.sum().takeIf { screenEvents }, pickupHours = wakes.takeIf { screenEvents },
        unlocks = unlocks.sum().takeIf { guardEvents }, unlockHours = unlocks.takeIf { guardEvents }
    ).let { if (coverage == null) it else it.withSessions(sessions) }
}
