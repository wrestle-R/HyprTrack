package app.hyprtrack

import android.text.format.DateFormat
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.YearMonth
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable private fun NumberField(value: String, label: String, max: Int, onValue: (String) -> Unit) {
    val invalid = value.toIntOrNull() !in 1..max
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val separate = maxWidth < 210.dp * LocalDensity.current.fontScale
        Column {
            if (separate) {
                Note(label, Modifier.clearAndSetSemantics {})
                Gap(4)
            }
            OutlinedTextField(value, { text ->
                if (text.length <= max.toString().length && text.all(Char::isDigit)) onValue(text)
            }, Modifier.fillMaxWidth().semantics { if (separate) contentDescription = label },
                singleLine = true, label = if (separate) null else {{ Text(label) }},
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(16.dp),
                isError = value.isNotEmpty() && invalid, supportingText = if (invalid) {{ Text("Choose 1 to $max minutes") }} else null)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun LimitDialog(s: State, id: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.tracker
    val excluded = id == ctx.packageName || id in s.excluded || id.startsWith('#')
    val savedGoal = app.prefs.getInt("$APP_GOAL$id", 0)
    var goal by rememberSaveable(id) { mutableStateOf(savedGoal > 0 && id !in s.limits) }
    var limitInput by rememberSaveable(id) { mutableStateOf((s.limits[id] ?: 30).toString()) }
    var goalInput by rememberSaveable(id) { mutableStateOf((savedGoal.takeIf { it > 0 } ?: 15).toString()) }
    val value = if (goal) goalInput else limitInput
    val type = if (goal) "goal" else "limit"
    fun save(minutes: Int) {
        if (goal) app.setAppGoal(id, minutes) else app.setLimit(id, minutes)
        close()
    }
    AlertDialog(onDismissRequest = close, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Title(s.label(id), 22, modifier = Modifier.semantics { heading() })
            if (s.label(id) != id) Note(id)
            Gap(16)
            Row {
                Metric("Today", duration(s.current.apps[id] ?: 0L), Modifier.weight(1f))
                val week = s.days.filter { it.date > s.today.minusDays(7) }.sumOf { it.apps[id] ?: 0L }
                Metric("Last 7 days", duration(week), Modifier.weight(1f))
            }
            Gap()
            if (excluded) Note("This app is unavailable for reminders.")
            else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!goal, { goal = false }, { Text("Limit") })
                    FilterChip(goal, { goal = true }, { Text("Goal") })
                }
                NumberField(value, "Daily $type in minutes", 1440) {
                    if (goal) goalInput = it else limitInput = it
                }
                Gap(8)
                Note(if (goal) "Get a reminder when you reach the time you want to spend in this app."
                    else "Get a reminder to take a break. The app stays available.")
                val reminders = reminderStatus()
                if (reminders != ReminderAccess.On && reminders != ReminderAccess.FocusMuted) {
                    Note("Reminders are off. You can still track progress in App limits.", color = accent)
                }
                if (if (goal) savedGoal > 0 else id in s.limits) {
                    TextButton(onClick = { save(0) }) { Text("Remove $type") }
                }
            }
        }
    }, confirmButton = {
        if (!excluded) Button(enabled = value.toIntOrNull() in 1..1440, onClick = { save(value.toInt()) }) {
            Text("Save $type")
        }
    }, dismissButton = { TextButton(onClick = close) { Text("Close") } })
}

@Composable internal fun ClassifyApps(s: State, close: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val tags = rememberCategories(remember(s.days) { Report(s.days) }, false, prefVersion())
    AppPicker(s, close, tags) { selected = it }
    selected?.let { id ->
        CategoryEditor(id, tags[id] ?: Classification()) { selected = null }
    }
}

