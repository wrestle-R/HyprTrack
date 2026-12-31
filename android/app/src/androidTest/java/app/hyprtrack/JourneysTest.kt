package app.hyprtrack

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.widget.RemoteViews
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import java.time.LocalDate

class JourneysTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.tracker
    private val scheduler get() = app.getSystemService(JobScheduler::class.java)
    private fun text(label: String) = ui.onNodeWithText(label,ignoreCase=false)
    private fun show(label: String) {
        ui.waitUntil(15000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun command(input: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(input)).use {
            it.readBytes()
        }
    }
    @Before fun disposableOnly() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        Assume.assumeTrue(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    @Test fun firstVisitAndFocus() {
        command("appops set app.hyprtrack GET_USAGE_STATS deny")
        runBlocking { app.erase().join();app.refresh(force=true) }
        show("Use focus without access")
        text("Use focus without access").performScrollTo().performClick()
        show("Start focus")
        text("Start focus").performScrollTo().performClick()
        ui.waitUntil(10000) { app.state.value.timer != null }
        ui.waitForIdle()
        show("End session")
        ui.activityRule.scenario.recreate()
        show("End session")
        text("End session").performScrollTo().performClick()
        ui.onAllNodesWithText("End session").onLast().performClick()
        show("Start focus")
        Assert.assertNull(app.timer())
        text("Today").performClick()
        show("Tracking is off")
    }

    @Test fun importedReportAndLimits() {
        command("appops set app.hyprtrack GET_USAGE_STATS allow")
        runBlocking { app.refresh(force=true) }
        Assert.assertTrue(app.hasUsageAccess())
        show("Screen time")
        text("7 days").performClick()
        text("Insights").performClick()
        show("Weekly rhythm")
        text("Dataflow").performClick()
        show("Total transferred")
        text("Focus").performClick()
        show("Add limit")
        text("Add limit").performScrollTo().performClick()
        show("Search apps")
        ui.onNodeWithText("Cancel").performClick()
        runBlocking { app.setLimit("org.example.read",15).join() }
        Assert.assertEquals(15,app.state.value.limits["org.example.read"] ?: 0)
        Assert.assertEquals(15*MINUTE, scheduler.allPendingJobs.single { it.id==104 }.intervalMillis)
        runBlocking { app.setLimit("org.example.read",0).join() }
        Assert.assertEquals(0,app.state.value.limits["org.example.read"] ?: 0)
        text("Settings").performClick()
        show("HyprTrack Wrapped")
        text("HyprTrack Wrapped").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Close Wrapped").assertIsDisplayed().performClick()
        show("Activity access")
        command("appops set app.hyprtrack GET_USAGE_STATS deny")
        runBlocking { app.refresh(force=true) }
        Assert.assertFalse(app.state.value.allowed)
        Assert.assertTrue(scheduler.allPendingJobs.none { it.id==104 })
    }

    @Test fun sampleSnapshotsAndWidgetLayouts() {
        val report = Report(listOf(Day(LocalDate.now(), mapOf("maps" to 3*MINUTE))))
        val art = StoryArt(app)
        val story = YearStory(report,2026,mapOf("maps" to "City atlas"))
        for(light in listOf(true,false)) {
            val b=art.poster(story,light)
            Assert.assertEquals(1080,b.width)
            Assert.assertEquals(1600,b.height)
            // Sample blocks, not a particular glyph. Text bounds vary with shaping.
            fun coverage(y: Int, expected: Int): Int = (0 until 20).sumOf { row ->
                (0 until 20).count { col -> b.getPixel(50+col*25, y+row*10) == expected }
            }
            Assert.assertEquals(if(light) cream else plum, b.getPixel(0,0))
            Assert.assertTrue(coverage(80,orange) > 160)
            Assert.assertTrue(coverage(456,0xffc1adff.toInt()) > 160)
            val uri=runBlocking { saveImage(app,b,2026) }
            try {
                val saved=app.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it) }
                Assert.assertTrue(b.sameAs(saved))
                saved.recycle()
            } finally {
                app.contentResolver.delete(uri,null,null)
                b.recycle()
            }
        }
        ui.runOnIdle {
            val manager=AppWidgetManager.getInstance(app)
            val providers=manager.installedProviders.filter { it.provider.packageName==app.packageName }
            Assert.assertEquals(2,providers.size)
            providers.forEach {
                val widget=RemoteViews(app.packageName,it.initialLayout).apply(app,FrameLayout(app))
                Assert.assertNotNull(widget.findViewById<TextView>(R.id.caption))
            }
        }
    }

    @Test fun wrappedStoryAndReplay() {
        val date=LocalDate.now()
        Ledger(app).use {
            it.replace(Day(date,mapOf("maps" to 60*MINUTE,"notes" to 30*MINUTE),
                hours=List(24) { h -> if(h==8) 60*MINUTE else if(h==9) 30*MINUTE else 0L }),
                NetworkDay(1,mapOf("notes" to Transfer(9000,500))))
            it.addFocus(12L,date,MINUTE)
        }
        runBlocking { app.refresh() }
        show("Settings")
        text("Settings").performClick()
        show("HyprTrack Wrapped")
        text("HyprTrack Wrapped").performScrollTo().performClick()
        show("Next")
        if(ui.onAllNodesWithText("Pause").fetchSemanticsNodes().isNotEmpty()) text("Pause").performClick()
        val chapters=YearStory(runBlocking { app.year(date.year) },date.year,app.state.value.labels).chapters
        repeat(chapters.size-2) {
            text("Next").assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        text("Snapshot").performClick()
        show("Use light")
        text("Use light").performClick()
        show("Use dark")
        text("Replay").performClick()
        show("Next")
        ui.onNodeWithContentDescription("Preview snapshot").performClick()
        show("Save PNG")
        ui.onNodeWithContentDescription("Previous story").performClick()
        show("Snapshot")
        ui.onNodeWithContentDescription("Close Wrapped").performClick()
        show("Activity access")
        runBlocking { app.erase().join() }
    }

    @Test fun limitsOnlyRemindOnce() {
        command("appops set app.hyprtrack GET_USAGE_STATS allow")
        if (Build.VERSION.SDK_INT>=33) command("pm grant app.hyprtrack android.permission.POST_NOTIFICATIONS")
        runBlocking { app.refresh(force=true) }
        val nm = app.getSystemService(NotificationManager::class.java)
        val id = "org.example.book"
        Ledger(app).use { db ->
            db.replace(Day(LocalDate.now(),mapOf(id to 60 * MINUTE)), null)
        }
        runBlocking { app.setLimit(id, 45).join() }
        ui.waitUntil(8000) { nm.activeNotifications.any { it.tag==id && it.id==11 } }
        nm.cancel(id,11)
        ui.waitUntil(8000) { nm.activeNotifications.none { it.tag==id } }
        runBlocking { app.refresh(force=true) }
        Assert.assertFalse(nm.activeNotifications.any { it.tag==id })
        Assert.assertEquals(45, app.state.value.limits[id])
        runBlocking { app.setLimit(id, 0).join() }
    }

    @Test fun focusCompletionInBackground() {
        if(Build.VERSION.SDK_INT>=33) command("pm grant app.hyprtrack android.permission.POST_NOTIFICATIONS")
        runBlocking { app.startFocus(1).join() }
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val timer=app.timer()!!
        app.prefs.edit().putLong("elapsed",SystemClock.elapsedRealtime()-10).commit()
        runBlocking { app.refresh();app.refresh() }
        Assert.assertNull(app.timer())
        Assert.assertEquals(timer.duration,app.state.value.current.focusMs)
        Assert.assertTrue(app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id==42 })
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test fun measureRefreshesAndPrepareReboot() {
        command("appops set app.hyprtrack GET_USAGE_STATS allow")
        runBlocking { app.refresh(force=true) }
        ui.waitForIdle()
        val config = app.resources.configuration
        val cpu = Process.getElapsedCpuTime()
        val before = SystemClock.elapsedRealtime()
        repeat(6) { runBlocking { app.refresh(force=true) } }
        val elapsed=SystemClock.elapsedRealtime()-before
        val work=Process.getElapsedCpuTime()-cpu
        val mem=Debug.MemoryInfo()
        Debug.getMemoryInfo(mem)
        android.util.Log.i("HTMetrics","api=${Build.VERSION.SDK_INT} dp=${config.screenWidthDp}x${config.screenHeightDp} cpu_ms=$work wall_ms=$elapsed refresh_count=6 pss_kib=${mem.totalPss} db_bytes=${app.getDatabasePath("history.db").length()}")
        Assert.assertTrue(scheduler.allPendingJobs.single { it.id==104 }.isPersisted)
        runBlocking { app.startFocus(25).join() }
        app.prefs.edit().putInt("testboot",app.boot).commit()
    }

    @Test fun afterReboot() {
        Assert.assertNotEquals(app.prefs.getInt("testboot",app.boot),app.boot)
        Assert.assertTrue(app.hasUsageAccess())
        Assert.assertNotNull(app.timer())
        Assert.assertTrue(scheduler.allPendingJobs.any { it.id==104 && it.isPersisted })
        runBlocking { app.cancelFocus().join() }
    }
}
