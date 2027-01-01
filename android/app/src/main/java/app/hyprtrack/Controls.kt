package app.hyprtrack

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

fun Context.askUsage() {
    launchSafely(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", packageName, null)),
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
}

@Composable internal fun AccessCard(range: ReportRange, saved: Boolean) {
    val context = LocalContext.current
    Panel {
        Title("Tracking is off", 20)
        Gap(4)
        Note("Turn on Usage Access for HyprTrack in Android settings to record new activity and data usage.")
        Gap(8)
        Button(onClick = { context.askUsage() }) { Text("Allow Usage Access") }
        Gap(6)
        Note(if (saved) "Saved readings · ${range.label}" else "No saved readings · ${range.label}")
    }
}

// Keep the app, scope and actions in one scrollable dialog even with a long
// package name in landscape. Neither dismiss nor Back runs the action.
@Composable internal fun HistoryConfirmation(
    title: String, message: String, label: String, close: () -> Unit, action: () -> Unit
) {
    HistoryDialog(close) { ConfirmationBody(title, message, label, close, action) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun HistoryDialog(close: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = close) {
        Surface(Modifier.widthIn(max = 512.dp), shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor, content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ConfirmationBody(
    title: String, message: String, label: String, close: () -> Unit, action: () -> Unit
) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
        Title(title, 22, modifier = Modifier.semantics { heading() })
        Gap()
        Text(message, color = ink)
        Gap(16)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = close) { Text("Cancel") }
            Button(onClick = { close(); action() }, colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError
            )) { Text(label) }
        }
    }
}

@Composable internal fun RemovalAction(label: String, action: () -> Unit) {
    Text(label, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action).padding(vertical = 14.dp))
}

@Composable internal fun ConfirmExclusion(name: String, id: String, close: () -> Unit, action: () -> Unit) {
    HistoryDialog(close) { ExclusionWarning(name, id, close, action) }
}

@Composable private fun ExclusionWarning(name: String, id: String, close: () -> Unit, action: () -> Unit) {
    val identity = if (name == id) name else "$name ($id)"
    ConfirmationBody("Exclude $name?",
        "This permanently deletes saved activity and data usage for all dates, plus the daily limit, goal and notification count for " +
            "$identity on this phone. Exported copies are unchanged.\n\n" +
            "Tracking stops. If you include the app again, screen time resumes immediately and data usage resumes the next day.",
        "Delete and exclude", close, action)
}

@Composable fun Confirmation(title: String, message: String, label: String, close: () -> Unit, action: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Title(title, 22) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { action(); close() }) { Text(label, color = MaterialTheme.colorScheme.error) }
        }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable internal fun SettingAction(
    label: String, detail: String, destructive: Boolean = false, modifier: Modifier = Modifier, action: () -> Unit
) {
    Column(modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = action)
        .padding(vertical = 12.dp), verticalArrangement = Arrangement.Center) {
        Text(label, color = if (destructive) MaterialTheme.colorScheme.error else ink,
            style = MaterialTheme.typography.titleMedium)
        if (detail.isNotBlank()) Note(detail)
    }
}

@Composable internal fun SettingSwitch(label: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .toggleable(checked, role = Role.Switch, onValueChange = change).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, color = ink, style = MaterialTheme.typography.titleMedium)
            Note(detail)
        }
        Switch(checked, onCheckedChange = null)
    }
}

@Composable internal fun SettingsSearch(label: String, query: String, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(24.dp)
    val style = MaterialTheme.typography.bodyLarge
    BasicTextField(query, change,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
            .then(if (focused) Modifier.border(1.5.dp, accent, shape) else Modifier)
            .semantics { if (query.isNotEmpty()) contentDescription = label },
        singleLine = true, interactionSource = interactions,
        textStyle = style.copy(color = ink), cursorBrush = SolidColor(accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        decorationBox = { field ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Search, null, Modifier.size(21.dp), tint = if (focused) accent else hint)
                }
                Box(Modifier.weight(1f).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(label, color = hint, style = style)
                    field()
                }
                if (query.isEmpty()) Spacer(Modifier.width(16.dp))
                else IconButton(onClick = { change("") }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Clear, "Clear search", Modifier.size(20.dp), tint = hint)
                }
            }
        })
}

