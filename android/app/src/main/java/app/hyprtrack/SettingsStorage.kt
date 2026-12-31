package app.hyprtrack

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun Retention.displayName() = if (this == Retention.PRIVATE) "Privacy mode" else title

@Composable internal fun RetentionChoices(s: State) {
    val app = LocalContext.current.tracker
    var confirm by rememberSaveable { mutableStateOf<Retention?>(null) }
    Column(Modifier.selectableGroup()) {
        Retention.entries.forEach { mode ->
            val selected = mode == s.retention
            Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                if (!selected) {
                    if (mode == Retention.ALL) app.setRetention(mode) else confirm = mode
                }
            }.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RadioButton(selected, onClick = null)
                Column(Modifier.weight(1f)) {
                    Text(mode.displayName(), color = ink, style = MaterialTheme.typography.titleMedium)
                    Note(when (mode) {
                        Retention.SMART -> "Recommended. Keep app sessions for three calendar months, network samples for 30 days and daily totals indefinitely."
                        Retention.ALL -> "Keep all sessions, network samples and summaries. Storage grows over time."
                        Retention.PRIVATE -> "Delete all history older than three calendar months, including daily summaries."
                    })
                }
            }
        }
    }
    when (confirm) {
        Retention.PRIVATE -> Confirmation("Delete older history?",
            "Privacy mode permanently deletes activity, network data and summaries older than three calendar months, starting now. Wrapped will only cover the remaining history. You can't undo this. Exported copies stay where you saved them.",
            "Delete older history", { confirm = null }) { app.setRetention(Retention.PRIVATE) }
        Retention.SMART -> Confirmation("Summarize older history?",
            "This permanently removes app sessions older than three calendar months and network samples older than 30 days. Daily totals stay available. You can't restore the details by changing modes.",
            "Use smart storage", { confirm = null }) { app.setRetention(Retention.SMART) }
        else -> Unit
    }
}

private data class StorageUse(
    val app: Long?, val data: Long?, val cache: Long?, val history: Long, val journals: Long
)

private fun Context.storageUse(): StorageUse {
    // The calling UID can inspect its own storage even without Usage Access. Some devices
    // withhold the totals, so the database measurements are independent of this query.
    val stats = runCatching {
        getSystemService(StorageStatsManager::class.java)
            .queryStatsForUid(applicationInfo.storageUuid, Process.myUid())
    }.getOrNull()
    val history = getDatabasePath("history.db")
    val journals = listOf("-wal", "-shm", "-journal").sumOf { File(history.path + it).length() }
    return StorageUse(stats?.appBytes, stats?.dataBytes, stats?.cacheBytes, history.length(), journals)
}

@Composable internal fun StorageSettings(s: State, privacy: () -> Unit) {
    val context = LocalContext.current
    var retry by remember { mutableIntStateOf(0) }
    val snapshot by produceState<StorageUse?>(null, retry, s.retention, resumeVersion(), s.updated) {
        value = withContext(Dispatchers.IO) { context.storageUse() }
    }
    Title("On this device", 19)
    Gap(8)
    val size = snapshot
    if (size == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Measuring storage" })
    } else {
        if (size.app != null && size.data != null && size.cache != null) {
            Title(formatBytes(size.app + size.data), 28, accent)
            Gap(10)
            StorageItem("Installed app", size.app)
            StorageItem("History database", size.history)
            StorageItem("Database journals", size.journals)
            StorageItem("Cache", size.cache)
            // Android's dataBytes includes cache and database files. The filesystem and Android's
            // storage service can update at different times or use different allocation units.
            val other = size.data - size.cache - size.history - size.journals
            if (other >= 0) StorageItem("Other app data", other)
            else Note("Android's totals may lag behind recent history changes.")
        } else {
            StorageItem("History database", size.history)
            StorageItem("Database journals", size.journals)
            SettingAction("Android storage settings", "Android couldn't report app and cache sizes here.") {
                context.launchSafely(context.appDetails())
            }
        }
        TextButton(onClick = { retry++ }) { Text("Refresh storage") }
    }
    HorizontalDivider(color = divider)
    Gap(18)
    Title("History storage", 19)
    RetentionChoices(s)
    HorizontalDivider(color = divider)
    SettingAction("Manage local history", "Inspect records, clear history or reset HyprTrack.", action = privacy)
}

@Composable private fun StorageItem(label: String, bytes: Long) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Note(label, Modifier.weight(1f))
        Text(formatBytes(bytes), color = ink, style = MaterialTheme.typography.bodyMedium)
    }
}

// The app owns long operations so rotation or navigating away does not interrupt a file write.
// Only a short status message survives leaving the screen. Never persist the URI or file contents.
private data class Operation(val busy: Boolean = false, val message: String = "")
private val operation = MutableStateFlow(Operation())

