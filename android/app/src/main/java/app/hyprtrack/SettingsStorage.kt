package app.hyprtrack

import androidx.compose.ui.res.stringResource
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton) {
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
        Retention.PRIVATE -> HistoryConfirmation("Delete older history?",
            "Privacy mode permanently deletes activity, network data and summaries older than three calendar months, starting now. Wrapped will only cover the remaining history. You can't undo this. Exported copies stay where you saved them.",
            "Delete older history", { confirm = null }) { app.setRetention(Retention.PRIVATE) }
        Retention.SMART -> HistoryConfirmation("Summarize older history?",
            "This permanently removes app sessions older than three calendar months and network samples older than 30 days. Daily totals stay available. You can't restore the details by changing modes.",
            "Use smart storage", { confirm = null }) { app.setRetention(Retention.SMART) }
        else -> Unit
    }
}

internal data class StorageUse(
    val app: Long?, val data: Long?, val cache: Long?, val history: Long, val journals: Long
) {
    // Android includes cache and database files in dataBytes. Never add them twice.
    // A stale reading can be smaller than the files measured a moment later.
    val other: Long? get() = if (data == null || cache == null) null else
        (data - cache - history - journals).takeIf { it >= 0 }
    val total: Long? get() = if (app != null && data != null && other != null) app + data else null
}

private fun Context.storageUse(): StorageUse {
    // The calling UID can inspect its own storage even without Usage Access. Some devices
    // withhold the totals, so the database measurements are independent of this query.
    val stats = runCatching {
        getSystemService(StorageStatsManager::class.java)
            .queryStatsForUid(applicationInfo.storageUuid, Process.myUid())
    }.getOrNull()
    val history = getDatabasePath("history.db")
    val journals = listOf("-wal", "-shm", "-journal").sumOf { File(history.path + it).length() }
    return StorageUse(stats?.appBytes?.takeIf { it >= 0 }, stats?.dataBytes?.takeIf { it >= 0 },
        stats?.cacheBytes?.takeIf { it >= 0 }, history.length(), journals)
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
        StorageBreakdown(size)
        if (size.total == null) {
            SettingsDestination(SettingsIcon.Storage, "Android storage settings", external = true) {
                context.launchSafely(context.appDetails())
            }
        }
        TextButton(onClick = { retry++ }) { Text("Refresh storage") }
    }
    HorizontalDivider(color = divider)
    Gap(24)
    Title("History storage", 19, modifier = Modifier.semantics { heading() })
    RetentionChoices(s)
    HorizontalDivider(color = divider)
    SettingsDestination(SettingsIcon.Privacy, "Manage local history", action = privacy)
}

@Composable internal fun StorageBreakdown(size: StorageUse) {
    val total = size.total
    if (total != null) Title(formatBytes(total), 28, accent)
    else {
        Text("Total unavailable", color = ink, style = MaterialTheme.typography.titleMedium)
        Note(if (size.data != null && size.cache != null && size.other == null)
            "Android's totals may lag behind recent history changes."
        else "Android couldn't report all storage sizes.")
    }
    Gap(10)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = maxWidth < 250.dp * LocalDensity.current.fontScale
        Column {
            StorageItem("Installed app", size.app, stack)
            StorageItem("History database", size.history, stack)
            StorageItem("Database journals", size.journals, stack)
            StorageItem("Cache", size.cache, stack)
            StorageItem("Other app data", size.other, stack)
        }
    }
}

@Composable private fun StorageItem(label: String, bytes: Long?, stack: Boolean) {
    val value = bytes?.let(::formatBytes) ?: "Unavailable"
    val row = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = 4.dp)
    if (stack) Column(row) {
        Note(label)
        Text(value, color = ink, style = MaterialTheme.typography.bodyMedium)
    } else Row(row, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Note(label, Modifier.weight(1f).alignByBaseline())
        Text(value, Modifier.alignByBaseline(), color = ink, style = MaterialTheme.typography.bodyMedium)
    }
}

// The app owns long operations so rotation or navigating away does not interrupt a file write.
// Only a short status message survives leaving the screen. Never persist the URI or file contents.
private enum class HistoryAction { Export, Import, Recover, Remove }
private data class Operation(
    val action: HistoryAction? = null, val busy: Boolean = false, val message: String = ""
)
private val operation = MutableStateFlow(Operation())

private fun Tracker.manageHistory(action: HistoryAction, start: String, failure: String, work: suspend () -> String) {
    if (operation.value.busy) return
    operation.value = Operation(action, true, start)
    scope.launch {
        operation.value = try {
            Operation(action, message = work())
        } catch (e: CancellationException) {
            operation.value = Operation()
            throw e
        } catch (_: Exception) {
            Operation(action, message = failure)
        }
    }
}

