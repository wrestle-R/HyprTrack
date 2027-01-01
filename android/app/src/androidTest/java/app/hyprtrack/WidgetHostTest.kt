package app.hyprtrack

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class WidgetHostTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.tracker
    private val manager get() = AppWidgetManager.getInstance(app)
    private val kind = WidgetKind.Apps
    private val light = WidgetLook("light")
    private val dark = WidgetLook("amoled", plain = true, opacity = 80)
    private val readings = MutableStateFlow(sample(17))
    private val providerChanges = mutableSetOf<Int>() // Accessed on the host's main thread.
    private val resets = mutableMapOf<Int, String>()
    private var redactedCopy: Int? = null
    private var exposedDuringReset = false

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(BuildConfig.DEBUG && app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    @Test fun allEditorPresetsAreReachableAndAnnouncedAtDoubleTextSize() {
        val saved = mutableListOf<WidgetLook>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HyprTheme {
                    Box(Modifier.size(320.dp, 410.dp)) {
                        WidgetEditor(WidgetKind.Screen, WidgetLook(), false, false, null,
                            onCancel = {}, onSave = { saved.add(it) })
                    }
                }
            }
        }
        val stage = ui.onNodeWithTag("widget-preview")
        val initial = stage.fetchSemanticsNode().size
        fun select(tag: String) {
            val item = ui.onNodeWithTag("widget-$tag").performScrollTo().assertIsDisplayed()
            item.performClick().assertIsSelected()
        }
        val choices = listOf("small" to "1 by 1", "square" to "2 by 2", "standard" to "3 by 2",
            "wide" to "4 by 2", "slim" to "4 by 1", "tall" to "2 by 3")
        for ((key, size) in choices) {
            select("size-$key")
            ui.onNodeWithTag("widget-preview-size").assertContentDescriptionEquals("Preview, $size cells")
            assertEquals(initial, stage.fetchSemanticsNode().size)
        }
        select("theme-light")
        select("theme-app")
        select("style-simple")
        select("style-detailed")
        ui.onNodeWithTag("widget-opacity").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(75f) }
        ui.onNodeWithText("75%").assertExists()
        val save = ui.onNodeWithTag("widget-save").performScrollTo().assertIsDisplayed()
        val cancel = ui.onNodeWithTag("widget-cancel").assertIsDisplayed()
        assertEquals(cancel.fetchSemanticsNode().boundsInRoot.center.y, save.fetchSemanticsNode().boundsInRoot.center.y, 1f)
        save.performClick()
        ui.runOnIdle { assertEquals(listOf(WidgetLook(opacity = 75)), saved) }
    }

    @Test fun galleryUsesOneOrTwoColumnsAsSpacePermits() {
        val wide = mutableStateOf(false)
        ui.setContent {
            // Keep both test widths inside a compact emulator's window.
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density * .4f, 1f)) {
                HyprTheme {
                    Column(Modifier.size(if (wide.value) 660.dp else 320.dp, 500.dp)
                        .verticalScroll(rememberScrollState())) { WidgetOptions(sample(17)) }
                }
            }
        }
        fun position(kind: String) = ui.onNodeWithTag("widget-gallery-$kind").fetchSemanticsNode().positionInRoot
        assertTrue(position("Goal").y > position("Screen").y)
        ui.runOnIdle { wide.value = true }
        assertEquals(position("Goal").y, position("Screen").y, 1f)
        assertNotEquals(position("Goal").x, position("Screen").x)
    }

    private fun usageAccess(allow: Boolean) {
        val mode = if (allow) "allow" else "deny"
        val result = inst.uiAutomation.executeShellCommand("appops set ${app.packageName} GET_USAGE_STATS $mode")
        ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
        ui.waitUntil(10_000) { app.hasUsageAccess() == allow }
    }

    private fun sample(minutes: Int): State {
        val today = LocalDate.now()
        val times = mapOf(
            SyntheticHistory.NOTES to minutes * MINUTE,
            "org.example.excluded" to 32 * MINUTE,
            "desktop:example" to 44 * MINUTE
        )
        return State(ready = true, allowed = true, today = today, days = listOf(Day(today, times)),
            labels = SyntheticHistory.labels, excluded = setOf("org.example.excluded"))
    }

    private fun options(width: Int, height: Int, locked: Boolean = false) = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, if (locked)
            AppWidgetProviderInfo.WIDGET_CATEGORY_KEYGUARD else AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
        if (Build.VERSION.SDK_INT >= 31) {
            putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES,
                arrayListOf(SizeF(width.toFloat(), height.toFloat())))
        }
    }

    private fun AppWidgetHost.withCopy(providerKind: WidgetKind = kind, test: (AppWidgetHostView) -> Unit) {
        val id = allocateAppWidgetId()
        check(id != AppWidgetManager.INVALID_APPWIDGET_ID)
        try {
            val automation = inst.uiAutomation
            automation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
            try {
                assertTrue("Could not bind the disposable ${providerKind.label} widget",
                    manager.bindAppWidgetIdIfAllowed(id, providerKind.component(app), options(272, 120)))
            } finally {
                automation.dropShellPermissionIdentity()
            }
            val info = requireNotNull(manager.getAppWidgetInfo(id))
            assertEquals(providerKind.component(app), info.provider)
            test(ui.runOnUiThread { createView(app, id, info) })
        } finally {
            deleteAppWidgetId(id)
        }
    }

    private fun withPanel(host: AppWidgetHost, vararg copies: AppWidgetHostView, test: () -> Unit) {
        val activity = ui.activity
        val panel = ui.runOnUiThread {
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val scale = resources.displayMetrics.density
                for (copy in copies) addView(copy, (272 * scale).toInt(), (120 * scale).toInt())
                activity.setContentView(this)
                host.startListening()
            }
        }
        try {
            test()
        } finally {
            ui.runOnUiThread {
                host.stopListening()
                panel.removeAllViews()
            }
        }
    }

    @Test fun changingTheGoalUpdatesBothDialsWithoutChangingEitherLook() {
        val host = AppWidgetHost(app, 0x485458)
        val old = app.prefs.all["goalMinutes"] as? Int
        fun setGoal(minutes: Int) {
            app.prefs.edit().putInt("goalMinutes", minutes).apply()
            updateWidgets(app, readings.value)
        }
        fun AppWidgetHostView.goalFace(expected: String, look: WidgetLook): Bitmap {
            var frame: Bitmap? = null
            val start = android.os.SystemClock.elapsedRealtime()
            var previous = ""
            ui.waitUntil(15_000) {
                frame = ui.runOnUiThread {
                    val view = findViewById<ImageView>(R.id.widget_face)
                    val bitmap = (view?.drawable as? BitmapDrawable)?.bitmap ?: return@runOnUiThread null
                    val paper = bitmap.getPixel(bitmap.width / 2, 2)
                    val text = view?.contentDescription.toString()
                    val matches = expected in text
                    val styled = Color.alpha(paper) == 255 * look.opacity / 100 &&
                        (if (look == light) Color.red(paper) > 220 else Color.red(paper) < 30)
                    val status = "id=$appWidgetId goal=$matches styled=$styled"
                    if (previous != status) {
                        previous = status
                        Log.i("HTWidgetHost", "$status wait_ms=${android.os.SystemClock.elapsedRealtime() - start}")
                    }
                    bitmap.takeIf { matches && styled }
                }
                frame != null
            }
            return requireNotNull(frame)
        }
        try {
            val fixture = sample(17)
            readings.value = fixture.copy(days = listOf(Day(fixture.today, mapOf(SyntheticHistory.NOTES to 17 * MINUTE))))
            withWidgetTestState(readings) {
                host.withCopy(WidgetKind.Goal) { first ->
                    host.withCopy(WidgetKind.Goal) { second ->
                        withPanel(host, first, second) {
                            runBlocking {
                                app.saveWidgetLook(WidgetKind.Goal, first.appWidgetId, light)
                                app.saveWidgetLook(WidgetKind.Goal, second.appWidgetId, dark)
                            }
                            setGoal(34)
                            val before = first.goalFace("50% used", light)
                            val other = second.goalFace("50% used", dark)
                            setGoal(17)
                            assertFalse(before.sameAs(first.goalFace("100% used", light)))
                            assertFalse(other.sameAs(second.goalFace("100% used", dark)))
                            setGoal(0)
                            first.goalFace("Choose a daily target", light)
                            second.goalFace("Choose a daily target", dark)
                            setGoal(17)
                            setGoal(68)
                            first.goalFace("25% used", light)
                            second.goalFace("25% used", dark)
                            runBlocking {
                                assertEquals(light, app.widgetLook(first.appWidgetId))
                                assertEquals(dark, app.widgetLook(second.appWidgetId))
                            }
                        }
                    }
                }
            }
        } finally {
            if (old == null) app.prefs.edit().remove("goalMinutes").apply()
            else app.prefs.edit().putInt("goalMinutes", old).apply()
            updateWidgets(app, app.state.value)
        }
    }

    // Android 12L can clear both views on a package change and deliver
    // APPWIDGET_UPDATE more than 15s later. Only wait for the host to replace
    // its empty initial layout here. The rendering and tap deadlines still
    // apply, and the test must not manufacture a refresh to make it pass.
    private fun AppWidgetHostView.awaitPlacement() {
        val start = android.os.SystemClock.elapsedRealtime()
        ui.waitUntil(45_000) {
            ui.runOnUiThread {
                findViewById<View>(R.id.widget_face) != null ||
                    findViewById<View>(R.id.widget_title) == null
            }
        }
        val elapsed = android.os.SystemClock.elapsedRealtime() - start
        Log.i("HTWidgetHost", "Placement id=$appWidgetId wait_ms=$elapsed")
    }

    @Test fun focusBodyOpensFocusAndTwoQuickTapsStartOneSession() {
        val host = AppWidgetHost(app, 0x485459)
        val enabled = app.prefs.getBoolean("focusEnabled", false)
        val previous = app.prefs.all["focusMinutes"] as? Int
        check(app.timer() == null && app.breakRemaining() == 0L)
        try {
            app.prefs.edit().putInt("focusMinutes", 25).apply()
            runBlocking { app.setFocusEnabled(true).join() }
            // Android batches the package change that enables this optional provider.
            val focus = WidgetKind.Focus.component(app)
            val deadline = android.os.SystemClock.elapsedRealtime() + 40_000
            while (manager.installedProviders.none { it.provider == focus } &&
                android.os.SystemClock.elapsedRealtime() < deadline) android.os.SystemClock.sleep(250)
            host.withCopy(WidgetKind.Focus) { copy ->
                withPanel(host, copy) {
                    fun play() = copy.findViewById<View>(R.id.widget_play)
                    fun face() = copy.findViewById<ImageView>(R.id.widget_face)
                    copy.awaitPlacement()
                    ui.waitUntil(15_000) {
                        ui.runOnUiThread { play()?.isShown == true && face()?.isShown == true }
                    }
                    val monitor = inst.addMonitor(MainActivity::class.java.name, null, false)
                    try {
                        ui.runOnUiThread { assertTrue(face().performClick()) }
                        val opened = requireNotNull(inst.waitForMonitorWithTimeout(monitor, 10_000))
                        try {
                            assertEquals(FOCUS, opened.intent.getStringExtra("page"))
                            assertEquals("Focus", opened.intent.getStringExtra("fromWidget"))
                            assertNull(app.timer())
                        } finally {
                            ui.runOnUiThread { opened.finish() }
                        }
                    } finally { inst.removeMonitor(monitor) }
                    ui.waitUntil(15_000) { ui.runOnUiThread { play()?.isShown == true } }
                    ui.runOnUiThread {
                        val start = play()
                        assertEquals("Start 25 minute focus session", start.contentDescription)
                        repeat(2) { assertTrue(start.performClick()) }
                    }
                    ui.waitUntil(10_000) { app.timer() != null }
                    val timer = requireNotNull(app.timer())
                    assertEquals(25 * MINUTE, timer.duration)
                    ui.waitUntil(15_000) {
                        ui.runOnUiThread {
                            play()?.visibility == View.GONE && play()?.contentDescription.isNullOrEmpty() &&
                                face()?.contentDescription?.contains("Focus ends at") == true
                        }
                    }
                    assertEquals(timer, app.timer())
                }
            }
        } finally {
            runBlocking {
                app.cancelFocus().join()
                app.setFocusEnabled(enabled).join()
            }
            if (previous == null) app.prefs.edit().remove("focusMinutes").apply()
            else app.prefs.edit().putInt("focusMinutes", previous).apply()
        }
    }

    // Launch the editor registered in the provider XML, with the same ID a launcher would send.
    private fun configure(id: Int, save: Boolean, draft: WidgetLook = dark) {
        val editor = requireNotNull(manager.getAppWidgetInfo(id)?.configure)
        assertEquals(app.packageName, editor.packageName)
        val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(editor)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        ActivityScenario.launchActivityForResult<Activity>(intent).use { scenario ->
            ui.waitUntil(10_000) {
                ui.onAllNodesWithTag("widget-preview").fetchSemanticsNodes().isNotEmpty()
            }
            fun tap(tag: String) {
                val node = ui.onNodeWithTag("widget-$tag")
                if (!node.isDisplayed()) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performClick()
            }
            ui.onNodeWithTag("widget-size-current").assertIsSelected()
            if (save) {
                tap("size-tall")
                ui.onNodeWithTag("widget-size-tall").assertIsSelected()
                tap("theme-${draft.theme}")
                tap(if (draft.plain) "style-simple" else "style-detailed")
                ui.onNodeWithTag("widget-opacity")
                    .performSemanticsAction(SemanticsActions.SetProgress) { it(draft.opacity.toFloat()) }
                tap("save")
            } else {
                ui.onNodeWithTag("widget-theme-amoled").assertIsSelected()
                ui.onNodeWithTag("widget-style-simple").assertIsSelected()
                ui.onNodeWithText("80%").assertExists()
                tap("theme-light")
                tap("style-detailed")
                // Reproduce a background publication while the editor is open.
                // Even without Usage Access, refresh replaces the phone snapshot.
                runBlocking { app.refresh() }
                assertFalse(app.state.value.allowed)
                assertNull(app.state.value.problem)
                ui.onNodeWithContentDescription("Field Notes 17m", substring = true).assertExists()
                tap("cancel")
            }
            val result = scenario.result
            assertEquals(if (save) Activity.RESULT_OK else Activity.RESULT_CANCELED, result.resultCode)
            if (save) assertEquals(id, result.resultData?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
        }
    }

    // The listener applies real RemoteViews asynchronously. Wait for the expected pixels as
    // well as the reading so an initial layout or an earlier update cannot satisfy the check.
    private fun AppWidgetHostView.face(width: Int, height: Int, look: WidgetLook, minutes: Int?): Bitmap {
        var result: Bitmap? = null
        var last = ""
        // Only describe the test view. Never include app names or a widget's actual text.
        fun observed(description: String) {
            if (last != description) Log.i("HTWidgetHost", "id=$appWidgetId expected=${width}x$height $description")
            last = description
        }
        ui.waitUntil(15_000) {
            result = ui.runOnUiThread {
                val image = findViewById<ImageView>(R.id.widget_face)
                val bitmap = (image?.drawable as? BitmapDrawable)?.bitmap
                if (image == null || bitmap == null) {
                    val initial = findViewById<View>(R.id.widget_title) != null
                    observed("initial=$initial face=${image != null} bitmap=false")
                    return@runOnUiThread null
                }
                val text = image.contentDescription?.toString().orEmpty()
                val ready = if (minutes == null) text == "HyprTrack"
                    else text.contains("Field Notes ${minutes}m")
                val paper = bitmap.getPixel(bitmap.width / 2, bitmap.height / 25)
                val state = app.widgetState.value
                val seeded = SyntheticHistory.NOTES in state.current.apps && "desktop:example" in state.current.apps
                observed("actual=${bitmap.width}x${bitmap.height} reading=$ready alpha=${Color.alpha(paper)} " +
                    "red=${Color.red(paper)} seeded=$seeded access=${state.allowed}")
                if (!ready || abs(bitmap.width.toFloat() / bitmap.height - width.toFloat() / height) > .03f)
                    return@runOnUiThread null
                if (abs(Color.alpha(paper) - 255 * look.opacity / 100) > 1 ||
                    (if (look == light) Color.red(paper) < 220 else Color.red(paper) > 30))
                    return@runOnUiThread null
                val expected = readWidget(kind, state, app.widgetSettings(), hidden = minutes == null)
                assertEquals(expected.description, text)
                assertFalse(text.contains("desktop:") || text.contains("org.example.excluded"))
                assertTrue(image.hasOnClickListeners())
                bitmap
            }
            result != null
        }
        return requireNotNull(result)
    }

    @Test fun twoCopiesKeepTheirLooksAcrossEditsResizeRefreshAndLock() {
        // The fixture should stay on one date even if CI runs across midnight.
        // Use a fixed offset in this test process only. WidgetArtTest checks
        // the real date change separately.
        val zone = TimeZone.getDefault()
        try {
            val offset = ZoneOffset.ofHours(12 - LocalTime.now(ZoneOffset.UTC).hour)
            TimeZone.setDefault(TimeZone.getTimeZone(offset))
            readings.value = sample(17)
            exerciseLauncher()
        } finally {
            TimeZone.setDefault(zone)
        }
    }

    private fun exerciseLauncher() {
        val previous = app.state.value
        val allowed = app.hasUsageAccess()
        val provider = kind.component(app)
        val originalSetting = app.packageManager.getComponentEnabledSetting(provider)
        val host = object : AppWidgetHost(app, 0x485457) {
            override fun onCreateView(
                context: Context, id: Int, info: AppWidgetProviderInfo
            ): AppWidgetHostView = object : AppWidgetHostView(context) {
                override fun updateAppWidget(views: RemoteViews?) {
                    super.updateAppWidget(views)
                    if (appWidgetId == redactedCopy) {
                        val face = findViewById<ImageView>(R.id.widget_face)
                        if (face != null && face.contentDescription?.toString() != "HyprTrack") exposedDuringReset = true
                    }
                    // Observe each applied layout on the host thread. A refresh
                    // can restore one copy before the other receives its reset.
                    val title = findViewById<View>(R.id.widget_title) ?: return
                    val marker = title.contentDescription?.toString() ?: return
                    if (marker.startsWith("reset-") && findViewById<ImageView>(R.id.widget_face) == null) {
                        resets[appWidgetId] = marker
                        Log.i("HTWidgetHost", "Cleared id=$appWidgetId marker=$marker")
                    }
                }
            }

            override fun onProviderChanged(id: Int, info: AppWidgetProviderInfo?) {
                Log.i("HTWidgetHost", "Provider changed id=$id same=${info?.provider == kind.component(app)}")
                super.onProviderChanged(id, info)
                if (info?.provider == provider) providerChanges.add(id)
            }
        }
        try {
            // A preceding journey can leave imports enabled. Binding a widget changes
            // the job interval, and some Android versions run that job immediately.
            if (allowed) usageAccess(false)
            runBlocking { app.refresh() }
            assertFalse(app.state.value.allowed)
            // An OS revocation can precede the next import. Check the live gate
            // before installing the separate, synthetic widget flow below.
            val stale = app.widgetSnapshot(kind, sample(17))
            assertTrue("Allow Usage Access" in readWidget(kind, stale, app.widgetSettings()).description)
            assertNull(app.getSystemService(android.app.job.JobScheduler::class.java).getPendingJob(104))
            withWidgetTestState(readings) {
                host.withCopy { first ->
                    host.withCopy { second ->
                        // Keep a foreground launcher behind the real configuration
                        // activity. An unattached host can leave this process in
                        // the background until after the placements are deleted.
                        val activity = ui.activity
                        val container = ui.runOnUiThread {
                            val panel = LinearLayout(activity).apply {
                                orientation = LinearLayout.VERTICAL
                                val scale = resources.displayMetrics.density
                                for (view in listOf(first, second)) {
                                    addView(view, (272 * scale).toInt(), (120 * scale).toInt())
                                }
                            }
                            activity.setContentView(panel)
                            host.startListening()
                            panel
                        }
                        try {
                            // A system window can take input focus without hiding
                            // either placement. Check what a launcher can display.
                            val rect = Rect()
                            fun visible(copy: AppWidgetHostView) =
                                copy.isAttachedToWindow && copy.isShown && copy.isLaidOut &&
                                    copy.getLocalVisibleRect(rect) && !rect.isEmpty
                            var previousHost = ""
                            ui.waitUntil(10_000) {
                                ui.runOnUiThread {
                                    val window = container.windowVisibility == View.VISIBLE
                                    val both = visible(first) && visible(second)
                                    val readiness = "window=$window both=$both focus=${container.hasWindowFocus()}"
                                    if (readiness != previousHost) Log.i("HTWidgetHost", readiness)
                                    previousHost = readiness
                                    window && both
                                }
                            }
                            exerciseCopies(first, second)
                        } finally {
                            ui.runOnUiThread {
                                host.stopListening()
                                container.removeAllViews()
                            }
                        }
                    }
                }
            }
        } finally {
            if (app.packageManager.getComponentEnabledSetting(provider) != originalSetting) {
                app.packageManager.setComponentEnabledSetting(provider, originalSetting, PackageManager.DONT_KILL_APP)
            }
            app.state.value = previous
            if (allowed) usageAccess(true)
            app.reschedule()
        }
    }

    private fun exerciseCopies(first: AppWidgetHostView, second: AppWidgetHostView) {
        val one = first.appWidgetId
        val two = second.appWidgetId
        assertNotEquals(one, two)
        runBlocking {
            app.saveWidgetLook(kind, one, light)
            assertEquals(WidgetLook(), app.widgetLook(two))
        }
        val wide = first.face(272, 120, light, 17)
        configure(two, save = true)
        if (ui.runOnUiThread { one in providerChanges }) first.awaitPlacement()
        assertTrue(wide.sameAs(first.face(272, 120, light, 17)))
        val simple = second.face(272, 120, dark, 17)
        assertFalse(wide.sameAs(simple))
        configure(two, save = false)
        runBlocking {
            assertEquals(light, app.widgetLook(one))
            assertEquals(dark, app.widgetLook(two))
        }
        assertTrue(simple.sameAs(second.face(272, 120, dark, 17)))

        // When the provider changes Android can discard a previously delivered
        // layout. Its next update must restore both copies even with no new usage.
        val copies = intArrayOf(one, two)
        // Consecutive refreshes exercise an existing session. Every request
        // must restore both faces before the next replacement starts.
        fun reset(cycle: Int) {
            val marker = "reset-$cycle"
            manager.updateAppWidget(copies, RemoteViews(app.packageName, R.layout.summary).apply {
                setContentDescription(R.id.widget_title, marker)
            })
            ui.waitUntil(10_000) {
                ui.runOnUiThread { copies.all { resets[it] == marker } }
            }
            Log.i("HTWidgetHost", "Requesting both copies again with unchanged readings, cycle=$cycle")
            // This is the foreground host asking for an immediate repaint.
            // Check broadcast delivery separately from applying RemoteViews.
            val delivered = CountDownLatch(1)
            val request = Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .setComponent(kind.component(app))
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, copies)
            app.sendOrderedBroadcast(request, null, object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    delivered.countDown()
                }
            }, null, Activity.RESULT_OK, null, null)
            assertTrue("Launcher request still pending in cycle $cycle", delivered.await(10, TimeUnit.SECONDS))
            Log.i("HTWidgetHost", "Delivered cycle=$cycle")
        }
        repeat(3) { cycle ->
            reset(cycle)
            assertTrue(wide.sameAs(first.face(272, 120, light, 17)))
            assertTrue(simple.sameAs(second.face(272, 120, dark, 17)))
        }
        Log.i("HTMetrics", "widget_restore_cycles=3")
        Log.i("HTMetrics", "widget_republished=2")

        fun resize(height: Int, locked: Boolean = false) {
            ui.runOnUiThread {
                val scale = first.resources.displayMetrics.density
                first.layoutParams = LinearLayout.LayoutParams((120 * scale).toInt(), (height * scale).toInt())
            }
            manager.updateAppWidgetOptions(one, options(120, height, locked))
        }
        resize(120)
        first.face(120, 120, light, 17)
        resize(240)
        val tall = first.face(120, 240, light, 17)
        resize(240, locked = true)
        val hidden = first.face(120, 240, light, null)
        assertFalse(tall.sameAs(hidden))
        // Android can clear the views while the usage, appearance and lock state
        // are all unchanged. The locked copy must stay redacted on every API.
        ui.runOnUiThread { redactedCopy = one }
        reset(3)
        assertTrue(hidden.sameAs(first.face(120, 240, light, null)))
        assertTrue(simple.sameAs(second.face(272, 120, dark, 17)))

        readings.value = sample(23)
        runBlocking {
            val glance = GlanceAppWidgetManager(app)
            for (id in listOf(one, two)) UsageWidget(kind).update(app, glance.getGlanceIdBy(id))
        }
        val updated = second.face(272, 120, dark, 23)
        assertFalse(simple.sameAs(updated))
        assertTrue(hidden.sameAs(first.face(120, 240, light, null)))
        if (Build.VERSION.SDK_INT == 32) {
            // 12L clears cached views for a package change. Both overrides keep
            // the provider enabled. Let Android request the replacement itself.
            val provider = kind.component(app)
            val setting = when (app.packageManager.getComponentEnabledSetting(provider)) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                else -> error("Top apps provider disabled")
            }
            ui.runOnUiThread {
                providerChanges.clear()
                app.packageManager.setComponentEnabledSetting(provider, setting, PackageManager.DONT_KILL_APP)
            }
            ui.waitUntil(15_000) { ui.runOnUiThread { one in providerChanges && two in providerChanges } }
            first.awaitPlacement()
            second.awaitPlacement()
            assertTrue(hidden.sameAs(first.face(120, 240, light, null)))
            assertTrue(updated.sameAs(second.face(272, 120, dark, 23)))
            Log.i("HTMetrics", "widget_provider_reset=2 hidden=1")
        }
        ui.runOnUiThread {
            redactedCopy = null
            assertFalse("A locked copy received a private reading", exposedDuringReset)
        }
        resize(240)
        val restored = first.face(120, 240, light, 23)
        assertFalse(tall.sameAs(restored))
        val changed = WidgetLook("dark", opacity = 95)
        configure(two, save = true, draft = changed)
        val saved = second.face(272, 120, changed, 23)
        assertFalse(updated.sameAs(saved))
        assertTrue(restored.sameAs(first.face(120, 240, light, 23)))
        runBlocking {
            assertEquals(light, app.widgetLook(one))
            assertEquals(changed, app.widgetLook(two))
        }
        readings.value = sample(23).copy(allowed = false)
        reset(4)
        for ((copy, look) in listOf(first to light, second to changed)) {
            val denied = readWidget(kind, readings.value, app.widgetSettings())
            assertTrue("Allow Usage Access" in denied.description)
            ui.waitUntil(15_000) {
                ui.runOnUiThread {
                    val image = copy.findViewById<ImageView>(R.id.widget_face)
                    val bitmap = (image?.drawable as? BitmapDrawable)?.bitmap
                    if (image?.contentDescription != denied.description || bitmap == null) return@runOnUiThread false
                    val width = if (copy === first) 120f else 272f
                    val height = if (copy === first) 240f else 120f
                    val alternatives = if (Build.VERSION.SDK_INT >= 31) 1 else 2
                    val expected = WidgetArt(app, denied, look, app.widgetSettings())
                        .bitmap(width, height, app.resources.displayMetrics.density, alternatives)
                    try { assertTrue(expected.sameAs(bitmap)) } finally { expected.recycle() }
                    true
                }
            }
        }
    }
}