private fun Tracker.manageHistory(start: String, failure: String, work: suspend () -> String) {
    if (operation.value.busy) return
    operation.value = Operation(true, start)
    scope.launch {
        operation.value = try {
            Operation(message = work())
        } catch (e: CancellationException) {
            operation.value = Operation()
            throw e
        } catch (_: Exception) {
            Operation(message = failure)
        }
    }
}

@Composable private fun OperationStatus(status: Operation) {
    if (status.message.isEmpty()) return
    Gap(10)
    if (status.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Note(status.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (!status.busy) TextButton(onClick = { operation.value = Operation() }) { Text("Dismiss") }
}

@Composable internal fun ArchiveSettings() {
    val app = LocalContext.current.tracker
    val status by operation.collectAsState(context = Dispatchers.Main.immediate)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            app.manageHistory("Saving history…", "Couldn't save the archive. Check free space and remove any incomplete file before trying again.") {
                val count = app.exportHistory(uri)
                "Exported $count " + if (count == 1) "day." else "days."
            }
        }
    }
    val openArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            app.manageHistory("Reading archive…", "Import failed. Check that this is a HyprTrack Android archive and that you have enough space.") {
                when (val count = app.importHistory(uri)) {
                    0 -> "No new days to import. Existing records and deletion rules were kept."
                    1 -> "Imported 1 day."
                    else -> "Imported $count days."
                }
            }
        }
    }
    fun picker(action: () -> Unit) {
        try { action() } catch (_: RuntimeException) {
            operation.value = Operation(message = "The file picker is unavailable. Enable a document provider and try again.")
        }
    }
    Title("Export local history", 19)
    Gap(6)
    Note("Save this device's history as a readable JSON file. It can include app identifiers, activity times and data usage. Paired device reports and credentials stay out of the file.")
    Gap(8)
    Note("Choose a private folder. A cloud folder may upload your file. Clearing local history cannot remove exported copies.")
    Gap(10)
    Button(onClick = { picker { export.launch("HyprTrack.json") } }, enabled = !status.busy) { Text("Export history") }
    Gap(18)
    HorizontalDivider(color = divider)
    Gap(18)
    Title("Import missing days", 19)
    Gap(6)
    Note("Choose a HyprTrack Android archive you trust. Existing days stay unchanged. Retention rules, exclusions and past deletions still apply.")
    Gap(10)
    OutlinedButton(onClick = { picker { openArchive.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) } },
        enabled = !status.busy) { Text("Import history") }
    OperationStatus(status)
}

@Composable internal fun PrivacySettings(s: State, go: (String) -> Unit) {
    val app = LocalContext.current.tracker
    val status by operation.collectAsState(context = Dispatchers.Main.immediate)
    var confirmation by rememberSaveable { mutableStateOf<String?>(null) }
    Title("Your records", 19)
    Gap(6)
    Note("This device keeps its own history. HyprTrack leaves it out of Android backups. Paired devices can request reports while connected, even if the laptop is locked.")
    SettingAction("Inspect activity", "Review apps and individual sessions. Select this device to make changes.") { go(APPS) }
    SettingAction("Connected devices", "Check which devices can see your reports and revoke access.") { go("Connect") }
    HorizontalDivider(color = divider)
    Gap(16)
    Title("Delete local data", 19)
    Gap(6)
    Note("These actions can't erase Android's usage logs, activity on other devices, saved images or exported archives. Delete those copies separately.")
    if (!status.busy) {
        SettingAction("Clear local history", "Keep your settings, exclusions and paired devices.", destructive = true) {
            confirmation = "history"
        }
        SettingAction("Reset HyprTrack", "Clear history and preferences, disconnect every device and start over.", destructive = true) {
            confirmation = "reset"
        }
    }
    OperationStatus(status)
    val history = "This permanently deletes local activity, network data, notification counts, app limits" +
        (if (s.focusEnabled) ", active and saved Focus sessions" else ", saved sessions") +
        " and cached Wrapped images. Android permissions remain in place. Tracking can resume from now on. " +
        "Your exports and saved images stay where you put them."
    when (confirmation) {
        "history" -> Confirmation("Clear local history?", history, "Clear history", { confirmation = null }) {
            app.manageHistory("Clearing history…", "Couldn't clear local history. Check available storage and try again.") {
                app.erase().join()
                check(app.state.value.problem == null)
                "Local history cleared."
            }
        }
        "reset" -> Confirmation("Reset HyprTrack?",
            "All pairings, exclusions and settings will be removed. $history This cannot be undone.",
            "Disconnect and reset", { confirmation = null }) {
            app.manageHistory("Disconnecting and resetting…", "Reset didn't finish. Check your paired devices and history before trying again.") {
                app.disconnectAll()
                app.erase(reset = true).join()
                check(app.state.value.problem == null)
                ""
            }
        }
    }
}
