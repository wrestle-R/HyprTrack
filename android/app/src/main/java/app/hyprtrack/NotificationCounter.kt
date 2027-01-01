package app.hyprtrack

import android.app.NotificationManager
import android.content.ComponentName
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.time.LocalDate

private const val COUNT = "countNotifications"
private const val DATE = "notificationDate"
private const val PREFIX = "notificationCount:"
private val countLock = Any()

private fun Tracker.canCount() = getSystemService(NotificationManager::class.java)
    .isNotificationListenerAccessGranted(ComponentName(this, NotificationCounter::class.java))

private fun Tracker.removeCounts() {
    val edit = prefs.edit().remove(DATE)
    prefs.all.keys.filter { it.startsWith(PREFIX) }.forEach { edit.remove(it) }
    edit.apply()
}

internal fun Tracker.discardOldCounts(today: LocalDate) = synchronized(countLock) {
    val date = prefs.getString(DATE, null)
    if (date != null && date != today.toString()) removeCounts()
}

fun Tracker.clearNotificationCounts(date: LocalDate, id: String? = null) = synchronized(countLock) {
    if (id != null && date == LocalDate.now()) cancelReminder("$APP_GOAL$id")
    if (prefs.getString(DATE, null) == date.toString()) {
        if (id == null) removeCounts() else prefs.edit().remove("$PREFIX$id").apply()
    }
}

// Never request the current notification list or inspect a Notification's contents.
// Transient hashes distinguish an update to a live notification from a new post.
// Persist only today's per-package totals. The app's own reminders are excluded.
class NotificationCounter : NotificationListenerService() {
    private val active = mutableSetOf<Int>()

    override fun onListenerConnected() {
        if (tracker.prefs.getBoolean(COUNT, false) && !tracker.state.value.ready) tracker.refreshWellbeing()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val app = tracker
        if (!app.prefs.getBoolean(COUNT, false) || sbn.user != Process.myUserHandle() ||
            sbn.packageName == packageName || sbn.isOngoing || !sbn.isClearable) return
        val id = sbn.packageName
        if (!active.add(sbn.key.hashCode())) return
        synchronized(countLock) {
            val state = app.state.value
            // The first refresh loads exclusions. Fail closed until they are known.
            if (!state.ready || id in state.excluded || !app.prefs.getBoolean(COUNT, false)) return
            val today = LocalDate.now()
            app.discardOldCounts(today)
            val key = "$PREFIX$id"
            app.prefs.edit().putString(DATE, today.toString())
                .putInt(key, app.prefs.getInt(key, 0) + 1).apply()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        active.remove(sbn.key.hashCode())
    }

    override fun onListenerDisconnected() {
        active.clear()
    }
}

@Composable internal fun NotificationFrequency(s: State) {
    val app = LocalContext.current.tracker
    val granted = remember(resumeVersion()) { app.canCount() }
    val version = prefVersion()
    val enabled = app.prefs.getBoolean(COUNT, false)
    var showAll by rememberSaveable { mutableStateOf(false) }
    Panel {
        NotificationCounts()
        if (granted || enabled) {
            SettingSwitch("Count notifications",
                "Keep today's counts on this phone. Turning this off clears the counts. You can also revoke access in Android settings.",
                enabled) { on ->
                synchronized(countLock) {
                    app.prefs.edit().putBoolean(COUNT, on).apply()
                    if (!on) app.removeCounts()
                }
            }
        }
        if (enabled && granted) {
            val counts = remember(version, s.today, s.excluded) {
                if (app.prefs.getString(DATE, null) != s.today.toString()) emptyList()
                else app.prefs.all.mapNotNull { (key, count) ->
                    val id = key.removePrefix(PREFIX)
                    if (key != id && count is Int && id !in s.excluded) id to count else null
                }.sortedByDescending { it.second }
            }
            val total = counts.sumOf { it.second }
            Gap()
            Header(if (total == 1) "1 notification today" else "$total notifications today")
            Note("New dismissible notifications since you turned this on. Updates and ongoing notifications are skipped.")
            val visible = if (showAll) counts else counts.take(5)
            for ((id, count) in visible) {
                AppRow(s.label(id), id, count.toString(), count.toFloat() / total.coerceAtLeast(1))
            }
            if (counts.size > 5) TextButton(onClick = { showAll = !showAll }) {
                Text(if (showAll) "Show fewer apps" else "Show all ${counts.size} apps")
            }
        }
    }
}
