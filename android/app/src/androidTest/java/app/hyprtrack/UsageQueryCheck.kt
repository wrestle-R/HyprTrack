package app.hyprtrack

import android.app.usage.UsageEvents
import android.app.usage.UsageEvents.Event as UsageEvent
import android.app.usage.UsageStatsManager
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry

internal fun checkUsageQueries(app: Tracker) {
    if (Build.VERSION.SDK_INT < 35) return
    check(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    check(InstrumentationRegistry.getArguments().getString("disposable") == "true")
    val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
    check(listOf("ro.boot.qemu", "ro.kernel.qemu").any { key ->
        ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand("getprop $key")).use {
            it.readBytes().toString(Charsets.UTF_8).trim() == "1"
        }
    }) { "Disposable emulator only" }

    // Exclude the current launch and reuse the same bounds for every read.
    val end = System.currentTimeMillis() - 5_000L
    val start = end - 24 * 60 * MINUTE
    val queries = listOf<() -> UsageEvents?>(
        { app.getSystemService(UsageStatsManager::class.java).queryEvents(start, end) },
        { app.trackingEvents(start, end) },
        { app.trackingEvents(start, end, screenOnly = true) },
    )
    var allCount = 0
    var trackingCount = 0
    var screenCount = 0
    var sawActivity = false
    // Walk the streams together without keeping a history or printing event details.
    run {
        val (all, tracking, screen) = queries.map { checkNotNull(it()) }
        val expected = UsageEvent()
        val actual = UsageEvent()
        fun UsageEvents.matchNext(activity: Boolean) {
            check(getNextEvent(actual)) { "Missing filtered event" }
            check(actual.eventType == expected.eventType && actual.timeStamp == expected.timeStamp) {
                "Filtered event sequence differs"
            }
            if (activity) check(actual.packageName == expected.packageName && actual.className == expected.className) {
                "Filtered activity differs"
            }
        }
        while (all.getNextEvent(expected)) {
            allCount++
            val activity = when (expected.eventType) {
                UsageEvent.ACTIVITY_RESUMED, UsageEvent.ACTIVITY_PAUSED, UsageEvent.ACTIVITY_STOPPED -> true
                UsageEvent.KEYGUARD_SHOWN, UsageEvent.KEYGUARD_HIDDEN -> false
                UsageEvent.SCREEN_INTERACTIVE, UsageEvent.SCREEN_NON_INTERACTIVE,
                UsageEvent.DEVICE_STARTUP, UsageEvent.DEVICE_SHUTDOWN -> {
                    screen.matchNext(activity = false)
                    screenCount++
                    false
                }
                else -> continue
            }
            tracking.matchNext(activity)
            trackingCount++
            if (activity) sawActivity = true
        }
        check(!tracking.hasNextEvent() && !screen.hasNextEvent()) { "Extra filtered events" }
        check(sawActivity && screenCount > 0) { "Incomplete emulator usage fixture" }
    }

    // The comparison warmed all three paths. Rotate first position across samples.
    val samples = 9
    val times = Array(queries.size) { LongArray(samples) }
    val counts = intArrayOf(allCount, trackingCount, screenCount)
    repeat(samples) { round ->
        for (offset in queries.indices) {
            val index = (round + offset) % queries.size
            val event = UsageEvent()
            var count = 0
            val before = SystemClock.elapsedRealtimeNanos()
            val events = checkNotNull(queries[index]())
            while (events.getNextEvent(event)) count++
            times[index][round] = SystemClock.elapsedRealtimeNanos() - before
            check(count == counts[index]) { "Usage window changed during measurement" }
        }
    }
    val (legacyUs, trackingUs, screenUs) = times.map { it.sorted()[samples / 2] / 1_000 }
    Log.i("HTMetrics", "query_api=${Build.VERSION.SDK_INT} all_events=$allCount tracking_events=$trackingCount " +
        "screen_events=$screenCount samples=$samples legacy_median_us=$legacyUs " +
        "tracking_median_us=$trackingUs screen_median_us=$screenUs")
}
