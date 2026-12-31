package app.hyprtrack

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Callable

enum class Retention(val title: String, val description: String) {
    SMART("Smart storage", "Keep app sessions for three calendar months and network intervals for 30 days. Keep daily app totals and hourly screen time."),
    ALL("Keep everything", "Keep all recorded sessions, network intervals and summaries until you clear them."),
    PRIVATE("Last 3 months", "Permanently delete history older than three calendar months, including completed focus sessions.")
}

const val ARCHIVE = "#archive"

interface LocalHistory {
    fun days(from: LocalDate, through: LocalDate): List<Day>
}

private fun String.bins() = split(',').map { it.toLong() }
private fun String.counts() = split(',').map { it.toInt() }

// Retain the immutable query result for long ranges. Only single-day traffic
// charts, explicit exports and consumers of the sample list need decoded maps.
private class SampleSeries(private val rows: List<SampleRow>) : AbstractList<NetworkSample>() {
    override val size get() = rows.size
    override fun get(index: Int): NetworkSample {
        val row = rows[index]
        return NetworkSample(row.start, row.stop, row.wifi?.decodeTraffic(), row.mobile?.decodeTraffic())
    }
    override fun equals(other: Any?): Boolean = (other is SampleSeries && rows == other.rows) || super.equals(other)
    private val hash by lazy { super.hashCode() }
    override fun hashCode(): Int = hash
}

class Ledger(context: Context, name: String = "history.db") : Closeable, LocalHistory {
    private val db = Room.databaseBuilder(context.applicationContext, HistoryDatabase::class.java, name)
        .addMigrations(migrateV1).build()
    private val dao = db.history()
    override fun close() = db.close()
    private fun <T> transaction(block: () -> T): T = db.runInTransaction(Callable { block() })
    private fun bounds() = dao.bounds() ?: Bounds()
    fun floor() = bounds().floor
    internal fun deleted(date: LocalDate): Boolean = dao.rules(date.toString()).any { it.app.isEmpty() }
    internal fun zoneFor(date: LocalDate, fallback: ZoneId): ZoneId =
        dao.zone(date.toString())?.let { ZoneId.of(it) } ?: fallback
    fun excluded() = dao.rules("").filter { it.stop == Long.MAX_VALUE }.mapTo(mutableSetOf()) { it.app }

    fun years(): List<Int> = dao.dates().map { LocalDate.parse(it).year }.distinct().asReversed()

    fun observe(from: LocalDate, through: LocalDate): Flow<List<Day>> =
        dao.observe(from.toString(), through.toString()).map { days(from, through) }.flowOn(Dispatchers.IO)

    override fun days(from: LocalDate, through: LocalDate): List<Day> = transaction {
        val first = from.toString()
        val last = through.toString()
        if (through.toEpochDay() - from.toEpochDay() < 31) read(first, last)
        else dao.dates().filter { it in first..last }.chunked(31).flatMap { keys ->
            read(keys.first(), keys.last(), lazySamples = true)
        }
    }

    // The dashboard needs daily summaries, the last seven bedtime windows
    // (which can span midnight) and today's data for the widgets.
    internal fun snapshot(today: LocalDate): List<Day> = transaction {
        read(today.minusDays(61).toString(), today.toString(),
            sessionsFrom = today.minusDays(7).toString(), samplesFrom = today.toString())
    }

    private fun read(
        from: String, through: String, sessionsFrom: String = from, samplesFrom: String = from,
        lazySamples: Boolean = false
    ): List<Day> {
        val records = sortedMapOf<String, Day>()
        val byDay = dao.apps(from, through).groupBy { it.day }
        val intervals = dao.intervals(sessionsFrom, through).groupBy { it.day }
        val samples = dao.samples(samplesFrom, through).groupBy { it.day }
        for (row in dao.days(from, through)) {
            val key = row.day
            val entries = byDay[key].orEmpty()
            val apps = entries.filter { it.ms != null }
            val traffic = entries.filter { it.rx != null }.associate { it.app to Transfer(it.rx!!, it.tx!!) }
            val wifi = if (row.splitTraffic && row.networks and 1 != 0)
                entries.filter { it.wifiRx != null }.associate { it.app to Transfer(it.wifiRx!!, it.wifiTx!!) } else null
            val mobile = if (row.splitTraffic && row.networks and 2 != 0)
                entries.filter { it.mobileRx != null }.associate { it.app to Transfer(it.mobileRx!!, it.mobileTx!!) } else null
            val wakes = row.wakes?.counts()
            val unlocks = row.unlocks?.counts()
            records[key] = Day(
                date = LocalDate.parse(key), apps = apps.associate { it.app to it.ms!! },
                hours = if (row.hours.isEmpty()) List(24) { 0L } else row.hours.bins(),
                switches = row.switches, longest = row.longest, networks = row.networks,
                detailed = ARCHIVE !in traffic, traffic = traffic, wifi = wifi, mobile = mobile,
                appHours = apps.filter { it.hours != null }.associate { it.app to it.hours!!.bins() },
                sessionCounts = apps.filter { it.sessions != null }.associate { it.app to it.sessions!! },
                pickups = row.wakeCount, pickupHours = wakes, unlocks = row.unlockCount, unlockHours = unlocks,
                coverageFrom = row.coverageFrom, coverageThrough = row.coverageThrough,
                zoneId = row.zone ?: ZoneId.systemDefault().id,
                sessions = if (!row.hasSessions || key < sessionsFrom) null else intervals[key].orEmpty().map {
                    AppSession(it.app, it.start, it.stop, it.breakBefore)
                },
                networkThrough = row.networkThrough,
                networkHistory = if (!row.hasSamples || key < samplesFrom) null else {
                    val series = SampleSeries(samples[key].orEmpty())
                    if (lazySamples) series else series.toList()
                }
            )
        }
        for ((key, completed) in dao.completed(from, through).groupBy { it.day }) {
            records[key] = (records[key] ?: Day(LocalDate.parse(key))).copy(focusMs = completed.sumOf { it.ms })
        }
        return records.values.toList()
    }

