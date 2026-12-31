package app.hyprtrack

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.app.job.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

const val TODAY = "Today"
const val INSIGHTS = "Insights"
const val FLOW = "Dataflow"
const val FOCUS = "Focus"
const val MORE = "Settings"
const val WRAPPED = "Wrapped"
const val APPS = "Apps"
private const val COMPLETE = "app.hyprtrack.COMPLETE"
private const val JOB = 104
private const val ALERTS = "limits"
private const val SESSIONS = "sessions"
private const val LIMIT_PREFIX = "limit:"

data class Timer(val started: Long, val duration: Long, val elapsedEnd: Long, val boot: Int) {
    fun remaining(now: Long, elapsed: Long, bootId: Int): Long =
        (if (bootId == boot) elapsedEnd - elapsed else started + duration - now).coerceIn(0, duration)
}

data class State(
    val allowed: Boolean = false,
    val ready: Boolean = false,
    val refreshing: Boolean = false,
    val today: LocalDate = LocalDate.now(),
    val days: List<Day> = emptyList(),
    val labels: Map<String, String> = emptyMap(),
    val limits: Map<String, Int> = emptyMap(),
    val timer: Timer? = null,
    val retention: Retention = Retention.SMART,
    val updated: Long = 0,
    val problem: String? = null
) {
    fun label(id: String) = when (id) {
        ARCHIVE -> "Archived apps"
        "#other" -> "System and unidentified"
        "#shared" -> "Shared app identities"
        else -> labels[id] ?: id
    }
    val current get() = days.lastOrNull { it.date == today } ?: Day(today)
}

val Context.tracker get() = applicationContext as Tracker

