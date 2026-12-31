package app.hyprtrack

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class Section(val label: String, val detail: String, val keywords: String = "") {
    Appearance("Appearance", "Theme, motion and haptics",
        "original HyprTrack follow system light dark AMOLED mode material you dynamic wallpaper colors colours reduce motion vibration haptic feedback"),
    Tracking("Tracking", "Screen time, mobile data and billing cycle",
        "usage access dashboard daily goal minutes network dataflow category categories analytics activity"),
    Wellbeing("Focus and wellbeing", "App limits, daily goals and reminders",
        "well being timer pomodoro break session enable schedule bedtime screen time Focus widget"),
    Permissions("Permissions", "Usage Access, camera and background activity",
        "notification listener access battery optimization network internet permission"),
    Notifications("Notifications", "Reminders and notification counts",
        "alerts android permission app limits count notifications frequency"),
    Exclusions("Application exclusions", "Choose which apps to track", "exclude exclusions ignore privacy hidden apps package"),
    Widgets("Widgets", "Add reports to your home screen", "widget launcher pin goal top apps phone pickups network weekly screen time"),
    Devices("Connected devices", "Pair a desktop or manage access", "connect QR code scan sync pairing laptop revoke unpair reconnect rename latency"),
    Connection("Connection preferences", "Choose how your devices connect",
        "sync synchronization direct internet Tailscale local only Wi-Fi wifi LAN relay network disable offline"),
    Storage("Storage and retention", "History storage", "space size database cache app bytes MB smart keep everything privacy mode delete months"),
    Privacy("Privacy", "Inspect records, clear history or reset", "delete erase backup local data pairings disconnect remove"),
    Archives("Data export and import", "Save or restore a history file", "download transfer JSON backup archive"),
    Help("Troubleshooting", "Missing activity, late reminders and pairing issues",
        "support fix help battery background permission recovery refresh connection diagnostics"),
    About("About and updates", "Android version and releases", "HyprTrack github license source code developer Wrapped preview year review")
}

private val sections = linkedMapOf(
    "On this device" to listOf(Section.Appearance, Section.Tracking, Section.Widgets),
    "HyprTrack Connect" to listOf(Section.Devices, Section.Connection),
    "Activity and reminders" to listOf(Section.Permissions, Section.Wellbeing, Section.Notifications, Section.Exclusions),
    "Your data" to listOf(Section.Storage, Section.Privacy, Section.Archives),
    "Support" to listOf(Section.Help, Section.About)
)

@OptIn(ExperimentalFoundationApi::class)
@Composable fun SettingsPage(s: State, go: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.tracker
    val focus = LocalFocusManager.current
    prefVersion()
    var selected by rememberSaveable { mutableStateOf<Section?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var exclusions by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = { selected = null }
    BackHandler(selected != null || query.isNotEmpty()) {
        if (selected != null) close() else { focus.clearFocus(); query = "" }
    }
    val open: (Section) -> Unit = {
        focus.clearFocus()
        when (it) {
            Section.Devices, Section.Connection -> go("Connect")
            Section.Exclusions -> exclusions = true
            else -> selected = it
        }
    }
    val current = selected
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 740.dp).fillMaxWidth()) {
            // Settings is a single item in the dashboard's list. Bring the new section's
            // heading into view even if its menu row was far down the previous screen.
            val top = remember { BringIntoViewRequester() }
            Spacer(Modifier.bringIntoViewRequester(top).height(1.dp).fillMaxWidth())
            LaunchedEffect(current) {
                withFrameNanos { }
                top.bringIntoView()
            }
            if (current == null) {
                SettingsSearch("Search settings", query) { query = it }
                SettingsIndex(s, query.trim(), open)
                val showWrapped = wrappedAvailable(s, app.prefs.getBoolean("wrappedPreview", false))
                if (showWrapped && (query.isBlank() || "HyprTrack Wrapped year review".contains(query.trim(), true))) {
                    Gap(18)
                    WrappedLink { go(WRAPPED) }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to settings")
                    }
                    Title(current.label, 22, modifier = Modifier.weight(1f).semantics { heading() })
                }
                Gap(8)
                Panel {
                    when (current) {
                        Section.Appearance -> AppearanceSettings()
                        Section.Tracking -> {
                            UsagePermission(s)
                            Gap(14)
                            HorizontalDivider(color = divider)
                            GoalSettings()
                            HorizontalDivider(color = divider)
                            SettingAction("Application exclusions", exclusionSummary(s)) { exclusions = true }
                            SettingAction("App categories", "Select an app in Activity to change its category or type.") { go(APPS) }
                        }
                        Section.Wellbeing -> WellbeingSettings(s, go)
                        Section.Permissions -> PermissionSettings(s)
                        Section.Notifications -> {
                            NotificationPermission()
                            Gap(12)
                            NotificationCounts()
                            HorizontalDivider(color = divider)
                            SettingAction("App limits", "Choose goals, reminders and which alerts to count.") { go("Limits") }
                        }
                        Section.Storage -> StorageSettings(s) { open(Section.Privacy) }
                        Section.Privacy -> PrivacySettings(s, go)
                        Section.Archives -> ArchiveSettings()
                        Section.Widgets -> WidgetOptions(s)
                        Section.Help -> RecoverySettings(s, go)
                        Section.About -> AboutSettings()
                        Section.Devices, Section.Connection, Section.Exclusions -> Unit
                    }
                }
            }
        }
    }
    if (exclusions) ExclusionPicker(s) { exclusions = false }
}

