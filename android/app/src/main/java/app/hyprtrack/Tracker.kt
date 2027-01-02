package app.hyprtrack

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.app.job.*
import android.content.*
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.channels.BufferOverflow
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
private const val PERIODIC = "history.reconcile"
private const val RECOVER = "history.recover"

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
    val problem: String? = null,
    val excluded: Set<String> = emptySet(),
    val focusEnabled: Boolean = false,
    val observedLabels: Map<String, String> = emptyMap()
) {
    fun label(id: String) = when (id) {
        ARCHIVE -> "Archived apps"
        "#other" -> "System and unidentified"
        "#shared" -> "Shared app identities"
        else -> appName(id, labels[id]) ?: observedLabels[id] ?: fallbackName(id)
    }
    val current get() = days.lastOrNull { it.date == today } ?: Day(today)
}

val Context.tracker get() = applicationContext as Tracker

class Tracker : Application(), androidx.work.Configuration.Provider {
    // The legacy persisted reminder job has a fixed ID outside this range.
    override val workManagerConfiguration: androidx.work.Configuration by lazy {
        androidx.work.Configuration.Builder().setJobSchedulerJobIdRange(1_000, 100_000).build()
    }

    private val store by lazy { Ledger(this) }
    val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val state = MutableStateFlow(State())
    internal val identities = MutableStateFlow(AppIdentities(this))
    private var identityUpdate: Job? = null
    private lateinit var identityConfig: Configuration
    // Only the visible remote report subscribes. Reuse the foreground refresh
    // cycle without persisting a timestamp or starting a second timer.
    private val refreshEvents = MutableSharedFlow<Boolean>(
        extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val reportRefreshes = refreshEvents.asSharedFlow()
    val boot by lazy { android.provider.Settings.Global.getInt(contentResolver, "boot_count", -1) }
    private val serial = Mutex()
    private var periodicScheduled: Boolean? = null
    private val focusEnabled get() = prefs.getBoolean("focusEnabled", false)
    private val alarms get() = getSystemService(AlarmManager::class.java)
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private val alarmIntent by lazy {
        PendingIntent.getBroadcast(this, 42, Intent(this, FinishReceiver::class.java).setAction(COMPLETE), PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onCreate() {
        super.onCreate()
        identityConfig = Configuration(resources.configuration)
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_PACKAGE_REMOVED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                reloadIdentities()
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        startConnect(this)
        notifications.createNotificationChannels(listOf(
            NotificationChannel(ALERTS, "Daily limits", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(SESSIONS, "Focus sessions", NotificationManager.IMPORTANCE_DEFAULT)))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val relevant = ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_UI_MODE
        if (identityConfig.updateFrom(newConfig) and relevant != 0) reloadIdentities()
        else if (state.value.ready) scope.launch { updateWidgets(this@Tracker, state.value) }
    }

    // Coalesce bursts of component changes. Refresh presentation only, without
    // collecting usage or firing reminders in response to a package broadcast.
    private fun reloadIdentities() {
        identityUpdate?.cancel()
        identityUpdate = scope.launch {
            delay(300)
            serial.withLock {
                val current = state.value
                val next = AppIdentities(this@Tracker)
                val previous = identities.value
                if (previous.loaded && current.labels == previous.installed) {
                    val labels = next.installed
                    state.value = current.copy(labels = labels, observedLabels = next.observed(current.days, labels))
                }
                identities.value = next
                if (current.ready) updateWidgets(this@Tracker, state.value)
            }
        }
    }

    fun notificationsEnabled(): Boolean = notifications.areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    private fun limits() = prefs.all.entries.mapNotNull { (k,v) ->
        if (k.startsWith(LIMIT_PREFIX) && v is Int) k.removePrefix(LIMIT_PREFIX) to v else null
    }.toMap()

    @Synchronized
    fun reschedule() {
        val scheduler = getSystemService(JobScheduler::class.java)
        val live = hasUsageAccess() || timer() != null
        val periodic = live || retention() == Retention.PRIVATE ||
            (retention() == Retention.SMART && (prefs.getLong("updated", 0L) > 0 || state.value.days.isNotEmpty()))
        if (periodic != periodicScheduled) {
            val manager = WorkManager.getInstance(this)
            if (periodic) {
                val work = PeriodicWorkRequestBuilder<HistoryWorker>(4, TimeUnit.HOURS)
                    .setInitialDelay(4, TimeUnit.HOURS).build()
                manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, work)
            } else manager.cancelUniqueWork(PERIODIC)
            periodicScheduled = periodic
        }
        if (!live) {
            scheduler.cancel(JOB)
            return
        }
        // Keep the persisted v1 job for time-sensitive checks and boot repair.
        // Ordinary history reconciliation belongs to the unique periodic worker.
        val interval = when {
            limits().isNotEmpty() || frequentReminders() -> 15 * MINUTE
            widgetsInstalled(this) -> 30 * MINUTE
            else -> 24 * 60 * MINUTE
        }
        if (scheduler.getPendingJob(JOB)?.intervalMillis == interval) return
        scheduler.schedule(JobInfo.Builder(JOB, ComponentName(this, RefreshJob::class.java))
            .setPeriodic(interval).setPersisted(true).build())
    }

    fun timer(): Timer? {
        if (!focusEnabled) return null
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
        if (focusEnabled && timer() == null && breakRemaining() == 0L && minutes in 1..180) {
            val duration = minutes * MINUTE
            prefs.edit().putLong("start", System.currentTimeMillis()).putLong("duration", duration)
                .putLong("elapsed", SystemClock.elapsedRealtime() + duration).putInt("boot",boot).commit()
            notifications.cancel(42)
            scheduleTimer(duration)
        }
    }

    private fun stopFocus() {
        alarms.cancel(alarmIntent)
        notifications.cancel(42)
        prefs.edit().remove("start").remove("duration").remove("elapsed").remove("boot").commit()
    }

    fun cancelFocus() = change { stopFocus() }

    fun setFocusEnabled(enabled: Boolean) = change {
        if (!enabled || !focusEnabled) stopFocus()
        prefs.edit().putBoolean("focusEnabled", enabled).commit()
    }

    fun setLimit(id: String, minutes: Int) = change {
        require(minutes in 0..1440)
        val editor = prefs.edit()
        if (minutes == 0 || id in store.excluded()) editor.remove(LIMIT_PREFIX + id) else editor.putInt(LIMIT_PREFIX + id,minutes)
        editor.commit()
        notifications.cancel(id, 11)
    }

    fun setRetention(mode: Retention) = change {
        prefs.edit().putString("retention", mode.name).commit()
        store.maintain(mode, LocalDate.now())
        ReportCache.clear()
    }

    fun erase(reset: Boolean = false) = change {
        stopFocus()
        notifications.cancelAll()
        val editor = prefs.edit()
        if (reset) editor.clear() else {
            val records = setOf("updated", "network", "zone", "maintenance", "notificationDate",
                "breakUntil", "breakElapsed", "breakBoot", "pomodoroRounds", "pomodoroDone")
            for (key in prefs.all.keys) {
                if (key in records || key.startsWith(LIMIT_PREFIX) || key.startsWith("warn:") ||
                    key.startsWith("notificationCount:") || key.startsWith("reminded:")) editor.remove(key)
            }
        }
        editor.commit()
        store.erase(System.currentTimeMillis(), reset)
        identities.value.clearLookups()
        clearSnapshots()
    }

    private fun clearSnapshots() {
        ReportCache.clear()
        java.io.File(cacheDir, "wrapped").deleteRecursively()
    }

    fun deleteDay(date: LocalDate) = change {
        store.deleteDay(date)
        clearNotificationCounts(date)
        clearSnapshots()
    }

    fun deleteApp(date: LocalDate, id: String) = change {
        store.deleteApp(date, id)
        clearNotificationCounts(date, id)
        clearSnapshots()
    }

    fun deleteSession(date: LocalDate, session: AppSession) = change {
        store.deleteSession(date, session)
        clearSnapshots()
    }

    fun setExcluded(id: String, excluded: Boolean) = change {
        store.setExcluded(id, excluded, System.currentTimeMillis())
        if (excluded) {
            prefs.edit().remove(LIMIT_PREFIX + id).remove("warn:$id").remove("appGoal:$id").commit()
            notifications.cancel(id, 11)
            clearNotificationCounts(LocalDate.now(), id)
            clearSnapshots()
        }
    }

    suspend fun exportHistory(uri: Uri): Int = withContext(Dispatchers.IO) {
        serial.withLock {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            checkNotNull(contentResolver.openOutputStream(uri, "wt")).buffered().use { store.exportHistory(it) }
        }
    }

    // Explicit, one-shot recovery. Android may keep traffic counters longer
    // than activity events. Do not turn an empty query into a zero-use day.
    suspend fun recoverRecentHistory(): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val today = LocalDate.now()
        val zone = ZoneId.systemDefault()
        var activity = 0
        var traffic = 0
        for (back in 1L..29L) {
            ensureActive()
            val date = today.minusDays(back)
            serial.withLock {
                check(hasUsageAccess())
                if (store.deleted(date) || store.days(date, date).isNotEmpty()) return@withLock
                val floor = store.floor()
                val start = date.start(zone)
                if (start < floor) return@withLock
                val end = date.plusDays(1).start(zone)
                val usage = try { readUsage(date, zone, end, floor)?.takeIf { it.coverageThrough != null } }
                    catch (_: RuntimeException) { null }
                val network = readNetwork(start, end)?.takeIf { it.wifi.orEmpty().isNotEmpty() || it.mobile.orEmpty().isNotEmpty() }
                check(hasUsageAccess())
                if (usage != null || network != null) {
                    store.reconcile(usage ?: Day(date, zoneId = zone.id), network)
                    val saved = store.days(date, date).singleOrNull()
                    if (saved?.hasUsageReading == true) activity++
                    if (saved?.hasTraffic == true) traffic++
                }
            }
        }
        serial.withLock { publish() }
        activity to traffic
    }

    suspend fun importHistory(uri: Uri): Int = withContext(Dispatchers.IO) {
        serial.withLock {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            val count = checkNotNull(contentResolver.openInputStream(uri)).buffered().use {
                store.importHistory(it, retention(), LocalDate.now())
            }
            publish()
            count
        }
    }

    private fun change(action: () -> Unit) = scope.launch {
        serial.withLock {
            runCatching { action(); publish() }.onFailure { failed() }
        }
    }

    private fun failed() {
        state.value = state.value.copy(ready=true, refreshing=false, allowed=hasUsageAccess(),
            problem="Couldn't update your report. Check Usage Access, available storage and try again.")
        updateWidgets(this, state.value)
    }

    fun observeRange(from: LocalDate, through: LocalDate): Flow<List<Day>> = store.observe(from, through)

    suspend fun range(from: LocalDate, through: LocalDate): List<Day> = withContext(Dispatchers.IO) {
        serial.withLock { store.days(from, through) }
    }

    // Keep exact wake times out of Room, exports, widget state and peer reports.
    // Serialize against erase so a pending request respects the new floor.
    internal suspend fun focusWakes(day: Day): List<Long>? = withContext(Dispatchers.IO) {
        serial.withLock {
            if (!focusEnabled || store.deleted(day.date)) return@withLock null
            try {
                readScreenWakes(day, store.floor())
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                null
            }
        }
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
            .setContentIntent(openPage(this, if (channel == ALERTS) "Limits" else FOCUS)).build()
        if (tag == null) notifications.notify(42,alert) else notifications.notify(tag,11,alert)
        return true
    }

    private fun publish(problem: String? = null) {
        val today = LocalDate.now()
        val labels = state.value.labels.ifEmpty { appLabels() }
        val days = store.snapshot(today)
        val next = State(allowed = hasUsageAccess(), ready = true, today = today,
            days = days, labels = labels, observedLabels = identities.value.observed(days, labels),
            limits = limits(), timer = timer(), retention = retention(),
            updated = prefs.getLong("updated",0), problem = problem,
            excluded = store.excluded(), focusEnabled = focusEnabled)
        state.value = next
        if (next.allowed) for ((id, limit) in next.limits) {
            if ((next.current.apps[id] ?: 0) >= limit * MINUTE &&
                prefs.getString("warn:$id",null) != today.toString() &&
                notify(ALERTS, "Daily limit reached", "You've used ${next.label(id)} for at least $limit min today.", id)) {
                prefs.edit().putString("warn:$id",today.toString()).apply()
            }
        }
        evaluateReminders(next)
        updateWidgets(this, next)
        reschedule()
    }

    private fun retention() = Retention.valueOf(prefs.getString("retention",null) ?: Retention.SMART.name)

    // Serialize Android snapshots, imports, preference changes and timer recovery.
    suspend fun refresh(force: Boolean = false, restore: Boolean = false) = withContext(Dispatchers.IO) {
        serial.withLock {
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            try {
                val allowed = hasUsageAccess()
                state.value = state.value.copy(refreshing = true, allowed = allowed)
                if (!focusEnabled && prefs.contains("start")) stopFocus()
                timer()?.let {
                    val left = remaining(it)
                    if (left == 0L) {
                        val date = Instant.ofEpochMilli(it.started + it.duration - 1).atZone(zone).toLocalDate()
                        val completed = store.addFocus(it.started, date, it.duration)
                        stopFocus()
                        if (completed) {
                            onFocusComplete(it)
                            notify(SESSIONS, "Focus complete", "You finished ${focusMinutes(it.duration / MINUTE)} of focus.")
                        }
                    } else if (restore) scheduleTimer(left)
                }
                val stamp = prefs.getLong("updated", 0L)
                var issue: String? = null
                if (restore) {
                    // Keep broadcasts short even when Android takes several
                    // seconds to return network counters after boot.
                    WorkManager.getInstance(this@Tracker).enqueueUniqueWork(RECOVER, ExistingWorkPolicy.KEEP,
                        OneTimeWorkRequestBuilder<HistoryWorker>().build())
                } else if (allowed && (force || now - stamp !in 0L..15_000L)) {
                    val floor = store.floor()
                    val rollover = stamp !in today.start(zone)..now || prefs.getString("zone", null) != zone.id
                    val networkAge = now - prefs.getLong("network", 0L)
                    val networkDue = force || rollover || networkAge !in 0L until 15 * MINUTE
                    for (back in (if (rollover) 2 else 0) downTo 0) {
                        ensureActive()
                        val date = today.minusDays(back.toLong())
                        if (store.deleted(date)) {
                            if (back == 0) prefs.edit().putLong("updated", now).putString("zone", zone.id).apply()
                            continue
                        }
                        // Keep a stored day's original wall-clock bins when travelling.
                        val dayZone = store.zoneFor(date, zone)
                        val end = minOf(now, date.plusDays(1).start(dayZone))
                        if (end <= floor) continue
                        val day = try { readUsage(date, dayZone, end, floor) } catch (_: RuntimeException) { null }
                        val network = if (networkDue) readNetwork(maxOf(date.start(dayZone), floor), end) else null
                        if (!hasUsageAccess()) break
                        val measured = store.reconcile(day ?: Day(date, zoneId = dayZone.id), network)
                        if (back == 0) {
                            issue = when {
                                day == null -> "Usage events unavailable. Showing saved values."
                                networkDue && !measured -> "Some network totals are unavailable. Showing saved values."
                                else -> null
                            }
                            prefs.edit().apply {
                                if (day != null) putLong("updated", now).putString("zone", zone.id)
                                if (networkDue) putLong("network", now)
                            }.apply()
                        }
                    }
                }
                if (prefs.getString("maintenance", null) != today.toString()) {
                    java.io.File(cacheDir, "wrapped").listFiles()?.forEach { file ->
                        if (file.lastModified() < now - 24 * 60 * MINUTE) file.delete()
                    }
                    store.maintain(retention(), today)
                    prefs.edit().putString("maintenance", today.toString()).apply()
                }
                publish(issue)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed() }
            // A missing permission or failed phone import must not block a desktop read.
            if (!restore) refreshEvents.tryEmit(force)
        }
    }
}

class HistoryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.tracker
        app.refresh()
        return if (app.state.value.problem != null && runAttemptCount < 2) Result.retry() else Result.success()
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
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            SharingService.restore(context.tracker)
        when (intent.action) {
            COMPLETE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED -> refreshAsync(context, true)
        }
    }
}
