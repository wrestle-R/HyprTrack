package app.hyprtrack

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate

enum class Retention(val title: String, val description: String) {
    SMART("Smart storage", "After 90 days keep daily totals for data use instead of individual apps. Keep screen time and focus trends."),
    ALL("Keep all summaries", "Keep daily app and data totals until you clear them."),
    PRIVATE("Last 3 months", "Delete older summaries and completed focus sessions permanently.")
}

// A future, separately authorized sync layer can exchange versioned daily
// snapshots keyed by device and date. No wire format or transport is installed.
interface LocalHistory {
    fun days(from: LocalDate, through: LocalDate): List<Day>
}

class Ledger(context: Context, name: String = "history.db") : SQLiteOpenHelper(context, name, null, 1), LocalHistory {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE daily(day TEXT PRIMARY KEY, hours TEXT, switches INTEGER, longest INTEGER, networks INTEGER)")
        db.execSQL("CREATE TABLE usage(day TEXT, app TEXT, ms INTEGER, PRIMARY KEY(day,app)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE bytes(day TEXT, app TEXT, down INTEGER, up INTEGER, PRIMARY KEY(day,app)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE focus(start INTEGER PRIMARY KEY, day TEXT, ms INTEGER)")
        db.execSQL("CREATE INDEX focus_day ON focus(day)")
        db.execSQL("CREATE TABLE control(id INTEGER PRIMARY KEY, floor INTEGER NOT NULL)")
        db.execSQL("INSERT INTO control VALUES(1,0)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = error("Unknown schema $old to $new")

    private inline fun transaction(block: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try { db.block(); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }
    fun floor(): Long = readableDatabase.rawQuery("SELECT floor FROM control WHERE id=1", null)
        .use { it.moveToFirst(); it.getLong(0) }

    // Each import is a complete snapshot for a day. A failed Android query
    // leaves the previous snapshot intact. There is no raw event log.
    fun replace(day: Day, network: NetworkDay?) = transaction {
        val key = day.date.toString()
        execSQL("INSERT OR IGNORE INTO daily(day,networks) VALUES(?,0)", arrayOf(key))
        val fields = ContentValues().apply {
            put("hours", day.hours.joinToString(","))
            put("switches", day.switches)
            put("longest", day.longest)
            network?.let { put("networks", it.sources) }
        }
        update("daily", fields, "day=?", arrayOf(key))
        delete("usage", "day=?", arrayOf(key))
        day.apps.forEach { (id, time) ->
            execSQL("INSERT INTO usage VALUES(?,?,?)", arrayOf<Any>(key, id, time))
        }
        if (network != null) {
            delete("bytes", "day=?", arrayOf(key))
            network.apps.forEach { (id, item) ->
                execSQL("INSERT INTO bytes VALUES(?,?,?,?)", arrayOf<Any>(key, id, item.rx, item.tx))
            }
        }
    }

    fun addFocus(start: Long, date: LocalDate, ms: Long) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO focus VALUES(?,?,?)", arrayOf<Any>(start, date.toString(), ms))
    }

    fun years(): List<Int> = readableDatabase.rawQuery(
        """SELECT substr(day,1,4) AS year FROM usage
           UNION SELECT substr(day,1,4) FROM focus ORDER BY year DESC""", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getInt(0)) } }

    override fun days(from: LocalDate, through: LocalDate): List<Day> {
        val args = arrayOf(from.toString(), through.toString())
        val db = readableDatabase
        val records = sortedMapOf<LocalDate, Day>()
        val times = mutableMapOf<LocalDate, MutableMap<String, Long>>()
        val bytes = mutableMapOf<LocalDate, MutableMap<String, Transfer>>()
        db.rawQuery("SELECT day,hours,switches,longest,networks FROM daily WHERE day BETWEEN ? AND ?", args).use { c ->
            while (c.moveToNext()) {
                val date = LocalDate.parse(c.getString(0))
                records[date] = Day(date, hours = c.getString(1).split(',').map { it.toLong() },
                    switches = c.getInt(2), longest = c.getLong(3), networks = c.getInt(4))
            }
        }
        db.rawQuery("SELECT day,app,ms FROM usage WHERE day BETWEEN ? AND ?", args).use { c ->
            while (c.moveToNext()) times.getOrPut(LocalDate.parse(c.getString(0))) { mutableMapOf() }[c.getString(1)] = c.getLong(2)
        }
        db.rawQuery("SELECT day,app,down,up FROM bytes WHERE day BETWEEN ? AND ?", args).use { c ->
            while (c.moveToNext()) bytes.getOrPut(LocalDate.parse(c.getString(0))) { mutableMapOf() }[c.getString(1)] =
                Transfer(c.getLong(2), c.getLong(3))
        }
        db.rawQuery("SELECT day,SUM(ms) FROM focus WHERE day BETWEEN ? AND ? GROUP BY day", args).use { c ->
            while (c.moveToNext()) {
                val date = LocalDate.parse(c.getString(0))
                records[date] = (records[date] ?: Day(date)).copy(focusMs = c.getLong(1))
            }
        }
        return records.map { (date, day) ->
            val traffic = bytes[date].orEmpty()
            day.copy(apps = times[date].orEmpty(), traffic = traffic, detailed = ARCHIVE !in traffic)
        }
    }

    fun maintain(mode: Retention, today: LocalDate) = transaction {
        when (mode) {
            Retention.SMART -> {
                val threshold = today.minusDays(90).toString()
                execSQL("""INSERT OR REPLACE INTO bytes
                    SELECT day,?,SUM(down),SUM(up) FROM bytes WHERE day<? AND app<>? GROUP BY day""",
                    arrayOf(ARCHIVE, threshold, ARCHIVE))
                execSQL("DELETE FROM bytes WHERE day<? AND app<>?", arrayOf(threshold, ARCHIVE))
            }
            Retention.PRIVATE -> listOf("daily","usage","bytes","focus").forEach { table ->
                delete(table, "day<?", arrayOf(today.minusMonths(3).toString()))
            }
            Retention.ALL -> Unit
        }
    }

    fun erase(now: Long) = transaction {
        listOf("daily","usage","bytes","focus").forEach { delete(it, null, null) }
        execSQL("UPDATE control SET floor=? WHERE id=1", arrayOf(now))
    }
}

const val ARCHIVE = "#archive"
data class NetworkDay(val sources: Int, val apps: Map<String, Transfer>)
