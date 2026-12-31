package app.hyprtrack

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import kotlin.math.abs

internal const val APP_GOAL = "appGoal:"
internal const val BEDTIME = "bedtime"
internal const val FOCUS_AT = "focusAt"
private const val BREAK = "break"
private const val ALERT_ID = 27
private const val LIMITS = "limits"
private const val SESSIONS = "sessions"

internal fun Tracker.refreshWellbeing() {
    scope.launch { refresh() }
}

internal fun Tracker.appGoals() = prefs.all.mapNotNull { (key, value) ->
    if (key.startsWith(APP_GOAL) && value is Int && value > 0) key.removePrefix(APP_GOAL) to value else null
}.toMap()

fun Tracker.frequentReminders(): Boolean = notificationsEnabled() &&
    (prefs.getInt("goalMinutes", 0) > 0 || prefs.getInt("dataGoalMB", 0) > 0 || appGoals().isNotEmpty())

private val Tracker.alerts get() = getSystemService(NotificationManager::class.java)

@SuppressLint("MissingPermission")
private fun Tracker.postReminder(tag: String, title: String, message: String, page: String): Boolean {
    val channel = if (page == FOCUS) SESSIONS else LIMITS
    if (!notificationsEnabled() || alerts.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE)
        return false
    val alert = Notification.Builder(this, channel)
        .setSmallIcon(R.drawable.ic_pulse)
        .setContentTitle(title)
        .setContentText(message)
        .setStyle(Notification.BigTextStyle().bigText(message))
        .setVisibility(Notification.VISIBILITY_SECRET)
        .setContentIntent(openPage(this, page))
        .setAutoCancel(true)
        .build()
    return try {
        alerts.notify(tag, ALERT_ID, alert)
        true
    } catch (_: SecurityException) {
        // Access may have changed between checking and posting.
        false
    }
}

private fun Tracker.remindOnce(tag: String, period: String, title: String, message: String, page: String = "Limits") {
    val key = "reminded:$tag"
    if (prefs.getString(key, null) != period && postReminder(tag, title, message, page)) {
        prefs.edit().putString(key, period).apply()
    }
}

private fun Tracker.checkGoals(s: State) {
    val today = s.today.toString()
    val goal = prefs.getInt("goalMinutes", 0)
    if (goal > 0 && s.current.total >= goal * MINUTE) {
        remindOnce("screen", today, "Screen time goal reached", "You've used this phone for ${duration(s.current.total)} today.")
    }
    for ((id, minutes) in appGoals()) {
        if (id !in s.excluded && (s.current.apps[id] ?: 0) >= minutes * MINUTE) {
            remindOnce("$APP_GOAL$id", today, "Daily goal reached",
                "You've spent ${duration(minutes * MINUTE)} in ${s.label(id)} today.")
        }
    }
    val mb = prefs.getInt("dataGoalMB", 0)
    if (mb <= 0) return
    val start = ReportRange.cycle(s.today, prefs.getInt("billingDay", 1)).from
    val used = s.days.filter { it.date in start..s.today }.sumOf { day ->
        day.mobile?.values?.sumOf { it.total } ?: 0L
    }
    val threshold = dataWarning(used, mb) ?: return
    if (prefs.getString("reminded:mobile100", null) == start.toString()) return
    if (threshold == 100) alerts.cancel("mobile80", ALERT_ID)
    remindOnce("mobile$threshold", start.toString(),
        if (threshold == 100) "Mobile data goal reached" else "80% of mobile data used",
        "At least ${formatBytes(used)} since ${start.shortName()}. Your goal is ${formatBytes(mb * 1_000_000L)}.", FLOW)
}

// A break is never stored in the app's focus timer or ledger. Use elapsed
// realtime on the same boot, falling back to the saved wall time after restart.
internal fun Tracker.breakRemaining(): Long {
    val end = prefs.getLong("breakUntil", 0L)
    if (end == 0L) return 0L
    return (if (prefs.getInt("breakBoot", -2) == boot) {
        prefs.getLong("breakElapsed", 0L) - SystemClock.elapsedRealtime()
    } else end - System.currentTimeMillis()).coerceIn(0L, 60 * MINUTE)
}

internal fun Tracker.clearBreak(resetRounds: Boolean = false) {
    val editor = prefs.edit().remove("breakUntil").remove("breakElapsed").remove("breakBoot")
    if (resetRounds) editor.remove("pomodoroDone")
    editor.apply()
    alerts.cancel(BREAK, ALERT_ID)
}