@Composable private fun SettingsIndex(s: State, query: String, open: (Section) -> Unit) {
    val app = LocalContext.current.tracker
    val version = prefVersion()
    val theme = remember(version) { app.themeName() }
    val words = remember(query) { query.split(Regex("\\s+")) }
    var found = false
    for ((title, items) in sections) {
        val matches = items.filter { item ->
            val haystack = "$title ${item.label} ${item.detail} ${item.keywords}"
            words.all { haystack.contains(it, ignoreCase = true) }
        }
        if (matches.isEmpty()) continue
        found = true
        Gap(21)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(when (items.first()) {
                Section.Appearance -> Icons.Default.Settings
                Section.Devices -> Icons.Default.Share
                Section.Permissions -> Icons.Default.Notifications
                Section.Storage -> Icons.Default.Lock
                else -> Icons.Default.Info
            }, null, Modifier.size(20.dp), tint = accent)
            Title(title, 19, modifier = Modifier.semantics { heading() })
        }
        Gap(5)
        matches.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = divider)
            val summary = when (item) {
                Section.Appearance -> "$theme · Motion and haptics"
                Section.Tracking -> if (s.allowed) item.detail else "Usage Access is off · Goals and billing cycle"
                Section.Storage -> s.retention.displayName()
                Section.Exclusions -> exclusionSummary(s)
                Section.About -> "HyprTrack ${BuildConfig.VERSION_NAME}"
                else -> item.detail
            }
            SettingAction(item.label, summary) { open(item) }
        }
    }
    if (!found) {
        Gap(26)
        Title("No matching settings", 20)
        Gap(6)
        Note("Try searching for a feature like storage, theme or reminders.")
    }
}

@Composable private fun AppearanceSettings() {
    val prefs = LocalContext.current.tracker.prefs
    prefVersion()
    Title("Theme", 19)
    Gap(12)
    ThemeChoices()
    Gap(18)
    HorizontalDivider(color = divider)
    SettingSwitch("Reduce motion", "Limit animated transitions and story effects.",
        prefs.getBoolean("reduceMotion", false)) { prefs.edit().putBoolean("reduceMotion", it).apply() }
    SettingSwitch("Haptic feedback", "Feel a tap when changing tabs or themes.",
        prefs.getBoolean("haptics", true)) { prefs.edit().putBoolean("haptics", it).apply() }
}

@Composable private fun WellbeingSettings(s: State, go: (String) -> Unit) {
    val app = LocalContext.current.tracker
    var confirm by rememberSaveable { mutableStateOf(false) }
    SettingAction("App limits", "Set daily limits, screen time goals and bedtime reminders.") { go("Limits") }
    HorizontalDivider(color = divider)
    SettingSwitch("Enable Focus", "Show the optional session timer, scheduled reminders and Focus widget.", s.focusEnabled) { enabled ->
        if (!enabled && s.timer != null) confirm = true else app.setFocusEnabled(enabled)
    }
    if (s.focusEnabled) {
        FilledTonalButton(onClick = { go(FOCUS) }) { Text("Open Focus") }
    }
    if (confirm) Confirmation("Turn off Focus?", "This cancels the running timer. Completed sessions stay saved.",
        "Turn off Focus", { confirm = false }) { app.setFocusEnabled(false) }
}

