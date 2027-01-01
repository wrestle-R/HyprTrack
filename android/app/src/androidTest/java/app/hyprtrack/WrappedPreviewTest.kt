package app.hyprtrack

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class WrappedPreviewTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>(effectContext = StandardTestDispatcher())
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val options = mutableStateOf(PosterOptions())

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    private fun story(year: Int, desktop: Boolean = false, both: Boolean = false): YearStory {
        val first = LocalDate.of(year, 1, 1)
        val apps = buildMap {
            if (!desktop || both) put("notes", 12 * MINUTE)
            if (desktop) put("desktop:studio", 24 * MINUTE)
        }
        val days = List(28) { i ->
            Day(first.plusDays(i.toLong()), apps,
                hours = List(24) { if (it == 10) apps.values.sum() else 0L },
                pickups = if (desktop && !both) null else 3,
                traffic = mapOf("notes" to Transfer(20_000, 5_000)))
        }
        val daily = Overlap(12 * MINUTE, 24 * MINUTE, 6 * MINUTE, 30 * MINUTE)
        return YearStory(Report(days), year, mapOf("notes" to "Field Notes", "desktop:studio" to "Lumen Studio"),
            classes = mapOf("notes" to "Productive", "desktop:studio" to "Productive"), remote = desktop,
            overlap = if (both) Overlap(336 * MINUTE, 672 * MINUTE, 168 * MINUTE, 840 * MINUTE) else null,
            series = if (both) List(28) { daily } else null)
    }

    // The host only draws synthetic reports. Never capture the system bars,
    // a live peer, or a real share chooser.
    private fun capture(name: String) {
        val bitmap = ui.onNodeWithTag("story-screen").captureCommittedImage().asAndroidBitmap()
        try {
            val folder = File(app.filesDir, "story")
            check(folder.isDirectory || folder.mkdirs())
            File(folder, "$name.png").outputStream().buffered().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun ready(label: String) {
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasContentDescription(label, substring = true)).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodes(hasText("Save PNG") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription(label, substring = true).assertExists()
        ui.onNodeWithText("Share").assertIsEnabled()
    }

    @Test fun sourceYearAndRevocationDropExpandedArtworkAndKeepPrivacy() {
        var paired by mutableStateOf(true)
        var selected by mutableIntStateOf(-1)
        var both by mutableStateOf(false)
        var year by mutableIntStateOf(2026)
        var closed by mutableStateOf(false)
        ui.setContent {
            HyprTheme {
                WrappedSurface {
                    if (!closed) Column(Modifier.fillMaxSize().testTag("story-screen")) {
                        val desktop = paired && selected == 0
                        val combined = desktop && both
                        if (paired) DeviceTabs(!desktop, combined, listOf("Demo laptop"), selected) { id, combine ->
                            selected = id
                            both = combine
                        }
                        key(year, desktop, combined) {
                            val report = remember { story(year, desktop, combined) }
                            StoryPlayer(report, listOf(2026, 2025), { year = it }, { closed = true },
                                options, reduced = true)
                        }
                    }
                }
            }
        }
        fun select(label: String) {
            ui.onNodeWithText(label).assertIsDisplayed().assertHeightIsAtLeast(48.dp).performTouchInput { click() }
            ui.onNodeWithText(label).assertIsSelected()
        }
        fun preview() = ui.onNodeWithContentDescription("Preview snapshot").performClick()
        fun absent(name: String) = ui.onNodeWithContentDescription(name, substring = true).assertDoesNotExist()
        fun tabLuminance(name: String): Float {
            val bitmap = ui.onNodeWithText(name).captureCommittedImage().asAndroidBitmap()
            try {
                // A median avoids the rounded ends and any two-line text.
                return (1..9).map { x ->
                    Color.luminance(bitmap.getPixel(bitmap.width * x / 10, bitmap.height / 6))
                }.sorted()[4]
            } finally { bitmap.recycle() }
        }
        ui.onNodeWithText("This phone").assertIsSelected()
        ui.onNodeWithText("Pause").assertDoesNotExist()
        val selectedLuma = tabLuminance("This phone")
        val railLuma = tabLuminance("Combined")
        assertTrue("Expected a dark rail", railLuma < .1f)
        assertTrue("Selection must stand out", (selectedLuma + .05f) / (railLuma + .05f) >= 3f)
        capture("phone")
        preview()
        ready("Field Notes")
        select("Demo laptop")
        absent("Field Notes")
        ui.onNodeWithText("Next").performClick()
        capture("desktop-time")
        preview()
        ready("Lumen Studio")
        select("Combined")
        absent("Lumen Studio")
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithContentDescription("on both at once", substring = true).assertIsDisplayed()
        capture("combined")
        preview()
        ready("Lumen Studio")
        ui.onNodeWithText("Hide app names").performClick()
        ready("Busiest day,")
        ui.onNodeWithText("Landscape").performClick()
        ready("Busiest day,")
        absent("Lumen Studio")
        capture("hidden-landscape")
        ui.onNodeWithText("2026 ▾").performClick()
        ui.onNodeWithText("2025").performClick()
        ui.onNodeWithText("Save PNG").assertDoesNotExist()
        preview()
        ready("Wrapped 2025.")
        absent("Lumen Studio")
        ui.onNodeWithText("Show app names").performClick()
        ready("Lumen Studio")
        ui.onNodeWithText("Tap to enlarge").performClick()
        ui.onNodeWithContentDescription("Close snapshot").assertExists()
        ui.runOnIdle { paired = false }
        ui.onNodeWithContentDescription("Close snapshot").assertDoesNotExist()
        ui.onNodeWithText("Save PNG").assertDoesNotExist()
        absent("Lumen Studio")
        preview()
        ready("Field Notes")
        ui.onNodeWithText("Replay").performClick()
        ui.onNodeWithText("Next").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close Wrapped").performClick()
        ui.onNodeWithTag("story-screen").assertDoesNotExist()
    }

    private class Print(val options: PosterOptions) {
        val result = CompletableDeferred<Bitmap>()
        fun finish(color: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(if (options.landscape) 160 else 108,
                if (options.landscape) 108 else 160, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            result.complete(bitmap)
            return bitmap
        }
    }

    @Test fun pendingRetryAndOverlappingRequestsOnlyExportTheDisplayedImage() {
        val requests = CopyOnWriteArrayList<Print>()
        val outputs = CopyOnWriteArrayList<Pair<Boolean, Bitmap>>()
        val published = CopyOnWriteArrayList<Boolean>()
        val save = CompletableDeferred<Unit>()
        val share = CompletableDeferred<Unit>()
        var report by mutableStateOf(story(2026, desktop = true))
        var reduced by mutableStateOf(true)
        ui.setContent {
            HyprTheme {
                WrappedSurface {
                    Column(Modifier.fillMaxSize().testTag("story-screen")) {
                        StoryPlayer(report, listOf(report.year), {}, {}, options, reduced,
                            render = { _, _, style ->
                                val print = Print(style)
                                requests.add(print)
                                print.result.await()
                            },
                            export = { _, image, _, saving ->
                                outputs.add(saving to image)
                                (if (saving) save else share).await()
                                published.add(saving)
                            })
                    }
                }
            }
        }
        fun print() = ui.onNodeWithTag("wrapped-print", useUnmergedTree = true)
        fun disabled() {
            for (text in listOf("Save PNG", "Share")) ui.onNodeWithText(text).assertIsNotEnabled()
            ui.onNodeWithText("Tap to enlarge").assertDoesNotExist()
            ui.onNodeWithContentDescription("Lumen Studio", substring = true).assertDoesNotExist()
        }
        fun pending(index: Int): Print {
            ui.waitUntil(10_000) { requests.size > index }
            // The renderer starts before BoxWithConstraints measures its
            // children. Check the held print once the layout is on screen.
            ui.waitForIdle()
            assertEquals("Unexpected render sequence: ${requests.map { it.options }}", index + 1, requests.size)
            assertEquals(options.value, requests[index].options)
            disabled()
            ui.onNodeWithText("Preparing snapshot…").assertIsDisplayed()
            val size = print().fetchSemanticsNode().size
            val ratio = if (requests[index].options.landscape) 1600f / 1080 else 1080f / 1600
            assertEquals("Wrong print aspect", size.height * ratio, size.width.toFloat(), 2f)
            return requests[index]
        }
        fun action(text: String) = requireNotNull(ui.onNodeWithText(text)
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)

        // Reach the ticket paused, then enable motion. The first few frames
        // must already be poster paper, even with the painter held back.
        repeat(report.chapters.indexOf(Chapter.TICKET)) { ui.onNodeWithText("Next").performClick() }
        ui.onNodeWithContentDescription("Wrapped 2026. Desktop.", substring = true)
            .performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        ui.onNodeWithText("Done").performClick()
        ui.runOnIdle { reduced = false }
        ui.onNodeWithText("Play").assertExists()
        ui.mainClock.autoAdvance = false
        try {
            ui.onNodeWithText("Snapshot").performClick()
            ui.mainClock.advanceTimeBy(48)
            val frame = ui.onNodeWithTag("story-screen").captureCommittedImage().asAndroidBitmap()
            try { assertEquals(Chapter.POSTER.paper, frame.getPixel(2, frame.height / 2)) }
            finally { frame.recycle() }
        } finally { ui.mainClock.autoAdvance = true }
        val first = pending(0)
        val initial = print().fetchSemanticsNode().boundsInRoot
        val actions = ui.onNodeWithText("Save PNG").fetchSemanticsNode().boundsInRoot
        capture("preparing")
        for (name in listOf("Save PNG", "Share")) ui.onNodeWithText(name).performTouchInput { click() }
        first.finish(Color.RED)
        ready("Lumen Studio")
        assertEquals(initial, print().fetchSemanticsNode().boundsInRoot)
        assertEquals(actions, ui.onNodeWithText("Save PNG").fetchSemanticsNode().boundsInRoot)

        // Deliver a privacy tap and two stale actions before the next frame.
        val hide = action("Hide app names")
        val oldSave = action("Save PNG")
        val oldShare = action("Share")
        ui.runOnIdle { hide(); oldSave(); oldShare() }
        assertTrue(options.value.hideApps)
        assertTrue("A stale action exported an unredacted print", outputs.isEmpty())
        val hidden = pending(1)
        assertTrue(hidden.options.hideApps)
        val cleared = print().captureCommittedImage().asAndroidBitmap()
        try {
            assertEquals("The previous print is still visible", plum,
                cleared.getPixel(cleared.width / 8, cleared.height / 8))
        } finally { cleared.recycle() }
        ui.onNodeWithText("Use light").performClick()
        val light = pending(2)
        ui.onNodeWithText("Landscape").performClick()
        val wide = pending(3)
        assertEquals(PosterOptions(light = true, landscape = true, hideApps = true), wide.options)
        hidden.finish(Color.BLUE)
        light.finish(Color.YELLOW)
        disabled()
        assertTrue(outputs.isEmpty())
        assertTrue(wide.result.completeExceptionally(IllegalStateException("Synthetic failure")))
        // This rule uses StandardTestDispatcher. Let the suspended renderer
        // finish and the replacement action reach the measured layout.
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Preparing snapshot…").fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithText("Preview unavailable").assertIsDisplayed()
        ui.onNodeWithText("Retry preview").assertIsDisplayed()
        disabled()
        capture("retry")
        ui.onNodeWithText("Retry preview").performClick()
        val retry = pending(4)
        val current = retry.finish(Color.GREEN)
        ready("Busiest day,")
        val bitmap = print().captureCommittedImage().asAndroidBitmap()
        try { assertEquals(Color.GREEN, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)) }
        finally { bitmap.recycle() }

        val saveNow = action("Save PNG")
        val shareNow = action("Share")
        ui.runOnIdle { saveNow(); saveNow(); shareNow() }
        ui.waitUntil(10_000) { outputs.isNotEmpty() }
        ui.onNodeWithText("Share").assertIsNotEnabled()
        assertEquals(listOf(true to current), outputs.toList())
        save.complete(Unit)
        ready("Busiest day,")
        ui.onNodeWithText("Share").performClick()
        ui.waitUntil(10_000) { outputs.size >= 2 }
        ui.onNodeWithText("Save PNG").assertIsNotEnabled()
        assertEquals(listOf(true to current, false to current), outputs.toList())
        // Refresh a report in place, while its outgoing share is still suspended.
        ui.runOnIdle { report = story(2025, desktop = true) }
        val replacement = pending(5)
        share.complete(Unit)
        disabled()
        replacement.finish(Color.CYAN)
        ready("Wrapped 2025. Desktop.")
        assertEquals("A revoked share must not launch", listOf(true), published.toList())
        ui.onNodeWithText("Portrait").performClick()
        val abandoned = pending(6)
        ui.onNodeWithContentDescription("Previous story").performClick()
        abandoned.finish(Color.RED)
        ui.onNodeWithText("Snapshot").assertExists()
        ui.onNodeWithText("Save PNG").assertDoesNotExist()
        ui.onNodeWithText("Snapshot").performClick()
        pending(7).finish(Color.BLUE)
        ready("Busiest day,")
    }
}
