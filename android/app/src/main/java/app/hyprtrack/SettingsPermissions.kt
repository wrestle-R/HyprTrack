package app.hyprtrack

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner

internal fun Context.appDetails() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
    Uri.fromParts("package", packageName, null))

private fun Context.notificationSettings() = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)

// Re-query Android after a settings screen or permission prompt closes, including on OEM builds
// that don't return an activity result for special access.
@Composable internal fun resumeVersion(): Int {
    var version by remember { mutableIntStateOf(0) }
    val lifecycle = (LocalActivity.current as? LifecycleOwner)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) version++
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    return version
}

private fun Context.granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun Capability(
    icon: SettingsIcon, label: String, status: String, detail: String, action: String, open: () -> Unit
) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon.vector, null, Modifier.size(22.dp), tint = hint)
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.padding(end = 10.dp).alignByBaseline(),
                style = MaterialTheme.typography.titleMedium, color = ink)
            Text(status, modifier = Modifier.alignByBaseline().semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = hint)
        }
    }
    Gap(5)
    Note(detail)
    TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(vertical = 8.dp)) { Text(action) }
}

@Composable internal fun UsagePermission(s: State, review: (() -> Unit)? = null) {
    val context = LocalContext.current
    val allowed = remember(resumeVersion(), s.allowed) { context.hasUsageAccess() }
    Capability(SettingsIcon.Tracking, "Usage Access", if (allowed) "Allowed" else "Off", when {
        allowed -> "Screen time, pickups and data usage."
        review != null -> "Needed for screen time and data usage."
        else -> "Select HyprTrack in Android settings."
    }, when {
        review != null -> "Review permissions"
        allowed -> "Manage Usage Access"
        else -> "Allow Usage Access"
    }, review ?: { context.askUsage() })
}

internal enum class ReminderAccess(val status: String, val detail: String) {
    Off("Off", "Limits and goals."),
    Restricted("Restricted", "Blocked by device policy."),
    Muted("Muted", "Muted in Android settings."),
    LimitsMuted("Partly muted", "Only focus alerts are on."),
    FocusMuted("Partly muted", "Focus alerts are muted."),
    On("Allowed", "Limits and goals.")
}

internal fun reminderAccess(
    enabled: Boolean, restricted: Boolean, limitsMuted: Boolean, focusEnabled: Boolean, focusMuted: Boolean
): ReminderAccess = when {
    restricted -> ReminderAccess.Restricted
    !enabled -> ReminderAccess.Off
    limitsMuted && (!focusEnabled || focusMuted) -> ReminderAccess.Muted
    limitsMuted -> ReminderAccess.LimitsMuted
    focusEnabled && focusMuted -> ReminderAccess.FocusMuted
    else -> ReminderAccess.On
}

@Composable internal fun reminderStatus(result: Int = 0): ReminderAccess {
    val context = LocalContext.current
    val app = context.tracker
    prefVersion()
    val focus = app.prefs.getBoolean("focusEnabled", false)
    return remember(resumeVersion(), result, focus) {
        val manager = context.getSystemService(NotificationManager::class.java)
        fun muted(id: String) = manager.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE
        val restricted = Build.VERSION.SDK_INT >= 33 && context.packageManager.isPermissionRevokedByPolicy(
            Manifest.permission.POST_NOTIFICATIONS, context.packageName)
        reminderAccess(app.notificationsEnabled(), restricted, muted("limits"), focus, focus && muted("sessions"))
    }
}

