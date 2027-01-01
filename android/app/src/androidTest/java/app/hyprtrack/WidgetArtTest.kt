package app.hyprtrack

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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

    @Test fun pickerAndResizeSheets() {
        val large = state.copy(labels = state.labels + ("notes" to "Field Notes and Reading Journal"))
        val scaled = settings.copy(fontScale = 2f)
        for (kind in WidgetKind.entries) {
            val id = kind.name.lowercase()
            val reading = readWidget(kind, state, settings)
            assertFalse("$id has no sample", reading.notice)
            WidgetArt(app, reading, dark, settings).bitmap(kind.columns * 84f - 16f, 152f, 3f)
                .useFrame { it.save("picker-$id") }
            WidgetArt(app, reading, light, settings).bitmap(kind.columns * 84f - 16f, 152f, 3f)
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
