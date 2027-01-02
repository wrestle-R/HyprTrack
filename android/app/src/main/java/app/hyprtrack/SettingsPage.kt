package app.hyprtrack

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

// Keep descriptive terms available to search without repeating them under each link.
private enum class Section(val label: String, val icon: SettingsIcon, val keywords: String) {
    Devices("Connected devices", SettingsIcon.Devices,
        "pair a desktop or manage access QR code scan sync pairing laptop revoke unpair reconnect rename latency"),
    Connection("Connection preferences", SettingsIcon.Connection,
        "choose how your devices connect sync synchronization direct internet Tailscale local only Wi-Fi wifi LAN relay network disable offline"),
    Appearance("Appearance", SettingsIcon.Appearance,
        "screenshots screen sharing recents privacy theme original HyprTrack follow system light dark AMOLED mode material you dynamic wallpaper colors colours reduce motion and haptics vibration feedback"),
    Widgets("Widgets", SettingsIcon.Widgets,
        "add edit home screen widget launcher pin goal top apps phone pickups network weekly screen time"),
    Notifications("Notifications", SettingsIcon.Notifications,
        "activity reminders alerts android permission app limits count notifications counts frequency"),
    Wellbeing("Focus and wellbeing", SettingsIcon.Focus,
        "activity app limits daily goals reminders well being timer pomodoro break session enable schedule bedtime screen time Focus widget"),
    Categories("Classify apps", SettingsIcon.Categories,
        "categories productivity productive entertainment distracting neutral labels"),
    Tracking("Tracking", SettingsIcon.Tracking,
        "on this device screen time mobile data and billing cycle usage access dashboard daily goal minutes network dataflow category categories analytics activity"),
    Permissions("Permissions", SettingsIcon.Permissions,
        "usage access camera and background activity reminders notification listener battery optimization network internet permission"),
    Exclusions("Application exclusions", SettingsIcon.Exclusions,
        "choose which apps to track activity and reminders exclude exclusions ignore privacy hidden apps package delete history"),
    Storage("Storage and retention", SettingsIcon.Storage,
        "history space size database cache app bytes MB smart keep everything privacy mode delete months"),
    Privacy("Privacy", SettingsIcon.Privacy,
        "inspect records clear history reset delete erase backup local data pairings disconnect remove"),
    Archives("Data export and import", SettingsIcon.Transfer,
        "save restore history file download transfer JSON backup archive"),
    Help("Troubleshooting", SettingsIcon.Help,
        "missing activity late reminders and pairing issues support fix help battery background permission recovery refresh connection diagnostics"),
    About("About and updates", SettingsIcon.About,
        "Android version releases HyprTrack github license source code developer Wrapped preview year review")
}

private val sections = linkedMapOf(
    "HyprTrack Connect" to listOf(Section.Devices, Section.Connection),
    "On this device" to listOf(Section.Appearance, Section.Widgets),
    "Reminders and focus" to listOf(Section.Notifications, Section.Wellbeing),
    "Activity" to listOf(Section.Tracking, Section.Categories, Section.Permissions, Section.Exclusions),
    "Your data" to listOf(Section.Storage, Section.Privacy, Section.Archives),
    "Support" to listOf(Section.Help, Section.About)
)

