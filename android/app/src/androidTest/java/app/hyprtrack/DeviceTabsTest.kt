package app.hyprtrack

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DeviceTabsTest {
    @get:Rule val ui = createComposeRule()
    private var names by mutableStateOf(listOf("Studio", "Library"))
    private var selection by mutableStateOf(-1 to false)
    private val choices = mutableListOf<Pair<Int, Boolean>>()

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    @Test fun preferencesLeadsWithRoutesWhileDevicesLeadsWithPairing() {
        var preferences by mutableStateOf(true)
        val initial = Connect.state.value
        ui.setContent {
            HyprTheme {
                key(preferences) { ConnectPage(scan = false, close = {}, preferences = preferences) }
            }
        }
        val scanner = ui.onNodeWithText("Scan desktop QR code")
        val labels = listOf("Off", "Local network", "Direct internet")
        val routes = labels.map { ui.onNodeWithText(it) }
        for (first in listOf(true, false)) {
            ui.runOnIdle { preferences = first }
            ui.onNodeWithText(if (first) "Connection preferences" else "Connected devices").assertIsDisplayed()
            ui.onNodeWithText("Embedded Tailscale").assertDoesNotExist()
            ui.onNodeWithText("Paste pairing code").assertExists()
            val positions = routes.map { it.getUnclippedBoundsInRoot().top }
            assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
            val scanTop = scanner.getUnclippedBoundsInRoot().top
            if (first) {
                routes.first().assertIsDisplayed()
                assertTrue(scanTop > positions.last())
            } else {
                scanner.assertIsDisplayed()
                assertTrue(scanTop < positions.first())
            }
            if (initial.mode == "off") routes.first().assertIsSelected()
            if (BuildConfig.DIRECT_CONFIGURED) routes.last().assertIsEnabled()
            else routes.last().assertIsNotEnabled()
            assertEquals(initial.mode, Connect.state.value.mode)
        }
    }

    @Test fun pairingRequiresMatchingRouteUnexpiredCodeAndExplicitConfirmation() {
        fun invite(name: String, valid: Boolean = true) = JSONObject().put("name", name)
            .put("mode", "local").put("expires", if (valid) System.currentTimeMillis() / 1000 + 120 else 0L)
        var offer by mutableStateOf<JSONObject?>(invite("Studio"))
        var status by mutableStateOf(LinkState())
        val approved = mutableListOf<Pair<String, Boolean>>()
        ui.setContent {
            HyprTheme {
                offer?.let { current ->
                    InviteConfirmation(current, status, dismiss = { offer = null }) { enableLocal ->
                        approved += current.getString("name") to enableLocal
                        offer = null
                    }
                }
            }
        }
        ui.onNodeWithText("Enable local sharing and pair").assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle {
            assertTrue(approved.isEmpty())
            assertEquals("off", status.mode)
            offer = invite("Studio")
        }
        ui.onNodeWithText("Enable local sharing and pair").performClick()
        ui.runOnIdle {
            assertEquals(listOf("Studio" to true), approved)
            approved.clear()
            status = LinkState(mode = "direct")
            offer = invite("Studio")
        }
        ui.onNodeWithText("Choose Local network", substring = true).assertExists()
        ui.onNodeWithText("Pair").assertDoesNotExist()
        ui.onNodeWithText("Got it").performClick()
        ui.runOnIdle {
            status = LinkState(mode = "local")
            offer = invite("Studio", valid = false)
        }
        ui.onNodeWithText("This code has expired", substring = true).assertExists()
        ui.onNodeWithText("Pair").assertDoesNotExist()
        ui.onNodeWithText("Got it").performClick()
        ui.runOnIdle { offer = invite("Wrong desktop") }
        ui.onNodeWithText("Pair with Wrong desktop?").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle {
            assertTrue(approved.isEmpty())
            assertNull(offer)
            offer = invite("Studio")
        }
        ui.onNodeWithText("Pair with Studio?").assertIsDisplayed()
        ui.onNodeWithText("One-time code expires", substring = true).assertExists()
        ui.onNodeWithText("Pair").performClick()
        ui.runOnIdle { assertEquals(listOf("Studio" to false), approved) }
    }

    @Test fun switchingReportsComposesTheFirstRoomResultOnTheUiThread() {
        val today = LocalDate.now()
        var offset by mutableIntStateOf(0)
        val state = State(ready = true, today = today)
        ui.setContent {
            val date = today.minusDays(offset.toLong())
            DeviceReport(state, date, date) { _, rows, remote ->
                check(Looper.getMainLooper().isCurrentThread)
                check(!remote && rows.all { it.date == date })
                // Creating the real lazy layout also initializes its frame scheduler.
                LazyColumn(Modifier.safeDrawingPadding()) { item { Text(date.toString()) } }
            }
        }
        for (i in 0..7) {
            ui.runOnIdle { offset = i }
            val label = today.minusDays(i.toLong()).toString()
            ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(label).assertIsDisplayed()
        }
    }

    private fun show(width: Dp = 680.dp, fontScale: Float = 1f) {
        ui.setContent {
            HyprTheme {
                val density = Density(LocalDensity.current.density, fontScale)
                CompositionLocalProvider(LocalDensity provides density) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.width(width).testTag("tabs")) {
                            val (index, combined) = selection
                            DeviceTabs(phone = index < 0, both = combined, names = names, selected = index) { id, both ->
                                selection = id to both
                                choices += selection
                            }
                        }
                    }
                }
            }
        }
    }

    // A partially clipped node can pass assertIsDisplayed and a semantics click can bypass hit testing.
    private fun control(label: String, inMenu: Boolean = false): SemanticsNodeInteraction {
        val parent = if (inMenu) isPopup() else hasTestTag("tabs")
        val item = ui.onNode(hasAnyAncestor(parent) and hasClickAction() and hasText(label))
            .assertIsDisplayed().assertIsEnabled()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        val container = ui.onNode(parent).fetchSemanticsNode().boundsInRoot
        val node = item.fetchSemanticsNode()
        val bounds = node.boundsInRoot
        assertEquals("Clipped width of $label", node.size.width.toFloat(), bounds.width, 1f)
        assertEquals("Clipped height of $label", node.size.height.toFloat(), bounds.height, 1f)
        assertTrue("$label at $bounds outside $container", bounds.left >= container.left &&
            bounds.top >= container.top && bounds.right <= container.right && bounds.bottom <= container.bottom)
        return item
    }

    private fun SemanticsNodeInteraction.tap() = performTouchInput { click() }

    private fun choose(from: String, name: String) {
        control(from).tap()
        control(name, inMenu = true).tap()
        control(name).assertIsSelected()
    }

    @Test fun switchingDesktopsChangesWhichDeviceIsCombinedWithThePhone() {
        show()
        control("This phone").assertIsSelected()
        control("Choose desktop").assertIsNotSelected()
        ui.onAllNodes(hasClickAction()).assertCountEquals(2)
        choose("Choose desktop", "Studio")
        control("This phone").assertIsNotSelected()
        control("Phone + Studio").assertIsNotSelected().tap()
        control("Phone + Studio").assertIsSelected()
        control("Studio").assertIsNotSelected()
        choose("Studio", "Library")
        ui.onNodeWithText("Phone + Studio").assertDoesNotExist()
        control("Phone + Library").assertIsNotSelected().tap()
        control("Phone + Library").assertIsSelected()
        control("This phone").tap()
        control("This phone").assertIsSelected()
        control("Choose desktop").assertIsNotSelected()
        ui.onNodeWithText("Phone + Library").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(0 to false, 0 to true, 1 to false, 1 to true, -1 to false), choices)
        }
    }

    @Test fun identicalNamesRouteEachDesktopAndCombinedChoiceByIndex() {
        names = listOf("Studio", "Studio")
        show()
        choose("Choose desktop", "2 · Studio")
        control("Phone + 2 · Studio").tap()
        choose("2 · Studio", "1 · Studio")
        control("Phone + 1 · Studio").tap()
        ui.runOnIdle { assertEquals(listOf(1 to false, 1 to true, 0 to false, 0 to true), choices) }
    }

    @Test fun losingTheSelectedDesktopClearsItsControlsAndLeavesTheRemainingPeerReachable() {
        selection = 1 to true
        show(width = 240.dp, fontScale = 2f)
        control("Phone + Library").assertIsSelected()
        control("Library").tap()
        control("Library", inMenu = true).assertIsSelected()
        control("Studio", inMenu = true).assertIsNotSelected()
        ui.runOnIdle {
            // DeviceRange supplies phone mode when the selected peer is no longer online.
            names = listOf("Studio")
            selection = -1 to false
        }
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.onNodeWithText("Library", substring = true).assertDoesNotExist()
        control("This phone").assertIsSelected()
        control("Studio").assertIsNotSelected().tap()
        control("Studio").assertIsSelected()
        control("Combined").assertIsNotSelected().tap()
        control("Combined").assertIsSelected()
        ui.runOnIdle {
            names = emptyList()
            selection = -1 to false
        }
        ui.onAllNodes(hasClickAction()).assertCountEquals(0)
        ui.runOnIdle { assertEquals(listOf(0 to false, 0 to true), choices) }
    }

    @Test fun installedAppGetsItsRealIconWithoutBroadPackageVisibility() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val catalog = AppIdentities(context)
        assertEquals("HyprTrack", catalog.installed[context.packageName])
        val first = requireNotNull(catalog.icon(context.packageName))
        assertTrue(first.width > 0 && first.height > 0)
        assertSame(first, catalog.icon(context.packageName))
        assertNull(catalog.icon("desktop:" + context.packageName))
        assertNull(catalog.icon("com.example.hyprtrack.removed"))
    }

    @Test fun dashboardBarAndRailHaveFourLabeledTouchTargets() {
        var rail by mutableStateOf(false)
        var scale by mutableFloatStateOf(1f)
        var selected by mutableStateOf(TODAY)
        ui.setContent {
            HyprTheme {
                val density = Density(LocalDensity.current.density, scale)
                CompositionLocalProvider(LocalDensity provides density) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        val frame = Modifier.width(280.dp).testTag("tabs")
                        if (rail) Row(frame.fillMaxHeight()) { DashboardNavigation(true, selected) { selected = it } }
                        else Column(frame) { DashboardNavigation(false, selected) { selected = it } }
                    }
                }
            }
        }
        for (vertical in listOf(false, true)) for (size in listOf(1f, 2f)) {
            ui.runOnIdle { rail = vertical; scale = size }
            ui.onAllNodes(hasClickAction()).assertCountEquals(4)
            ui.onNodeWithTag("tab-$APPS").assertDoesNotExist()
            val labels = listOf("Today", "Insights", "Dataflow", "Settings")
            val positions = labels.map { label ->
                control(label).tap()
                val bounds = control(label).assertIsSelected().getUnclippedBoundsInRoot()
                ui.onAllNodes(isSelected()).assertCountEquals(1)
                val layouts = mutableListOf<TextLayoutResult>()
                ui.onNodeWithText(label, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single()
                assertFalse("Truncated $label at scale $size, rail=$vertical, box=${layout.size}, " +
                    "content=${layout.multiParagraph.width}×${layout.multiParagraph.height}", layout.hasVisualOverflow)
                assertEquals("A word wrapped in $label at scale $size, rail=$vertical", 1, layout.lineCount)
                bounds
            }
            val (today, insights, dataflow, settings) = positions
            when {
                vertical -> assertTrue(positions.zipWithNext().all { (a, b) -> a.bottom <= b.top + .01.dp })
                size == 1f -> assertTrue(positions.zipWithNext().all { (a, b) -> a.right <= b.left + .01.dp })
                else -> {
                    assertTrue(today.right <= insights.left + .01.dp && dataflow.right <= settings.left + .01.dp)
                    assertTrue(today.bottom <= dataflow.top + .01.dp && insights.bottom <= settings.top + .01.dp)
                    assertEquals(today.top, insights.top)
                    assertEquals(dataflow.top, settings.top)
                }
            }
            val layout = if (vertical) "rail" else "bar"
            val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "navigation")
            check(directory.isDirectory || directory.mkdirs())
            val bitmap = ui.onNodeWithTag("tabs").captureCommittedImage().asAndroidBitmap()
            try {
                val file = File(directory, "$layout-${size.toInt()}x.png")
                file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun narrowActivityShowsEveryChoiceAtNormalAndDoubleTextSize() {
        var scale by mutableFloatStateOf(1f)
        var view by mutableStateOf("Apps")
        ui.setContent {
            HyprTheme {
                val density = Density(LocalDensity.current.density, scale)
                CompositionLocalProvider(LocalDensity provides density) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.width(240.dp).testTag("tabs")) {
                            ActivityViews(false, view) { view = it }
                        }
                    }
                }
            }
        }
        for (size in listOf(1f, 2f)) {
            ui.runOnIdle { scale = size }
            for (label in listOf("Apps", "Timeline", "Installed", "Excluded")) {
                control(label).tap()
                control(label).assertIsSelected()
                val layouts = mutableListOf<TextLayoutResult>()
                ui.onNodeWithText(label, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertFalse("Truncated $label at scale $size", layouts.single().hasVisualOverflow)
            }
        }
    }

    @Test fun singleDesktopEllipsisKeepsTheFullAccessibleName() {
        val name = "Studio workstation " + "north wing ".repeat(6) + "42"
        names = listOf(name)
        show(width = 240.dp)
        control(name).assertContentDescriptionEquals(name).tap()
        control(name).assertIsSelected()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(name, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val text = layouts.single()
        assertTrue(text.isLineEllipsized(text.lineCount - 1))
    }

    @Test fun longNamesStayTappableInANarrowContainerAtDoubleFontScale() {
        val first = "North studio " + "workstation".repeat(7)
        val second = "South studio " + "workstation".repeat(7)
        names = listOf(first, second)
        show(width = 240.dp, fontScale = 2f)
        for (label in listOf("This phone", "Choose desktop")) {
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val result = layouts.single()
            assertFalse("Truncated $label at ${result.size}, content ${result.multiParagraph.width} x " +
                "${result.multiParagraph.height}, lines ${result.lineCount}", result.hasVisualOverflow)
        }
        choose("Choose desktop", second)
        control(second).assertContentDescriptionEquals(second)
        control("Phone + $second").assertContentDescriptionEquals("Phone + $second").tap()
        control("Phone + $second").assertIsSelected()
        choose(second, first)
        control("Phone + $first").tap()
        control("This phone").tap()
        control("This phone").assertIsSelected()
        ui.runOnIdle {
            assertEquals(listOf(1 to false, 1 to true, 0 to false, 0 to true, -1 to false), choices)
        }
    }
}
