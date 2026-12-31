package app.hyprtrack

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class HistoryTest {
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