@Composable private fun OperationStatus(status: Operation) {
    if (status.message.isEmpty()) return
    Gap(10)
    if (status.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Note(status.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (!status.busy) TextButton(onClick = { operation.compareAndSet(status, Operation()) }) { Text("Dismiss") }
}

@Composable internal fun ArchiveSettings() {
    val app = LocalContext.current.tracker
    val status by operation.collectAsState(context = Dispatchers.Main.immediate)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            app.manageHistory(HistoryAction.Export, "Saving history…", "Couldn't save the archive. Check free space and remove any incomplete file before trying again.") {
                val count = app.exportHistory(uri)
                "Exported $count " + if (count == 1) "day." else "days."
            }
        }
    }
    val openArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            app.manageHistory(HistoryAction.Import, "Reading archive…", "Import failed. Check that this is a HyprTrack Android archive and that you have enough space.") {
                when (val count = app.importHistory(uri)) {
                    0 -> "No new days to import. Existing records and deletion rules were kept."
                    1 -> "Imported 1 day."
                    else -> "Imported $count days."
                }
            }
        }
    }
    fun picker(action: HistoryAction, launch: () -> Unit) {
        if (operation.value.busy) return
        operation.value = Operation()
        try { launch() } catch (_: RuntimeException) {
            operation.value = Operation(action, message = "The file picker is unavailable. Enable a document provider and try again.")
        }
    }
    Title("Recover from Android", 19, modifier = Modifier.semantics { heading() })
    Gap(6)
    Note("Fill missing days from the last 30. Android may have kept data usage longer than screen time.")
    Gap(8)
    Button(onClick = {
        app.manageHistory(HistoryAction.Recover, "Checking Android history…", "Check Usage Access and try again. Saved days are kept.") {
            val (usage, network) = app.recoverRecentHistory()
            "Days added · Screen time $usage · Data usage $network"
        }
    }, enabled = !status.busy) { Text("Recover missing days") }
    if (status.action == HistoryAction.Recover) OperationStatus(status)
    Gap(24)
    HorizontalDivider(color = divider)
    Gap(24)
    Title("Export local history", 19, modifier = Modifier.semantics { heading() })
    Gap(6)
    Note("Save only this device's history as a readable JSON file. It can include app identifiers, activity times and data usage. Paired device reports and credentials stay out of the file.")
    Gap(8)
    Note("Choose a private folder. A cloud folder may upload your file. Clearing local history cannot remove exported copies.")
    Gap(10)
    Button(onClick = { picker(HistoryAction.Export) { export.launch("HyprTrack.json") } },
        enabled = !status.busy) { Text("Export history") }
    if (status.action == HistoryAction.Export) OperationStatus(status)
    Gap(24)
    HorizontalDivider(color = divider)
    Gap(24)
    Title("Import missing days", 19, modifier = Modifier.semantics { heading() })
    Gap(6)
    Note("Import adds missing days only. Existing days stay unchanged. Retention rules, exclusions and past deletions still apply.")
    Gap(8)
    Note("Only open a HyprTrack Android archive you trust.", color = ink)
    Gap(10)
    OutlinedButton(onClick = {
        picker(HistoryAction.Import) {
            openArchive.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        }
    }, enabled = !status.busy) { Text("Import history") }
    if (status.action == HistoryAction.Import || status.action == HistoryAction.Remove && status.busy) OperationStatus(status)
}

@Composable internal fun PrivacySettings(s: State, go: (String) -> Unit, archive: () -> Unit) {
    val app = LocalContext.current.tracker
    val status by operation.collectAsState(context = Dispatchers.Main.immediate)
    var confirmation by rememberSaveable { mutableStateOf<String?>(null) }
    Title("Your records", 19, modifier = Modifier.semantics { heading() })
    Gap(6)
    Note("This device keeps its own history. HyprTrack leaves it out of Android backups.")
    Note(stringResource(R.string.sharing_availability))
    SettingsDestination(SettingsIcon.Tracking, "Inspect activity", "Select this device to edit its records.") { go(APPS) }
    SettingsDestination(SettingsIcon.Devices, "Connected devices", "Review or revoke access to reports.") { go("Connect") }
    SettingsDestination(SettingsIcon.Transfer, "Data export and import", action = archive)
    Gap(24)
    HorizontalDivider(color = divider)
    Gap(24)
    Title("Delete local data", 19, modifier = Modifier.semantics { heading() })
    Gap(6)
    Note("These actions can't erase Android's usage logs, activity on other devices, saved images or exported archives. Delete those copies separately.")
    if (!status.busy) {
        SettingsDestination(SettingsIcon.Delete, "Clear local history",
            "Delete records and app limits. Keep settings, goals, exclusions and paired devices.", destructive = true) {
            confirmation = "history"
        }
        HorizontalDivider(color = divider)
        SettingsDestination(SettingsIcon.Reset, "Reset HyprTrack",
            "Delete history, settings, goals and exclusions. Disconnect all devices and restart setup. Android permissions stay in place.", destructive = true) {
            confirmation = "reset"
        }
    }
    if (status.action == HistoryAction.Remove || status.busy) OperationStatus(status)
    val history = "This permanently deletes local activity, network data, notification counts, app limits" +
        (if (s.focusEnabled) ", active and saved Focus sessions" else ", saved sessions") +
        " and cached Wrapped images. Android permissions remain in place. Tracking can resume from now on. " +
        "Your exports and saved images stay where you put them.\n\n" + stringResource(R.string.restore_cutoff)
    when (confirmation) {
        "history" -> HistoryConfirmation("Clear local history?",
            "$history Settings, goals, exclusions and paired devices stay in place.", "Clear history", { confirmation = null }) {
            app.manageHistory(HistoryAction.Remove, "Clearing history…", "Couldn't clear local history. Check available storage and try again.") {
                app.erase().join()
                check(app.state.value.problem == null)
                "Local history cleared."
            }
        }
        "reset" -> HistoryConfirmation("Reset HyprTrack?",
            "All pairings, exclusions and settings will be removed. $history This cannot be undone.",
            "Disconnect and reset", { confirmation = null }) {
            app.manageHistory(HistoryAction.Remove, "Disconnecting and resetting…", "Reset didn't finish. Check your paired devices and history before trying again.") {
                app.disconnectAll()
                app.erase(reset = true).join()
                check(app.state.value.problem == null)
                ""
            }
        }
    }
}
