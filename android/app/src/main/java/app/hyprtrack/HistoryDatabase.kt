package app.hyprtrack

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "days")
internal data class DayRow(
    @PrimaryKey val day: String,
    val zone: String?,
    val hours: String,
    val switches: Int,
    val longest: Long,
    val networks: Int,
    val hasSessions: Boolean,
    val wakeCount: Int?,
    val unlockCount: Int?,
    val wakes: String?,
    val unlocks: String?,
    val coverageFrom: Long?,
    val coverageThrough: Long?,
    val splitTraffic: Boolean,
    val hasSamples: Boolean,
    val networkThrough: Long?
)

@Entity(tableName = "app_totals", primaryKeys = ["day", "app"], indices = [Index("app")])
internal data class AppTotalsRow(
    val day: String, val app: String, val ms: Long?, val hours: String?, val sessions: Int?,
    val rx: Long?, val tx: Long?, val wifiRx: Long?, val wifiTx: Long?, val mobileRx: Long?, val mobileTx: Long?
)

@Entity(tableName = "intervals", primaryKeys = ["day", "start"])
internal data class IntervalRow(
    val day: String, val start: Long, val stop: Long, val app: String, val breakBefore: Boolean
)

// Each sample is the observed change between two network snapshots, never a
// copy of the whole cumulative series. Daily transport totals live in app_totals.
@Entity(tableName = "samples", primaryKeys = ["day", "start", "stop"])
internal data class SampleRow(
    val day: String, val start: Long, val stop: Long, val wifi: String?, val mobile: String?
)

@Entity(tableName = "completed", indices = [Index("day")])
internal data class FocusRow(@PrimaryKey val start: Long, val day: String, val ms: Long)

@Entity(tableName = "bounds")
internal data class Bounds(@PrimaryKey val id: Int = 1, val floor: Long = 0, val privateBefore: String = "")

// An empty date applies to all days. An empty package applies to the whole day.
@Entity(tableName = "redactions", primaryKeys = ["day", "app", "start"])
internal data class Redaction(val day: String, val app: String, val start: Long = 0, val stop: Long = Long.MAX_VALUE)

