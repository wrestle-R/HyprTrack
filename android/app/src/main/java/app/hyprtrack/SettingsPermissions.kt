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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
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

@Composable internal fun UsagePermission(s: State) {
    val context = LocalContext.current
    val allowed = remember(resumeVersion(), s.allowed) { context.hasUsageAccess() }
    Title("Usage Access", 19)
    Gap(5)
    Note(if (allowed) "On. HyprTrack can read app activity and available Wi-Fi and mobile data totals."
        else "Off. Android uses this permission for screen time, pickups and data usage. Select HyprTrack in the next screen and turn on usage access.")
    Gap(7)
    FilledTonalButton(onClick = { context.askUsage() }) {
        Text(if (allowed) "Manage Usage Access" else "Allow Usage Access")
    }
}

@Composable internal fun NotificationPermission() {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableIntStateOf(0) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result++ }
    val enabled = remember(resumeVersion(), result) { context.tracker.notificationsEnabled() }
    val canRequest = !enabled && !asked && Build.VERSION.SDK_INT >= 33 &&
        !context.granted(Manifest.permission.POST_NOTIFICATIONS)
    Title("Reminder notifications", 19)
    Gap(5)
    Note(if (enabled) "On. Android can show reminders when you reach a limit."
        else "Off. Allow reminders if you want an alert when you reach a limit. Apps stay available either way.")
    TextButton(onClick = {
        if (Build.VERSION.SDK_INT >= 33 && canRequest) {
            asked = true
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else context.launchSafely(context.notificationSettings(), context.appDetails())
    }) { Text(if (canRequest) "Allow notifications" else "Notification settings") }
}

@Composable internal fun NotificationCounts() {
    val context = LocalContext.current
    val component = ComponentName(context, NotificationCounter::class.java)
    val granted = remember(resumeVersion()) {
        context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)
    }
    prefVersion()
    val counting = context.tracker.prefs.getBoolean("countNotifications", false)
    Title("Notification access", 19)
    Gap(5)
    Note((if (granted) "Allowed. " else "Off. ") +
        "Android grants access to notification contents. HyprTrack counts alerts by app without reading the messages. Reminders work without this permission.")
    Gap(5)
    Note(when {
        counting && granted -> "Counting notifications on this device."
        counting -> "Allow access again to resume counting."
        granted -> "Turn on Count notifications in App limits to start counting."
        else -> "After granting access, turn on Count notifications in App limits."
    })
    TextButton(onClick = {
        val all = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        if (Build.VERSION.SDK_INT >= 30) {
            context.launchSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString()), all)
        } else context.launchSafely(all)
    }) { Text("Manage notification access") }
}

@Composable internal fun BackgroundAccess() {
    val context = LocalContext.current
    val version = resumeVersion()
    val restricted = remember(version) { context.getSystemService(ActivityManager::class.java).isBackgroundRestricted }
    val exempt = remember(version) {
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }
    SettingAction("Background activity",
        (if (restricted) "Restricted. " else "Allowed. ") +
            "Android schedules report updates and reminders. Restrictions can delay both.") {
        context.launchSafely(context.appDetails())
    }
    SettingAction("Battery optimization",
        if (exempt) "Exempt. Android can still delay some background work."
        else "Optimized. Keep this setting unless you often miss reminders. You can exempt HyprTrack in battery settings.") {
        context.launchSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), context.appDetails())
    }
}

@Composable internal fun PermissionSettings(s: State) {
    val context = LocalContext.current
    val version = resumeVersion()
    val camera = remember(version) { context.granted(Manifest.permission.CAMERA) }
    val network = remember(version) { context.granted(Manifest.permission.INTERNET) }
    UsagePermission(s)
    Gap(18)
    NotificationPermission()
    Gap(8)
    NotificationCounts()
    HorizontalDivider(color = divider)
    BackgroundAccess()
    HorizontalDivider(color = divider)
    SettingAction("Camera", (if (camera) "Allowed. " else "Off. ") +
        "Used to scan a desktop pairing code. Manage camera access in Android app permissions.") {
        context.launchSafely(context.appDetails())
    }
    SettingAction("Network access", (if (network) "Allowed. " else "Unavailable. ") +
        "HyprTrack Connect uses the network to link your devices and show their reports. Android manages network restrictions in app settings.") {
        context.launchSafely(context.appDetails())
    }
}
