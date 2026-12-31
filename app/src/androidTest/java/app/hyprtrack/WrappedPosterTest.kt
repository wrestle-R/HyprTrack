package app.hyprtrack

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDate

class WrappedPosterTest {
    @Test fun everyStoryScenePaintsOnSmallAndWideScreens() {
        val art = StoryArt(InstrumentationRegistry.getInstrumentation().targetContext)
        val date = LocalDate.of(2026, 1, 1)
        val report = Report(List(40) { i ->
            Day(date.plusDays(i.toLong()), mapOf("desktop:mail" to 3*MINUTE, "phone" to 2*MINUTE),
                hours=List(24) { if (it==15) 5*MINUTE else 0L }, pickups=i, focusMs=MINUTE,
                traffic=mapOf("phone" to Transfer(9000,700)))
        })
        val story = YearStory(report, date.year, mapOf("desktop:mail" to "Mail and calendar ".repeat(8)),
            focusEnabled=true, classes=mapOf("phone" to "Productive"),
            overlap=Overlap(80*MINUTE,120*MINUTE,20*MINUTE,180*MINUTE), remote=true)
        for ((w,h) in listOf(274 to 236,415 to 148,900 to 460)) {
            val blank = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            val frame = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(frame)
                for (chapter in story.chapters.filterNot { it == Chapter.POSTER }) {
                    frame.eraseColor(Color.TRANSPARENT)
                    art.chapter(canvas,w.toFloat(),h.toFloat(),chapter,story,date.year,null,1f)
                    assertFalse("Empty $chapter at ${w}x$h", blank.sameAs(frame))
                }
            } finally {
                blank.recycle()
                frame.recycle()
            }
        }
    }

    // Comparing entire bitmaps catches leaks outside the headline too, without
    // requiring a fixed Android version, type rasterizer or image fixture.
    @Test fun hiddenAppsAndDisabledFocusLeaveNoTraceInTheExport() {
        val art = StoryArt(InstrumentationRegistry.getInstrumentation().targetContext)
        val date = LocalDate.of(2026, 12, 30)
        val day = Day(date, mapOf("desktop:mail" to 46*MINUTE, "phone" to 31*MINUTE))
        fun story(label: String, focus: Long) = YearStory(
            Report(listOf(day.copy(focusMs=focus))), date.year,
            mapOf("desktop:mail" to label), remote=true,
            overlap=Overlap(31*MINUTE, 46*MINUTE, 11*MINUTE, 66*MINUTE)
        )
        val a = story("Mail", 0)
        val b = story("Private activity", 70*MINUTE)
        for (wide in listOf(false, true)) for (hidden in listOf(true, false)) {
            val first = art.poster(a, light=wide, landscape=wide, hideApps=hidden)
            try {
                val second = art.poster(b, light=wide, landscape=wide, hideApps=hidden)
                try {
                    assertEquals("Landscape $wide, hidden $hidden", hidden, first.sameAs(second))
                } finally { second.recycle() }
            } finally { first.recycle() }
        }
    }
}