@Composable private fun WidgetOptions(s: State) {
    val context = LocalContext.current
    val manager = remember(context) { AppWidgetManager.getInstance(context) }
    val version = resumeVersion()
    val pin = remember(version) { manager.isRequestPinAppWidgetSupported }
    val help = "Long press an empty spot on your home screen, choose Widgets, then HyprTrack."
    Note("Widgets show this device's activity. Long press a widget on the home screen to resize it.")
    Gap(10)
    if (!pin) Note(help)
    val widgets = listOf(
        "Screen time" to TodayWidget::class.java, "Daily goal" to GoalWidget::class.java,
        "Top apps" to TopAppsWidget::class.java, "Last 7 days" to WeekWidget::class.java,
        "Pickups" to PickupsWidget::class.java, "Data today" to NetworkWidget::class.java,
        "Focus" to FocusWidget::class.java
    )
    for ((title, provider) in widgets) {
        if (provider == FocusWidget::class.java && !s.focusEnabled) continue
        val component = ComponentName(context, provider)
        val active = remember(component, version) { manager.getAppWidgetIds(component).isNotEmpty() }
        if (pin) {
            TextButton(onClick = {
                val requested = runCatching { manager.requestPinAppWidget(component, null, null) }.getOrDefault(false)
                if (!requested) Toast.makeText(context, help, Toast.LENGTH_LONG).show()
            }) { Text("Add $title widget") }
        } else {
            Gap(12)
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        if (active) Note("Already on your home screen")
    }
}

@Composable private fun RecoverySettings(s: State, go: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.tracker
    Title("Missing activity", 19)
    Gap(6)
    Note(if (s.updated > 0) "Last updated " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.updated))
        else "HyprTrack hasn't imported activity yet.")
    Note("After restarting, unlock the device and open HyprTrack. Android keeps recent activity for a limited time, so gaps can remain.")
    if (!s.allowed) {
        Gap(10)
        UsagePermission(s)
    } else {
        TextButton(onClick = { app.scope.launch { app.refresh(force = true) } }, enabled = !s.refreshing) {
            Text(if (s.refreshing) "Refreshing…" else "Refresh now")
        }
    }
    Gap(14)
    HorizontalDivider(color = divider)
    Gap(14)
    Title("Late reminders", 19)
    Gap(6)
    Note("Check notification settings and battery restrictions. On some phones, allow HyprTrack to start automatically after a restart.")
    BackgroundAccess()
    NotificationPermission()
    Gap(14)
    HorizontalDivider(color = divider)
    SettingAction("Connection diagnostics", "Open HyprTrack on both devices. Check that they allow the same connection method.") { go("Connect") }
    Note("Android may delay network totals or group several apps together. Your carrier's billing figures can differ.")
}

@Composable private fun AboutSettings() {
    val context = LocalContext.current
    val prefs = context.tracker.prefs
    prefVersion()
    val project = "https://github.com/wrestle-R/HyprTrack"
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Mark(46)
        Column(Modifier.weight(1f)) {
            Title("HyprTrack", 22)
            Note("Version ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}")
        }
    }
    Gap(12)
    Note("By Russel Daniel Paul. Released under the MIT license.")
    SettingAction("Check for updates", "View Android releases on GitHub.") {
        context.launchSafely(Intent(Intent.ACTION_VIEW, Uri.parse("$project/releases?q=android")))
    }
    SettingAction("Source code", "View the Android app in the HyprTrack repository.") {
        context.launchSafely(Intent(Intent.ACTION_VIEW, Uri.parse("$project/tree/main/android")))
    }
    HorizontalDivider(color = divider)
    Gap(18)
    Title("Developer options", 19)
    SettingSwitch("Wrapped preview", "Open your year in review outside December 30 and 31.",
        prefs.getBoolean("wrappedPreview", false)) { prefs.edit().putBoolean("wrappedPreview", it).apply() }
}