fun Tracker.onFocusComplete(timer: Timer) {
    if (!prefs.getBoolean("focusEnabled", false) || !prefs.getBoolean("pomodoro", false)) return
    val elapsed = SystemClock.elapsedRealtime()
    val now = System.currentTimeMillis()
    val late = if (timer.boot == boot) elapsed - timer.elapsedEnd else now - timer.started - timer.duration
    val (completed, left) = pomodoroBreak(prefs.getInt("pomodoroDone", 0),
        prefs.getInt("shortBreak", 5), prefs.getInt("longBreak", 15), late)
    val edit = prefs.edit().putInt("pomodoroDone", completed)
    // A delayed job must not start a new full break hours after the session ended.
    if (left > 0) {
        edit.putLong("breakUntil", now + left).putLong("breakElapsed", elapsed + left).putInt("breakBoot", boot)
    }
    edit.apply()
}

private fun Tracker.checkBreak(s: State, now: Long): Long? {
    val until = prefs.getLong("breakUntil", 0L)
    if (!s.focusEnabled || !prefs.getBoolean("pomodoro", false) || s.timer != null) {
        if (until != 0L || (!s.focusEnabled && prefs.contains("pomodoroDone"))) clearBreak(!s.focusEnabled)
        return null
    }
    if (until == 0L) return null
    val left = breakRemaining()
    if (left == 0L) {
        clearBreak()
        if (now - until < 30 * MINUTE) postReminder(BREAK, "Break complete", "Start your next session when you're ready.", FOCUS)
        return null
    }
    if (abs(now + left - until) < 1_000L) return until
    prefs.edit().putLong("breakUntil", now + left).apply()
    return now + left
}

private fun Tracker.checkDaily(key: String, now: ZonedDateTime, idle: Boolean): Long? {
    val minutes = prefs.getInt(key, -1)
    if (minutes !in 0..1439) return null
    val focus = key == FOCUS_AT
    val window = reminderWindow(now, minutes, focus && prefs.getBoolean("weekdays", false),
        prefs.getLong("since:$key", 0L))
    if (window.due != null) {
        val period = window.due.toString()
        when {
            focus && !idle -> prefs.edit().putString("reminded:$key", period).apply()
            focus -> remindOnce(key, period, "Time to focus", "Your scheduled session is ready to start.", FOCUS)
            else -> remindOnce(key, period, "Bedtime", "Time to put your phone away for the night.")
        }
    }
    return window.next
}

// One inexact alarm covers both daily schedules and the current break. A null
// value on process start forces reconciliation, including after a reboot.
@Volatile private var scheduledTime: Long? = null

private fun Tracker.scheduleWellbeing(at: Long) {
    if (scheduledTime == at) return
    val manager = getSystemService(AlarmManager::class.java)
    val intent = PendingIntent.getBroadcast(this, 73, Intent(this, WellbeingReceiver::class.java).setAction("app.hyprtrack.REMIND"),
        PendingIntent.FLAG_IMMUTABLE)
    if (at == 0L) manager.cancel(intent)
    else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    scheduledTime = at
}

// Called from Tracker.publish while the refresh mutex is held, including on
// boot, a zone change, and on devices where Usage Access has never been given.
fun Tracker.evaluateReminders(s: State) {
    val now = ZonedDateTime.now()
    discardOldCounts(s.today)
    if (!s.focusEnabled && (prefs.contains(FOCUS_AT) || prefs.contains("reminded:$FOCUS_AT"))) {
        prefs.edit().remove(FOCUS_AT).remove("since:$FOCUS_AT").remove("reminded:$FOCUS_AT").apply()
        alerts.cancel(FOCUS_AT, ALERT_ID)
    }
    if ((!s.focusEnabled || s.timer != null) && prefs.getBoolean("pomodoro", false)) {
        alerts.cancel(BREAK, ALERT_ID)
    }
    val breakEnd = checkBreak(s, now.toInstant().toEpochMilli())
    val next = mutableListOf<Long>()
    if (breakEnd != null) next += breakEnd
    if (notificationsEnabled()) {
        if (s.allowed) checkGoals(s)
        if (prefs.getBoolean("bedtimeReminder", false)) checkDaily(BEDTIME, now, true)?.let { next += it }
        if (s.focusEnabled) checkDaily(FOCUS_AT, now, s.timer == null && breakEnd == null)?.let { next += it }
    }
    scheduleWellbeing(next.minOrNull() ?: 0L)
}

class WellbeingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_TIME_CHANGED && intent.action != "app.hyprtrack.REMIND") return
        scheduledTime = null
        refreshAsync(context, restore = true)
    }
}

internal fun Tracker.setAppGoal(id: String, minutes: Int) {
    require(minutes in 0..1440)
    val key = "$APP_GOAL$id"
    val editor = prefs.edit()
    if (minutes == 0 || id in state.value.excluded) editor.remove(key) else editor.putInt(key, minutes)
    editor.apply()
    alerts.cancel(key, ALERT_ID)
    refreshWellbeing()
}

internal fun Tracker.cancelReminder(key: String) {
    alerts.cancel(key, ALERT_ID)
}