@Dao
internal interface HistoryDao {
    @Query("SELECT zone FROM days WHERE day=:day") fun zone(day: String): String?
    @Query("SELECT * FROM days WHERE day BETWEEN :from AND :through ORDER BY day")
    fun days(from: String, through: String): List<DayRow>
    @Query("SELECT * FROM app_totals WHERE day BETWEEN :from AND :through")
    fun apps(from: String, through: String): List<AppTotalsRow>
    @Query("SELECT * FROM intervals WHERE day BETWEEN :from AND :through ORDER BY day,start")
    fun intervals(from: String, through: String): List<IntervalRow>
    @Query("SELECT * FROM samples WHERE day BETWEEN :from AND :through ORDER BY day,start,stop")
    fun samples(from: String, through: String): List<SampleRow>
    @Query("SELECT * FROM completed WHERE day BETWEEN :from AND :through ORDER BY day,start")
    fun completed(from: String, through: String): List<FocusRow>
    @Query("SELECT day FROM days WHERE day BETWEEN :from AND :through UNION SELECT day FROM completed WHERE day BETWEEN :from AND :through")
    fun observe(from: String, through: String): Flow<List<String>>
    @Query("SELECT day FROM days UNION SELECT day FROM completed ORDER BY day")
    fun dates(): List<String>
    @Query("SELECT day FROM app_totals WHERE app=:app")
    fun datesFor(app: String): List<String>
    @Query("SELECT * FROM redactions WHERE day='' OR day=:day")
    fun rules(day: String): List<Redaction>
    @Query("SELECT * FROM bounds WHERE id=1")
    fun bounds(): Bounds?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun setBounds(row: Bounds)
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun redact(row: Redaction)
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun setDay(row: DayRow)
    @Insert fun insertApps(rows: List<AppTotalsRow>)
    @Insert fun insertIntervals(rows: List<IntervalRow>)
    @Insert fun insertSamples(rows: List<SampleRow>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun addFocus(row: FocusRow): Long

    @Query("DELETE FROM days WHERE day=:day") fun deleteDay(day: String)
    @Query("DELETE FROM app_totals WHERE day=:day") fun deleteApps(day: String)
    @Query("DELETE FROM intervals WHERE day=:day AND start>=:since") fun deleteIntervals(day: String, since: Long)
    @Query("DELETE FROM samples WHERE day=:day AND start>=:since") fun deleteSamples(day: String, since: Long)
    @Query("DELETE FROM completed WHERE day=:day") fun deleteFocus(day: String)
    @Query("DELETE FROM intervals WHERE day<:before") fun expireIntervals(before: String)
    @Query("DELETE FROM samples WHERE day<:before") fun expireSamples(before: String)
    @Query("DELETE FROM app_totals WHERE day<:before") fun expireApps(before: String)
    @Query("DELETE FROM days WHERE day<:before") fun expireDays(before: String)
    @Query("DELETE FROM completed WHERE day<:before") fun expireFocus(before: String)
    @Query("DELETE FROM redactions WHERE :allRules OR day<>'' OR stop<9223372036854775807") fun clearRules(allRules: Boolean)
    @Query("DELETE FROM redactions WHERE day<>'' AND day<:before") fun expireRules(before: String)
    @Query("UPDATE days SET hasSessions=0 WHERE day<:before AND hasSessions=1")
    fun summarizeIntervals(before: String)
    @Query("UPDATE days SET hasSamples=0 WHERE day<:before AND hasSamples=1")
    fun summarizeSamples(before: String)

    // Only the old combined counters lack a transport breakdown.
    @Query("""INSERT OR REPLACE INTO app_totals(day,app,rx,tx)
        SELECT day,'#archive',SUM(rx),SUM(tx) FROM app_totals
        WHERE day<:before AND day IN (SELECT day FROM days WHERE splitTraffic=0)
        AND app<>'#archive' AND rx IS NOT NULL GROUP BY day""")
    fun archiveLegacy(before: String)
    @Query("""UPDATE app_totals SET rx=NULL,tx=NULL WHERE day<:before AND app<>'#archive'
        AND rx IS NOT NULL AND day IN (SELECT day FROM days WHERE splitTraffic=0)""")
    fun clearLegacy(before: String)
    @Query("DELETE FROM app_totals WHERE day<:before AND ms IS NULL AND rx IS NULL")
    fun removeEmpty(before: String)
}

@Database(
    entities = [DayRow::class, AppTotalsRow::class, IntervalRow::class, SampleRow::class,
        FocusRow::class, Bounds::class, Redaction::class],
    version = 2, exportSchema = true
)
internal abstract class HistoryDatabase : RoomDatabase() {
    abstract fun history(): HistoryDao
}

// v1 used SQLiteOpenHelper and nullable primary keys. Rebuild into Room's
// schema in the upgrade transaction, copying all v1 fields before any drop.
internal val migrateV1 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) = with(db) {
        execSQL("""CREATE TABLE days(day TEXT NOT NULL PRIMARY KEY, zone TEXT, hours TEXT NOT NULL,
            switches INTEGER NOT NULL, longest INTEGER NOT NULL, networks INTEGER NOT NULL,
            hasSessions INTEGER NOT NULL, wakeCount INTEGER, unlockCount INTEGER, wakes TEXT, unlocks TEXT,
            coverageFrom INTEGER, coverageThrough INTEGER,
            splitTraffic INTEGER NOT NULL, hasSamples INTEGER NOT NULL, networkThrough INTEGER)""")
        execSQL("""CREATE TABLE app_totals(day TEXT NOT NULL, app TEXT NOT NULL, ms INTEGER, hours TEXT,
            sessions INTEGER, rx INTEGER, tx INTEGER, wifiRx INTEGER, wifiTx INTEGER,
            mobileRx INTEGER, mobileTx INTEGER, PRIMARY KEY(day,app))""")
        execSQL("CREATE INDEX index_app_totals_app ON app_totals(app)")
        execSQL("""CREATE TABLE intervals(day TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL,
            app TEXT NOT NULL, breakBefore INTEGER NOT NULL, PRIMARY KEY(day,start))""")
        execSQL("""CREATE TABLE samples(day TEXT NOT NULL, start INTEGER NOT NULL, stop INTEGER NOT NULL,
            wifi TEXT, mobile TEXT, PRIMARY KEY(day,start,stop))""")
        execSQL("CREATE TABLE completed(start INTEGER NOT NULL PRIMARY KEY, day TEXT NOT NULL, ms INTEGER NOT NULL)")
        execSQL("CREATE INDEX index_completed_day ON completed(day)")
        execSQL("CREATE TABLE bounds(id INTEGER NOT NULL PRIMARY KEY, floor INTEGER NOT NULL, privateBefore TEXT NOT NULL)")
        execSQL("""CREATE TABLE redactions(day TEXT NOT NULL, app TEXT NOT NULL, start INTEGER NOT NULL,
            stop INTEGER NOT NULL, PRIMARY KEY(day,app,start))""")
        execSQL("""INSERT INTO days(day,hours,switches,longest,networks,hasSessions,splitTraffic,hasSamples)
            SELECT day,coalesce(hours,''),coalesce(switches,0),coalesce(longest,0),coalesce(networks,0),0,0,0 FROM daily""")
        execSQL("""INSERT INTO app_totals(day,app,ms,rx,tx)
            SELECT day,app,usage.ms,bytes.down,bytes.up FROM usage LEFT JOIN bytes USING(day,app)""")
        execSQL("INSERT OR IGNORE INTO app_totals(day,app,rx,tx) SELECT day,app,down,up FROM bytes")
        execSQL("INSERT INTO completed SELECT start,day,ms FROM focus")
        execSQL("INSERT INTO bounds SELECT id,floor,'' FROM control")
        for (table in listOf("daily", "usage", "bytes", "focus", "control")) execSQL("DROP TABLE $table")
    }
}
