package app.hyprtrack

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class WrappedPosterTest {
    @Test fun calendarSeparatesTheCountAndLabelAtExportAndPreviewSize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val art = StoryArt(context)
        val evidence = if (InstrumentationRegistry.getArguments().getString("disposable") == "true")
            File(context.filesDir,"story").apply { check(isDirectory || mkdirs()) } else null
        val measurements = StringBuilder("days,landscape,light,gap_px,clear_columns_at_25_percent\n")
        val first = LocalDate.of(2024, 1, 1)
        val days = List(366) { Day(first.plusDays(it.toLong()), mapOf("notes" to MINUTE)) }
        for (count in listOf(1, 9, 99, 120, 365, 366)) {
            val story = YearStory(Report(days.take(count)), first.year, mapOf("notes" to "Field Notes"))
            val label = if (count == 1) "1 active day." else "$count active days."
            assertTrue(story.describe(Chapter.POSTER).contains(label))
            for (wide in listOf(false, true)) for (light in listOf(false, true)) {
                val image = art.poster(story, light, wide, hideApps = light)
                try {
                    val row = if (wide) 380 else 700
                    val right = if (wide) 398 else 558
                    val case = "$count days, landscape=$wide, light=$light"
                    // Project the ink in the mint tile, above the calendar dots.
                    // The tall digits extend above the lowercase label. Start at
                    // the rightmost tall stroke, then find the next word break.
                    fun ink(x: Int, top: Int, bottom: Int) =
                        (top until bottom).any { Color.green(image.getPixel(x, row + it)) < 100 }
                    val tall = (36 until right - 8).last { ink(it, 24, 57) }
                    val end = (tall until right - 8).first { !ink(it, 24, 119) }
                    val start = (end until right - 8).first { ink(it, 24, 119) }
                    val gap = start - end
                    assertTrue("$case, word gap $gap px", gap in 14..40)
                    val last = (start until right - 8).last { ink(it, 24, 119) }
                    assertTrue("$case, clipped label", last < right - 16 && last - start >= 120)
                    val small = Bitmap.createScaledBitmap(image, image.width / 4, image.height / 4, true)
                    try {
                        val clear = (end / 4 until start / 4).count { x ->
                            ((row + 24) / 4 until (row + 119) / 4).all { y ->
                                Color.green(small.getPixel(x, y)) > 190
                            }
                        }
                        assertTrue("$case, only $clear clear columns at 25%", clear >= 2)
                        measurements.appendLine("$count,$wide,$light,$gap,$clear")
                    } finally { small.recycle() }
                    if (evidence != null && count == 365 && wide == light) {
                        val shape = if (wide) "landscape" else "portrait"
                        File(evidence,"365-$shape.png").outputStream().buffered().use {
                            check(image.compress(Bitmap.CompressFormat.PNG,100,it))
                        }
                    }
                } finally { image.recycle() }
            }
        }
        if (evidence != null) File(evidence,"calendar.csv").writeText(measurements.toString())
    }

    @Test fun posterHeadlineChangesOnlyAtTheMinuteBoundary() {
        val art = StoryArt(InstrumentationRegistry.getInstrumentation().targetContext)
        val date = LocalDate.of(2026, 1, 1)
        fun headline(seconds: Long): Bitmap {
            val day = Day(date, mapOf("notes" to 1245 * MINUTE + seconds * 1000))
            val story = YearStory(Report(listOf(day)), date.year, mapOf("notes" to "Notes"))
            val poster = art.poster(story, light = false, landscape = false)
            return try { Bitmap.createBitmap(poster, 0, 137, poster.width, 119) }
            finally { poster.recycle() }
        }
        val baseline = headline(0)
        try {
            for (seconds in listOf(30L, 59L, 60L)) {
                val image = headline(seconds)
                try { assertEquals(seconds < 60, baseline.sameAs(image)) }
                finally { image.recycle() }
            }
        } finally { baseline.recycle() }
    }

    @Test fun sixDigitTotalsKeepTheLastDigitInBothPosterShapes() {
        val art = StoryArt(InstrumentationRegistry.getInstrumentation().targetContext)
        val first = LocalDate.of(2026, 1, 1)
        fun story(minutes: Long): YearStory {
            val days = List(365) { i ->
                val used = minutes / 365 + if (i < minutes % 365) 1 else 0
                Day(first.plusDays(i.toLong()), apps = mapOf("notes" to used * MINUTE))
            }
            return YearStory(Report(days), first.year, mapOf("notes" to "Notes"))
        }
        // These two headlines differ only at the end. Ignore changes to the
        // rest of the poster, including the app total, calendar and bars.
        for (wide in listOf(false, true)) {
            fun headline(minutes: Long): Bitmap {
                val poster = art.poster(story(minutes), light = false, landscape = wide)
                return try {
                    val left = if (wide) 423 else 489
                    val top = if (wide) 121 else 137
                    Bitmap.createBitmap(poster, left, top, 102, if (wide) 102 else 119)
                } finally { poster.recycle() }
            }
            val a = headline(203406L)
            val b = headline(203409L)
            try {
                assertFalse("Missing final digit in landscape=$wide", a.sameAs(b))
            } finally {
                a.recycle()
                b.recycle()
            }
        }
    }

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
        for (wide in listOf(false, true)) for (light in listOf(false, true)) for (hidden in listOf(true, false)) {
            val first = art.poster(a, light=light, landscape=wide, hideApps=hidden)
            try {
                val second = art.poster(b, light=light, landscape=wide, hideApps=hidden)
                try {
                    assertEquals("Landscape $wide, light $light, hidden $hidden", hidden, first.sameAs(second))
                } finally { second.recycle() }
            } finally { first.recycle() }
        }
    }
}
