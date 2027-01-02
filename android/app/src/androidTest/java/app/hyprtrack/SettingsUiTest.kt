package app.hyprtrack

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class SettingsUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(ui.activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    @Composable private fun Compact(scale: Float, content: @Composable () -> Unit) {
        val density = Density(LocalDensity.current.density, scale)
        CompositionLocalProvider(LocalDensity provides density) {
            HyprTheme {
                Box(Modifier.safeDrawingPadding().size(320.dp, 410.dp)) { content() }
            }
        }
    }

    // A semantics click alone can activate an item behind another control or outside the viewport.
    private fun visible(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
        node.performScrollTo().assertIsDisplayed()
        val measured = node.fetchSemanticsNode()
        assertEquals(measured.size.height.toFloat(), measured.boundsInRoot.height, 1f)
        assertEquals(measured.size.width.toFloat(), measured.boundsInRoot.width, 1f)
        return node
    }

    private fun tap(label: String) {
        visible(ui.onNode(hasText(label) and hasClickAction()))
            .assertHeightIsAtLeast(48.dp).performTouchInput { click() }
    }

    @Test fun allSetupStepsScrollTogetherAndAllowBackAndSkipAtLargeText() {
        var scale by mutableFloatStateOf(1f)
        var finished = 0
        ui.setContent {
            key(scale) {
                Compact(scale) { SetupPage(State(), { error("Unexpected scanner") }) { finished++ } }
            }
        }
        for (size in listOf(1f, 1.3f, 2f)) {
            ui.runOnIdle { scale = size }
            visible(ui.onNodeWithText("Your history stays on your devices"))
            tap("Get started")
            visible(ui.onNodeWithText("Usage Access"))
            visible(ui.onNodeWithText("Reminder notifications"))
            tap("Continue")
            visible(ui.onNodeWithText("On your computer"))
            visible(ui.onNodeWithText("On this device"))
            visible(ui.onNodeWithText("Scan desktop QR code"))
            tap("Skip for now")
            visible(ui.onNodeWithText("Storage and retention"))
            visible(ui.onNodeWithContentDescription("Previous step")).performTouchInput { click() }
            tap("Skip for now")
            tap("Finish setup")
        }
        ui.runOnIdle { assertEquals(3, finished) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun returningFromSupportRestoresQueryScrollAndKeyboardFocus() {
        val state = StateRestorationTester(ui)
        state.setContent {
            Compact(1.3f) {
                Column(Modifier.fillMaxSize().testTag("settings-host").background(Color.Magenta)) {
                    Spacer(Modifier.fillMaxWidth().height(40.dp).testTag("reserved-header"))
                    SettingsPage(State()) {}
                }
            }
        }
        for (filter in listOf("", "support")) {
            if (filter.isNotEmpty()) {
                val search = ui.onNode(hasSetTextAction())
                search.performScrollTo().performTextInput(filter)
                search.performImeAction()
            }
            for (label in listOf("About and updates", "Troubleshooting")) {
                val row = visible(ui.onNodeWithText(label))
                val y = row.fetchSemanticsNode().positionInRoot.y
                row.performTouchInput { click() }
                ui.onNodeWithText(label).assertIsDisplayed()
                if (label == "About and updates") {
                    visible(ui.onNodeWithText("View releases"))
                    state.emulateSavedInstanceStateRestore()
                    visible(ui.onNodeWithContentDescription("Back to settings")).performTouchInput { click() }
                } else {
                    tap("Pairing")
                    ui.onNodeWithText("Connection diagnostics").assertIsDisplayed()
                    ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                }
                // Focus is restored after the index has measured its saved scroll offset.
                val source = ui.onNodeWithText(label)
                source.assertIsDisplayed()
                val header = ui.onNodeWithTag("reserved-header").fetchSemanticsNode().size
                val image = ui.onNodeWithTag("settings-host").captureCommittedImage().toPixelMap()
                for (py in 1 until header.height - 1 step 2) {
                    for (px in 1 until header.width - 1 step 2) {
                        if (image[px, py] != Color.Magenta) fail("Settings drew above the list at $px, $py after $label")
                    }
                }
                ui.mainClock.advanceTimeByFrame()
                val returned = source.assertIsFocused()
                assertEquals(y, returned.fetchSemanticsNode().positionInRoot.y, 2f)
                if (filter.isNotEmpty()) ui.onNode(hasSetTextAction()).assertTextContains(filter)
                returned.performKeyInput { pressKey(Key.Enter) }
                ui.onNodeWithContentDescription("Back to settings").assertIsDisplayed().performClick()
                ui.onNodeWithText(label).assertIsDisplayed().assertIsFocused()
            }
        }
    }

    @Test fun permissionOwnersAndThemeFallbackRemainReachableAtDoubleSize() {
        ui.setContent { Compact(2f) { SettingsPage(State()) {} } }
        tap("Tracking")
        tap("Review permissions")
        tap("Review notification counting")
        visible(ui.onNodeWithText("Reminder notifications"))
        visible(ui.onNodeWithText("Manage notification counting"))
        for (parent in listOf("Permissions", "Tracking", "settings")) {
            visible(ui.onNodeWithContentDescription("Back to $parent")).performTouchInput { click() }
        }
        tap("Appearance")
        for (label in listOf("Follow system", "Original HyprTrack", "Light", "Dark", "AMOLED", "Material You")) {
            val choice = visible(ui.onNodeWithText(label))
            if (label == "Material You" && Build.VERSION.SDK_INT < 31) choice.assertIsNotEnabled()
            else choice.assertIsEnabled()
        }
        visible(ui.onNodeWithText("Reduce motion")).assertIsEnabled()
        visible(ui.onNodeWithText("Haptic feedback")).assertIsEnabled()
    }

    @Test fun partialStorageAndDestructiveCancelDoNotMisleadOrErase() {
        var partial by mutableStateOf(true)
        ui.setContent {
            Compact(1.3f) {
                if (partial) Column(Modifier.verticalScroll(rememberScrollState())) {
                    StorageBreakdown(StorageUse(null, null, null, 48, 12))
                } else SettingsPage(State()) {}
            }
        }
        ui.onNodeWithText("Total unavailable").assertExists()
        ui.onNodeWithText("Installed app").assertTextContains("Unavailable")
        ui.onNodeWithText("Cache").assertTextContains("Unavailable")
        ui.onNodeWithText("History database").assertTextContains(formatBytes(48))
        ui.onNodeWithText("Database journals").assertTextContains(formatBytes(12))
        ui.onNodeWithText(formatBytes(60)).assertDoesNotExist()

        ui.runOnIdle { partial = false }
        tap("Privacy")
        for (action in listOf("Clear local history", "Reset HyprTrack")) {
            tap(action)
            ui.onNodeWithText("$action?").assertExists()
            ui.onNodeWithText("Imports skip any day that began before this action", substring = true).assertExists()
            visible(ui.onNode(hasText("Cancel") and hasAnyAncestor(isDialog()))).performTouchInput { click() }
            ui.onNodeWithText("$action?").assertDoesNotExist()
        }
        tap("Data export and import")
        visible(ui.onNodeWithText("Import missing days"))
        visible(ui.onNodeWithText("Only open a HyprTrack Android archive you trust."))
        visible(ui.onNodeWithText("Import history"))
    }

    @Test fun invalidSecondRecordRollsBackAndRetryOnlyAddsMissingDays() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "settings-test-${UUID.randomUUID()}.db"
        val today = LocalDate.of(2026, 6, 1)
        val yesterday = today.minusDays(1)
        val archive = ByteArrayOutputStream().apply {
            writeArchive(this, sequenceOf(yesterday, today).map {
                SavedDay(Day(it, mapOf("maps" to MINUTE)), emptyList())
            })
        }.toString("UTF-8")
        val malformed = archive.replace("\"date\":\"$today\"", "\"date\":\"$today\",\"date\":\"$today\"")
        assertNotEquals(archive, malformed)
        try {
            Ledger(context, name).use { ledger ->
                ledger.replace(Day(today, mapOf("notes" to 2 * MINUTE)), null)
                val failure = runCatching {
                    ledger.importHistory(malformed.byteInputStream(), Retention.ALL, today)
                }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
                assertEquals(listOf(today), ledger.days(yesterday, today).map { it.date })
                assertEquals(1, ledger.importHistory(archive.byteInputStream(), Retention.ALL, today))
                assertEquals(0, ledger.importHistory(archive.byteInputStream(), Retention.ALL, today))
                val imported = ledger.days(yesterday, today).associateBy { it.date }
                assertEquals(mapOf("notes" to 2 * MINUTE), imported.getValue(today).apps)
                assertEquals(mapOf("maps" to MINUTE), imported.getValue(yesterday).apps)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test fun billingDayChangesOnlyTheMobileMeterAndTheGoalWidgetFollowsBoth() {
        val today = LocalDate.of(2026, 4, 12)
        val state = State(allowed = true, today = today, days = listOf(
            Day(today.minusDays(1), mobile = mapOf("notes" to Transfer(3_000_000, 0))),
            Day(today, apps = mapOf("notes" to 15 * MINUTE), mobile = mapOf("notes" to Transfer(0, 2_000_000)))
        ))
        var billing by mutableIntStateOf(1)
        ui.setContent {
            Compact(1f) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GoalProgress(state, minutes = 60, mb = 10, billingDay = billing)
                }
            }
        }
        fun checkGoals(expected: Float) {
            val key = SemanticsProperties.ProgressBarRangeInfo
            val meters = ui.onAllNodes(SemanticsMatcher.keyIsDefined(key)).fetchSemanticsNodes()
            assertEquals(2, meters.size)
            assertEquals(.25f, meters[0].config[key].current, .001f)
            assertEquals(expected, meters[1].config[key].current, .001f)
            val widget = ui.onNodeWithText("Add screen time goal widget").assertHasClickAction().fetchSemanticsNode()
            assertTrue(widget.positionInRoot.y >= meters[1].positionInRoot.y + meters[1].size.height)
        }
        checkGoals(.5f)
        ui.runOnIdle { billing = 12 }
        checkGoals(.2f)
    }

    @Test fun focusIsOptionalAndPresetsUpdateTheAccessibleLength() {
        var enabled by mutableStateOf(false)
        ui.setContent {
            Compact(2f) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FocusPage(State(focusEnabled = enabled), wide = false) {}
                }
            }
        }
        ui.onNodeWithText("Start focus").assertDoesNotExist()
        ui.runOnIdle { enabled = true }
        visible(ui.onNodeWithText("15 min")).performTouchInput { click() }
        visible(ui.onNodeWithContentDescription("Session length, 15 minutes"))
        visible(ui.onNodeWithText("Start focus")).assertIsEnabled()
        ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("181")
        ui.onNodeWithText("Start focus").assertIsNotEnabled()
        ui.runOnIdle { enabled = false }
        ui.onNodeWithText("Start focus").assertDoesNotExist()
    }
}