@Composable internal fun GoalSettings(dailyOnly: Boolean = false) {
    val app = LocalContext.current.tracker
    prefVersion()
    val minutes = app.prefs.getInt("goalMinutes", 0)
    NumberSetting("goalMinutes", "Daily screen time goal", "Minutes per day", minutes, 0..1440,
        if (minutes == 0) "Off" else duration(minutes * MINUTE))
    if (dailyOnly) return
    val megabytes = app.prefs.getInt("dataGoalMB", 0)
    val day = app.prefs.getInt("billingDay", 1)
    NumberSetting("dataGoalMB", "Mobile data goal", "MB per billing cycle", megabytes, 0..9999999,
        if (megabytes == 0) "Off" else formatBytes(megabytes * 1_000_000L))
    NumberSetting("billingDay", "Billing cycle starts", "Day of the month", day, 1..28, "Day $day of each month")
}

@Composable private fun NumberSetting(
    key: String, title: String, unit: String, value: Int, range: IntRange, summary: String
) {
    val app = LocalContext.current.tracker
    var editing by rememberSaveable { mutableStateOf(false) }
    SettingAction(title, summary) { editing = true }
    if (!editing) return
    var input by rememberSaveable { mutableStateOf(value.takeIf { it > 0 }?.toString().orEmpty()) }
    val number = input.toIntOrNull()
    val valid = number in range
    fun save(number: Int? = input.toIntOrNull()) {
        if (number != null && number in range) {
            app.prefs.edit().putInt(key, number).apply()
            editing = false
            app.scope.launch { app.refresh() }
        }
    }
    AlertDialog(onDismissRequest = { editing = false }, title = { Title(title, 22) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(input, { raw ->
                if (raw.length <= range.last.toString().length && raw.all(Char::isDigit)) input = raw
            }, Modifier.fillMaxWidth(), label = { Text(unit) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                isError = input.isNotEmpty() && !valid,
                supportingText = { Text("Choose ${range.first} to ${range.last}." +
                    if (range.first == 0) " Enter 0 to turn the goal off." else "") })
            if (range.first == 0 && value > 0) {
                TextButton(onClick = { save(0) }) { Text("Turn off goal") }
            }
        }
    }, confirmButton = { Button(enabled = valid, onClick = { save() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
}

@Composable internal fun ExclusionPicker(s: State, close: () -> Unit) {
    val app = LocalContext.current.tracker
    ExclusionList(s, close) { id, exclude -> app.setExcluded(id, exclude) }
}

@Composable internal fun ExclusionList(s: State, close: () -> Unit, change: (String, Boolean) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val ids = remember(s.labels, s.days, s.excluded) {
        val known = s.labels.keys + s.excluded + s.days.flatMap { it.apps.keys + it.traffic.keys }
        known.filterNot { it.startsWith("#") || it.startsWith("desktop:") }.sortedWith(
            compareByDescending<String> { it in s.excluded }.thenBy { s.label(it).lowercase() })
    }
    val matches = remember(ids, search, s.labels) {
        val term = search.trim()
        ids.filter { it.contains(term, true) || s.label(it).contains(term, true) }
    }
    // Swap the content inside one window. A second modal can take focus
    // from the picker as Android dispatches Back. Keep its search and offset.
    val list = rememberLazyListState()
    val dismiss = { if (pending != null) pending = null else close() }
    HistoryDialog(dismiss) {
        val target = pending
        if (target != null) {
            ExclusionWarning(s.label(target), target, dismiss) { change(target, true) }
        } else Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 450.dp),
                state = list, contentPadding = PaddingValues(vertical = 12.dp)) {
                item {
                    Title("Application exclusions", 22, modifier = Modifier.semantics { heading() })
                    Gap(8)
                    Note("Checked apps are excluded. Excluding an app permanently deletes its history, limit, goal and notification count on this phone.")
                    Gap(8)
                    SettingsSearch("Search apps", search) { search = it }
                }
                if (matches.isEmpty()) item { Gap(); Note("No matching apps") }
                items(matches, key = { it }) { id ->
                    val excluded = id in s.excluded
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                        stateDescription = if (excluded) "Excluded" else "Included"
                    }.toggleable(excluded, role = Role.Checkbox) {
                        if (it) pending = id else change(id, false)
                    }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Badge(id, s.label(id))
                        Column(Modifier.weight(1f)) {
                            Text(s.label(id), color = ink)
                            if (s.label(id) != id) Note(id)
                            if (!excluded) Note("Exclude and delete local history…")
                        }
                        Checkbox(excluded, onCheckedChange = null)
                    }
                }
            }
            TextButton(onClick = close, modifier = Modifier.align(Alignment.End)) { Text("Done") }
        }
    }
}
