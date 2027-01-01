package app.hyprtrack

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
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
    Widgets("Widgets", "Add or edit home screen widgets", "widget launcher pin goal top apps phone pickups network weekly screen time"),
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

@Composable fun SettingsPage(s: State, go: (String) -> Unit) {
    val app = LocalContext.current.tracker
    val focus = LocalFocusManager.current
    prefVersion()
    var query by rememberSaveable { mutableStateOf("") }
    var exclusions by rememberSaveable { mutableStateOf(false) }
    var trail by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var returnTo by rememberSaveable { mutableStateOf<Section?>(null) }
    val pages = rememberSaveableStateHolder()
    val current = trail.lastOrNull()?.let { Section.valueOf(it) }
    val close: () -> Unit = {
        focus.clearFocus()
        if (current != null) {
            pages.removeState(current.name)
            trail = ArrayList(trail.dropLast(1))
        }
    }
    BackHandler(current != null || query.isNotEmpty()) {
        if (current != null) close() else { focus.clearFocus(); query = "" }
    }
    val open: (Section) -> Unit = { section ->
        focus.clearFocus()
        if (current == null) returnTo = section
        when (section) {
            Section.Devices, Section.Connection -> {
                go(if (section == Section.Connection) "Connection" else "Connect")
            }
            Section.Exclusions -> exclusions = true
            else -> trail = ArrayList(trail + section.name)
        }
    }

    // The index and each detail have separate saved scroll positions. Popping discards
    // only the detail being closed so a subsequent visit starts at its heading.
    // Bound drawing independently of the saved scroll layer. Reusing a
    // detail's layout node for a scrolled index can paint over the toolbar.
    Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.TopCenter) {
        pages.SaveableStateProvider(current?.name ?: "index") {
            val scroll = rememberScrollState()
            key(current) {
                Column(Modifier.widthIn(max = 740.dp).fillMaxSize().verticalScroll(scroll)
                    .padding(top = 6.dp, bottom = 28.dp)) {
                    if (current == null) {
                        s.problem?.let { Note(it, color = MaterialTheme.colorScheme.error); Gap(14) }
                        SettingsSearch("Search settings", query) { query = it }
                        SettingsIndex(s, query.trim(), open, if (exclusions) null else returnTo) { returnTo = null }
                        val showWrapped = wrappedAvailable(s, app.prefs.getBoolean("wrappedPreview", false))
                        if (showWrapped && (query.isBlank() || "HyprTrack Wrapped year review".contains(query.trim(), true))) {
                            Gap(18)
                            WrappedLink { go(WRAPPED) }
                        }
                    } else {
                        val previous = trail.dropLast(1).lastOrNull()?.let { Section.valueOf(it).label }
                        Row(Modifier.fillMaxWidth().semantics { paneTitle = current.label },
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = close) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to ${previous ?: "settings"}")
                            }
                            Title(current.label, 22, modifier = Modifier.weight(1f).semantics { heading() })
                        }
                        Gap(8)
                        s.problem?.let { Note(it, color = MaterialTheme.colorScheme.error); Gap(14) }
                        if (current == Section.Widgets) WidgetOptions(s) else Panel {
                            when (current) {
                                Section.Appearance -> AppearanceSettings(scroll.viewportSize)
                                Section.Tracking -> {
                                    UsagePermission(s) { open(Section.Permissions) }
                                    Gap(14)
                                    HorizontalDivider(color = divider)
                                    GoalSettings()
                                    HorizontalDivider(color = divider)
                                    SettingAction("Application exclusions", exclusionSummary(s)) { exclusions = true }
                                    SettingAction("App categories", "Select an app in Activity to change its category or type.") { go(APPS) }
                                }
                                Section.Wellbeing -> WellbeingSettings(s, go)
                                Section.Permissions -> PermissionSettings(s) { open(Section.Notifications) }
                                Section.Notifications -> {
                                    NotificationPermission()
                                    Gap(16)
                                    NotificationCounts()
                                    Gap(12)
                                    HorizontalDivider(color = divider)
                                    SettingAction("App limits", "Choose goals, reminders and which alerts to count.") { go("Limits") }
                                }
                                Section.Storage -> StorageSettings(s) { open(Section.Privacy) }
                                Section.Privacy -> PrivacySettings(s, go) { open(Section.Archives) }
                                Section.Archives -> ArchiveSettings()
                                Section.Help -> RecoverySettings(s, scroll, go)
                                Section.About -> AboutSettings()
                                Section.Devices, Section.Connection, Section.Exclusions, Section.Widgets -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
    if (exclusions) ExclusionPicker(s) { exclusions = false }
}

@Composable private fun SettingsIndex(
    s: State, query: String, open: (Section) -> Unit, returnTo: Section?, restored: () -> Unit
) {
    val app = LocalContext.current.tracker
    val version = prefVersion()
    val theme = remember(version) { app.themeName() }
    val filtered = remember(query) {
        val words = query.split(Regex("\\s+"))
        sections.mapValues { (title, items) ->
            items.filter { item ->
                val haystack = "$title ${item.label} ${item.detail} ${item.keywords}"
                words.all { haystack.contains(it, ignoreCase = true) }
            }
        }
    }
    val visible = filtered.values.flatten()
    val target = returnTo?.let { origin ->
        val order = sections.values.flatten()
        visible.minByOrNull { kotlin.math.abs(order.indexOf(it) - order.indexOf(origin)) }
    }
    if (returnTo != null && target == null) LaunchedEffect(returnTo) { restored() }
    for ((title, items) in sections) {
        val matches = filtered.getValue(title)
        if (matches.isEmpty()) continue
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
            key(item) {
                var focused by remember { mutableStateOf(false) }
                // A clickable uses system focusability, which depends on input
                // mode. Give the row one focus stop even after a touch Back.
                val requester = remember { FocusRequester() }
                val activate = { open(item) }
                SettingAction(item.label, summary, modifier = Modifier
                    .focusRequester(requester).onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { event ->
                        when (event.key) {
                            Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar -> {
                                if (event.type == KeyEventType.KeyUp) activate()
                                true
                            }
                            else -> false
                        }
                    }.focusable().focusProperties { canFocus = false }
                    .border(2.dp, if (focused) accent else Color.Transparent, RoundedCornerShape(8.dp)),
                    action = activate)
                if (item == target) LaunchedEffect(requester) {
                    // Focusable brings itself into view after the saved scroll
                    // position is applied. A second scroll can cancel the focus request.
                    withFrameNanos { }
                    requester.requestFocus()
                    restored()
                }
            }
        }
    }
    if (visible.isEmpty()) {
        Gap(26)
        Title("No matching settings", 20)
        Gap(6)
        Note("Try searching for a feature like storage, theme or reminders.")
    }
}

@Composable private fun AppearanceSettings(height: Int) {
    val prefs = LocalContext.current.tracker.prefs
    prefVersion()
    Title("Theme", 19)
    Gap(12)
    ThemeChoices(compact = with(LocalDensity.current) { height.toDp() < 560.dp * fontScale })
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
    if (confirm) HistoryConfirmation("Turn off Focus?", "This cancels the running timer. Completed sessions stay saved.",
        "Turn off Focus", { confirm = false }) { app.setFocusEnabled(false) }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable private fun RecoverySettings(s: State, scroll: ScrollState, go: (String) -> Unit) {
    val app = LocalContext.current.tracker
    val scope = rememberCoroutineScope()
    val links = remember { listOf("Activity", "Reminders", "Pairing", "Data usage") }
    val anchors = remember { List(links.size) { BringIntoViewRequester() } }
    val focus = remember { List(links.size) { FocusRequester() } }
    var linksHeight by rememberSaveable { mutableIntStateOf(0) }
    var jumps by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(scroll.viewportSize, scroll.maxValue, linksHeight) {
        if (scroll.viewportSize > 0) jumps = scroll.maxValue > (if (jumps) linksHeight else 0)
    }
    if (jumps) FlowRow(Modifier.fillMaxWidth().onSizeChanged { linksHeight = it.height }
        .padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        links.forEachIndexed { index, label ->
            TextButton(onClick = {
                scope.launch {
                    anchors[index].bringIntoView(Rect(0f, 0f, 1f, scroll.viewportSize.toFloat()))
                    focus[index].requestFocus()
                }
            }, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 6.dp)) {
                Text(label)
            }
        }
    }
    @Composable fun symptom(index: Int, label: String) {
        Title(label, 19, modifier = Modifier.bringIntoViewRequester(anchors[index])
            .focusRequester(focus[index]).focusable().semantics { heading() })
    }
    symptom(0, "Missing activity")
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
    symptom(1, "Late reminders")
    Gap(6)
    Note("Android may delay reminders after a restart or while the phone is idle.")
    Gap(14)
    NotificationPermission()
    Gap(14)
    BackgroundAccess()
    Gap(14)
    HorizontalDivider(color = divider)
    Gap(16)
    symptom(2, "Pairing issues")
    SettingAction("Connection diagnostics", "Open HyprTrack on both devices. Check that they allow the same connection method.") { go("Connect") }
    Gap(14)
    symptom(3, "Missing data usage")
    Gap(6)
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
    SettingAction("View releases", "Open the Android releases page on GitHub.") {
        context.launchSafely(Intent(Intent.ACTION_VIEW, Uri.parse("$project/releases?q=android")))
    }
    SettingAction("Source code", "Open the Android source on GitHub.") {
        context.launchSafely(Intent(Intent.ACTION_VIEW, Uri.parse("$project/tree/main/android")))
    }
    Gap(12)
    HorizontalDivider(color = divider)
    Gap(24)
    Title("Developer options", 19, modifier = Modifier.semantics { heading() })
    SettingSwitch("Wrapped preview", "Open your year in review outside December 30 and 31.",
        prefs.getBoolean("wrappedPreview", false)) { prefs.edit().putBoolean("wrappedPreview", it).apply() }
}
