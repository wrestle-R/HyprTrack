package app.hyprtrack

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class LedgerV2Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "ledger-" + UUID.randomUUID() + ".db"
    private val zone = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.parse("2026-05-31")

    @After fun cleanup() {
        context.deleteDatabase(name)
        context.deleteDatabase("restored-$name")
    }

    private fun day(date: LocalDate): Day {
        val start = date.start(zone)
        return usage(date, zone, start + 75 * MINUTE, sequenceOf(
            Event(start, Change.WAKE), Event(start, Change.HIDDEN),
            Event(start, Change.OPEN, "reader"), Event(start + 55 * MINUTE, Change.OPEN, "maps"),
            Event(start + 70 * MINUTE, Change.SLEEP)))
    }

    private fun network(date: LocalDate): NetworkDay {
        val start = date.start(zone)
        val wifi = mapOf("reader" to Transfer(100, 10))
        val mobile = mapOf("maps" to Transfer(50, 5))
        return NetworkDay(3, wifi + mobile, wifi, mobile, start, start + 75 * MINUTE)
    }

    @Test fun upgradeFromRealV1SchemaKeepsMixedAppRowsFocusAndEraseBoundary() {
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE daily(day TEXT PRIMARY KEY, hours TEXT, switches INTEGER, longest INTEGER, networks INTEGER)")
            db.execSQL("CREATE TABLE usage(day TEXT, app TEXT, ms INTEGER, PRIMARY KEY(day,app)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE bytes(day TEXT, app TEXT, down INTEGER, up INTEGER, PRIMARY KEY(day,app)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE focus(start INTEGER PRIMARY KEY, day TEXT, ms INTEGER)")
            db.execSQL("CREATE INDEX focus_day ON focus(day)")
            db.execSQL("CREATE TABLE control(id INTEGER PRIMARY KEY, floor INTEGER NOT NULL)")
            db.execSQL("INSERT INTO control VALUES(1,1234)")
            val hours = List(24) { if (it == 12) 250L else 0L }.joinToString(",")
            db.execSQL("INSERT INTO daily VALUES(?,?,1,200,3)", arrayOf(today.toString(), hours))
            db.execSQL("INSERT INTO usage VALUES('$today','reader',200),('$today','offline',50)")
            db.execSQL("INSERT INTO bytes VALUES('$today','reader',7,8),('$today','background',9,10)")
            db.execSQL("INSERT INTO focus VALUES(5678,'$today',60000)")
            db.version = 1
        }
        repeat(2) {
            Ledger(context, name).use { ledger ->
                val saved = ledger.days(today, today).single()
                assertEquals(1234L, ledger.floor())
                assertEquals(250L, saved.hours[12])
                assertEquals(mapOf("reader" to 200L, "offline" to 50L), saved.apps)
                assertEquals(mapOf("reader" to Transfer(7,8), "background" to Transfer(9,10)), saved.traffic)
                assertEquals(MINUTE, saved.focusMs)
                assertNull(saved.sessions)
                assertNull(saved.pickups)
                assertNull(saved.wifi)
                assertNull(saved.networkHistory)
            }
        }
    }

    @Test fun smartUsesCalendarMonthsAndKeepsAppHoursAndTrafficAfterCompaction() {
        val recent = today.minusDays(30)
        val edge = today.minusMonths(3)
        val old = edge.minusDays(1)
        Ledger(context, name).use { ledger ->
            for (date in listOf(old, edge, recent)) ledger.replace(day(date), network(date))
            ledger.maintain(Retention.ALL, today)
            assertNotNull(ledger.days(old, old).single().networkHistory)
            repeat(2) { ledger.maintain(Retention.SMART, today) }
            val days = ledger.days(old, today)
            assertNull(days.first().sessions)
            assertNull(days.first().networkHistory)
            assertNotNull(days[1].sessions)
            assertNull(days[1].networkHistory)
            assertNotNull(days.last().networkHistory)
            assertEquals(165L, Report(listOf(days.first())).bytes.total)
            assertEquals(mapOf("reader" to 1, "maps" to 1), days.first().sessionCounts)
            assertEquals(10 * MINUTE, days.first().appHours.getValue("maps")[1])
            assertEquals(Transfer(50, 5), days.first().mobile!!["maps"])
            ledger.maintain(Retention.PRIVATE, today)
            ledger.maintain(Retention.ALL, today)
            ledger.reconcile(day(old), network(old))
            assertEquals(listOf(edge, recent), ledger.days(old, today).map { it.date })
        }
    }

    @Test fun deletedSessionsAppsAndDaysStayRemovedAfterReplayAndReopen() {
        val source = day(today)
        val network = network(today)
        val original = ByteArrayOutputStream()
        Ledger(context, name).use { ledger ->
            ledger.reconcile(source, network)
            ledger.exportHistory(original)
            ledger.deleteSession(today, source.sessions!!.last())
            ledger.reconcile(source, network)
            assertEquals(55 * MINUTE, ledger.days(today, today).single().total)
            ledger.deleteApp(today, "reader")
        }
        Ledger(context, name).use { ledger ->
            ledger.reconcile(source, network)
            val after = ledger.days(today, today).single()
            assertTrue(after.apps.isEmpty())
            assertFalse("reader" in after.traffic)
            assertTrue(after.networkHistory!!.single().wifi!!.isEmpty())
            ledger.deleteDay(today)
            ledger.reconcile(source, network)
            assertEquals(0, ledger.importHistory(original.toByteArray().inputStream(), Retention.ALL, today))
            assertTrue(ledger.days(today, today).isEmpty())
        }
    }

    @Test fun exclusionsAndEraseApplyToAndroidAndArchives() {
        val original = ByteArrayOutputStream()
        val start = today.start(zone)
        Ledger(context, name).use { ledger ->
            ledger.replace(day(today), network(today))
            ledger.exportHistory(original)
        }
        val bytes = original.toByteArray()
        Ledger(context, "restored-$name").use { ledger ->
            ledger.setExcluded("maps", true, start + 3 * MINUTE)
            assertEquals(1, ledger.importHistory(bytes.inputStream(), Retention.ALL, today))
            assertEquals(setOf("reader"), ledger.days(today, today).single().traffic.keys)
            ledger.setExcluded("maps", false, start + 65 * MINUTE)
            ledger.reconcile(day(today), network(today))
            val restored = ledger.days(today, today).single()
            assertEquals(5 * MINUTE, restored.apps["maps"])
            assertFalse("maps" in restored.traffic)
            ledger.erase(start + 80 * MINUTE)
            ledger.reconcile(day(today), network(today))
            assertEquals(0, ledger.importHistory(bytes.inputStream(), Retention.ALL, today))
            assertTrue(ledger.days(today, today).isEmpty())
        }
    }

    @Test fun archiveRoundTripIsAtomicRepeatableAndVisibleThroughFlow() {
        val stream = ByteArrayOutputStream()
        val expected = Ledger(context, name).use { ledger ->
            ledger.replace(day(today), network(today))
            ledger.addFocus(today.start(zone), today, MINUTE)
            assertEquals(1, ledger.exportHistory(stream))
            ledger.days(today, today)
        }
        val bytes = stream.toByteArray()
        Ledger(context, "restored-$name").use { ledger ->
            assertTrue(runCatching {
                ledger.importHistory(bytes.copyOf(bytes.size - 1).inputStream(), Retention.ALL, today)
            }.isFailure)
            assertTrue(ledger.days(today, today).isEmpty())
            assertEquals(1, ledger.importHistory(bytes.inputStream(), Retention.ALL, today))
            assertEquals(0, ledger.importHistory(bytes.inputStream(), Retention.ALL, today))
            assertEquals(expected, runBlocking { ledger.observe(today, today).first() })
        }
    }

    @Test fun leapYearReadPreservesIntervalsAndCoverageWhileDashboardReadsRecentDetail() {
        val start = LocalDate.parse("2024-01-01")
        val end = LocalDate.parse("2024-12-31")
        Ledger(context, name).use { ledger ->
            for (offset in 0L..365L) {
                val date = start.plusDays(offset)
                ledger.replace(day(date), network(date))
            }
            val year = runBlocking { ledger.observe(start, end).first() }
            assertEquals(366, year.size)
            assertEquals(start, year.first().date)
            assertEquals(end, year.last().date)
            assertEquals(366 * 70 * MINUTE, Report(year).total)
            assertEquals(366, Report(year).pickups)
            for (date in listOf(start, LocalDate.parse("2024-02-29"), end)) {
                val saved = year.single { it.date == date }
                assertEquals(day(date).sessions, saved.sessions)
                assertEquals(Transfer(50,5), saved.networkHistory!!.single().mobile!!["maps"])
            }
            val dashboard = ledger.snapshot(end)
            assertEquals(62, dashboard.size)
            assertNotNull(dashboard[dashboard.size - 8].sessions)
            assertEquals(year.last(), dashboard.last())
        }
    }
}
