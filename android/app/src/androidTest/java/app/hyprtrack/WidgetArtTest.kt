package app.hyprtrack

import android.appwidget.AppWidgetManager
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.graphics.toArgb
import androidx.test.platform.app.InstrumentationRegistry
import app.hyprtrack.WidgetKind.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.Locale

class WidgetArtTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val date = LocalDate.of(2026, 7, 19)
    private val now = date.atTime(21, 46).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val settings = WidgetSettings("light", 240 * MINUTE, 25, 0, 0, now, 1f)
    private val running = settings.copy(timerEnd = now + 17 * MINUTE)
    private val light = WidgetLook("light")
    private val dark = WidgetLook("dark")

    // One complete fixture for both the picker and the resize comparisons. No installed app icons.
    private val day = Day(
        date, apps = mapOf("atlas" to 14, "post" to 42, "radio" to 27, "notes" to 63,
            "books" to 10, "calendar" to 5, "trail" to 3).mapValues { it.value * MINUTE },
        hours = listOf(4, 0, 0, 0, 0, 0, 0, 6, 16, 9, 2, 8, 21, 11, 3, 14, 5, 4, 24, 8, 15, 14, 0, 0)
            .map { it * MINUTE },
        pickups = 46, unlocks = 32, focusMs = 50 * MINUTE,
        pickupHours = listOf(1, 0, 0, 0, 0, 0, 1, 3, 5, 2, 1, 3, 5, 3, 2, 1, 3, 2, 6, 3, 4, 1, 0, 0),
        coverageFrom = date.start(ZoneId.systemDefault()), coverageThrough = now,
        wifi = mapOf("radio" to Transfer(710_000_000, 20_000_000), "post" to Transfer(160_000_000, 70_000_000)),
        mobile = mapOf("atlas" to Transfer(180_000_000, 60_000_000)), networkThrough = now
    )
    private val state = State(
        ready = true, allowed = true, today = date, updated = now, focusEnabled = true,
        labels = mapOf("notes" to "Field Notes", "post" to "Postcard", "radio" to "Wave Radio",
            "atlas" to "City Atlas", "books" to "Bookshelf", "calendar" to "Fern Calendar", "trail" to "Trail Mix"),
        days = listOf(126, 192, 114, 248, 145, 212).mapIndexed { i, minutes ->
            Day(date.minusDays(6L - i), mapOf("notes" to minutes * MINUTE))
        } + day
    )

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    @Test fun readingsUseObservedHoursAndRecordedDays() {
        val screen = readWidget(Screen, state, settings)
        assertEquals("2h 44m", screen.value)
        assertEquals(24 * MINUTE, screen.bins[18])
        assertEquals(0L, screen.bins[5])
        assertEquals(listOf(null, null), screen.bins.takeLast(2))
        assertTrue(screen.description.contains("Peak ${hourLabel(18)}, 24m"))
        val pickups = readWidget(Pickups, state, settings)
        assertEquals("46", pickups.value)
        assertEquals("32 unlocks", pickups.detail)
        assertEquals(6L, pickups.bins[18])
        assertNull(pickups.bins[22])
        val legacy = state.copy(days = listOf(day.copy(coverageThrough = null)))
        assertNull(readWidget(Pickups, legacy, settings).bins[22])
        assertNull(readWidget(Screen, legacy, settings).bins[23])
        assertTrue(pickups.description.contains("6 pickups"))

        val goal = readWidget(Goal, state, settings)
        assertEquals("68%", goal.value)
        assertEquals("1h 16m left", goal.detail)
        assertEquals(164f / 240, goal.fraction!!, .0001f)
        assertEquals("44m over", readWidget(Goal, state, settings.copy(goal = 120 * MINUTE)).detail)
        assertTrue(readWidget(Goal, state, settings.copy(goal = 0)).notice)
        val week = readWidget(Week, state, settings)
        assertEquals("20h 1m", week.value)
        assertEquals("2h 51m daily avg", week.detail)
        assertEquals(listOf(126, 192, 114, 248, 145, 212, 164).map { it * MINUTE }, week.bins)
        val partial = state.copy(days = listOf(Day(date.minusDays(1), sessions = emptyList()), day))
        val sparse = readWidget(Week, partial, settings)
        assertEquals(listOf(null, null, null, null, null, 0L, 164 * MINUTE), sparse.bins)
        assertEquals("1h 22m daily avg", sparse.detail)
        assertEquals("2 of 7 days recorded", sparse.footer)
    }

    @Test fun midnightClearsThePreviousDaysDetailsUntilRefresh() {
        val midnight = date.plusDays(1).start(ZoneId.systemDefault())
        val before = settings.copy(now = midnight - 1)
        val nextDay = settings.copy(now = midnight)
        assertTrue(readWidget(Apps, state, before).apps.isNotEmpty())
        for (kind in listOf(Screen, Goal, Apps, Week, Pickups, Network)) {
            val reading = readWidget(kind, state, nextDay)
            assertEquals("Refresh", reading.value)
            assertTrue(reading.notice)
            assertTrue(reading.apps.isEmpty() && reading.bins.isEmpty() && reading.stamp.isEmpty())
            assertEquals(TODAY, reading.open)
        }
    }

    @Test fun networkCombinesBothDirectionsAndUsesItsOwnTimestamp() {
        val data = readWidget(Network, state, settings)
        assertEquals(formatBytes(1_200_000_000), data.value)
        assertEquals("Wi-Fi " + formatBytes(960_000_000), data.detail)
        assertEquals("Mobile " + formatBytes(240_000_000), data.footer)
        assertEquals(listOf("Down " + formatBytes(1_050_000_000), "Up " + formatBytes(150_000_000)), data.labels)
        assertEquals(.8f, data.fraction!!, .0001f)
        val wifi = readWidget(Network, state.copy(days = listOf(day.copy(mobile = null))), settings)
        assertEquals("Wi-Fi only", wifi.detail)
        assertNull(wifi.fraction)
        assertFalse(readWidget(Network, state.copy(updated = now - 150 * MINUTE), settings).stale)
        val old = state.copy(days = listOf(day.copy(networkThrough = now - 150 * MINUTE)))
        assertTrue(readWidget(Network, old, settings).stale)
    }

    @Test fun rankingOmitsExcludedDesktopAndAggregateApps() {
        val apps = day.apps + mapOf("desktop:mail" to 90 * MINUTE, "#other" to 70 * MINUTE, "zero" to 0L)
        val filtered = state.copy(days = listOf(day.copy(apps = apps)), excluded = setOf("notes"))
        val top = readWidget(Apps, filtered, settings)
        assertEquals(listOf("post", "radio", "atlas", "books", "calendar", "trail"), top.apps.map { it.id })
        assertEquals("42m", top.value)
        assertTrue(top.description.contains("Postcard 42m"))
        assertFalse(top.description.contains("Field Notes"))
        val renamed = filtered.copy(labels = filtered.labels + ("notes" to "Private journal"))
        val other = readWidget(Apps, renamed, settings)
        assertEquals(top.description, other.description)
        assertSamePixels(top, other, true)
        val visible = filtered.copy(labels = filtered.labels + ("post" to "Letters"))
        assertSamePixels(top, readWidget(Apps, visible, settings), false)
    }

    @Test fun privacyAndMissingReadingsStayDistinctFromZero() {
        val empty = state.copy(days = emptyList())
        val zero = Day(date, pickups = 0, wifi = emptyMap(), mobile = emptyMap(), networkThrough = now)
        val measured = state.copy(days = listOf(zero))
        for (kind in WidgetKind.entries) {
            val hidden = readWidget(kind, state, running, hidden = true)
            assertEquals(WidgetReading(kind, "HyprTrack", title = "", notice = true, open = TODAY), hidden)
            if (kind == Focus) continue
            val blocked = readWidget(kind, state.copy(allowed = false), settings)
            assertTrue(blocked.notice)
            assertEquals("Allow Usage Access", blocked.detail)
            assertEquals(TODAY, blocked.open)
            assertTrue(readWidget(kind, empty, settings).notice)
            assertTrue(readWidget(kind, state.copy(today = date.minusDays(1)), settings).notice)
            val observed = readWidget(kind, measured, settings)
            assertEquals(when (kind) {
                Goal -> "0%"
                Pickups -> "0"
                Network -> formatBytes(0)
                Apps -> "No apps"
                else -> "0m"
            }, observed.value)
            assertEquals(kind == Apps, observed.notice)
            assertSamePixels(observed, blocked, false)
        }
        val current = readWidget(Screen, state, settings)
        val stale = readWidget(Screen, state, settings.copy(now = now + 90 * MINUTE))
        assertFalse(current.stale)
        assertTrue(stale.stale)
        assertEquals(current.value, stale.value)
        assertTrue(stale.description.contains("Last reading"))
        assertSamePixels(current, stale, false)
    }

    @Test fun focusOnlyOffersStartWhenIdleAndThereIsRoom() {
        val idle = readWidget(Focus, state, settings)
        assertEquals("25m", idle.value)
        assertEquals("50m completed", idle.detail)
        assertEquals(25, idle.startMinutes)
        val art = WidgetArt(app, idle, light, settings)
        assertFalse(art.canStart(64f, 316f))
        assertTrue(art.canStart(148f, 64f))
        val active = readWidget(Focus, state, running)
        assertEquals("Focus ends", active.title)
        assertEquals(clock(now + 17 * MINUTE), active.value)
        assertEquals(running.timerEnd, active.end)
        assertFalse(WidgetArt(app, active, light, running).canStart(316f, 316f))
        assertSamePixels(idle, active, false)
        val rest = readWidget(Focus, state, settings.copy(breakEnd = now + 4 * MINUTE))
        assertEquals("Break ends", rest.title)
        assertNull(rest.startMinutes)
        assertEquals(idle, readWidget(Focus, state, settings.copy(timerEnd = now)))
        assertEquals(readWidget(Focus, state, settings, hidden = true),
            readWidget(Focus, state.copy(focusEnabled = false), running))
    }

    @Test fun focusStartTargetAndItsPaintShareTheSameBoundary() {
        val idle = readWidget(Focus, state, settings)
        val active = readWidget(Focus, state, running)
        val finished = readWidget(Focus, state.copy(days = listOf(day.copy(focusMs = 75 * MINUTE))), settings)
        val off = readWidget(Focus, state.copy(focusEnabled = false), settings)
        val accent = hyprScheme(app, "light", false).primary.toArgb()
        for (look in listOf(light, light.copy(plain = true))) {
            for ((w, h) in listOf(129 to 60, 130 to 59, 130 to 60, 148 to 148, 316 to 232)) {
                val eligible = w >= 130 && h >= 60
                val width = w.toFloat()
                val height = h.toFloat()
                val frame = FrameLayout(app)
                fun views(reading: WidgetReading, id: Int = 1_000_001) =
                    app.widgetViews(id, reading, look, settings, emptyMap(), width, height).apply(app, frame)
                val view = views(idle)
                val play = view.findViewById<View>(R.id.widget_play)
                assertEquals(eligible, play.visibility == View.VISIBLE)
                if (eligible) {
                    assertEquals("Start 25 minute focus session", play.contentDescription)
                    assertTrue(play.hasOnClickListeners())
                    assertTrue(runs(idle, w, h, look).filter { it.text == idle.value }
                        .single().bounds.right < width - 60)
                }
                fun painted(view: View): Boolean {
                    val image = view.findViewById<ImageView>(R.id.widget_face)
                    val bitmap = (image.drawable as BitmapDrawable).bitmap
                    return bitmap.getPixel(((width - 23f) * bitmap.width / width).toInt(), bitmap.height / 2) == accent
                }
                assertEquals(eligible, painted(view))
                assertFalse(painted(views(idle, AppWidgetManager.INVALID_APPWIDGET_ID)))
                for (reading in listOf(active, off)) {
                    val other = views(reading)
                    assertEquals(View.GONE, other.findViewById<View>(R.id.widget_play).visibility)
                    assertTrue(other.findViewById<View>(R.id.widget_play).contentDescription.isNullOrEmpty())
                }
                val lines = runs(active, w, h, look)
                assertTrue(lines.any { it.text.lowercase().contains("ends") })
                assertTrue(lines.any { it.text == active.value })
                if (h >= 148) assertTrue(runs(finished, w, h, look).any { it.text == "1h 15m completed" })
            }
        }
        assertTrue(runs(active, 64, 64).any { it.text == "Ends" })
        assertTrue("1h 15m completed today" in finished.description)
    }

    @Test fun resizeRevealsTheHourlyChartAndSimpleModeHidesIt() {
        val normal = readWidget(Screen, state, settings)
        val hours = day.hours.toMutableList().apply { Collections.swap(this, 8, 11) }
        val changed = readWidget(Screen, state.copy(days = listOf(day.copy(hours = hours))), settings)
        assertSamePixels(normal, changed, true, 64f, 64f)
        assertSamePixels(normal, changed, false, 316f, 64f)
        assertSamePixels(normal, changed, false, 148f, 316f)
        assertSamePixels(normal, changed, true, look = light.copy(plain = true))
    }

    @Test fun appearanceOptionsChangeLayoutAndOnlyDimTheSurface() {
        val colors = hyprScheme(app, "light", false)
        val ink = colors.onSurface.toArgb()
        val accent = colors.primary.toArgb()
        for (kind in WidgetKind.entries) {
            val reading = readWidget(kind, state, settings)
            fun render(look: WidgetLook, scale: Float) =
                WidgetArt(app, reading, look, settings.copy(fontScale = scale)).bitmap(316f, 232f, 2f)
            render(light, 1f).useFrame { normal ->
                render(light, 2f).useFrame { large -> assertFalse("$kind ignores text scale", normal.sameAs(large)) }
                render(light.copy(plain = true), 1f).useFrame { simple ->
                    assertFalse("$kind ignores simple mode", normal.sameAs(simple))
                }
                render(light.copy(opacity = 80), 1f).useFrame { dim ->
                    assertEquals(204, Color.alpha(dim.getPixel(dim.width / 2, 2)))
                    val before = normal.pixels()
                    val after = dim.pixels()
                    for (token in listOf(ink, accent)) {
                        val count = before.count { it == token }
                        val kept = before.indices.count { before[it] == token && after[it] == token }
                        assertTrue("$kind lost opaque foreground", count > 0 && kept >= count * .95)
                    }
                }
            }
        }
    }

    // Observe the final strings and glyph bounds, after fitting, on a real raster canvas.
    private data class Run(val text: String, val bounds: RectF, val color: Int)
    private fun runs(reading: WidgetReading, width: Int, height: Int, look: WidgetLook = light,
        scale: Float = 1f, rtl: Boolean = false): List<Run> {
        val result = mutableListOf<Run>()
        val context = if (!rtl) app else app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            setLayoutDirection(Locale.forLanguageTag("ar"))
        })
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).useFrame { bitmap ->
            val canvas = object : Canvas(bitmap) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                    super.drawText(text, x, y, paint)
                    val advance = when (paint.textAlign) {
                        Paint.Align.CENTER -> paint.measureText(text) / 2
                        Paint.Align.RIGHT -> paint.measureText(text)
                        else -> 0f
                    }
                    val rect = Rect()
                    paint.getTextBounds(text, 0, text.length, rect)
                    result += Run(text, RectF(rect).apply { offset(x - advance, y) }, paint.color)
                }
            }
            WidgetArt(context, reading, look, settings.copy(fontScale = scale))
                .draw(canvas, width.toFloat(), height.toFloat())
        }
        for (run in result) {
            assertTrue("${reading.kind} ${width}x$height clipped $run", run.bounds.left >= -1 &&
                run.bounds.top >= -1 && run.bounds.right <= width + 1 && run.bounds.bottom <= height + 1)
        }
        return result
    }

    @Test fun simpleScreenKeepsUnitsAndUsesTallSpaceAtEveryGridSize() {
        val look = dark.copy(plain = true)
        val sample = readWidget(Screen, state, settings)
        for (value in listOf("0m", "59m", "10h 05m")) {
            val current = sample.copy(value = value)
            val tiny = runs(current, 64, 64, look)
            val tall = runs(current, 64, 316, look)
            val parts = value.split(' ')
            assertTrue(tall.map { it.text }.containsAll(parts + "Today"))
            assertTrue(tall.filter { it.text in parts }.sumOf { it.bounds.height().toDouble() } >
                tiny.first { it.text.any(Char::isDigit) }.bounds.height())
            for (w in listOf(64, 148, 232, 316)) for (h in listOf(64, 148, 232, 316)) {
                val texts = runs(current, w, h, look, 2f).map { it.text }
                assertTrue("$value on ${w}x$h", texts.containsAll(parts) || value in texts || value.replace(" ", "") in texts)
            }
        }
        val stale = sample.copy(stale = true)
        assertTrue(runs(stale, 64, 316, look).any { it.text.contains("Stale") })
        val leading = listOf(232, 316).map { h -> runs(sample, 316, h, look).single { it.text == sample.value }.bounds.left }
        assertEquals(leading[0], leading[1], 2f)
    }

    @Test fun goalAlwaysPairsThePercentWithItsOwnStatus() {
        val target = settings.copy(goal = 100 * MINUTE)
        for ((used, status) in listOf(0 to "1h 40m left", 99 to "1m left", 100 to "Goal reached", 102 to "2m over")) {
            val reading = readWidget(Goal, state.copy(days = listOf(day.copy(apps = mapOf("app" to used * MINUTE)))), target)
            assertEquals("$used%", reading.value)
            assertEquals(status, reading.detail)
            assertTrue(reading.description.contains(status))
            for ((w, h) in listOf(64 to 64, 64 to 316, 148 to 148, 316 to 64, 316 to 232)) {
                for (look in listOf(light, dark.copy(plain = true))) {
                    val lines = runs(reading, w, h, look, 2f)
                    val percent = lines.single { it.text == "$used%" }.bounds
                    val detail = lines.single { it.text == status }.bounds
                    assertTrue("$lines", percent.bottom < detail.top)
                }
            }
        }
        assertEquals("Set goal", readWidget(Goal, state, settings.copy(goal = 0)).value)
    }

    @Test fun rankingsReserveTheLongestVisibleDurationAndSpeakFullNames() {
        val names = (1..6).associate { "id$it" to "Similar name $it and a very long title" }
        val times = names.keys.zip(listOf(665, 665, 380, 56, 23, 1)).associate { it.first to it.second * MINUTE }
        val input = state.copy(labels = names, days = listOf(day.copy(apps = times.toList().reversed().toMap())))
        val reading = readWidget(Apps, input, settings)
        assertEquals(names.values.toList(), reading.apps.map { it.label })
        names.values.forEach { assertTrue(it in reading.description) }
        val lines = runs(reading, 316, 316, scale = 2f)
        val durations = lines.filter { run -> reading.apps.any { it.time == run.text } }
        assertTrue(durations.size in 3..6)
        for (time in durations) {
            val name = lines.single { it.text.startsWith("Similar") && kotlin.math.abs(it.bounds.centerY() - time.bounds.centerY()) < 5 }
            assertTrue(name.bounds.right < time.bounds.left && name.text.endsWith("…"))
            assertEquals(durations.first().bounds.right, time.bounds.right, 3f)
        }
        val only = readWidget(Apps, input.copy(days = listOf(day.copy(apps = times.entries.take(1).associate { it.toPair() }))), settings)
        for (item in listOf(only, reading)) {
            val simple = runs(item, 148, 316, dark.copy(plain = true), 2f)
            assertEquals(1, simple.count { it.text == duration(665 * MINUTE) })
        }
        val hidden = readWidget(Apps, input, settings, hidden = true)
        assertEquals(listOf("HyprTrack"), runs(hidden, 316, 232).map { it.text })
        assertEquals("HyprTrack", hidden.description)
    }

    @Test fun weekKeepsMissingWeekdaysAndMirrorsTodaySeparatelyFromPeak() {
        val end = LocalDate.of(2026, 8, 2)
        val days = listOf(10, 72, 0, 16, 5, 3, 2).mapIndexedNotNull { index, minutes ->
            if (index == 3) null else Day(end.minusDays(6L - index), mapOf("app" to minutes * MINUTE), sessions = emptyList())
        }
        val saved = settings.copy(now = end.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
        val reading = readWidget(Week, state.copy(today = end, days = days, updated = saved.now), saved)
        assertEquals("1h 32m", reading.value)
        assertNull(reading.bins[3])
        assertEquals(0L, reading.bins[2])
        assertTrue(reading.description.contains("Peak ${reading.labels[1]}, 1h 12m"))
        assertTrue(reading.description.contains("Today 2m"))
        for (rtl in listOf(false, true)) {
            val lines = runs(reading, 316, 232, rtl = rtl)
            val labels = lines.filter { it.text in reading.labels }.sortedBy { it.bounds.centerX() }
            assertEquals(if (rtl) reading.labels.reversed() else reading.labels, labels.map { it.text })
            assertTrue(lines.any { it.text == reading.value })
            val context = if (!rtl) app else app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLayoutDirection(Locale.forLanguageTag("ar"))
            })
            val ink = hyprScheme(context, "light", false).onSurface.toArgb()
            WidgetArt(context, reading, light, saved).bitmap(316f, 232f, 2f).useFrame { tile ->
                // The high dot and bottom tick belong to different weekdays. Sample
                // at the measured weekday centers, independent of the direction.
                fun inkRows(index: Int): List<Int> {
                    val x = (2 * lines.single { it.text == reading.labels[index] }.bounds.centerX()).toInt()
                    return (200 until 396).filter { y -> tile.getPixel(x, y) == ink }
                }
                val peak = inkRows(1)
                val today = inkRows(6)
                assertTrue(peak.isNotEmpty() && today.isNotEmpty() && peak.last() < today.first())
                assertTrue(inkRows(3).isEmpty())
            }
        }
    }

    @Test fun pickupBaselinePositivePeakAndUnknownAreDifferentPixels() {
        val midnight = date.plusDays(1).start(ZoneId.systemDefault())
        val counts = List(24) { if (it == 23 || it == 19) 30 else if (it == 1) 1 else 0 }
        val sample = day.copy(pickupHours = counts, pickups = counts.sum(), coverageThrough = midnight - 1)
        val reading = readWidget(Pickups, state.copy(days = listOf(sample)), settings.copy(now = midnight - 1))
        assertTrue("61 pickups today. 32 unlocks" in reading.description)
        assertTrue("Peak ${hourLabel(19)}, 30 pickups" in reading.description)
        val late = reading.copy(bins = reading.bins.mapIndexed { i, v -> if (i == 19) null else v })
        assertTrue("Peak ${hourLabel(23)}, 30 pickups" in late.description)
        val zero = late.copy(bins = List(24) { 0L })
        val none = zero.copy(bins = List(24) { null })
        val one = zero.copy(bins = List(24) { if (it == 23) 1L else 0L })
        for (look in listOf(light, dark)) {
            assertSamePixels(zero, none, false, look = look)
            assertSamePixels(zero, one, false, look = look)
            assertSamePixels(late, reading, false, look = look)
            val text = runs(reading, 316, 232, look).map { it.text }
            assertTrue(text.containsAll(listOf("Pickups", "61", "32 unlocks")))
            WidgetArt(app, late, look, settings).bitmap(316f, 232f, 2f).useFrame { tile ->
                val surface = hyprScheme(app, look.theme, false).surface.toArgb()
                fun mark(hour: Int): List<Int> {
                    val x = ((20f + (hour + .5f) * 276f / 24f) * 2).toInt()
                    return (200 until 390).filter { tile.getPixel(x, it) != surface }
                }
                assertTrue(mark(19).isEmpty())
                assertTrue(mark(0).size in 1..4)
                assertTrue(mark(1).size >= 9)
                val peak = mark(23)
                assertTrue(peak.size > mark(1).size && peak.zipWithNext().any { (y, next) -> next - y > 2 })
            }
        }
    }

    @Test fun networkKeepsUnitsGroupsAndContrastOverEitherWallpaper() {
        for (amount in listOf(850L, 633_000L, 1_350_000_000L)) {
            val wifi = mapOf("app" to Transfer(amount, 5))
            val reading = readWidget(Network, state.copy(days = listOf(day.copy(wifi = wifi, mobile = emptyMap()))), settings)
            assertEquals(formatBytes(amount + 5), reading.value)
            assertEquals(1f, reading.fraction!!, .0001f)
            for (look in listOf(light, dark)) {
                val faint = look.copy(opacity = WidgetLook.MIN_OPACITY)
                val lines = runs(reading, 316, 232, faint)
                assertTrue(lines.map { it.text }.containsAll(listOf(reading.value, reading.detail, reading.footer) + reading.labels))
                assertTrue(lines.first { it.text == reading.footer }.bounds.bottom + 5 <
                    lines.first { it.text == reading.labels.first() }.bounds.top)
                val paper = hyprScheme(app, look.theme, false).surface.toArgb()
                for (wall in listOf(Color.BLACK, Color.WHITE)) {
                    val background = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(paper, 191), wall)
                    for (run in lines) assertTrue("$run", ColorUtils.calculateContrast(run.color, background) >= 4.5)
                }
                assertFalse(runs(reading, 316, 64, faint).any { it.text in reading.labels })
            }
            val single = readWidget(Network, state.copy(days = listOf(day.copy(wifi = wifi, mobile = null))), settings)
            assertTrue("Mobile unavailable" in single.description)
            assertTrue(runs(single, 316, 232).any { it.text == "Mobile unavailable" })
        }
    }

    @Test fun pickerAndResizeSheets() {
        val large = state.copy(labels = state.labels + ("notes" to "Field Notes and Reading Journal"))
        val scaled = settings.copy(fontScale = 2f)
        for (kind in WidgetKind.entries) {
            val id = kind.name.lowercase()
            val reading = readWidget(kind, state, settings)
            assertFalse("$id has no sample", reading.notice)
            if (kind == Week) {
                val names = runs(reading, kind.columns * 84 - 16, 152).map { it.text }
                assertTrue("Weekday labels should fit together in the picker: $names", names.containsAll(reading.labels))
            }
            WidgetArt(app, reading, dark, settings, allowStart = false).bitmap(kind.columns * 84f - 16f, 152f, 3f)
                .useFrame { it.save("picker-$id") }
            WidgetArt(app, reading, light, settings, allowStart = false).bitmap(kind.columns * 84f - 16f, 152f, 3f)
                .useFrame { it.save("picker-$id-day") }
            sheet("$id-light", reading, light)
            sheet("$id-dark", reading, dark)
            sheet("$id-simple", reading, dark.copy(plain = true))
            sheet("$id-large", readWidget(kind, large, scaled), light, scaled)
        }
        sheet("focus-running", readWidget(Focus, state, running), dark, running)
    }

    private fun sheet(name: String, reading: WidgetReading, look: WidgetLook, config: WidgetSettings = settings) {
        val sizes = listOf(64, 148, 232, 316)
        val density = 1.5f
        val gap = 12
        val side = ((sizes.sum() + (sizes.size + 1) * gap) * density).toInt()
        val colors = hyprScheme(app, look.theme, false)
        val art = WidgetArt(app, reading, look, config)
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).useFrame { sheet ->
            sheet.eraseColor(colors.background.toArgb())
            val canvas = Canvas(sheet)
            var y = gap
            for (h in sizes) {
                var x = gap
                for (w in sizes) {
                    art.bitmap(w.toFloat(), h.toFloat(), density).useFrame { tile ->
                        val label = "$name ${w}x$h"
                        assertEquals(label, (w * density).toInt(), tile.width)
                        assertEquals(label, (h * density).toInt(), tile.height)
                        assertEquals(label, Color.TRANSPARENT, tile.getPixel(0, 0))
                        assertEquals(label, colors.surface.toArgb(), tile.getPixel(tile.width / 2, 2))
                        assertTrue("$label missing text", colors.onSurface.toArgb() in tile.pixels())
                        canvas.drawBitmap(tile, x * density, y * density, null)
                    }
                    x += w + gap
                }
                y += h + gap
            }
            sheet.save(name)
        }
    }

    private fun assertSamePixels(a: WidgetReading, b: WidgetReading, same: Boolean,
        w: Float = 316f, h: Float = 232f, look: WidgetLook = light) {
        WidgetArt(app, a, look, settings).bitmap(w, h, 2f).useFrame { first ->
            WidgetArt(app, b, look, settings).bitmap(w, h, 2f).useFrame { second ->
                assertEquals("${a.kind} ${w}x$h", same, first.sameAs(second))
            }
        }
    }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    private inline fun Bitmap.useFrame(block: (Bitmap) -> Unit) {
        try { block(this) } finally { recycle() }
    }

    private fun Bitmap.save(name: String) {
        val dir = File(app.filesDir, "widget-evidence").apply { mkdirs() }
        File(dir, "$name.png").outputStream().buffered().use { check(compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