    // Most refreshes only extend the last open session or append a sample.
    // Keep the unchanged prefix on disk, even on a day with many app switches.
    private fun <T> changedSuffix(
        old: List<T>, new: List<T>, start: (T) -> Long, deleteFrom: (Long) -> Unit
    ): List<T> {
        var i = 0
        while (i < old.size && i < new.size && old[i] == new[i]) i++
        if (i < old.size) deleteFrom(start(old[i]))
        return new.subList(i, new.size)
    }

    private fun save(day: Day, previous: Day? = null) {
        val key = day.date.toString()
        dao.setDay(DayRow(key, day.zoneId, day.hours.joinToString(","), day.switches, day.longest,
            day.networks, day.sessions != null, day.pickups, day.unlocks, day.pickupHours?.joinToString(","),
            day.unlockHours?.joinToString(","), day.coverageFrom, day.coverageThrough,
            day.wifi != null || day.mobile != null, day.networkHistory != null, day.networkThrough))
        dao.deleteApps(key)
        dao.insertApps((day.apps.keys + day.traffic.keys).map { id ->
            val traffic = day.traffic[id]
            val wifi = day.wifi?.get(id)
            val mobile = day.mobile?.get(id)
            AppTotalsRow(key, id, day.apps[id], day.appHours[id]?.joinToString(","), day.sessionCounts[id],
                traffic?.rx, traffic?.tx, wifi?.rx, wifi?.tx, mobile?.rx, mobile?.tx)
        })
        val intervals = changedSuffix(previous?.sessions.orEmpty(), day.sessions.orEmpty(), AppSession::start) {
            dao.deleteIntervals(key, it)
        }
        if (intervals.isNotEmpty()) dao.insertIntervals(intervals.map {
            IntervalRow(key, it.start, it.end, it.id, it.breakBefore)
        })
        val samples = changedSuffix(previous?.networkHistory.orEmpty(), day.networkHistory.orEmpty(), NetworkSample::start) {
            dao.deleteSamples(key, it)
        }
        if (samples.isNotEmpty()) dao.insertSamples(samples.map {
            SampleRow(key, it.start, it.end, it.wifi?.encodeTraffic(), it.mobile?.encodeTraffic())
        })
    }

    // Explicit local snapshots retain the v1 API. Android replays go through
    // reconcile(), which also checks the erase boundary and source coverage.
    fun replace(day: Day, network: NetworkDay?) = transaction {
        val key = day.date.toString()
        val rules = dao.rules(key)
        if (rules.none { it.app.isEmpty() }) {
            val previous = read(key, key).singleOrNull()
            save(day.withNetwork(previous, network).redacted(rules), previous)
        }
    }

    internal fun reconcile(day: Day, network: NetworkDay?): Boolean = transaction {
        val key = day.date.toString()
        val limits = bounds()
        val rules = dao.rules(key)
        if (key < limits.privateBefore || rules.any { it.app.isEmpty() }) return@transaction false
        val prior = read(key, key).singleOrNull()
        val fresh = day.redacted(rules)
        val usage = when {
            fresh.coverageFrom == null || fresh.coverageThrough == null || fresh.coverageFrom < limits.floor -> prior
            prior?.coverageFrom != null && (fresh.coverageFrom > prior.coverageFrom ||
                fresh.coverageThrough < (prior.coverageThrough ?: 0L)) -> prior
            prior != null && prior.coverageFrom == null && prior.total > fresh.total -> prior
            else -> fresh
        }
        val traffic = network?.takeIf { it.start >= limits.floor }
        if (usage == null && traffic == null) return@transaction false
        val base = usage ?: Day(day.date, zoneId = day.zoneId)
        val result = base.copy(focusMs = prior?.focusMs ?: 0).withNetwork(prior, traffic)
        val filtered = if (traffic == null) result else result.redacted(rules)
        if (prior != filtered) save(filtered, prior)
        traffic != null && filtered.networkThrough == traffic.end
    }