@Composable internal fun NotificationPermission(
    showOnlyProblems: Boolean = false, review: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val app = context.tracker
    var asked by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableIntStateOf(0) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        result++
        app.refreshWellbeing()
    }
    val access = reminderStatus(result)
    if (showOnlyProblems && access == ReminderAccess.On) return
    if (showOnlyProblems) Gap(14)
    val canRequest = access == ReminderAccess.Off && !asked && Build.VERSION.SDK_INT >= 33 &&
        !context.granted(Manifest.permission.POST_NOTIFICATIONS)
    Capability(SettingsIcon.Notifications, "Reminders", access.status, access.detail, when {
        review != null -> "Review reminders"
        canRequest -> "Allow notifications"
        else -> "Notification settings"
    }) {
        when {
            review != null -> review()
            Build.VERSION.SDK_INT >= 33 && canRequest -> {
                asked = true
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            access == ReminderAccess.LimitsMuted || access == ReminderAccess.FocusMuted -> {
                val channel = if (access == ReminderAccess.LimitsMuted) "limits" else "sessions"
                context.launchSafely(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, channel), context.notificationSettings())
            }
            else -> context.launchSafely(context.notificationSettings(), context.appDetails())
        }
    }
}

@Composable internal fun NotificationCounts(review: (() -> Unit)? = null) {
    val context = LocalContext.current
    val component = remember(context) { ComponentName(context, NotificationCounter::class.java) }
    val granted = remember(resumeVersion()) {
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)
    }
    prefVersion()
    val counting = context.tracker.prefs.getBoolean("countNotifications", false)
    val status = when {
        counting && granted -> "On"
        counting -> "Access lost"
        granted -> "Off · Access allowed"
        else -> "Off"
    }
    val detail = when {
        counting && granted -> "Counts alerts by app."
        counting -> "Restore access to resume."
        granted -> "Enable counts in App limits."
        else -> "Access includes notification contents."
    }
    Capability(SettingsIcon.Counts, "Notification counting", status, detail,
        if (review == null) "Manage access" else "Review counts") {
        if (review != null) review() else {
            val all = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            if (Build.VERSION.SDK_INT >= 30) {
                context.launchSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString()), all)
            } else context.launchSafely(all)
        }
    }
}

@Composable internal fun BackgroundAccess() {
    val context = LocalContext.current
    val version = resumeVersion()
    val restricted = remember(version) { context.getSystemService(ActivityManager::class.java).isBackgroundRestricted }
    val exempt = remember(version) {
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }
    Capability(SettingsIcon.Background, "Background activity", if (restricted) "Restricted" else "Allowed",
        "Android schedules report updates and reminders. Restrictions can delay both.", "App settings") {
        context.launchSafely(context.appDetails())
    }
    Gap(14)
    Capability(SettingsIcon.Battery, "Battery optimization", if (exempt) "Exempt" else "Optimized",
        if (exempt) "Android can still delay some background work."
        else "You can keep optimization on. Android may delay reminders while the phone is idle.",
        "Battery settings") {
        context.launchSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), context.appDetails())
    }
}

@Composable internal fun PermissionSettings(s: State, notifications: () -> Unit) {
    val context = LocalContext.current
    val version = resumeVersion()
    val camera = remember(version) {
        when {
            context.granted(Manifest.permission.CAMERA) -> "Allowed"
            context.packageManager.isPermissionRevokedByPolicy(Manifest.permission.CAMERA, context.packageName) -> "Restricted"
            else -> "Off"
        }
    }
    val network = remember(version) { context.granted(Manifest.permission.INTERNET) }
    UsagePermission(s)
    Gap(14)
    NotificationPermission(review = notifications)
    Gap(14)
    NotificationCounts(review = notifications)
    Gap(14)
    HorizontalDivider(color = divider)
    Gap(18)
    BackgroundAccess()
    Gap(14)
    HorizontalDivider(color = divider)
    Gap(18)
    Capability(SettingsIcon.Camera, "Camera", camera,
        "The scanner uses your camera to read a desktop pairing code.", "Manage camera access") {
        context.launchSafely(context.appDetails())
    }
    Gap(14)
    Capability(SettingsIcon.Connection, "Network access", if (network) "Allowed" else "Unavailable",
        "HyprTrack Connect uses the network to show reports from paired devices. Android manages network restrictions.",
        "Review network access") {
        context.launchSafely(context.appDetails())
    }
}