@Composable private fun AppPicker(s: State, close: () -> Unit, tags: Map<String, Classification>? = null,
    choose: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val ctx = LocalContext.current
    val options = remember(s.labels, s.days, s.excluded) {
        (s.labels.keys + s.days.flatMap { it.apps.keys })
            .filterNot { it in s.excluded || it == ctx.packageName || it.startsWith('#') }
            .sortedBy { s.label(it).lowercase() }
    }
    AlertDialog(onDismissRequest = close, title = { Title(if (tags == null) "Choose an app" else "Classify apps", 22) }, text = {
        val matches = options.filter { s.label(it).contains(query.trim(), true) || it.contains(query.trim(), true) }
        LazyColumn(Modifier.heightIn(max = 410.dp)) {
            item { SettingsSearch("Search apps", query) { query = it } }
            if (matches.isEmpty()) item { Note("No matching apps") }
            items(matches, key = { it }) { id ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { choose(id) }.padding(vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Badge(id)
                    Column(Modifier.weight(1f)) {
                        Text(s.label(id))
                        if (tags != null) Note(tags[id]?.kind ?: "Neutral")
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(if (tags == null) "Cancel" else "Done") } })
}

@Composable fun AlertOptions() {
    NotificationPermission(showOnlyProblems = true)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun AppTargets(s: State, edit: (String) -> Unit, showReminderSettings: Boolean = true) {
    val ctx = LocalContext.current
    val app = ctx.tracker
    var picker by rememberSaveable { mutableStateOf(false) }
    val goals = remember(prefVersion()) { app.appGoals() }
    Panel {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Title("Daily limits", 20, modifier = Modifier.alignByBaseline().semantics { heading() })
            TextButton(onClick = { picker = true }, modifier = Modifier.alignByBaseline()) { Text("Add limit") }
        }
        val ids = (s.limits.keys + goals.keys).minus(s.excluded).sortedBy { s.label(it) }
        if (ids.isEmpty()) Note("Choose an app, then set a daily limit or a goal for time you want to spend there.")
        for (id in ids) {
            val used = s.current.apps[id] ?: 0L
            val limit = s.limits[id]
            val goal = goals[id]
            fun status(name: String, minutes: Int) =
                if (used >= minutes * MINUTE) "$name reached ($minutes min)" else "$name $minutes min"
            val detail = listOfNotNull(limit?.let { status("Limit", it) }, goal?.let { status("Goal", it) })
                .joinToString(" · ")
            AppRow(s.label(id), id, duration(used), used.toFloat() / ((limit ?: goal ?: 1) * MINUTE), detail) { edit(id) }
        }
        Gap()
        if (!s.allowed) {
            UsagePermission(s)
            Gap(8)
        }
        Note("Each target can send one reminder a day. Apps stay available. HyprTrack checks on open and about every 15 minutes in the background. Android can delay reminders.")
        if (showReminderSettings) AlertOptions()
    }
    if (picker) AppPicker(s, { picker = false }) { picker = false; edit(it) }
}

@Composable fun LimitsPage(s: State, edit: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.tracker
    prefVersion()
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        AppTargets(s, edit)
        Panel {
            Header("Phone goals")
            GoalSettings()
            GoalProgress(s, app.prefs.getInt("goalMinutes", 0), app.prefs.getInt("dataGoalMB", 0),
                app.prefs.getInt("billingDay", 1))
        }
        BedtimePanel(s)
        NotificationFrequency(s)
    }
}

@Composable internal fun GoalProgress(s: State, minutes: Int, mb: Int, billingDay: Int) {
    val context = LocalContext.current
    if (minutes > 0) {
        Gap(6)
        if (s.allowed && s.current.hasUsageReading) {
            Note("Today · ${duration(s.current.total)} of ${duration(minutes * MINUTE)}")
            Gap(6)
            Meter(s.current.total.toFloat() / (minutes * MINUTE))
        } else Note(if (s.allowed) "No screen time recorded today." else "Screen time needs Usage Access.")
    }
    if (mb > 0) {
        Gap()
        val cycle = ReportRange.cycle(s.today, billingDay)
        val days = s.days.filter { it.date in cycle.from..cycle.through && it.mobile != null }
        if (s.allowed && days.isNotEmpty()) {
            val bytes = days.sumOf { day -> day.mobile.orEmpty().values.sumOf { it.total } }
            Note("Mobile · ${formatBytes(bytes)} of ${formatBytes(mb * 1_000_000L)}")
            Gap(6)
            Meter(bytes.toFloat() / (mb * 1_000_000L))
            Gap(6)
            if (days.size < cycle.count) Note("Recorded on ${days.size} of ${cycle.count} days this cycle.")
        } else Note(if (s.allowed) "No mobile data recorded this cycle." else "Mobile data needs Usage Access.")
        Gap(6)
        Note("Get warnings at 80% and 100% of your mobile goal. Your carrier may count data differently.")
    }
    Gap(14)
    FilledTonalButton(onClick = { context.openWidgetEditor(WidgetKind.Goal) },
        modifier = Modifier.testTag("widget-add-Goal"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Add screen time goal widget")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun TimeSetting(label: String, minutes: Int, other: Int? = null, save: (Int) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val twentyFour = DateFormat.is24HourFormat(LocalContext.current)
    val format = DateTimeFormatter.ofPattern(if (twentyFour) "HH:mm" else "h:mm a")
    SettingAction(label, wallTime(minutes).format(format)) { editing = true }
    if (!editing) return
    val time = rememberTimePickerState(minutes / 60, minutes % 60, twentyFour)
    val choice = time.hour * 60 + time.minute
    AlertDialog(onDismissRequest = { editing = false }, title = { Title(label, 22) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            TimeInput(time, Modifier.horizontalScroll(rememberScrollState()))
            if (choice == other) Note("Bedtime and wake-up time must differ.", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        Button(enabled = choice != other, onClick = { save(choice); editing = false }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
}

private fun Tracker.setTime(key: String, minutes: Int) {
    prefs.edit().putInt(key, minutes).putLong("since:$key", System.currentTimeMillis()).apply()
    if (minutes < 0) cancelReminder(key)
    refreshWellbeing()
}

@Composable private fun BedtimePanel(s: State) {
    val app = LocalContext.current.tracker
    prefVersion()
    val bed = app.prefs.getInt(BEDTIME, -1)
    val wake = app.prefs.getInt("wakeTime", 420)
    Panel {
        SettingSwitch("Bedtime", "See phone use during your usual sleep hours.", bed >= 0) {
            app.setTime(BEDTIME, if (!it) -1 else if (wake == 1380) 1320 else 1380)
        }
        if (bed >= 0) {
            TimeSetting("Bedtime starts", bed, wake) { app.setTime(BEDTIME, it) }
            TimeSetting("Wake-up time", wake, bed) { app.setTime("wakeTime", it) }
            SettingSwitch("Bedtime reminder", "Send a reminder at bedtime.", app.prefs.getBoolean("bedtimeReminder", false)) {
                app.prefs.edit().putBoolean("bedtimeReminder", it)
                    .putLong("since:$BEDTIME", System.currentTimeMillis()).apply()
                if (!it) app.cancelReminder(BEDTIME)
                app.refreshWellbeing()
            }
            Gap()
            Header("After bedtime")
            val nights = remember(s.days, s.updated, bed, wake) {
                bedtimeUsage(s.days, ZonedDateTime.now(), bed, wake)
            }
            val recorded = nights.filter { it.used != null }
            if (recorded.isEmpty()) Note("No recorded sessions during this window yet.")
            else {
                val longest = recorded.maxOf { it.used ?: 0L }.coerceAtLeast(1L)
                for (night in nights) {
                    Gap(8)
                    val time = night.used?.let { duration(it) } ?: "No record"
                    HistoryLabel(night.date.shortName(), if (night.used != null && night.partial) "$time · Partial" else time)
                    night.used?.let {
                        Gap(4)
                        Meter(it.toFloat() / longest)
                    }
                }
                Gap()
                Note("Each date marks the start of the window. Partial means only part of that night was recorded.")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun FocusPage(s: State, wide: Boolean, edit: (String) -> Unit) {
    if (!s.focusEnabled) return
    val app = LocalContext.current.tracker
    prefVersion()
    val timer = s.timer
    val breakEnd = app.prefs.getLong("breakUntil", 0L)
    val onBreak = timer == null && breakEnd > 0
    val pomodoro = app.prefs.getBoolean("pomodoro", false)
    val done = app.prefs.getInt("pomodoroDone", 0)
    var input by rememberSaveable { mutableStateOf(app.prefs.getInt("focusMinutes", 25).toString()) }
    val mins = input.toIntOrNull()
    var cancel by rememberSaveable(timer?.started) { mutableStateOf(false) }
    Split(wide, {
        Panel {
            Header(when {
                onBreak -> if (done == 4) "Long break" else "Short break"
                pomodoro -> "Pomodoro ${done % 4 + 1} of 4"
                else -> "Focus session"
            })
            Gap(8)
            key(timer?.started, breakEnd) { TimerDial(app, timer, breakEnd, mins) }
            Gap(8)
            when {
                onBreak -> {
                    OutlinedButton(onClick = { app.clearBreak(); app.refreshWellbeing() },
                        modifier = Modifier.fillMaxWidth()) { Text("Skip break") }
                    Gap(8)
                    Note("The next session starts when you choose. Breaks don't count toward focus time.")
                }
                timer != null -> {
                    Note("Session length · ${focusMinutes(timer.duration / MINUTE)}")
                    Gap(8)
                    Button(onClick = { cancel = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("End session")
                    }
                }
                else -> {
                    NumberField(input, "Session length in minutes", 180) { input = it }
                    Gap(10)
                    Button(onClick = {
                        val minutes = input.toInt()
                        app.prefs.edit().putInt("focusMinutes", minutes).apply()
                        app.startFocus(minutes)
                    }, enabled = mins in 1..180, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                        Text("Start focus")
                    }
                    Gap(4)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (p in listOf(15, 25, 50)) {
                            FilterChip(mins == p, { input = p.toString() }, { Text("$p min") })
                        }
                    }
                }
            }
            Gap()
            Note("Completed today · ${duration(s.current.focusMs)}")
            Gap(6)
            AddWidgetButton(WidgetKind.Focus)
            AlertOptions()
        }
        Gap(14)
        Panel {
            SettingSwitch("Pomodoro", "Take a short break after each session and a longer one after four.", pomodoro) {
                app.prefs.edit().putBoolean("pomodoro", it).apply()
                if (!it) app.clearBreak(resetRounds = true)
                app.refreshWellbeing()
            }
            if (pomodoro) {
                BreakLength("Short break", "shortBreak", 5)
                BreakLength("Long break", "longBreak", 15)
                if (onBreak) Note("Changes apply to the next break.")
            }
        }
        Gap(14)
        Panel {
            Header("Schedule")
            val time = app.prefs.getInt(FOCUS_AT, -1)
            SettingSwitch("Daily reminder", "Get a reminder to start a session.", time >= 0) {
                app.setTime(FOCUS_AT, if (it) 9 * 60 else -1)
            }
            if (time >= 0) {
                TimeSetting("Reminder time", time) { app.setTime(FOCUS_AT, it) }
                SettingSwitch("Weekdays only", "Skip Saturdays and Sundays.", app.prefs.getBoolean("weekdays", false)) {
                    app.prefs.edit().putBoolean("weekdays", it).apply()
                    app.setTime(FOCUS_AT, time)
                }
            }
            Note("Android may delay alerts while the phone is idle.")
        }
    }, {
        FocusHistory(s)
        Gap(14)
        AppTargets(s, edit, showReminderSettings = false)
    })
    if (cancel && timer != null) {
        HistoryConfirmation("End this session?", "Only completed sessions count toward your focus time.",
            "End session", { cancel = false }) { app.cancelFocus() }
    }
}

@Composable private fun TimerDial(app: Tracker, timer: Timer?, breakEnd: Long, minutes: Int?) {
    val lifecycle = (LocalActivity.current as? LifecycleOwner)?.lifecycle
    val running = timer != null || breakEnd > 0L
    fun remaining() = timer?.let { app.remaining(it) } ?: app.breakRemaining()
    val span = remember(timer, breakEnd) {
        val long = app.prefs.getInt("pomodoroDone", 0) == 4
        timer?.duration ?: (if (long) app.prefs.getInt("longBreak", 15) else app.prefs.getInt("shortBreak", 5)) * MINUTE
    }
    val left by produceState(initialValue = remaining(), timer, breakEnd, lifecycle) {
        if (running && lifecycle != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = remaining()
                if (value == 0L) {
                    app.refresh()
                    break
                }
                delay(minOf(value, 1000L))
            }
        }
    }
    val valid = minutes in 1..180
    val seconds = if (running) (left + 999) / 1000 else if (valid) (minutes ?: 0) * 60L else 0L
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val scale = density.fontScale
    val short = window.height < with(density) { (720 * scale).dp.toPx() }
    val diameter = if (short) 136.dp else 196.dp
    val fraction = when {
        running -> (left.toFloat() / span.coerceAtLeast(1)).coerceIn(0f, 1f)
        valid -> 1f
        else -> 0f
    }
    BoxWithConstraints(Modifier.fillMaxWidth().clearAndSetSemantics {
        contentDescription = if (!running && !valid) "Choose 1 to 180 minutes" else focusTimeDescription(seconds, running)
    }, contentAlignment = Alignment.Center) {
        val ring = scale <= 1.3f && maxWidth >= diameter
        if (ring) {
            CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(diameter), color = accent,
                strokeWidth = if (short) 6.dp else 8.dp, trackColor = divider, strokeCap = StrokeCap.Round)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val size = when {
                !ring -> 28
                short && seconds >= 6000 -> 25
                short -> 29
                seconds >= 6000 -> 33
                else -> 38
            }
            Title(String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60), size)
            Note(if (running) "Remaining" else "Minutes")
            if (!ring) {
                Gap(8)
                Meter(fraction)
            }
        }
    }
}

@Composable private fun BreakLength(label: String, key: String, default: Int) {
    val app = LocalContext.current.tracker
    val minutes = app.prefs.getInt(key, default)
    var editing by rememberSaveable { mutableStateOf(false) }
    SettingAction(label, "$minutes min") { editing = true }
    if (editing) {
        var input by rememberSaveable { mutableStateOf(minutes.toString()) }
        AlertDialog(onDismissRequest = { editing = false }, title = { Title(label, 22) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                NumberField(input, "Minutes", 60) { input = it }
            }
        }, confirmButton = {
            Button(enabled = input.toIntOrNull() in 1..60, onClick = {
                app.prefs.edit().putInt(key, input.toInt()).apply()
                editing = false
            }) { Text("Save") }
        }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun HistoryLabel(date: String, value: String) {
    FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween) {
        Note(date, Modifier.alignByBaseline().padding(end = 8.dp))
        Text(value, Modifier.alignByBaseline(), color = ink)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FocusHistory(s: State) {
    val app = LocalContext.current.tracker
    val current = YearMonth.from(s.today)
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val month = current.minusMonths(offset.toLong())
    var older by remember(month) { mutableStateOf<List<Day>?>(null) }
    var failed by remember(month) { mutableStateOf(false) }
    LaunchedEffect(month) {
        if (month != current) {
            try {
                older = app.range(month.atDay(1), month.atEndOfMonth())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    Panel {
        Header("Focus history")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { offset++ }, enabled = month.year > 1970 || month.monthValue > 1,
                modifier = Modifier.alignByBaseline()) { Text("Earlier") }
            Text(month.format(DateTimeFormatter.ofPattern("MMM yyyy")), Modifier.alignByBaseline(), color = ink)
            TextButton(onClick = { offset-- }, enabled = offset > 0, modifier = Modifier.alignByBaseline()) { Text("Later") }
        }
        val days = if (month == current) s.days.filter { YearMonth.from(it.date) == current } else older
        when {
            failed -> Note("Could not load this month.")
            days == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> {
                val records = days.filter { it.focusMs > 0L }.sortedByDescending { it.date }
                if (records.isEmpty()) Note("No completed sessions this month.")
                else {
                    val peak = records.maxOf { it.focusMs }
                    var expanded by rememberSaveable(offset) { mutableStateOf(false) }
                    Title(duration(records.sumOf { it.focusMs }), 28)
                    Note("Completed in ${month.format(DateTimeFormatter.ofPattern("MMMM"))}")
                    for (day in if (expanded) records else records.take(7)) {
                        Gap()
                        HistoryLabel(day.date.shortName(), duration(day.focusMs))
                        Gap(5)
                        Meter(day.focusMs.toFloat() / peak)
                    }
                    if (records.size > 7) TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Show fewer days" else "Show all ${records.size} days")
                    }
                }
            }
        }
    }
}