@Composable fun SettingsPage(s: State, go: (String) -> Unit) {
    val app = LocalContext.current.tracker
    val focus = LocalFocusManager.current
    prefVersion()
    var query by rememberSaveable { mutableStateOf("") }
    var classify by rememberSaveable { mutableStateOf(false) }
    var exclusions by rememberSaveable { mutableStateOf(false) }
    var trail by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var returnTo by rememberSaveable { mutableStateOf<Section?>(null) }
    val pages = rememberSaveableStateHolder()
    val current = trail.lastOrNull()?.let { Section.valueOf(it) }
    val close: () -> Unit = {
        focus.clearFocus()
        if (current != null) {
            pages.removeState(current.name)
            trail = trail.dropLast(1)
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
            Section.Categories -> classify = true
            Section.Exclusions -> exclusions = true
            else -> trail = trail + section.name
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
                Column(Modifier.widthIn(max = if (current == null) 980.dp else 740.dp).fillMaxSize().verticalScroll(scroll)
                    .padding(top = 6.dp, bottom = 28.dp)) {
                    if (current == null) {
                        s.problem?.let { Note(it, color = MaterialTheme.colorScheme.error); Gap(14) }
                        SettingsSearch("Search settings", query) {
                            returnTo = null
                            query = it
                        }
                        SettingsIndex(s, query.trim(), open, if (exclusions) null else returnTo)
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
                                    SettingsDestination(SettingsIcon.Exclusions, "Application exclusions", exclusionSummary(s)) { exclusions = true }
                                    SettingsDestination(SettingsIcon.Categories, "App categories",
                                        "Productive, entertainment and more") { classify = true }
                                }
                                Section.Wellbeing -> WellbeingSettings(s, go)
                                Section.Permissions -> PermissionSettings(s) { open(Section.Notifications) }
                                Section.Notifications -> {
                                    NotificationPermission()
                                    Gap(16)
                                    NotificationCounts()
                                    Gap(12)
                                    HorizontalDivider(color = divider)
                                    SettingsDestination(SettingsIcon.Limits, "App limits",
                                        "Goals, reminders and alert counts") { go("Limits") }
                                }
                                Section.Storage -> StorageSettings(s) { open(Section.Privacy) }
                                Section.Privacy -> PrivacySettings(s, go) { open(Section.Archives) }
                                Section.Archives -> ArchiveSettings()
                                Section.Help -> RecoverySettings(s, scroll, go)
                                Section.About -> AboutSettings()
                                Section.Devices, Section.Connection, Section.Categories, Section.Exclusions, Section.Widgets -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
    if (classify) ClassifyApps(s) { classify = false }
    if (exclusions) ExclusionPicker(s) { exclusions = false }
}

@Composable private fun SettingsIndex(
    s: State, query: String, open: (Section) -> Unit, returnTo: Section?
) {
    val app = LocalContext.current.tracker
    val version = prefVersion()
    val theme = remember(version) { app.themeName() }
    val connection by Connect.state.collectAsState(context = Dispatchers.Main.immediate)
    val groups = remember(query) {
        val words = query.split(Regex("\\s+"))
        sections.mapNotNull { (title, items) ->
            val matches = items.filter { item ->
                val terms = "$title ${item.label} ${item.keywords}"
                words.all { terms.contains(it, ignoreCase = true) }
            }
            if (matches.isEmpty()) null else title to matches
        }
    }
    if (groups.isEmpty()) {
        Gap(26)
        Title("No matching settings", 20)
        Gap(6)
        Note("Try searching for a feature like storage, theme or reminders.")
        return
    }

    @Composable fun group(title: String, items: List<Section>) {
        Gap(20)
        Text(title, Modifier.padding(start = 16.dp).semantics { heading() },
            color = hint, style = MaterialTheme.typography.labelLarge)
        Gap(7)
        val shape = RoundedCornerShape(18.dp)
        // Some themes use exactly the same color for the panel and page.
        Column(Modifier.fillMaxWidth().clip(shape).background(sheet)
            .then(if (sheet == base) Modifier.border(1.dp, divider, shape) else Modifier)) {
            items.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 52.dp), color = divider)
                val detail = when (item) {
                    Section.Devices -> when {
                        connection.error -> "Pairings unavailable"
                        connection.devices.isEmpty() -> "Pair a desktop"
                        else -> "${connection.devices.size} paired"
                    }
                    Section.Connection -> if (connection.error) "Unavailable" else when (connection.mode) {
                        "off" -> "Sync off"
                        "local" -> "Local network"
                        "direct" -> "Direct internet"
                        else -> null
                    }
                    Section.Tracking -> if (!s.allowed) "Usage Access is off" else null
                    Section.Exclusions -> "Excluding an app deletes its local history."
                    else -> null
                }
                val value = when (item) {
                    Section.Appearance -> theme
                    Section.Storage -> s.retention.displayName()
                    Section.Exclusions -> if (s.excluded.isEmpty()) null else "${s.excluded.size} excluded"
                    Section.About -> BuildConfig.VERSION_NAME
                    else -> null
                }
                key(item) {
                    val top = if (index == 0) 18.dp else 0.dp
                    val bottom = if (index == items.lastIndex) 18.dp else 0.dp
                    SettingsLink(item, detail, value, item == returnTo,
                        RoundedCornerShape(top, top, bottom, bottom)) { open(item) }
                }
            }
        }
    }

    // Keep each group intact, in traversal order, and allow one column at large font scales.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (groups.size > 1 && maxWidth >= 620.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                groups.chunked((groups.size + 1) / 2).forEach { column ->
                    Column(Modifier.weight(1f)) {
                        column.forEach { (title, items) -> group(title, items) }
                    }
                }
            }
        } else Column { groups.forEach { (title, items) -> group(title, items) } }
    }
}

