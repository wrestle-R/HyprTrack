package app.hyprtrack

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.widget.DatePicker
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions
import androidx.test.espresso.matcher.RootMatchers
import androidx.test.espresso.matcher.ViewMatchers
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.*
import org.junit.Assume
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.concurrent.timer

class JourneysTest {
    // Room and icon loads can complete on a worker during a range change.
    // Queue their continuations on the Compose test clock instead of
    // letting the unconfined test dispatcher resume composition inline.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val ui = createAndroidComposeRule<MainActivity>(effectContext = StandardTestDispatcher())
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.tracker
    private val scheduler get() = app.getSystemService(JobScheduler::class.java)
    private val notifications get() = app.getSystemService(NotificationManager::class.java)
    private var diagnostics: java.util.Timer? = null

    @Before fun disposableOnly() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        Assume.assumeTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        // The outer CI timeout can stop the runner before JUnit reports a failure.
        // Capture only method names and stack locations, never view or history contents.
        val test = Thread.currentThread()
        val main = android.os.Looper.getMainLooper().thread
        diagnostics = timer("journey-diagnostics", daemon = true, initialDelay = 60_000L, period = 60_000L) {
            for (thread in listOf(test, main)) {
                val trace = thread.stackTrace.take(36).joinToString("\n")
                android.util.Log.i("HTJourney", "${thread.name} ${thread.state}\n$trace")
            }
        }
    }

    @After fun stopDiagnostics() { diagnostics?.cancel() }

    private fun command(input: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(input)).use {
            it.readBytes().toString(Charsets.UTF_8).trim()
        }

    private fun usageAccess(allow: Boolean) {
        command("appops set ${app.packageName} GET_USAGE_STATS ${if (allow) "allow" else "deny"}")
        ui.waitUntil(15_000) { app.hasUsageAccess() == allow }
    }

    private fun grantNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            command("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        }
        ui.waitUntil(10_000) { app.notificationsEnabled() }
    }

    // CI starts each method in a separate process. Only the reboot pair shares state.
    private fun reset(onboarding: Boolean = false) {
        usageAccess(false)
        runBlocking {
            app.erase(reset = true).join()
            check(app.prefs.edit().putBoolean("reduceMotion", true)
                .putBoolean("setupComplete", !onboarding).commit())
            app.refresh()
        }
        assertFalse(app.state.value.allowed)
        assertFalse(app.state.value.focusEnabled)
        if (onboarding) show("Get started") else show("Tracking is off")
    }

    private fun exists(matcher: SemanticsMatcher) =
        ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(15_000) { exists(matcher) }
        return ui.onNode(matcher)
    }

    private fun show(label: String) = find(hasText(label)).assertExists()

    private fun tap(matcher: SemanticsMatcher) {
        android.util.Log.i("HTJourney", "Find " + matcher.description)
        val node = find(matcher)
        // A chip in a horizontally scrolling row can be far above the outer
        // vertical viewport. Move each axis independently with a bounded
        // number of attempts. Always verify visibility before tapping.
        for (attempt in 0 until 6) {
            val target = node.fetchSemanticsNode()
            val moved = ui.runOnIdle {
                val center = target.positionInRoot + androidx.compose.ui.geometry.Offset(
                    target.size.width / 2f, target.size.height / 2f)
                val parents = generateSequence(target.parent) { it.parent }
                parents.any { parent ->
                    val scroll = parent.config.getOrNull(SemanticsActions.ScrollBy)?.action
                        ?: return@any false
                    val x = center.x - parent.positionInRoot.x
                    val y = center.y - parent.positionInRoot.y
                    val dx = if (SemanticsProperties.HorizontalScrollAxisRange in parent.config &&
                        (x < 0 || x >= parent.size.width)) x - parent.size.width / 2f else 0f
                    val dy = if (SemanticsProperties.VerticalScrollAxisRange in parent.config &&
                        (y < 0 || y >= parent.size.height)) y - parent.size.height / 2f else 0f
                    (dx != 0f || dy != 0f) && scroll(dx, dy)
                }
            }
            if (!moved) break
            // ScrollBy can enqueue a coroutine before the list requests
            // layout. Give that work a frame before reading bounds again.
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
        }
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun tap(label: String) = tap(hasText(label) and hasClickAction())
    private fun icon(label: String) = tap(hasContentDescription(label))
    private fun dialog(label: String) = tap(hasText(label) and hasAnyAncestor(isDialog()))

    private fun tab(name: String) {
        tap(hasTestTag("tab-$name"))
        ui.onNodeWithTag("tab-$name").assertIsSelected().assertTextContains(name)
    }

    private fun openActivity() {
        tab(TODAY)
        ui.onNodeWithTag("tab-$APPS").assertDoesNotExist()
        // Top apps lives in the first report item, which can be taller than
        // a small screen. Scroll that item into composition and let tap()
        // bring its button into the viewport with bounded scrolls.
        find(hasScrollToIndexAction())
        scrollActivityTo(0)
        if (!exists(hasText("All apps") and hasClickAction())) scrollActivityTo(1)
        tap("All apps")
        find(hasContentDescription("Back"))
        show("Activity")
        ui.onNodeWithTag("tab-$TODAY").assertIsSelected()
    }

    private fun systemBack() {
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    private fun setup(capture: (String) -> Unit = {}) {
        capture("01-welcome")
        tap("Get started")
        show("Allow Usage Access")
        capture("02-permissions")
        tap("Continue")
        show("Scan desktop QR code")
        show("Skip for now")
        capture("03-skip-pairing")
        tap("Skip for now")
        show("Finish setup")
        capture("04-setup-options")
        tap("Finish setup")
        show("Tracking is off")
        assertTrue(app.prefs.getBoolean("setupComplete", false))
    }

    private fun wellbeing() {
        tab("Settings")
        tap("Focus and wellbeing")
        show("Enable Focus")
    }

    private fun assertNoFocusTab() {
        ui.onNodeWithTag("tab-Focus").assertDoesNotExist()
        ui.onNodeWithText("Focus").assertDoesNotExist()
        ui.onNodeWithText("Start focus").assertDoesNotExist()
        ui.onNodeWithText("Open Focus").assertDoesNotExist()
    }

    @Test fun firstVisitAndFocus() {
        reset(onboarding = true)
        setup()
        ui.activityRule.scenario.recreate()
        show("Tracking is off")
        ui.onNodeWithText("Get started").assertDoesNotExist()
        assertNoFocusTab()
        // No permission and no readings. The app list must still be reachable.
        openActivity()
        activityList().performScrollToNode(hasText("Installed"))
        tap("Installed")
        icon("Back")
        show("HyprTrack")
        runBlocking { app.startFocus(1).join() }
        assertNull(app.timer())

        wellbeing()
        show("Enable Focus").assertIsOff()
        assertNoFocusTab()
        tap("Enable Focus")
        show("Open Focus")
        show("Enable Focus").assertIsOn()
        ui.onNodeWithTag("tab-Focus").assertDoesNotExist()
        tap("Open Focus")
        show("Pomodoro").assertIsOff()
        tap("Pomodoro")
        show("Short break")
        show("Long break")
        show("Daily reminder").assertIsOff()
        tap("Pomodoro")
        show("Pomodoro").assertIsOff()
        tap("15 min")
        tap("Start focus")
        show("End session")
        val running = requireNotNull(app.timer())
        assertEquals(15 * MINUTE, running.duration)
        ui.activityRule.scenario.recreate()
        show("End session")
        assertEquals(running, app.timer())
        assertTrue(app.state.value.focusEnabled)
        tap("End session")
        dialog("End session")
        show("Start focus")
        assertNull(app.timer())

        // Disabling an active timer must leave previously completed sessions intact.
        val yesterday = LocalDate.now().minusDays(1)
        val start = yesterday.start(ZoneId.systemDefault()) + 9 * 60 * MINUTE
        Ledger(app).use { it.addFocus(start, yesterday, 25 * MINUTE) }
        tap("Start focus")
        show("End session")
        wellbeing()
        tap("Enable Focus")
        dialog("Turn off Focus")
        ui.waitUntil(15_000) { !app.state.value.focusEnabled && app.timer() == null }
        show("Enable Focus").assertIsOff()
        assertNoFocusTab()
        tab("Today")
        ui.activityRule.scenario.recreate()
        show("Tracking is off")
        assertNoFocusTab()
        assertFalse(app.state.value.focusEnabled)
        assertNull(app.timer())
        assertNull(scheduler.getPendingJob(104))
        runBlocking { app.setFocusEnabled(true).join() }
        assertNull(app.timer())
        assertEquals(25 * MINUTE, runBlocking { app.range(yesterday, yesterday) }.single().focusMs)
        runBlocking { app.setFocusEnabled(false).join() }
    }

    private fun chooseRange(label: String) {
        icon("Choose date range")
        dialog(label)
        find(hasContentDescription("Choose date range")).assertTextContains(label)
    }

    private fun activityList() = ui.onNode(hasScrollToIndexAction() and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    private fun scrollActivityTo(index: Int) {
        activityList().performScrollToIndex(index)
        ui.mainClock.advanceTimeByFrame()
        ui.waitForIdle()
    }

    private fun openNotes() {
        show("Find an app")
        val notes = hasText("Field Notes") and hasClickAction()
        if (!exists(notes)) scrollActivityTo(1)
        tap(notes)
        show("Total usage")
        show("14") // Two Field Notes sessions per day in the selected week.
    }

    private fun timeline(capture: (String) -> Unit = {}) {
        tap("Timeline")
        val chart = hasContentDescription("Filter sessions by hour")
        if (!exists(chart)) scrollActivityTo(1)
        find(chart).performSemanticsAction(SemanticsActions.SetProgress) { it(9f) }
        show("Show all hours")
        capture("10b-timeline")
        tap("Show all hours")
        scrollActivityTo(0)
        tap("Apps")
    }

    private fun editDate(field: String, date: LocalDate) {
        dialog(field)
        val picker = ViewMatchers.isAssignableFrom(DatePicker::class.java)
        onView(picker).inRoot(RootMatchers.isDialog()).perform(object : ViewAction {
            override fun getDescription() = "Choose a date in Android's calendar"
            override fun getConstraints() = picker
            override fun perform(uiController: UiController, view: View) {
                (view as DatePicker).updateDate(date.year, date.monthValue - 1, date.dayOfMonth)
                uiController.loopMainThreadUntilIdle()
            }
        })
        onView(ViewMatchers.withId(android.R.id.button1)).inRoot(RootMatchers.isDialog()).perform(ViewActions.click())
    }

    @Test fun importedReportAndLimits() {
        reset()
        usageAccess(true)
        runBlocking { app.refresh(force = true) }
        assertTrue(app.state.value.allowed)
        SyntheticHistory.seed(app, 14)
        runBlocking { app.refresh() }
        app.state.value = app.state.value.copy(labels = SyntheticHistory.labels)
        show("Screen time")
        assertNoFocusTab()
        icon("Choose date range")
        for (range in listOf("Today", "Yesterday", "Last 7 days", "Last 30 days", "This month",
                "This year", "Custom date range")) {
            ui.onNode(hasText(range) and hasAnyAncestor(isDialog())).assertExists()
        }
        dialog("Custom date range")
        show("Apply dates")
        dialog("Cancel")
        find(hasContentDescription("Choose date range")).assertTextContains(TODAY)
        chooseRange("Last 7 days")
        icon("Choose date range")
        dialog("Custom date range")
        val today = app.state.value.today
        val separateDates = exists(hasText("From") and hasAnyAncestor(isDialog()))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2) assertTrue(separateDates)
        val start = today.minusDays(if (separateDates) 8 else 6)
        val end = if (separateDates) today.minusDays(1) else today
        if (separateDates) {
            editDate("From", start)
            editDate("Through", end)
        }
        dialog("Apply dates")
        find(hasContentDescription("Choose date range")).assertTextContains("Custom")
        assertEquals("$start/$end", app.prefs.getString("range", null))
        chooseRange("Last 7 days")
        find(hasContentDescription("Screen time by day"))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        tap("Reset")
        tab("Insights")
        show("Weekly rhythm")
        ui.onNodeWithText("Focus time").assertDoesNotExist()
        tab("Dataflow")
        show("Total transferred")
        openActivity()
        show("Find an app")
        timeline()
        openNotes()
        // Simulate midnight without changing the system clock. Six of the
        // seven seeded days remain in the new window. Restoring the date
        // must bring all fourteen sessions back in the same app detail.
        val before = app.state.value
        try {
            val tomorrow = before.today.plusDays(1)
            ui.runOnUiThread { app.state.value = before.copy(today = tomorrow) }
            show(ReportRange.selected("Last 7 days", tomorrow).label)
            show("12")
            find(hasContentDescription("Back to report"))
        } finally {
            ui.runOnUiThread { app.state.value = before }
        }
        show(ReportRange.selected("Last 7 days", before.today).label)
        show("14")
        chooseRange("Yesterday")
        show("Total usage")
        show("2")
        chooseRange("Last 7 days")
        show("14")
        find(hasContentDescription("Back to report"))
        tap("Add limit")
        val input = find(hasSetTextAction() and hasAnyAncestor(isDialog()))
        input.performTextReplacement("15")
        dialog("Save limit")
        ui.waitUntil(15_000) { app.state.value.limits[SyntheticHistory.NOTES] == 15 }
        ui.waitUntil(15_000) { scheduler.getPendingJob(104)?.intervalMillis == 15 * MINUTE }
        ui.onNodeWithContentDescription("Back").assertDoesNotExist()
        systemBack()
        ui.onNodeWithContentDescription("Back to report").assertDoesNotExist()
        show("Find an app")
        systemBack()
        show("HyprTrack")
        ui.onNodeWithTag("tab-$TODAY").assertIsSelected()
        wellbeing()
        show("Enable Focus").assertIsOff()
        tap("App limits")
        tap("Add limit")
        show("Search apps")
        dialog("Cancel")
        tap("Field Notes")
        dialog("Remove limit")
        ui.waitUntil(15_000) { SyntheticHistory.NOTES !in app.state.value.limits }
        assertFalse(app.state.value.focusEnabled)

        tab("Today")
        usageAccess(false)
        runBlocking { app.refresh(force = true) }
        show("Tracking is off")
        assertFalse(app.state.value.allowed)
        assertNull(scheduler.getPendingJob(104))
        usageAccess(true)
        runBlocking { app.refresh(force = true) }
        show("Screen time")
        ui.onNodeWithText("Tracking is off").assertDoesNotExist()
        assertTrue(app.state.value.allowed)
        assertTrue(scheduler.getPendingJob(104)!!.isPersisted)
    }

    private fun openConnect(entry: String) {
        tap(entry)
        show("Scan desktop QR code")
        show("Connected devices")
    }

    private fun backFromConnect() {
        systemBack()
        show("Search settings")
    }

    @Test fun settingsAndRetention() {
        reset()
        val today = app.state.value.today
        val old = today.minusMonths(4)
        Ledger(app).use {
            it.replace(Day(old, mapOf(SyntheticHistory.NOTES to 30 * MINUTE)), null)
            it.replace(Day(today, mapOf(SyntheticHistory.NOTES to MINUTE)), null)
        }
        tab("Settings")
        show("Search settings")
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput("appearance")
        search.performImeAction()
        show("Appearance")
        ui.onNodeWithText("Storage and retention").assertDoesNotExist()
        icon("Clear search")
        tap("Appearance")
        tap("AMOLED")
        ui.waitUntil(10_000) { app.prefs.getString("theme", null) == "amoled" }
        icon("Back to settings")
        openConnect("Connected devices")
        backFromConnect()
        openConnect("Connection preferences")
        backFromConnect()
        tap("Privacy")
        tap("Inspect activity")
        find(hasContentDescription("Back"))
        ui.onNodeWithTag("tab-$MORE").assertIsSelected()
        icon("Back")
        show("Your records")
        // A new widget intent must discard the previous Settings origin.
        ui.activityRule.scenario.onActivity { activity ->
            // ActivityScenario identifies its activity by the launch filter
            // even after onNewIntent. Preserve it while delivering a new route.
            activity.startActivity(Intent(activity.intent)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("page", WidgetKind.Apps.page).putExtra("fromWidget", WidgetKind.Apps.name))
        }
        find(hasContentDescription("Back"))
        show("Activity")
        ui.onNodeWithTag("tab-$TODAY").assertIsSelected()
        find(hasContentDescription("Choose date range")).assertTextContains(TODAY)
        systemBack()
        show("HyprTrack")
        tab(MORE)
        tap("Storage and retention")
        tap("Privacy mode")
        dialog("Cancel")
        assertEquals(Retention.SMART, app.state.value.retention)
        assertEquals(30 * MINUTE, runBlocking { app.range(old, old) }.single().total)
        tap("Privacy mode")
        dialog("Delete older history")
        ui.waitUntil(15_000) { app.state.value.retention == Retention.PRIVATE }
        assertTrue(runBlocking { app.range(old, old) }.isEmpty())
        assertEquals(MINUTE, runBlocking { app.range(today, today) }.single().total)
    }

    @Test fun sampleSnapshotsAndWidgetLayouts() {
        reset()
        val date = app.state.value.today
        val report = Report(listOf(Day(date, mapOf(SyntheticHistory.NOTES to 3 * MINUTE))))
        val story = YearStory(report, date.year, SyntheticHistory.labels)
        val art = StoryArt(app)
        val choices = listOf(true, false)
        for (light in choices) for (landscape in choices) for (hide in choices) {
            val image = art.poster(story, light, landscape, hideApps = hide)
            try {
                assertEquals(if (landscape) 1600 else 1080, image.width)
                assertEquals(if (landscape) 1080 else 1600, image.height)
                assertEquals(if (light) cream else plum, image.getPixel(0, 0))
                // Sample the cards, avoiding assertions about individual glyphs.
                fun coverage(x: Int, y: Int, expected: Int) = (0 until 20).sumOf { row ->
                    (0 until 20).count { col -> image.getPixel(x + col * 25, y + row * 10) == expected }
                }
                assertTrue(coverage(50, 80, orange) > 160)
                assertTrue(coverage(if (landscape) 910 else 50, if (landscape) 60 else 456,
                    0xffc1adff.toInt()) > 160)
                val uri = runBlocking { saveImage(app, image, date.year) }
                try {
                    val saved = app.contentResolver.openInputStream(uri)!!.use {
                        requireNotNull(BitmapFactory.decodeStream(it))
                    }
                    try { assertTrue(image.sameAs(saved)) } finally { saved.recycle() }
                } finally {
                    app.contentResolver.delete(uri, null, null)
                }
                // Check the stream the receiving app would see without opening
                // the system chooser or sending anything to another app.
                val share = runBlocking { snapshotIntent(app, image) }
                val stream = requireNotNull(share.clipData?.getItemAt(0)?.uri)
                try {
                    assertEquals(Intent.ACTION_SEND, share.action)
                    assertEquals("image/png", share.type)
                    assertEquals("${app.packageName}.snapshot", stream.authority)
                    assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, share.flags)
                    assertEquals(stream, IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java))
                    val shared = app.contentResolver.openInputStream(stream)!!.use {
                        requireNotNull(BitmapFactory.decodeStream(it))
                    }
                    try { assertTrue(image.sameAs(shared)) } finally { shared.recycle() }
                } finally {
                    assertEquals(1, app.contentResolver.delete(stream, null, null))
                }
            } finally {
                image.recycle()
            }
        }

        val manager = AppWidgetManager.getInstance(app)
        fun providers() = manager.installedProviders.filter { it.provider.packageName == app.packageName }
        fun names() = providers().map { it.provider.className.substringAfterLast('.') }.toSet()
        val standard = setOf("TodayWidget", "GoalWidget", "TopAppsWidget", "WeekWidget",
            "PickupsWidget", "NetworkWidget")
        val focus = ComponentName(app, FocusWidget::class.java)
        fun checkWidgets(enabled: Boolean) {
            val expected = if (enabled) standard + "FocusWidget" else standard
            val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else if (Build.VERSION.SDK_INT < 31) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            assertEquals(enabled, app.state.value.focusEnabled)
            assertEquals(state, app.packageManager.getComponentEnabledSetting(focus))
            // Android batches PACKAGE_CHANGED after DONT_KILL_APP. Check the real
            // provider list too, without querying the package manager every frame.
            val deadline = SystemClock.elapsedRealtime() + 40_000L
            while (names() != expected && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(250)
            }
            assertEquals(expected, names())
        }
        checkWidgets(false)
        runBlocking { app.setFocusEnabled(true).join() }
        checkWidgets(true)
        ui.runOnIdle {
            providers().forEach {
                assertEquals(AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, it.widgetCategory)
                val widget = RemoteViews(app.packageName, it.initialLayout).apply(app, FrameLayout(app))
                assertNotNull(widget.findViewById<TextView>(R.id.caption))
            }
        }
        runBlocking { app.setFocusEnabled(false).join() }
        checkWidgets(false)
    }

    @Test fun limitsOnlyRemindOnce() {
        reset()
        usageAccess(true)
        grantNotifications()
        runBlocking { app.refresh(force = true) }
        val id = "org.example.book"
        Ledger(app).use { it.replace(Day(LocalDate.now(), mapOf(id to 60 * MINUTE)), null) }
        runBlocking { app.setLimit(id, 45).join() }
        fun notified() = notifications.activeNotifications.any { it.tag == id && it.id == 11 }
        ui.waitUntil(10_000) { notified() }
        notifications.cancel(id, 11)
        ui.waitUntil(10_000) { !notified() }
        runBlocking { app.refresh(force = true) }
        assertTrue((app.state.value.current.apps[id] ?: 0) >= 45 * MINUTE)
        assertFalse(notified())
        assertFalse(app.state.value.focusEnabled)
        assertEquals(45, app.state.value.limits[id])
        runBlocking { app.setLimit(id, 0).join() }
    }

    @Test fun focusCompletionInBackground() {
        reset()
        grantNotifications()
        runBlocking {
            app.setFocusEnabled(true).join()
            app.startFocus(1).join()
        }
        val timer = requireNotNull(app.timer())
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        try {
            // Move both clocks back together so completion lands on today's date,
            // even if CI started the test in the last minute before midnight.
            check(app.prefs.edit().putLong("start", timer.started - timer.duration)
                .putLong("elapsed", SystemClock.elapsedRealtime() - 10).commit())
            runBlocking { app.refresh(); app.refresh() }
            assertNull(app.timer())
            assertEquals(timer.duration, app.state.value.current.focusMs)
            ui.waitUntil(10_000) { notifications.activeNotifications.any { it.id == 42 } }
        } finally {
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            runBlocking { app.setFocusEnabled(false).join() }
        }
        ui.waitUntil(10_000) { notifications.activeNotifications.none { it.id == 42 } }
        // The dashboard survives repeated returns from the launcher. Force
        // a report refresh while stopped to also exercise the new observer.
        repeat(3) {
            show("Tracking is off")
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            try { runBlocking { app.refresh(force = true) } }
            finally { ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED) }
        }
        show("Tracking is off")
    }

    private fun openWrapped() {
        tab("Settings")
        tap("HyprTrack Wrapped")
        show("Next")
    }

    private fun waitForPoster(hidden: Boolean = false) {
        find(hasText("Save PNG") and isEnabled()).assertExists()
        val detail = if (hidden) "Busiest day," else "Most used app,"
        find(hasContentDescription(detail, substring = true)).assertExists()
    }

    @Test fun wrappedStoryAndReplay() {
        reset()
        SyntheticHistory.seed(app, 7)
        runBlocking { app.refresh() }
        app.state.value = app.state.value.copy(labels = SyntheticHistory.labels)
        openWrapped()
        // Drive the actual scenes. The number can change with available history.
        var next = 0
        while (!exists(hasText("Snapshot")) && next < 16) {
            tap("Next")
            next++
        }
        assertTrue("Expected multiple usage and data chapters", next >= 7)
        tap("Snapshot")
        waitForPoster()
        tap("Use light")
        show("Use dark")
        tap("Landscape")
        show("Portrait")
        waitForPoster()
        tap("Hide app names")
        show("Show app names")
        waitForPoster(hidden = true)
        for (label in SyntheticHistory.labels.values) {
            ui.onNodeWithContentDescription(label, substring = true).assertDoesNotExist()
        }
        tap("Replay")
        show("Next")
        icon("Preview snapshot")
        waitForPoster(hidden = true)
        icon("Previous story")
        show("Snapshot")
        icon("Close Wrapped")
        show("Search settings")
    }

    private fun capture(name: String) {
        // Only the Compose content is captured. Never collect the status bar,
        // notification shade, keyboard or a screenshot of the entire device.
        check(!app.hasUsageAccess())
        check(!app.prefs.getBoolean("countNotifications", false))
        ui.waitForIdle()
        check(Connect.state.value.devices.isEmpty()) { "Evidence requires an unpaired emulator" }
        val root = ui.onRoot().captureCommittedImage().asAndroidBitmap()
        try {
            if (name.endsWith("-dark")) {
                // A different file hash alone could just mean a clock tick or
                // a changed ripple. Check the rendered canvas on each screen.
                var nearBlack = 0
                for (row in 1..20) for (column in 1..20) {
                    val pixel = root.getPixel(column * root.width / 21, row * root.height / 21)
                    if (android.graphics.Color.alpha(pixel) == 255 &&
                        android.graphics.Color.red(pixel) <= 12 &&
                        android.graphics.Color.green(pixel) <= 12 &&
                        android.graphics.Color.blue(pixel) <= 12) nearBlack++
                }
                check(nearBlack >= 20) { "$name did not paint the dark background" }
            }
            val directory = File(inst.targetContext.filesDir, "evidence")
            check(directory.isDirectory || directory.mkdirs())
            val file = File(directory, "$name.png")
            file.outputStream().use { check(root.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, dimensions)
            assertEquals(root.width, dimensions.outWidth)
            assertEquals(root.height, dimensions.outHeight)
        } finally {
            root.recycle()
        }
    }

    private fun captureSection(section: String, ready: String, name: String) {
        tap(section)
        show(ready)
        capture(name)
        icon("Back to settings")
    }

    private fun captureDark(name: String) {
        val previous = app.prefs.getString("theme", null)
        try {
            ui.runOnIdle { app.prefs.edit().putString("theme", "dark").apply() }
            ui.mainClock.advanceTimeByFrame()
            capture("$name-dark")
        } finally {
            ui.runOnIdle { app.prefs.edit().putString("theme", previous).apply() }
            ui.mainClock.advanceTimeByFrame()
        }
    }

    @Test fun syntheticScreenshots() {
        reset(onboarding = true)
        try {
            setup(::capture)
            capture("05-tracking-off")
            // Leave the report before the test-only Ledger connection writes.
            // Reopening Today makes the UI read the complete new range.
            tab("Settings")
            SyntheticHistory.seed(app, 30, wellbeing = true)
            runBlocking { app.setLimit(SyntheticHistory.NOTES, 90).join() }
            val state = app.state.value
            assertEquals(30, state.days.size)
            assertTrue(state.days.all { it.apps.keys == SyntheticHistory.labels.keys })
            // Show the normal report layout without granting the OS permission
            // to import real activity. Only the in-memory UI state is changed.
            app.state.value = state.copy(allowed = true, labels = SyntheticHistory.labels)
            tab("Today")
            show("Screen time")
            show("Field Notes")
            capture("06-today")
            captureDark("06-today")
            // Switch while both the current and comparison ranges have
            // history. Verify the chart and ranked apps on each pass.
            repeat(3) { turn ->
                if (turn != 0) {
                    chooseRange(TODAY)
                    find(hasContentDescription("Screen time by hour"))
                    show("Field Notes")
                }
                chooseRange("Last 7 days")
                find(hasContentDescription("Screen time by day"))
                show("Field Notes")
            }
            capture("07-week")
            tab("Insights")
            show("Weekly rhythm")
            capture("08-insights")
            tab("Dataflow")
            show("Total transferred")
            // Seven days of Wi-Fi and mobile counters in the fixture.
            show(formatBytes(3_490_000_000L))
            capture("09-dataflow")
            openActivity()
            show("Find an app")
            val viewport = activityList().getUnclippedBoundsInRoot()
            for (label in listOf("Apps", "Timeline", "Installed", "Excluded")) {
                val tab = ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
                check(tab.left >= viewport.left && tab.right <= viewport.right) { "Clipped Activity filter: $label" }
            }
            capture("10-activity")
            timeline(::capture)
            openNotes()
            capture("11-app-details")
            icon("Back to report")
            tab("Settings")
            show("Search settings")
            capture("12-settings")
            captureDark("12-settings")
            openConnect("Connected devices")
            capture("13-connected-devices")
            captureDark("13-connected-devices")
            backFromConnect()
            captureSection("Appearance", "AMOLED", "14-appearance")
            withWidgetTestState(kotlinx.coroutines.flow.MutableStateFlow(app.state.value)) {
                captureSection("Widgets", "Widgets", "14b-widgets")
            }
            captureSection("Storage and retention", "History database", "15-retention")
            captureSection("Privacy", "Your records", "15b-privacy")
            captureSection("Data export and import", "Import missing days", "15c-export-import")
            tap("Focus and wellbeing")
            show("Enable Focus").assertIsOff()
            capture("16-wellbeing")
            tap("App limits")
            show("Add limit")
            capture("17-app-limits")
            wellbeing()
            tap("Enable Focus")
            tap("Open Focus")
            show("Start focus")
            capture("18-focus")
            openWrapped()
            capture("19-wrapped")
            tap("Next")
            capture("20-wrapped-time")
            icon("Preview snapshot")
            waitForPoster()
            capture("21-wrapped-summary")
            tap("Landscape")
            show("Portrait")
            waitForPoster()
            capture("22-wrapped-landscape")
        } finally {
            // Keep the evidence directory for the runner, never the demo records.
            runBlocking { app.erase(reset = true).join() }
        }
    }

    @Test fun recoverFromBatterySaverAndDoze() {
        check(command("getprop ro.boot.qemu") == "1" || command("getprop ro.kernel.qemu") == "1") {
            "Disposable emulator only"
        }
        reset()
        usageAccess(true)
        runBlocking {
            app.refresh(force = true)
            app.setFocusEnabled(true).join()
            app.startFocus(25).join()
        }
        val power = app.getSystemService(PowerManager::class.java)
        val timer = requireNotNull(app.timer())
        val lowPower = command("settings get global low_power")
        val deepDisabled = command("dumpsys deviceidle enabled deep") == "0"
        check(lowPower in setOf("null", "0", "1"))
        try {
            command("dumpsys battery unplug")
            // BatteryService broadcasts asynchronously. PowerManager refuses
            // a saver request until it has processed the unplug event.
            ui.waitUntil(10_000) {
                command("dumpsys power").lineSequence().any { it.trim() == "mIsPowered=false" }
            }
            command("cmd power set-mode 1")
            ui.waitUntil(10_000) { power.isPowerSaveMode }
            // A stopped ActivityScenario leaves a helper activity on top. Its
            // resume broadcast can be deferred after Doze. Close the window
            // fully here and reopen through the actual launcher intent below.
            // focusCompletionInBackground covers same-instance resumes.
            ui.activityRule.scenario.close()
            ui.waitUntil(10_000) { !Connect.visible }
            if (deepDisabled) command("dumpsys deviceidle enable deep")
            command("dumpsys deviceidle force-idle")
            ui.waitUntil(10_000) { power.isDeviceIdleMode }
            // Let the real 15-second foreground import guard expire without
            // changing the clock, editing the ledger or manually firing a job.
            SystemClock.sleep(16_000)
            assertTrue(power.isDeviceIdleMode)
            assertTrue(scheduler.getPendingJob(104)!!.isPersisted)
            assertEquals(timer, app.timer())
        } finally {
            command("dumpsys deviceidle unforce")
            if (deepDisabled) command("dumpsys deviceidle disable deep")
            command("cmd power set-mode 0")
            command("dumpsys battery reset")
            if (lowPower == "null") command("settings delete global low_power")
            else command("settings put global low_power $lowPower")
        }
        ui.waitUntil(10_000) { !power.isDeviceIdleMode && power.isPowerSaveMode == (lowPower == "1") }
        val beforeOpen = app.state.value.updated
        val launch = requireNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName))
        ActivityScenario.launch<MainActivity>(launch).use { reopened ->
            assertEquals(Lifecycle.State.RESUMED, reopened.state)
            ui.waitUntil(20_000) {
                val state = app.state.value
                Connect.visible && state.allowed && !state.refreshing && state.updated > beforeOpen
            }
            show("Screen time")
            assertEquals(timer, app.timer())
            assertTrue(app.remaining(timer) in 1L until timer.duration)
            assertTrue(scheduler.getPendingJob(104)!!.isPersisted)
            runBlocking { app.cancelFocus().join(); app.setFocusEnabled(false).join() }
        }
    }

    @Test fun measureRefreshesAndPrepareReboot() {
        reset()
        usageAccess(true)
        runBlocking { app.refresh(force = true) }
        ui.waitForIdle()
        val config = app.resources.configuration
        val cpu = Process.getElapsedCpuTime()
        val before = SystemClock.elapsedRealtime()
        repeat(6) { runBlocking { app.refresh(force = true) } }
        val elapsed = SystemClock.elapsedRealtime() - before
        val work = Process.getElapsedCpuTime() - cpu
        val mem = Debug.MemoryInfo()
        Debug.getMemoryInfo(mem)
        android.util.Log.i("HTMetrics", "api=${Build.VERSION.SDK_INT} dp=${config.screenWidthDp}x${config.screenHeightDp} " +
            "cpu_ms=$work wall_ms=$elapsed refresh_count=6 pss_kib=${mem.totalPss} db_bytes=${app.getDatabasePath("history.db").length()}")
        checkUsageQueries(app)
        assertTrue(scheduler.getPendingJob(104)!!.isPersisted)
        runBlocking {
            app.setFocusEnabled(true).join()
            app.startFocus(25).join()
        }
        val timer = requireNotNull(app.timer())
        check(app.prefs.edit().putInt("testboot", app.boot).putLong("testStart", timer.started).commit())
    }

    @Test fun afterReboot() {
        assertNotEquals(app.prefs.getInt("testboot", app.boot), app.boot)
        assertTrue(app.hasUsageAccess())
        ui.waitUntil(15_000) { app.state.value.ready }
        assertTrue(app.state.value.focusEnabled)
        val timer = requireNotNull(app.timer())
        assertEquals(app.prefs.getLong("testStart", -1L), timer.started)
        assertEquals(25 * MINUTE, timer.duration)
        assertTrue(scheduler.getPendingJob(104)!!.isPersisted)
        runBlocking { app.cancelFocus().join(); app.setFocusEnabled(false).join() }
    }
}
