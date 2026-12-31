package app.hyprtrack

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.util.Locale

@Composable private fun NumberField(value: String, label: String, max: Int, onValue:(String)->Unit) {
    val invalid = value.toIntOrNull() !in 1..max
    OutlinedTextField(value, { text ->
        if(text.length<=4 && text.all(Char::isDigit)) onValue(text)
    }, Modifier.fillMaxWidth(),singleLine=true, label = { Text(label) },
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number), shape=RoundedCornerShape(16.dp),
        isError=value.isNotEmpty() && invalid, supportingText=if (invalid) {{ Text("Choose 1 to $max minutes") }} else null)
}

@Composable fun LimitDialog(s: State, id: String, close: ()->Unit) {
    val ctx = LocalContext.current
    val app = ctx.tracker
    val excluded = id == ctx.packageName
    var value by rememberSaveable(id) { mutableStateOf((s.limits[id] ?: 30).toString()) }
    val valid = value.toIntOrNull() in 1..1440
    AlertDialog(onDismissRequest=close,title={Title(s.label(id),22)},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Note(id)
            Gap(16)
            Row {
                Metric("Today",duration(s.current.apps[id] ?: 0L),Modifier.weight(1f))
                Metric("Last 7 days",duration(s.days.filter {it.date>s.today.minusDays(7)}.sumOf {it.apps[id] ?: 0L}),Modifier.weight(1f))
            }
            Gap(16)
            if(excluded) Note("HyprTrack does not send reminders about its own use.")
            else {
                NumberField(value,"Daily limit in minutes",1440){ value=it }
                Gap(8)
                Note("Resets at midnight. You get a reminder, and the app stays available.")
                if (!app.notificationsEnabled()) Note("Notifications are off. You can still follow progress in Focus.",color=accent)
                if (id in s.limits) TextButton(onClick={app.setLimit(id,0);close()}) {Text("Remove limit")}
            }
        }
    },confirmButton={
        if (!excluded) Button(enabled=valid,onClick={app.setLimit(id,value.toInt());close()}) {Text("Save limit")}
    },dismissButton={TextButton(onClick=close){Text("Close")}})
}

@Composable private fun AppPicker(s: State, close: ()->Unit, choose: (String)->Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val ctx = LocalContext.current
    val options = remember(s.labels, s.days) {
        val excluded = setOf(ctx.packageName)
        (s.labels.keys + s.days.flatMap { it.apps.keys }).filter { it !in excluded }
            .sortedBy { s.label(it).lowercase() }
    }
    AlertDialog(onDismissRequest=close,title={Title("Choose an app",22)},text={
        Column {
            OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),label={Text("Search apps")},singleLine=true)
            val matches=options.filter { s.label(it).contains(query.trim(),true) || it.contains(query.trim(),true) }
            if (matches.isEmpty()) Note("No matching apps")
            LazyColumn(Modifier.heightIn(max=345.dp)) {
                items(matches,key={it}) { id ->
                    Row(Modifier.fillMaxWidth().clickable(role=Role.Button) {choose(id)}.padding(vertical=9.dp),
                        horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
                        Badge(id,s.label(id))
                        Text(s.label(id))
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick=close){ Text("Cancel") }})
}

@Composable fun AlertOptions() {
    val ctx = LocalContext.current
    val app = ctx.tracker
    var denied by rememberSaveable { mutableStateOf(false) }
    var granted by remember { mutableStateOf(app.notificationsEnabled()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted=ok
        denied=!ok
    }
    if (!granted && !app.notificationsEnabled()) {
        Gap(6)
        Note("Enable notifications for focus completions and daily limit reminders.")
        TextButton(onClick={
            if (Build.VERSION.SDK_INT>=33 && !denied) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else ctx.launchSafely(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,ctx.packageName))
        }) { Text(if (denied) "Notification settings" else "Allow notifications") }
    }
}

@Composable fun FocusPage(s: State, wide: Boolean, edit: (String)->Unit) {
    val ctx = LocalContext.current
    val app = ctx.tracker
    var input by rememberSaveable { mutableStateOf("25") }
    var picker by rememberSaveable { mutableStateOf(false) }
    var cancel by rememberSaveable { mutableStateOf(false) }
    val timer = s.timer
    val mins = input.toIntOrNull()
    val activity = LocalActivity.current as MainActivity
    val left by produceState(initialValue=timer?.let {app.remaining(it)} ?: 0L,timer) {
        if(timer!=null) activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value=app.remaining(timer)
                if (value==0L) { app.refresh();break }
                delay(1000)
            }
        }
    }
    Split(wide, {
        Panel {
            Header("Focus session")
            Gap(8)
            val seconds = if (timer!=null) (left + 999)/1000 else (mins ?: 0).coerceIn(0,180)*60L
            Box(Modifier.fillMaxWidth().height(210.dp),contentAlignment=Alignment.Center) {
                CircularProgressIndicator(progress = {if(timer == null) 1f else left.toFloat()/timer.duration.coerceAtLeast(1)},
                    modifier=Modifier.size(196.dp),color=accent,strokeWidth=8.dp,trackColor=divider,strokeCap=StrokeCap.Round)
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    Title(String.format(Locale.getDefault(),"%02d:%02d",seconds/60,seconds%60),38)
                    Note(if (timer==null) "Minutes" else "Remaining")
                }
            }
            Gap(14)
            if(timer==null) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    for (p in listOf(15,25,50)) FilterChip(mins==p,{ input=p.toString() },{Text("$p min")},Modifier.weight(1f))
                }
                Gap(5)
                NumberField(input,"Session length",180) {input=it}
                Gap(14)
                Button(onClick={app.startFocus(input.toInt())},enabled=mins in 1..180, modifier=Modifier.fillMaxWidth().heightIn(min=50.dp)) {Text("Start focus")}
            } else {
                Button(onClick={ cancel=true },modifier=Modifier.fillMaxWidth()) { Text("End session") }
            }
            Gap(12);Note("Completed today · ${duration(s.current.focusMs)}")
            AlertOptions()
        }
    }, {
        Panel {
            Header("Daily limits","Add limit") { picker=true }
            if (s.limits.isEmpty()) Note("Choose an app and how much time you want to spend in it each day.")
            s.limits.toList().sortedBy { s.label(it.first) }.forEach { (id,minsAllowed) ->
                val used = s.current.apps[id] ?: 0
                val reached = used>=minsAllowed*MINUTE
                AppRow(s.label(id),id,duration(used),used.toFloat()/(minsAllowed*MINUTE),
                    if(reached) "Limit reached · $minsAllowed min" else "$minsAllowed min per day"){edit(id)}
            }
            Gap()
            if(!s.allowed) {
                Note("Limits need Usage Access to count time.")
                TextButton(onClick={ctx.askUsage()}) {Text("Allow Usage Access")}
            }
            Note("Limits send one reminder per app each day. Apps stay available. HyprTrack checks on open and about every 15 minutes in the background. Android can delay reminders.")
        }
    })
    if (picker) AppPicker(s,{picker=false}) { picker=false;edit(it) }
    if (cancel) Confirmation("End this session?", "Only completed sessions count toward your focus time.","End session",{cancel=false}) {app.cancelFocus()}

}

