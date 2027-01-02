package app.hyprtrack

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.espresso.action.ViewActions
import androidx.test.espresso.matcher.RootMatchers
import androidx.test.espresso.matcher.ViewMatchers
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ReportInteractionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val today = LocalDate.of(2024, 3, 1)
    private val yesterday = today.minusDays(1)
    private val id = "com.example.reader"

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(ui.activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    private fun tap(label: String) {
        ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
    }

    private fun backFromDialog() {
        // The activity behind a newly opened dialog can still be Espresso's
        // default root. Wait for the dialog itself to take window focus.
        ui.onAllNodes(isDialog()).assertCountEquals(1)
        Espresso.onView(ViewMatchers.isRoot())
            .inRoot(RootMatchers.isDialog())
            .perform(ViewActions.pressBack())
    }

    @Composable private fun Fixture(content: @Composable ColumnScope.() -> Unit) {
        HyprTheme {
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()), content = content)
        }
    }

    @Test fun denialShowsOneActionAndKeepsHistoryDistinctFromAnEmptyOrMeasuredZeroDay() {
        val empty = State(today = today, ready = true)
        var state by mutableStateOf(empty)
        ui.setContent {
            HyprTheme {
                val selection = remember { mutableStateOf<String?>(null) }
                ReportBody(TODAY, state, state.days, ReportRange(today, today), false, false, false, selection) {}
            }
        }
        ui.onAllNodesWithText("Allow Usage Access").assertCountEquals(1)
        ui.onNodeWithText("No saved readings", substring = true).assertExists()
        ui.onNodeWithText("Top apps").assertDoesNotExist()
        ui.onNodeWithText("Daily goal").assertExists()
        ui.onNodeWithText("Unavailable").assertExists()
        ui.onNodeWithText("Add widget").assertDoesNotExist()
        ui.runOnIdle { state = empty.copy(days = listOf(Day(today, apps = mapOf(id to 43 * MINUTE)))) }
        ui.onNodeWithText("Tracking is off").assertExists()
        ui.onNodeWithText("Saved readings", substring = true).assertExists()
        ui.onAllNodesWithText("43m").onFirst().assertExists()
        ui.runOnIdle { state = empty.copy(allowed = true) }
        ui.onNodeWithText("Tracking is off").assertDoesNotExist()
        ui.onNodeWithText("No readings").assertExists()
        ui.runOnIdle { state = state.copy(days = listOf(Day(today, sessions = emptyList()))) }
        ui.onNodeWithText("No readings").assertDoesNotExist()
        ui.onNodeWithText("0m").assertExists()
    }

    @Test fun typedLeapDaySurvivesRecreationAndModeSwitchAndInvalidDatesCannotApply() {
        val applied = mutableListOf<String>()
        var cancelled = 0
        val tester = StateRestorationTester(ui)
        tester.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HyprTheme {
                    Box(Modifier.fillMaxSize().safeDrawingPadding().widthIn(max = 320.dp)) {
                        CustomDates(ReportRange(today, today), today, true, { cancelled++ }) { applied += it }
                    }
                }
            }
        }
        tap("Enter dates")
        val fields = ui.onAllNodes(hasSetTextAction())
        fields.assertCountEquals(2)
        fields[1].performScrollTo().performTextReplacement("2024-02-29")
        ui.onNodeWithText("Apply dates").assertIsNotEnabled()
        ui.onNodeWithText("End date precedes start date").assertExists()
        fields[0].performScrollTo().performTextReplacement("2024-02-28")
        tester.emulateSavedInstanceStateRestore()
        fields[1].assertTextContains("2024-02-29")
        tap("Calendar")
        ui.onNodeWithText(ReportRange(yesterday, yesterday).label).assertExists()
        assertTrue(applied.isEmpty())
        tap("Apply dates")
        assertEquals(listOf("2024-02-28/2024-02-29"), applied)
        tap("Cancel")
        assertEquals(1, cancelled)
        assertEquals(1, applied.size)
    }

    @Test fun weeklyGridTapAndAccessibleSelectionAgreeAndResetRestoresPeak() {
        val monday = LocalDate.of(2024, 2, 26)
        val day = Day(monday, zoneId = "UTC", coverageThrough = monday.plusDays(1).start(ZoneOffset.UTC),
            hours = List(24) { if (it == 12) 32 * MINUTE else 0L })
        ui.setContent { Fixture { WeeklyRhythm(Report(listOf(day))) } }
        val plot = ui.onNodeWithContentDescription("Activity by weekday and hour")
        plot.performScrollTo().performTouchInput { click(Offset(width * .5f / 24, height * .5f / 7)) }
        ui.onNodeWithText("12 AM to 1 AM · 0m", substring = true).assertExists()
        plot.performSemanticsAction(SemanticsActions.SetProgress) { it(47f) }
        ui.onNodeWithText("11 PM to 12 AM · No reading", substring = true).assertExists()
        tap("Reset")
        ui.onNodeWithText("12 PM to 1 PM · 32m", substring = true).assertExists()
        ui.onNodeWithText("Reset").assertDoesNotExist()
    }

    @Test fun monthlyGroupingClipsToTheRangeAndDirectionUsesTheRightCounter() {
        val filters = FlowFilters(ui.activity.getSharedPreferences("report-fixture", Context.MODE_PRIVATE))
        val start = today.minusDays(6)
        val range = ReportRange(start, today)
        val report = Report(List(7) { n ->
            Day(start.plusDays(n.toLong()), traffic = mapOf(id to Transfer(30L, 4L)))
        })
        ui.setContent { Fixture { NetworkTrend(report, range, false, filters) } }
        tap("Monthly")
        ui.onNodeWithText(range.label).assertExists()
        ui.onNodeWithText("Partial month", substring = true).assertExists()
        ui.onNodeWithText("204 B", substring = true).assertExists()
        tap("Down")
        ui.onNodeWithText("180 B", substring = true).assertExists()
        tap("Up")
        ui.onNodeWithText("24 B", substring = true).assertExists()
        ui.onNodeWithContentDescription("Transfer history")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        ui.onNodeWithText(" · 4 B", substring = true).assertExists()
        ui.onNodeWithText(range.label).assertExists()
    }

    @Test fun serviceSearchAndUploadSortUseSeparateAppCounters() {
        val prefs = ui.activity.getSharedPreferences("report-sort-fixture", Context.MODE_PRIVATE)
        val filters = FlowFilters(prefs).apply { order = "Total" }
        val day = Day(today, traffic = mapOf(id to Transfer(800, 10), "camera" to Transfer(10, 390)), networks = 1)
        val state = State(today = today, days = listOf(day), labels = mapOf(id to "Reader", "camera" to "Camera"))
        ui.setContent { HyprTheme {
            LazyColumn(Modifier.fillMaxSize().safeDrawingPadding()) {
                dataflow(state, Report(state.days), ReportRange(today, today), null, filters, true, false) {}
            }
        } }
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("Sort · Total"))
        tap("Sort · Total")
        tap("Uploaded")
        list.performScrollToNode(hasText("Camera"))
        list.performScrollToNode(hasText("Reader"))
        val camera = ui.onNodeWithText("Camera").assertTextContains("400 B")
        val reader = ui.onNodeWithText("Reader").assertTextContains("810 B")
        assertTrue(camera.getUnclippedBoundsInRoot().top < reader.getUnclippedBoundsInRoot().top)
        list.performScrollToNode(hasSetTextAction())
        val search = ui.onNode(hasSetTextAction())
        search.performScrollTo().performTextReplacement("book")
        search.performImeAction()
        ui.onNodeWithText("No matching transfers.").assertExists()
        search.performTextReplacement("reader")
        search.performImeAction()
        reader.assertExists()
        camera.assertDoesNotExist()
        ui.onNodeWithText("Sort · Uploaded").assertExists()
    }

    @Test fun installedWithoutAReadingHasNoMeterAndOnlyAppsOffersTopApps() {
        val s = State(today = today, ready = true, allowed = true, labels = mapOf(id to "Reader"))
        ui.setContent {
            HyprTheme {
                val selection = remember { mutableStateOf<String?>(null) }
                ReportBody(APPS, s, emptyList(), ReportRange(today, today), false, false, false, selection) {}
            }
        }
        ui.onNodeWithTag("widget-add-Apps").assertExists()
        for (view in listOf("Timeline", "Excluded", "Installed")) {
            tap(view)
            ui.onNodeWithTag("widget-add-Apps").assertDoesNotExist()
        }
        ui.onNodeWithText("No reading").assertExists()
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
            useUnmergedTree = true).assertCountEquals(0)
        tap("Filters")
        tap("All types")
        tap("Productive")
        // AlertDialog actions sit outside the scrolling filter content.
        ui.onNodeWithText("Done").assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText("No apps match your search and filters.").assertExists()
        tap("Filters (1)")
        ui.onNodeWithText("Reset").assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText("Reader").assertExists()
    }

    @Test fun hourFilterDoesNotNarrowTheDayWarning() {
        val day = Day(today, apps = mapOf(id to 35 * MINUTE),
            hours = List(24) { when (it) { 9 -> 10 * MINUTE; 10 -> 25 * MINUTE; else -> 0L } })
        ui.setContent { HyprTheme { DeleteDayButton(day, 9) } }
        ui.onNodeWithText("Delete day").performClick()
        ui.onNodeWithText("including 35m", substring = true).assertExists()
        ui.onNodeWithText("only accounts for 10m", substring = true).assertExists()
        tap("Cancel")
        ui.onNode(isDialog()).assertDoesNotExist()
    }

    @Test fun timelineDistinguishesDayRemovalFromOneSessionBeforeConfirming() {
        val start = today.start(ZoneOffset.UTC) + 9 * 60 * MINUTE
        val day = Day(today, zoneId = "UTC").withSessions(listOf(AppSession(id, start, start + 10 * MINUTE)))
        val state = State(today = today, ready = true, allowed = true, labels = mapOf(id to "Reader"))
        ui.setContent {
            HyprTheme {
                val selection = remember { mutableStateOf<String?>(null) }
                ReportBody(APPS, state, listOf(day), ReportRange(today, today), false, false, false, selection) {}
            }
        }
        tap("Timeline")
        val list = ui.onNode(hasScrollToIndexAction())
        val dayButton = hasText("Delete day") and hasClickAction()
        list.performScrollToNode(dayButton)
        ui.onNode(dayButton).performScrollTo().performClick()
        ui.onNodeWithText("entire day from this phone, including 10m", substring = true).assertExists()
        tap("Cancel")
        val sessionButton = hasContentDescription("Delete Reader session at", substring = true)
        list.performScrollToNode(sessionButton)
        ui.onNode(sessionButton).performScrollTo().performClick()
        ui.onNodeWithText("Data transfers are unchanged.", substring = true).assertExists()
        backFromDialog()
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNode(sessionButton).assertExists()
    }

    @Test fun exclusionPickerRequiresConfirmationAndBackAndCancelLeaveTheAppTracked() {
        val s = State(today = today, labels = mapOf(id to "Reader", "another" to "Browser"))
        val changes = mutableListOf<Pair<String, Boolean>>()
        ui.setContent { HyprTheme { ExclusionList(s, {}) { key, excluded -> changes += key to excluded } } }
        ui.onNode(hasSetTextAction()).performTextInput("Read")
        ui.onNode(hasSetTextAction()).performImeAction()
        fun open() {
            ui.onNode(hasSetTextAction()).assertTextContains("Read")
            ui.onNodeWithText("Browser").assertDoesNotExist()
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Reader"))
            ui.onNodeWithText("Reader").performScrollTo().performClick()
            ui.onAllNodes(isDialog()).assertCountEquals(1)
            ui.onNode(hasSetTextAction()).assertDoesNotExist()
            ui.onNodeWithText("Exclude Reader?").assertExists()
            ui.onNodeWithText("$id) on this phone", substring = true).assertExists()
            ui.onNodeWithText("daily limit, goal and notification count", substring = true).assertExists()
            assertTrue(changes.isEmpty())
        }
        open()
        tap("Cancel")
        open()
        backFromDialog()
        ui.onNodeWithText("Exclude Reader?").assertDoesNotExist()
        open()
        tap("Delete and exclude")
        assertEquals(listOf(id to true), changes)
    }

    @Test fun selectingADayDeletesOnlyThatDayAndExcludingRemovesTheRemainingAppHistory() {
        val context = ui.activity.applicationContext
        val file = "report-" + UUID.randomUUID() + ".db"
        try {
            Ledger(context, file).use { ledger ->
                for (date in listOf(yesterday, today)) {
                    val start = date.start(ZoneOffset.UTC)
                    ledger.replace(Day(date, zoneId = "UTC").withSessions(listOf(
                        AppSession(id, start, start + MINUTE), AppSession("other", start + MINUTE, start + 2 * MINUTE)
                    )), null)
                }
                val removals = mutableListOf<LocalDate>()
                var exclude = false
                var dates by mutableStateOf(listOf(yesterday, today))
                ui.setContent { Fixture {
                    AppHistoryActions("Reader", id, dates, { exclude = true }) { removals += it }
                } }
                tap("Delete a day of app history…")
                tap(yesterday.toString())
                ui.onNodeWithText("on this phone for $yesterday only", substring = true).assertExists()
                tap("Cancel")
                assertTrue(removals.isEmpty())
                tap("Delete a day of app history…")
                tap(today.toString())
                tap("Delete history")
                assertEquals(listOf(today), removals)
                ledger.deleteApp(removals.single(), id)
                assertEquals(listOf(true, false), ledger.days(yesterday, today).map { id in it.apps })
                ui.runOnIdle { dates = listOf(yesterday) }
                tap("Delete app history for $yesterday…")
                ui.onNodeWithText("on this phone for $yesterday only", substring = true).assertExists()
                backFromDialog()
                ui.onNode(isDialog()).assertDoesNotExist()
                assertEquals(listOf(today), removals)
                tap("Exclude and delete local history…")
                assertFalse(exclude)
                tap("Delete and exclude")
                assertTrue(exclude)
                ledger.setExcluded(id, exclude, today.plusDays(1).start(ZoneOffset.UTC))
                assertEquals(setOf(id), ledger.excluded())
                assertEquals(listOf(setOf("other"), setOf("other")), ledger.days(yesterday, today).map { it.apps.keys })
            }
        } finally {
            context.deleteDatabase(file)
        }
    }
}
