@file:Suppress("DEPRECATION")
package app.hyprtrack

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Process
import java.time.LocalDate
import java.time.ZoneId

fun Context.hasUsageAccess(): Boolean = getSystemService(AppOpsManager::class.java)
    .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) ==
    AppOpsManager.MODE_ALLOWED

fun Context.appLabels(): Map<String, String> {
    val pm = packageManager
    val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
    return list.associate { it.activityInfo.packageName to it.loadLabel(pm).toString() }
}

fun Context.readUsage(date: LocalDate, zone: ZoneId, end: Long, floor: Long): Day? {
    val start = maxOf(date.start(zone) - 12 * 60 * MINUTE, floor)
    if (start >= end) return null
    val data = getSystemService(UsageStatsManager::class.java).queryEvents(start, end) ?: return null
    return usage(date, zone, end, sequence {
        val item = UsageEvents.Event()
        while (data.getNextEvent(item)) {
            val change = when (item.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> Change.OPEN
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> Change.CLOSE
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.KEYGUARD_SHOWN -> Change.LOCK
                UsageEvents.Event.SCREEN_INTERACTIVE, UsageEvents.Event.KEYGUARD_HIDDEN -> Change.UNLOCK
                UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> Change.RESET
                else -> continue
            }
            if (item.timeStamp >= start) yield(Event(item.timeStamp, change, item.packageName.orEmpty(), item.className.orEmpty()))
        }
    })
}

// Only query public aggregate counters. Never identify a SIM, interface or endpoint.
fun Context.readNetwork(start: Long, end: Long): NetworkDay? {
    if (end <= start) return null
    val totals = mutableMapOf<String, Transfer>()
    val ids = mutableMapOf<Int, String>()
    var observed = 0
    val stats = getSystemService(NetworkStatsManager::class.java)
    for ((mask, type) in listOf(1 to ConnectivityManager.TYPE_WIFI, 2 to ConnectivityManager.TYPE_MOBILE)) {
        val data = mutableMapOf<String, Transfer>()
        try {
            val query = stats.querySummary(type, null, start, end) ?: continue
            query.use {
                val b = NetworkStats.Bucket()
                while (it.getNextBucket(b)) {
                    if (b.rxBytes <= 0 && b.txBytes <= 0) continue
                    val key = ids.getOrPut(b.uid) {
                        val packages = packageManager.getPackagesForUid(b.uid)
                        packages?.singleOrNull() ?: if (packages.isNullOrEmpty()) "#other" else "#shared"
                    }
                    data[key] = (data[key] ?: Transfer()) + Transfer(b.rxBytes.coerceAtLeast(0), b.txBytes.coerceAtLeast(0))
                }
            }
            data.forEach { (id, bytes) -> totals[id] = (totals[id] ?: Transfer()) + bytes }
            observed = observed or mask
        } catch (_: RuntimeException) {
            // Android distributions and carrier policies vary by transport.
        }
    }
    return if (observed == 0) null else NetworkDay(observed, totals)
}