@Composable fun Confirmation(title: String, message: String, label: String, close: ()->Unit, action: ()->Unit) {
    AlertDialog(onDismissRequest=close,title={Title(title,22)},text={Text(message)},
        confirmButton={TextButton(onClick={action();close()}) { Text(label,color=MaterialTheme.colorScheme.error) }},
        dismissButton={TextButton(onClick=close){Text("Cancel")}})
}

@Composable fun SettingsPage(s: State, go: (String)->Unit) {
    val context = LocalContext.current
    val app = context.tracker
    var privacy by rememberSaveable { mutableStateOf(false) }
    var erase by rememberSaveable { mutableStateOf(false) }
    Panel {
        Title("Activity access",21)
        Gap(6)
        Note(if(s.allowed) "On. Android keeps the activity events. HyprTrack updates summaries on open and periodically after sign-in."
            else "Off. Focus sessions still work.")
        TextButton(onClick={context.askUsage()}) {Text(if(s.allowed) "Manage Usage Access" else "Allow Usage Access")}
        HorizontalDivider(color=divider);Gap()
        Note("Notifications · " + if(app.notificationsEnabled()) "On" else "Off")
        TextButton(onClick={context.launchSafely(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))}) {
            Text("Notification settings")
        }
    }
    Gap(14)
    WrappedLink { go(WRAPPED) }
    Gap(14)
    Panel {
        Title("Home screen",21)
        Note("Add a screen time or focus widget. Tap it to open that report.")
        val manager = AppWidgetManager.getInstance(context)
        if (manager.isRequestPinAppWidgetSupported) {
            for ((title, type) in listOf("Screen time" to TodayWidget::class.java,"Focus" to FocusWidget::class.java)) {
                TextButton(onClick={
                    val ok = runCatching { manager.requestPinAppWidget(ComponentName(context,type),null,null) }.getOrDefault(false)
                    if(!ok) Toast.makeText(context,"Use the launcher's Widgets menu.",Toast.LENGTH_LONG).show()
                }) {Text("Add $title widget")}
            }
        } else Note("Long press your home screen and choose Widgets, then HyprTrack.")
    }
    Gap(14)
    Panel {
        Title("History",21)
        Gap(6)
        Note("Only summaries are stored. Android activity logs are managed separately by your device.")
        Retention.entries.forEach { mode ->
            Row(Modifier.fillMaxWidth().clickable(role=Role.RadioButton) {
                if (mode!=s.retention) {
                    if (mode==Retention.PRIVATE) privacy=true else app.setRetention(mode)
                }
            }.padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                RadioButton(mode==s.retention,null)
                Column {Text(mode.title,color=ink);Note(mode.description)}
            }
        }
        TextButton(onClick={erase=true}) {Text("Clear local history",color=MaterialTheme.colorScheme.error)}
    }
    Gap(15)
    Note("HyprTrack 1.0.0 · On this device only")
    Note("No accounts or internet permission. Only a Wrapped image you choose to share leaves the app.")
    if(privacy) Confirmation("Delete older history?","This permanently removes screen time, traffic and focus sessions older than three calendar months. Wrapped will only show remaining data.","Delete older history",{privacy=false}) {app.setRetention(Retention.PRIVATE)}
    if(erase) Confirmation("Clear local history?","This deletes your summaries, daily limits and focus sessions. It cannot change Android's own records. Tracking can resume from now if access stays on.","Clear history",{erase=false}) {app.erase()}
}
