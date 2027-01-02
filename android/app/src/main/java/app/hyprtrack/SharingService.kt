package app.hyprtrack

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

/** Owns the paired connection, never a wake lock. Pairing still needs the activity. */
class SharingService : Service() {
    companion object {
        private const val PREF = "connect.background"
        private const val CHANNEL = "paired_devices"
        private const val STOP = "app.hyprtrack.STOP_SYNC"
        val enabled = MutableStateFlow(false)
        val blocked = MutableStateFlow(false)

        fun paired(app: Tracker) {
            if (!enabled.value && !blocked.value && app.prefs.getBoolean(PREF, true)) enable(app)
        }

        fun restore(app: Tracker) {
            if (!enabled.value && app.prefs.getBoolean(PREF, false)) enable(app)
        }

        fun enable(app: Tracker) {
            blocked.value = false
            app.prefs.edit().putBoolean(PREF, true).apply()
            try {
                app.startForegroundService(Intent(app, SharingService::class.java))
            } catch (_: RuntimeException) {
                blocked.value = true
                disable(app)
            }
        }

        fun disable(app: Tracker) {
            if (!enabled.value && !app.prefs.getBoolean(PREF, false)) return
            app.prefs.edit().putBoolean(PREF, false).apply()
            app.stopService(Intent(app, SharingService::class.java))
        }
    }

    private var job: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || !tracker.prefs.getBoolean(PREF, false)) {
            disable(tracker)
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Device sharing", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, SharingService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notice = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_pulse)
            .setContentTitle("Background sync is on").setContentText("Paired devices can read reports.")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop sync", stop).build()).build()
        try {
            startForeground(47821, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: RuntimeException) {
            blocked.value = true
            disable(tracker)
            stopSelf()
            return START_NOT_STICKY
        }
        enabled.value = true
        Connect.serviceRunning(true)
        if (job == null) job = tracker.scope.launch {
            // Let pairing settle. Android can defer these delays during sleep.
            delay(60_000)
            while (isActive) {
                try {
                    withTimeoutOrNull(45_000) { refreshSavedReport() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the last complete report until the next scheduled read.
                }
                delay(30 * MINUTE)
            }
        }
        return START_STICKY
    }

    private suspend fun refreshSavedReport() {
        if (Connect.visible || !enabled.value) return
        val peers = Connect.state.value.devices.filter { it.online && !it.paused }
        val zone = ZoneId.systemDefault()
        val key = ReportCache.latest(peers.map { it.id }.toSet(), LocalDate.now(zone), zone) ?: return
        val previous = ReportCache.read(key) ?: return
        if (System.currentTimeMillis() - previous.at < 30 * MINUTE) return
        val epoch = ReportCache.epoch
        if (key.both) tracker.refresh()
        val rows = if (key.both) tracker.range(key.from, key.through) else null
        val report = loadPeer(key.from, key.through, rows, mutableMapOf(), zone) {
            check(enabled.value && !Connect.visible)
            Connect.query(key.peer, it)
        }
        if (key.both && report.matched == null && report.overlap?.combined == null) return
        if (!enabled.value || Connect.visible || ReportCache.read(key) !== previous) return
        val peer = peers.first { it.id == key.peer }
        ReportCache.put(key, ReportSnapshot(report, System.currentTimeMillis(), peer.lastConnected), epoch)
    }

    override fun onDestroy() {
        job?.cancel()
        enabled.value = false
        Connect.serviceRunning(false)
        super.onDestroy()
    }
}
