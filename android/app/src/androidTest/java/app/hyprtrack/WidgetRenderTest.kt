package app.hyprtrack

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil

class WidgetRenderTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val density = 3f
    private val WidgetKind.widthDp get() = columns * 84 - 16
    private val height = 152
    private val look = WidgetLook("light")
    private val date = LocalDate.of(2026, 7, 19)
    private val now = date.atTime(21, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val settings = WidgetSettings("light", 240 * MINUTE, 25, 0, 0, now, 1f)
    private val pickups = List(24) { if (it in 7..20) it % 5 + 1 else 0 }
    private val today = Day(
        date, apps = mapOf("notes" to 60 * MINUTE, "radio" to 42 * MINUTE, "maps" to 27 * MINUTE),
        hours = pickups.map { it * 3 * MINUTE }, focusMs = 50 * MINUTE,
        pickups = pickups.sum(), pickupHours = pickups, unlocks = 31, coverageThrough = now,
        wifi = mapOf("radio" to Transfer(710_000_000, 20_000_000)),
        mobile = mapOf("maps" to Transfer(150_000_000, 16_000_000)), networkThrough = now
    )
    private val state = State(
        ready = true, allowed = true, today = date, updated = now, focusEnabled = true,
        labels = mapOf("notes" to "Field Notes", "radio" to "Wave Radio", "maps" to "City Maps"),
        days = listOf(86, 153, 122, 205, 91, 176).mapIndexed { i, minutes ->
            Day(date.minusDays(6L - i), mapOf("notes" to minutes * MINUTE))
        } + today
    )

    private data class Sample(val kind: WidgetKind, val wallNs: Long, val cpuNs: Long, val bytes: Long)

    @Test fun mixedRenderAndHostBudget() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val warmups = 3
        val rounds = 21
        val samples = mutableListOf<Sample>()
        assertEquals(7, WidgetKind.entries.size)
        repeat(warmups + rounds) { round ->
            for (kind in WidgetKind.entries) {
                val sample = render(kind, checkInk = round == 0)
                if (round >= warmups) samples += sample
            }
        }
        val report = buildString {
            appendLine("sdk=${Build.VERSION.SDK_INT} density=$density height_dp=$height theme=${look.theme} " +
                "font_scale=${settings.fontScale} icons=initials scope=read_and_draw cpu=thread " +
                "warmup_rounds=$warmups rounds=$rounds")
            for ((kind, frames) in samples.groupBy { it.kind }) {
                appendLine("kind=$kind width_dp=${kind.widthDp} bitmap_bytes=${frames.first().bytes} ${frames.stats()}")
            }
            val bytes = samples.map { it.bytes }.sorted()
            appendLine("kind=mixed ${samples.stats()} round_bitmap_bytes=${bytes.sum() / rounds} " +
                "bitmap_median_bytes=${bytes[bytes.size / 2]} bitmap_p95_bytes=${bytes.p95()}")
            val sizes = listOf(1200 to 1200, 1200 to 800, 800 to 1200, 1200 to 600)
            appendLine(hostAllocation(sizes.take(1)))
            appendLine(hostAllocation(sizes))
            val grid = listOf(64, 148, 232, 316)
            appendLine(hostAllocation(grid.flatMap { width -> grid.map { height -> width to height } }))
        }
        val dir = File(app.filesDir, "widget-evidence").apply { mkdirs() }
        File(dir, "measurements.txt").writeText(report)
    }

    private fun render(kind: WidgetKind, checkInk: Boolean): Sample {
        val width = kind.widthDp
        val wall = SystemClock.elapsedRealtimeNanos()
        val cpu = Debug.threadCpuTimeNanos()
        val reading = readWidget(kind, state, settings)
        val frame = WidgetArt(app, reading, look, settings).bitmap(width.toFloat(), height.toFloat(), density)
        try {
            val cpuNs = Debug.threadCpuTimeNanos() - cpu
            val wallNs = SystemClock.elapsedRealtimeNanos() - wall
            val bytes = frame.allocationByteCount.toLong()
            assertFalse("$kind rendered a notice", reading.notice)
            assertEquals((width * density).toInt(), frame.width)
            assertEquals((height * density).toInt(), frame.height)
            assertEquals(Bitmap.Config.ARGB_8888, frame.config)
            assertEquals("$kind allocation", 4L * frame.width * frame.height, bytes)
            assertEquals(Color.TRANSPARENT, frame.getPixel(0, 0))
            if (checkInk) {
                val ink = hyprScheme(app, look.theme, false).onSurface.toArgb()
                val row = IntArray(frame.width)
                assertTrue("$kind missing foreground", (0 until frame.height).any { y ->
                    frame.getPixels(row, 0, row.size, 0, y, row.size, 1)
                    ink in row
                })
            }
            return Sample(kind, wallNs, cpuNs, bytes)
        } finally {
            frame.recycle()
        }
    }

    private fun List<Long>.p95() = this[ceil(size * .95).toInt() - 1]

    private fun List<Sample>.stats(): String {
        val wall = map { it.wallNs }.sorted()
        val cpu = map { it.cpuNs }.sorted()
        return "renders=$size wall_median_ns=${wall[size / 2]} wall_p95_ns=${wall.p95()} " +
            "cpu_median_ns=${cpu[size / 2]} cpu_p95_ns=${cpu.p95()} " +
            "wall_total_ns=${wall.sum()} cpu_total_ns=${cpu.sum()} bitmap_total_bytes=${sumOf { it.bytes }}"
    }

    // A host retains every size. Sum their allocations without retaining the bitmaps in the test.
    private fun hostAllocation(sizes: List<Pair<Int, Int>>): String {
        val art = WidgetArt(app, readWidget(WidgetKind.Week, state, settings), look, settings)
        val limit = 3L * 1024 * 1024 // 760,000 ARGB pixels plus room for dimension rounding.
        val bytes = sizes.sumOf { (w, h) ->
            val frame = art.bitmap(w.toFloat(), h.toFloat(), density, alternatives = sizes.size)
            try {
                val ratio = w.toFloat() / h
                // Each dimension rounds independently to the nearest pixel.
                assertEquals(ratio, frame.width.toFloat() / frame.height, (.51f + ratio * .51f) / frame.height)
                frame.allocationByteCount.toLong()
            } finally {
                frame.recycle()
            }
        }
        assertTrue("${sizes.size} sizes allocated $bytes bytes", bytes in 1..limit)
        val dimensions = sizes.joinToString(",") { (w, h) -> "${w}x$h" }
        return "host_kind=Week alternatives=${sizes.size} sizes_dp=$dimensions bitmap_total_bytes=$bytes limit_bytes=$limit"
    }
}
