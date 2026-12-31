package app.hyprtrack

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

fun Context.askUsage() {
    launchSafely(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", packageName, null)),
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
}

@Composable fun AccessCard() {
    val context = LocalContext.current
    Panel {
        Title("Tracking is off", 20)
        Gap(6)
        Note("Allow Usage Access to see new screen time and data usage. Select HyprTrack in Android settings, then turn on usage access.")
        Gap()
        Button(onClick = { context.askUsage() }) { Text("Allow Usage Access") }
    }
}

@Composable fun Confirmation(title: String, message: String, label: String, close: () -> Unit, action: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Title(title, 22) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { action(); close() }) { Text(label, color = MaterialTheme.colorScheme.error) }
        }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable internal fun SettingAction(
    label: String, detail: String, destructive: Boolean = false, action: () -> Unit
) {
    Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = action)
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
    OutlinedTextField(query, change, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = if (query.isEmpty()) null else {{
            IconButton(onClick = { change("") }) { Icon(Icons.Filled.Clear, "Clear search") }
        }}, shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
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
    var search by rememberSaveable { mutableStateOf("") }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val ids = remember(s.labels, s.days, s.excluded) {
        val known = s.labels.keys + s.excluded + s.days.flatMap { it.apps.keys + it.traffic.keys }
        known.filterNot { it.startsWith("#") }.sortedWith(
            compareByDescending<String> { it in s.excluded }.thenBy { s.label(it).lowercase() })
    }
    val matches = remember(ids, search, s.labels) {
        val term = search.trim()
        ids.filter { it.contains(term, true) || s.label(it).contains(term, true) }
    }
    AlertDialog(onDismissRequest = close, title = { Title("Application exclusions", 22) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 450.dp)) {
                item {
                    Note("Checked apps are excluded. Excluding an app deletes its saved activity and data usage.")
                    Gap(8)
                    SettingsSearch("Search apps", search) { search = it }
                }
                if (matches.isEmpty()) item { Gap(); Note("No matching apps") }
                items(matches, key = { it }) { id ->
                    val excluded = id in s.excluded
                    Row(Modifier.fillMaxWidth().toggleable(excluded, role = Role.Checkbox) {
                        if (it) pending = id else app.setExcluded(id, false)
                    }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Badge(id, s.label(id))
                        Column(Modifier.weight(1f)) {
                            Text(s.label(id), color = ink)
                            if (s.label(id) != id) Note(id)
                        }
                        Checkbox(excluded, onCheckedChange = null)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
    pending?.let { id ->
        Confirmation("Exclude ${s.label(id)}?",
            "HyprTrack will permanently delete this app's activity, data usage, daily limit, goal and notification count on this device. Tracking stops. " +
                "If you include it again, screen time resumes immediately and data usage resumes the next day. Exported copies stay where you saved them.",
            "Delete and exclude", { pending = null }) { app.setExcluded(id, true) }
    }
}
