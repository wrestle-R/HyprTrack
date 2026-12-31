package app.hyprtrack

import java.time.ZoneId

data class NetworkDay(
    val sources: Int, val apps: Map<String, Transfer>,
    val wifi: Map<String, Transfer>? = null, val mobile: Map<String, Transfer>? = null,
    val start: Long = 0, val end: Long = 0
)

private fun deltas(now: Map<String, Transfer>?, old: Map<String, Transfer>?): Map<String, Transfer>? {
    if (now == null) return null
    return buildMap {
        for ((key, value) in now) {
            val prior = old?.get(key) ?: Transfer()
            val bytes = Transfer(value.rx - prior.rx, value.tx - prior.tx)
            if (bytes.total > 0) put(key, bytes)
        }
    }
}

private fun revised(now: Map<String, Transfer>?, old: Map<String, Transfer>?) =
    (now == null) != (old == null) || old.orEmpty().any { (id, t) ->
        val newer = now?.get(id) ?: Transfer()
        newer.rx < t.rx || newer.tx < t.tx
    }

// Two Android queries per day, not per app/hour. A delayed counter correction
// replaces the affected series with one measured interval rather than inventing
// negative traffic or spreading it evenly across unobserved hours.
internal fun Day.withNetwork(prior: Day?, network: NetworkDay?): Day {
    if (network == null || prior != null && network.sources and prior.networks != prior.networks) {
        val saved = prior ?: return this
        return copy(traffic = saved.traffic, networks = saved.networks, detailed = saved.detailed,
            wifi = saved.wifi, mobile = saved.mobile, networkHistory = saved.networkHistory,
            networkThrough = saved.networkThrough)
    }
    val old = prior?.networkHistory.orEmpty()
    val last = old.lastOrNull()
    val reset = last == null || last.end >= network.end || old.first().start != network.start ||
        revised(network.wifi, prior?.wifi) || revised(network.mobile, prior?.mobile)
    val samples = when {
        network.end <= network.start -> null
        reset -> if (last?.end == network.end && prior?.wifi == network.wifi && prior?.mobile == network.mobile)
            old else listOf(NetworkSample(network.start, network.end, network.wifi, network.mobile))
        else -> {
            val wifiDelta = deltas(network.wifi, prior?.wifi)
            val mobileDelta = deltas(network.mobile, prior?.mobile)
            val tail = requireNotNull(last)
            // Repeated manual refreshes in one 15 minute window share a row.
            if (network.end - tail.start <= 15 * MINUTE) {
                old.dropLast(1) + NetworkSample(tail.start, network.end,
                    wifiDelta?.let { listOfNotNull(tail.wifi, it).combined() },
                    mobileDelta?.let { listOfNotNull(tail.mobile, it).combined() })
            } else old + NetworkSample(tail.end, network.end, wifiDelta, mobileDelta)
        }
    }
    return copy(traffic = network.apps, networks = network.sources, detailed = ARCHIVE !in network.apps,
        wifi = network.wifi, mobile = network.mobile, networkHistory = samples,
        networkThrough = network.end.takeIf { it > network.start })
}

private fun AppSession.except(rule: Redaction): List<AppSession> {
    if (end <= rule.start || rule.stop <= start) return listOf(this)
    return buildList {
        if (start < rule.start) add(copy(end = rule.start))
        if (end > rule.stop) add(copy(start = rule.stop, breakBefore = true))
    }
}

internal fun Day.redacted(rules: List<Redaction>): Day {
    if (rules.isEmpty()) return this
    val midnight = date.start(ZoneId.of(zoneId))
    val applicable = rules.filter { it.stop > midnight && it.app.isNotEmpty() }
    if (applicable.isEmpty()) return this
    val blocked = applicable.filter { it.start == 0L }.mapTo(hashSetOf()) { it.app }
    val result = if (sessions != null) {
        val byApp = applicable.groupBy { it.app }
        var interrupted = false
        val retained = buildList<AppSession> {
            for (item in sessions) {
                val parts = byApp[item.id].orEmpty().fold(listOf(item)) { slices, rule ->
                    slices.flatMap { it.except(rule) }
                }
                for (part in parts) {
                    add(if (interrupted) part.copy(breakBefore = true) else part)
                    interrupted = false
                }
                if (parts.lastOrNull()?.end != item.end) interrupted = true
            }
        }
        if (retained == sessions) this else withSessions(retained)
    } else {
        // A summary cannot isolate part of a deleted interval. Suppress that
        // app on replay. Never leave its time behind in the hourly chart.
        val removed = applicable.map { it.app }.intersect(apps.keys)
        if (removed.isEmpty()) this else {
            val remaining = appHours - removed
            copy(apps = apps - removed, hours = List(24) { h -> remaining.values.sumOf { it[h] } },
                appHours = remaining, sessionCounts = sessionCounts - removed, switches = 0, longest = 0L)
        }
    }
    if (blocked.isEmpty()) return result
    return result.copy(traffic = traffic - blocked, wifi = wifi?.minus(blocked), mobile = mobile?.minus(blocked),
        networkHistory = networkHistory?.map { sample ->
            sample.copy(wifi = sample.wifi?.minus(blocked), mobile = sample.mobile?.minus(blocked))
        })
}