// Keep the invoking row stable as it takes focus. Clear its saved key on a
// new search, not during the frame that gives it back to the keyboard.
@Composable private fun SettingsLink(
    item: Section, detail: String?, value: String?, restore: Boolean,
    shape: RoundedCornerShape, open: () -> Unit
) {
    val requester = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Keyboard
    var focused by remember { mutableStateOf(false) }
    SettingsDestination(item.icon, item.label, detail, value, grouped = true,
        featured = false,
        modifier = Modifier.focusRequester(requester)
            .onFocusChanged { focused = it.isFocused }
            .focusProperties { canFocus = true }
            .then(if (keyboard && focused) Modifier.border(2.dp, accent, shape) else Modifier), action = open)
    // Clickable brings the focus target into view without a second scroll.
    LaunchedEffect(restore) {
        if (restore) {
            withFrameNanos { }
            requester.requestFocus()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun SettingsDestination(
    icon: SettingsIcon, label: String, detail: String? = null, value: String? = null,
    grouped: Boolean = false, featured: Boolean = false, external: Boolean = false,
    destructive: Boolean = false, modifier: Modifier = Modifier, action: () -> Unit
) {
    val error = MaterialTheme.colorScheme.error
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = action)
        .padding(start = if (grouped) 16.dp else 0.dp, end = if (grouped) 12.dp else 0.dp,
            top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon.vector, null, Modifier.size(22.dp), tint = when {
            destructive -> error
            featured -> accent
            else -> hint
        })
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            val color = if (destructive) error else ink
            if (value == null) {
                Text(label, color = color, style = MaterialTheme.typography.titleMedium)
            } else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, Modifier.padding(end = 8.dp).alignByBaseline(), color = color,
                    style = MaterialTheme.typography.titleMedium)
                Note(value, Modifier.alignByBaseline())
            }
            if (detail != null) Note(detail)
        }
        if (!destructive) {
            Spacer(Modifier.width(8.dp))
            Icon(if (external) SettingsIcon.External.vector else SettingsIcon.Next.vector,
                null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.outline)
        }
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
    SettingSwitch("Hide screen previews", "Block screenshots, mirroring and app previews.",
        prefs.getBoolean("secureScreen", false)) { prefs.edit().putBoolean("secureScreen", it).apply() }
    SettingSwitch("Reduce motion", "Limit animated transitions and story effects.",
        prefs.getBoolean("reduceMotion", false)) { prefs.edit().putBoolean("reduceMotion", it).apply() }
    SettingSwitch("Haptic feedback", "Feel a tap when changing tabs or themes.",
        prefs.getBoolean("haptics", true)) { prefs.edit().putBoolean("haptics", it).apply() }
}

@Composable private fun WellbeingSettings(s: State, go: (String) -> Unit) {
    val app = LocalContext.current.tracker
    var confirm by rememberSaveable { mutableStateOf(false) }
    SettingsDestination(SettingsIcon.Limits, "App limits", "Daily limits, goals and bedtime reminders") { go("Limits") }
    HorizontalDivider(color = divider)
    SettingSwitch("Enable Focus", "Show the optional session timer, scheduled reminders and Focus widget.", s.focusEnabled) { enabled ->
        if (!enabled && s.timer != null) confirm = true else app.setFocusEnabled(enabled)
    }
    if (s.focusEnabled) {
        SettingsDestination(SettingsIcon.Focus, "Open Focus") { go(FOCUS) }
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
    SettingsDestination(SettingsIcon.Connection, "Connection diagnostics",
        "Open HyprTrack on both devices and check that the connection methods match.") { go("Connect") }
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
    SettingsDestination(SettingsIcon.Releases, "View releases", external = true) {
        context.launchSafely(Intent(Intent.ACTION_VIEW, Uri.parse("$project/releases?q=android")))
    }
    SettingsDestination(SettingsIcon.Code, "Source code", external = true) {
        context.launchSafely(Intent(Intent.ACTION_VIEW, Uri.parse("$project/tree/main/android")))
    }
    Gap(12)
    HorizontalDivider(color = divider)
    Gap(24)
    Title("Developer options", 19, modifier = Modifier.semantics { heading() })
    SettingSwitch("Wrapped preview", "Open your year in review outside December 30 and 31.",
        prefs.getBoolean("wrappedPreview", false)) { prefs.edit().putBoolean("wrappedPreview", it).apply() }
}