class Tracker : Application() {
    private val store by lazy { Ledger(this) }
    val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val state = MutableStateFlow(State())
    val boot by lazy { android.provider.Settings.Global.getInt(contentResolver, "boot_count", -1) }
    private val serial = Mutex()
    private val alarms get() = getSystemService(AlarmManager::class.java)
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private val alarmIntent by lazy {
        PendingIntent.getBroadcast(this, 42, Intent(this, FinishReceiver::class.java).setAction(COMPLETE), PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannels(listOf(
            NotificationChannel(ALERTS, "Daily limits", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(SESSIONS, "Focus sessions", NotificationManager.IMPORTANCE_DEFAULT)))
    }

    fun notificationsEnabled(): Boolean = notifications.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    private fun limits() = prefs.all.entries.mapNotNull { (k,v) ->
        if (k.startsWith(LIMIT_PREFIX) && v is Int) k.removePrefix(LIMIT_PREFIX) to v else null
    }.toMap()

    fun reschedule() {
        val scheduler = getSystemService(JobScheduler::class.java)
        if (!hasUsageAccess() && timer() == null) {
            scheduler.cancel(JOB)
            return
        }
        val interval = if (limits().isNotEmpty()) 15 * MINUTE else if (widgetsInstalled(this)) 30 * MINUTE else 4 * 60 * MINUTE
        if (scheduler.getPendingJob(JOB)?.intervalMillis == interval) return
        scheduler.schedule(JobInfo.Builder(JOB, ComponentName(this, RefreshJob::class.java))
            .setPeriodic(interval).setPersisted(true).build())
    }

    fun timer(): Timer? {
        val start = prefs.getLong("start",0)
        if (start == 0L) return null
        return Timer(start, prefs.getLong("duration",0), prefs.getLong("elapsed",0), prefs.getInt("boot",-2))
    }

    fun remaining(timer: Timer) = timer.remaining(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot)

    private fun scheduleTimer(ms: Long) {
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + ms, alarmIntent)
    }

    fun startFocus(minutes: Int) = change {
        if (timer() == null && minutes in 1..180) {
            val duration = minutes * MINUTE
            prefs.edit().putLong("start", System.currentTimeMillis()).putLong("duration", duration)
                .putLong("elapsed", SystemClock.elapsedRealtime() + duration).putInt("boot",boot).commit()
            notifications.cancel(42)
            scheduleTimer(duration)
        }
    }

    fun cancelFocus() = change {
        alarms.cancel(alarmIntent)
        prefs.edit().remove("start").commit()
    }

    fun setLimit(id: String, minutes: Int) = change {
        require(minutes in 0..1440)
        val editor = prefs.edit()
        if (minutes == 0) editor.remove(LIMIT_PREFIX + id) else editor.putInt(LIMIT_PREFIX + id,minutes)
        editor.commit()
        notifications.cancel(id, 11)
    }

    fun setRetention(mode: Retention) = change {
        prefs.edit().putString("retention", mode.name).commit()
        store.maintain(mode, LocalDate.now())
    }

    fun erase() = change {
        alarms.cancel(alarmIntent)
        notifications.cancelAll()
        prefs.edit().clear().commit()
        store.erase(System.currentTimeMillis())
        java.io.File(cacheDir, "wrapped").deleteRecursively()
    }

    private fun change(action: () -> Unit) = scope.launch {
        serial.withLock {
            runCatching { action(); publish() }.onFailure { failed() }
        }
    }

    private fun failed() {
        state.value = state.value.copy(ready=true, refreshing=false, allowed=hasUsageAccess(),
            problem="Couldn't update your report. Check Usage Access, available storage and try again.")
    }

    suspend fun years(): List<Int> = withContext(Dispatchers.IO) {
        serial.withLock { store.years() }
    }

    suspend fun year(year: Int): Report = serial.withLock {
        withContext(Dispatchers.IO) { Report(store.days(LocalDate.of(year,1,1), LocalDate.of(year,12,31))) }
    }

    @SuppressLint("MissingPermission")
    private fun notify(channel: String, title: String, body: String, tag: String? = null): Boolean {
        if (!notificationsEnabled() || notifications.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val alert = Notification.Builder(this,channel)
            .setSmallIcon(R.drawable.ic_pulse).setContentTitle(title).setContentText(body)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
            .setContentIntent(openPage(this, FOCUS)).build()
        if (tag == null) notifications.notify(42,alert) else notifications.notify(tag,11,alert)
        return true
    }

    private fun publish(problem: String? = null) {
        val today = LocalDate.now()
        val labels = state.value.labels.ifEmpty { appLabels() }
        val next = State(allowed = hasUsageAccess(), ready = true, today = today,
            days = store.days(today.minusDays(29),today), labels = labels,
            limits = limits(), timer = timer(), retention = retention(),
            updated = prefs.getLong("updated",0), problem = problem)
        state.value = next
        if (next.allowed) for ((id, limit) in next.limits) {
            if ((next.current.apps[id] ?: 0) >= limit * MINUTE &&
                prefs.getString("warn:$id",null) != today.toString() &&
                notify(ALERTS, "Daily limit reached", "You've used ${next.label(id)} for at least $limit min today.", id)) {
                prefs.edit().putString("warn:$id",today.toString()).apply()
            }
        }
        updateWidgets(this, next)
        reschedule()
    }

    private fun retention() = Retention.valueOf(prefs.getString("retention",null) ?: Retention.SMART.name)

    // Invocations from the dashboard, boot, alarms and JobScheduler are serialized.
    // Reconcile yesterday after midnight. Skip clean historical days on refresh.
    suspend fun refresh(force: Boolean = false, restore: Boolean = false) = withContext(Dispatchers.IO) {
        serial.withLock {
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            try {
                val allowed = hasUsageAccess()
                state.value = state.value.copy(refreshing=true, allowed=allowed)
                timer()?.let {
                    val left = remaining(it)
                    if (left == 0L) {
                        val date = Instant.ofEpochMilli(it.started + it.duration - 1).atZone(zone).toLocalDate()
                        store.addFocus(it.started, date, it.duration)
                        prefs.edit().remove("start").commit()
                        alarms.cancel(alarmIntent)
                        notify(SESSIONS,"Focus complete","You finished ${it.duration / MINUTE} minutes of focus.")
                    } else if (restore) scheduleTimer(left)
                }
                val stamp = prefs.getLong("updated",0L)
                var issue: String? = null
                if (allowed && (force || now - stamp !in 0L..15_000L)) {
                    val floor = store.floor()
                    val boundary = today.start(zone)
                    val rollover = stamp !in boundary..now || prefs.getString("zone",null) != zone.id
                    val networkDue = force || rollover || now - prefs.getLong("network",0) >= 15 * MINUTE
                    for (back in (if (rollover) 2 else 0) downTo 0) {
                        ensureActive()
                        val date = today.minusDays(back.toLong())
                        val end = minOf(now, date.plusDays(1).start(zone))
                        if (end <= floor) continue
                        val day = readUsage(date,zone,end,floor) ?: continue
                        val network = if (networkDue) readNetwork(maxOf(date.start(zone), floor), end) else null
                        if (!hasUsageAccess()) break
                        val prior = store.days(date,date).singleOrNull()
                        // Android may prune its event journal. Never replace an
                        // already fuller day with a partial replay.
                        val complete = if (prior != null && prior.total > day.total) prior else day
                        val keep = prior != null && network != null && (network.sources and prior.networks) != prior.networks
                        store.replace(complete, if (keep) null else network)
                        if (back == 0) {
                            if (networkDue && (network == null || keep)) issue = "Network totals unavailable. Showing any saved values."
                            prefs.edit().putLong("updated",now).putString("zone",zone.id).apply()
                            if (network != null && !keep) prefs.edit().putLong("network",now).apply()
                        }
                    }
                }
                if (prefs.getString("maintenance",null) != today.toString()) {
                    java.io.File(cacheDir, "wrapped").listFiles()?.forEach { file ->
                        if (file.lastModified() < now - 24 * 60 * MINUTE) file.delete()
                    }
                    store.maintain(retention(),today)
                    prefs.edit().putString("maintenance",today.toString()).apply()
                }
                publish(issue)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed() }
        }
    }
}

class RefreshJob : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        work = tracker.scope.launch { tracker.refresh(); jobFinished(params, false) }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }
}

fun BroadcastReceiver.refreshAsync(context: Context, restore: Boolean = false) {
    val pending = goAsync()
    val app = context.tracker
    app.scope.launch {
        try { app.refresh(restore = restore) } finally { pending.finish() }
    }
}

class FinishReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            COMPLETE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED -> refreshAsync(context, true)
        }
    }
}
