package app.hyprtrack

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class HistoryTest {
    @Test fun clearAndResetRespectEachArchivedDayStart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val date = LocalDate.of(2026, 6, 1)
        val noon = java.time.Instant.parse("2026-06-01T12:00:00Z").toEpochMilli()
        for (reset in listOf(false, true)) for (zone in listOf("UTC", "Pacific/Kiritimati")) {
            val name = "cutoff-${java.util.UUID.randomUUID()}.db"
            try {
                Ledger(context, name).use { db ->
                    val archive = java.io.ByteArrayOutputStream()
                    writeArchive(archive, (0L..2L).asSequence().map { offset ->
                        SavedDay(Day(date.plusDays(offset), mapOf("reader" to MINUTE), zoneId = zone), emptyList())
                    })
                    db.erase(noon, reset = reset)
                    val end = date.plusDays(2)
                    db.importHistory(archive.toByteArray().inputStream(), Retention.ALL, end)
                    // June 2 at UTC+14 started two hours before the cutoff.
                    val expected = if (zone == "UTC") listOf(date.plusDays(1), end) else listOf(end)
                    assertEquals(expected, db.days(date, end).map { it.date }.sorted())
                }
            } finally { context.deleteDatabase(name) }
        }
    }

    @Test fun importsAreRepeatableAndEraseSetsABoundary() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val now = LocalDate.now()
        val d = now.minusDays(120)
        val old = Day(d, mapOf("browser" to MINUTE))
        Ledger(context, "history-test.db").use { db ->
            db.erase(1L)
            db.replace(old, NetworkDay(3, mapOf("browser" to Transfer(20,10),"reader" to Transfer(25,5))))
            db.replace(old,null)
            db.addFocus(1L,d,MINUTE)
            db.addFocus(1L,d,MINUTE)
            db.maintain(Retention.ALL,now)
            assertEquals(2,db.days(d,now).single().traffic.size)
            repeat(2) { db.maintain(Retention.SMART,now) }
            val saved = db.days(d,now).single()
            assertEquals(MINUTE,saved.total)
            assertEquals(MINUTE,saved.focusMs)
            assertEquals(mapOf(ARCHIVE to Transfer(45,15)), saved.traffic)
            db.maintain(Retention.PRIVATE,now)
            assertTrue(db.days(d,now).isEmpty())
            db.replace(Day(now),null)
            db.erase(1234L)
            assertEquals(1234L,db.floor())
            assertTrue(db.days(d,now).isEmpty())
        }
    }
}