    fun addFocus(start: Long, date: LocalDate, ms: Long): Boolean = transaction {
        val key = date.toString()
        key >= bounds().privateBefore && dao.rules(key).none { it.app.isEmpty() } &&
            dao.addFocus(FocusRow(start, key, ms)) != -1L
    }

    fun deleteDay(date: LocalDate) = transaction {
        val key = date.toString()
        dao.redact(Redaction(key, ""))
        dao.deleteDay(key)
        dao.deleteApps(key)
        dao.deleteIntervals(key, Long.MIN_VALUE)
        dao.deleteSamples(key, Long.MIN_VALUE)
        dao.deleteFocus(key)
    }

    private fun remove(rule: Redaction) {
        dao.redact(rule)
        read(rule.day, rule.day).singleOrNull()?.let { save(it.redacted(listOf(rule)), it) }
    }

    fun deleteApp(date: LocalDate, id: String) = transaction {
        require(id.isNotBlank())
        remove(Redaction(date.toString(), id))
    }

    fun deleteSession(date: LocalDate, session: AppSession) = transaction {
        require(session.id.isNotBlank() && session.start > 0 && session.end > session.start)
        val key = date.toString()
        val prior = dao.rules(key).firstOrNull {
            it.day == key && it.app == session.id && it.start == session.start
        }
        remove(Redaction(key, session.id, session.start, maxOf(prior?.stop ?: 0L, session.end)))
    }

    fun setExcluded(id: String, excluded: Boolean, now: Long) = transaction {
        require(id.isNotBlank())
        if (excluded != (id in this.excluded())) {
            val rule = Redaction("", id, stop = if (excluded) Long.MAX_VALUE else now)
            dao.redact(rule)
            if (excluded) for (key in dao.datesFor(id)) {
                read(key, key).singleOrNull()?.let { save(it.redacted(listOf(rule)), it) }
            }
        }
    }

    fun maintain(mode: Retention, today: LocalDate) = transaction {
        val activity = today.minusMonths(3).toString()
        when (mode) {
            Retention.SMART -> {
                val network = today.minusDays(30).toString()
                dao.expireIntervals(activity)
                dao.summarizeIntervals(activity)
                dao.expireSamples(network)
                dao.summarizeSamples(network)
                // Only v1 combined counters use the previous 90-day archive
                // rule. New per-app transport totals survive compaction.
                val legacy = today.minusDays(90).toString()
                dao.archiveLegacy(legacy)
                dao.clearLegacy(legacy)
                dao.removeEmpty(legacy)
            }
            Retention.PRIVATE -> {
                val old = bounds()
                val cutoff = maxOf(activity, old.privateBefore)
                dao.setBounds(old.copy(privateBefore = cutoff))
                expire(cutoff)
            }
            Retention.ALL -> Unit
        }
    }

    private fun expire(before: String) {
        dao.expireDays(before)
        dao.expireApps(before)
        dao.expireIntervals(before)
        dao.expireSamples(before)
        dao.expireFocus(before)
        dao.expireRules(before)
    }

    fun erase(now: Long, reset: Boolean = false) = transaction {
        expire("~")
        dao.clearRules(reset)
        dao.setBounds(Bounds(floor = maxOf(now, floor())))
    }

    internal fun exportHistory(output: OutputStream): Int {
        val keys = dao.dates()
        writeArchive(output, keys.asSequence().map { key ->
            SavedDay(read(key, key).single(), dao.completed(key, key))
        })
        return keys.size
    }

    internal fun importHistory(input: InputStream, mode: Retention, today: LocalDate): Int = transaction {
        val present = dao.dates().toMutableSet()
        val boundary = bounds()
        var count = 0
        readArchive(input) { entry ->
            val day = entry.day
            val key = day.date.toString()
            require(day.date <= today.plusDays(1))
            if (day.date.start(ZoneId.of(day.zoneId)) < boundary.floor || key < boundary.privateBefore ||
                mode == Retention.PRIVATE && day.date < today.minusMonths(3)) return@readArchive
            val rules = dao.rules(key)
            if (rules.any { it.app.isEmpty() } || !present.add(key)) return@readArchive
            save(day.redacted(rules))
            entry.focus.filter { it.start >= boundary.floor }.forEach { dao.addFocus(it) }
            count++
        }
        maintain(mode, today)
        count
    }
}
