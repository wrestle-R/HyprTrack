package app.hyprtrack

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

const val MINUTE = 60_000L

data class Day(
    val date: LocalDate,
    val apps: Map<String, Long> = emptyMap(),
    val hours: List<Long> = List(24) { 0L },
    val switches: Int = 0,
    val longest: Long = 0,
    val traffic: Map<String, Transfer> = emptyMap(),
    val networks: Int = 0,
    val focusMs: Long = 0,
    val detailed: Boolean = true
) {
    val total get() = apps.values.sum()
}

data class Transfer(val rx: Long = 0, val tx: Long = 0) {
    val total get() = rx + tx
    operator fun plus(other: Transfer) = Transfer(rx + other.rx, tx + other.tx)
}

data class Report(val days: List<Day>) {
    val total = days.sumOf { it.total }
    val active = days.count { it.total > 0 }
    val focused = days.sumOf { it.focusMs }
    val hours = List(24) { h -> days.sumOf { it.hours[h] } }
    val apps = buildMap<String, Long> {
        days.forEach { day -> day.apps.forEach { (id, time) -> put(id, (get(id) ?: 0L) + time) } }
    }.toList().sortedByDescending { it.second }
    val traffic = buildMap<String, Transfer> {
        days.forEach { day -> day.traffic.forEach { (id, t) -> put(id, (get(id) ?: Transfer()) + t) } }
    }.toList().sortedByDescending { it.second.total }
    val bytes = traffic.fold(Transfer()) { acc, (_, item) -> acc + item }
    val peak = hours.indices.maxBy { hours[it] }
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

enum class Change { OPEN, CLOSE, LOCK, UNLOCK, RESET }
data class Event(val time: Long, val change: Change, val id: String = "", val activity: String = "")

fun LocalDate.start(zone: ZoneId) = atStartOfDay(zone).toInstant().toEpochMilli()

// Charge each millisecond to at most one app, even in split screen.
// Boundaries use elapsed time and local clock labels, including repeated hours.
fun usage(date: LocalDate, zone: ZoneId, until: Long, events: Sequence<Event>): Day {
    val start = date.start(zone)
    val end = minOf(until, date.plusDays(1).start(zone))
    val apps = mutableMapOf<String, Long>()
    val hours = MutableList(24) { 0L }
    var owner: Event? = null
    var previous: String? = null
    var lastEnd = Long.MIN_VALUE
    var switches = 0
    var longest = 0L
    var locked = false

    fun close(at: Long) {
        val session = owner ?: return
        owner = null
        var cursor = maxOf(session.time, start)
        val stop = minOf(at, end)
        if (stop <= cursor) return
        val duration = stop - cursor
        if (previous != null && previous != session.id && lastEnd >= cursor - 5 * MINUTE) switches++
        previous = session.id
        lastEnd = stop
        apps[session.id] = (apps[session.id] ?: 0) + duration
        longest = maxOf(longest, duration)
        while (cursor < stop) {
            val local = Instant.ofEpochMilli(cursor).atZone(zone)
            val next = minOf(stop, local.withMinute(0).withSecond(0).withNano(0)
                .plusHours(1).toInstant().toEpochMilli().coerceAtLeast(cursor + 1))
            hours[local.hour] += next - cursor
            cursor = next
        }
    }

    for (e in events) {
        if (e.time >= end) break
        when (e.change) {
            Change.OPEN -> if (!locked && e.id.isNotBlank()) {
                if (owner?.id != e.id) {
                    close(e.time)
                    owner = e
                } else owner = owner?.copy(activity = e.activity)
            }
            Change.CLOSE -> if (owner?.id == e.id &&
                (e.activity.isEmpty() || owner?.activity == e.activity)) close(e.time)
            Change.LOCK, Change.RESET -> {
                close(e.time)
                previous = null
                locked = e.change == Change.LOCK
            }
            Change.UNLOCK -> locked = false
        }
    }
    close(end)
    return Day(date, apps, hours, switches, longest)
}
