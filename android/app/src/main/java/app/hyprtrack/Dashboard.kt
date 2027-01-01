package app.hyprtrack

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val tabs = listOf(TODAY, INSIGHTS, FLOW, APPS, MORE)
private fun tabName(tab: String) = if (tab == APPS) "Activity" else tab

@Composable fun Dashboard(s: State, page: String, widgetPeriod: String? = null, go: (String) -> Unit) = HyprTheme {
    val app = LocalContext.current.tracker
    val prefs = app.prefs
    val preferences = prefVersion()
    var requestedPeriod by rememberSaveable { mutableStateOf(widgetPeriod) }
    val stored = requestedPeriod ?: remember(preferences) { prefs.getString("range", TODAY) ?: TODAY }
    val range = remember(stored, s.today) { ReportRange.selected(stored, s.today) }
    val setup = !prefs.getBoolean("setupComplete", false)
    val onboarding = rememberSaveableStateHolder()
    val wrapped = wrappedAvailable(s, prefs.getBoolean("wrappedPreview", false))
    val current = when {
        page == FOCUS && !s.focusEnabled -> MORE
        page == WRAPPED && !wrapped -> MORE
        page in tabs || page in listOf(FOCUS, WRAPPED, "Connect", "Scan", "Limits") -> page
        else -> TODAY
    }
    LaunchedEffect(s.ready, setup, current, page) {
        if (s.ready && !setup && page != current) go(current)
    }
    var parent by rememberSaveable { mutableStateOf(MORE) }
    val navigate: (String) -> Unit = { destination ->
        if (destination !in tabs) parent = if (current in tabs) current else MORE
        go(destination)
    }
    val back: () -> Unit = { go(if (setup || current in tabs) TODAY else parent) }
    BackHandler(!setup && current != TODAY || current == "Connect" || current == "Scan", back)
    Surface(Modifier.fillMaxSize(), color = base) {
        when {
            !s.ready -> Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading HyprTrack" })
            }
            current == "Connect" || current == "Scan" -> ConnectPage(current == "Scan", back)
            setup -> onboarding.SaveableStateProvider("setup") {
                SetupPage(s, navigate) {
                    prefs.edit().putBoolean("setupComplete", true).apply()
                    go(TODAY)
                }
            }
            current == WRAPPED -> WrappedPage(s, back)
            else -> BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val rail = maxWidth >= 680.dp || maxHeight < 420.dp && maxWidth >= 540.dp
                val scale = LocalDensity.current.fontScale
                val compact = maxWidth < 360.dp * scale
                val wide = maxWidth >= 920.dp && scale < 1.5f
                val pad = if (rail && maxWidth >= 800.dp) 24.dp else 16.dp
                val haptics = LocalHapticFeedback.current
                val selectTab: (String) -> Unit = {
                    if (it != current && prefs.getBoolean("haptics", true))
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    navigate(it)
                }
                Column {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        if (rail) NavigationRail(containerColor = sheet, windowInsets = WindowInsets(0,0,0,0)) {
                            Column(Modifier.verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Gap(8)
                                Mark()
                                Gap(12)
                                for (tab in tabs) {
                                    val active = current == tab
                                    NavigationRailItem(active, { selectTab(tab) },
                                        { Glyph(tab, if (active) accent else hint) },
                                        modifier = Modifier.testTag("tab-$tab"), label = { Text(tabName(tab)) })
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                            Column(Modifier.widthIn(max = if (wide) 1100.dp else 680.dp).fillMaxSize()
                                .padding(horizontal = pad)) {
                                val reports = current in tabs && current != MORE
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (current !in tabs) IconButton(onClick = back) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                                    } else if (!rail && !compact && current == TODAY) Mark(28)
                                    Title(if (current == TODAY) "HyprTrack" else tabName(current),
                                        if (compact) 19 else 22, modifier = Modifier.weight(1f))
                                    if (reports) RangeButton(stored, range, s.today, compact) {
                                        requestedPeriod = null
                                        prefs.edit().putString("range", it).apply()
                                    }
                                    if (s.refreshing) CircularProgressIndicator(
                                        Modifier.padding(13.dp).size(22.dp), strokeWidth = 2.dp)
                                    else IconButton(onClick = { app.scope.launch { app.refresh(force = true) } }) {
                                        Icon(Icons.Default.Refresh, "Refresh report", tint = hint)
                                    }
                                }
                                if (reports) {
                                    // A phone app stays selected while a new date range loads.
                                    // Keep only its id in memory, outside the range subscription.
                                    val phoneApp = remember(current) { mutableStateOf<String?>(null) }
                                    DeviceReport(s, range.from, range.through) { state, days, remote ->
                                        key(current, remote, if (remote) range else null) {
                                            val registry = if (remote) null else LocalSaveableStateRegistry.current
                                            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                                                ReportBody(current, state, days, range, remote, wide, wrapped, phoneApp, navigate)
                                            }
                                        }
                                    }
                                } else key(current) {
                                    var edit by remember { mutableStateOf<String?>(null) }
                                    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding,
                                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        s.problem?.let { item { Note(it, color = accent) } }
                                        item {
                                            when (current) {
                                                FOCUS -> FocusPage(s, wide) { edit = it }
                                                "Limits" -> LimitsPage(s) { edit = it }
                                                else -> SettingsPage(s, navigate)
                                            }
                                        }
                                    }
                                    edit?.let { LimitDialog(s, it) { edit = null } }
                                }
                            }
                        }
                    }
                    if (!rail) NavigationBar(containerColor = sheet, windowInsets = WindowInsets(0,0,0,0)) {
                        for (tab in tabs) {
                            val active = current == tab
                            NavigationBarItem(active, { selectTab(tab) }, { Glyph(tab, if (active) accent else hint) },
                                modifier = Modifier.testTag("tab-$tab"),
                                label = { Text(tabName(tab), fontSize = 11.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis) })
                        }
                    }
                }
            }
        }
    }
}

private val listPadding = PaddingValues(top = 6.dp, bottom = 28.dp)

@Composable private fun ReportBody(
    page: String, s: State, days: List<Day>, range: ReportRange, remote: Boolean,
    wide: Boolean, wrapped: Boolean, phoneApp: MutableState<String?>, go: (String) -> Unit
) {
    val app = LocalContext.current.tracker
    val version = prefVersion()
    val activity = remember(range) { ActivityFilters(app.prefs) }
    val flowFilters = remember(range) { FlowFilters(app.prefs) }
    val list = key(range) { rememberLazyListState() }
    // Desktop and Combined selections belong only to the current live report.
    // A disconnect or a change of peer disposes their selection with its data.
    var detail by if (remote) {
        LaunchedEffect(Unit) { phoneApp.value = null }
        remember { mutableStateOf<String?>(null) }
    } else phoneApp
    val id = detail
    val inspect: (String) -> Unit = { detail = it }
    val devices = LocalDesktopSource.current
    val combined = LocalOverlap.current
    val onTimeline = page == APPS && activity.view == "Timeline"
    val detailDate = when {
        !remote -> null
        onTimeline -> activity.date ?: range.through
        id != null && range.count == 1 && id.startsWith("desktop:") && id != "desktop:#other" -> range.from
        else -> null
    }
    val history = detailDate?.let { selectedTimeline(it) }
    val selectedDay = history?.day
    val report = remember(days, selectedDay) {
        val sorted = days.sortedBy { it.date }
        Report(if (selectedDay == null) sorted else sorted.map { if (it.date == selectedDay.date) selectedDay else it })
    }
    val categories = rememberCategories(report, remote, version)
    val effective = remember(s, history?.labels) {
        if (history == null || history.labels.isEmpty()) s else s.copy(labels = history.labels + s.labels)
    }
    BackHandler(id != null) { detail = null }
    if (id != null) {
        key(id, range) {
            val period = if (onTimeline && selectedDay != null) ReportRange(selectedDay.date, selectedDay.date) else range
            val source = remember(devices, period, report, history) {
                when {
                    devices != null -> Report(devices.appDays(id, period, history))
                    onTimeline && selectedDay != null -> Report(listOf(selectedDay))
                    else -> report
                }
            }
            AppDetail(effective, source, period, id, categories[id], remote, wide, page == FLOW) { detail = null }
        }
        return
    }
    if (remote && page == TODAY && devices?.phone != null && combined != null) {
        CombinedDashboard(s, range, devices, combined, LocalCombinedSeries.current, wide, inspect, go)
        return
    }
    val past = if (!remote && page != APPS) localDays(range.previous, s) else null
    val previous = remember(past, report, range, s.today, page) {
        if (past != null && page != FLOW) range.previousUsage(report.days, past, s.today) else null
    }
    val priorNote = remember(past, previous, range) {
        if (previous == null && !past.isNullOrEmpty()) {
            val observed = past.filter { it.hasUsageReading }
            if (observed.isNotEmpty()) "${range.previous.label} · ${duration(observed.sumOf { it.total })} recorded on " +
                "${observed.size} of ${range.count} days. Coverage differs." else null
        } else null
    }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = listPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!remote) {
            s.problem?.let { item { Note(it, color = MaterialTheme.colorScheme.error) } }
            if (!s.allowed) item { AccessCard() }
        }
        when (page) {
            TODAY -> {
                item { key(range) { Overview(s, report, range, previous, priorNote, categories, remote, wide, inspect, go) } }
                item { DashboardStats(s, report, range, categories, remote, wide, go) }
            }
            INSIGHTS -> item { key(range) { Insights(s, report, range, previous, priorNote, categories, remote, wide, inspect) } }
            APPS -> applications(effective, report, range, categories, activity, remote, inspect, history, combined)
            FLOW -> dataflow(s, report, range, past, flowFilters, remote, wide, inspect)
        }
        if (wrapped && !remote && page in listOf(TODAY, INSIGHTS)) item { WrappedLink { go(WRAPPED) } }
        if (!remote) item {
            val kind = when (page) {
                TODAY -> WidgetKind.Screen
                APPS -> WidgetKind.Apps
                FLOW -> WidgetKind.Network
                else -> WidgetKind.Week
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AddWidgetButton(kind) }
        }
    }
}

// New keys get an empty state immediately. Never display the old range during a read.
@Composable internal fun localDays(range: ReportRange, s: State): List<Day>? {
    val app = LocalContext.current.tracker
    val revision = remember(s.days) { Any() }
    return key(range, s.updated, revision) {
        val result by produceState<List<Day>?>(null) {
            value = try {
                withContext(Dispatchers.IO) { app.range(range.from, range.through).sortedBy { it.date } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        result
    }
}

@Composable private fun RangeButton(
    key: String, range: ReportRange, today: LocalDate, compact: Boolean, select: (String) -> Unit
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val label = if (key in rangeOptions) key else "Custom"
    TextButton(onClick = { choosing = true }, contentPadding = PaddingValues(horizontal = 6.dp),
        modifier = Modifier.semantics {
            contentDescription = "Choose date range"
            stateDescription = range.label
            if (compact) text = AnnotatedString(label)
        }) {
        if (compact) Icon(Icons.Default.DateRange, null)
        else {
            Text(label, fontSize = 14.sp)
            Icon(Icons.Default.ArrowDropDown, null)
        }
    }
    if (!choosing) return
    val close = { choosing = false }
    val apply: (String) -> Unit = { close(); select(it) }
    var custom by rememberSaveable { mutableStateOf(false) }
    // The scrolling Material range calendar stalls on Android 11 and 12.
    // Use Android's single-date picker for each endpoint on older phones.
    // Narrow windows also need those controls so all seven columns fit.
    val separateDates = compact || Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = !custom || separateDates)) {
        when {
            !custom -> DatePanel("Date range", close) {
                rangeOptions.forEach { option ->
                    val active = option == key || option == rangeOptions.last() && label == "Custom"
                    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) {
                        if (option == rangeOptions.last()) custom = true else apply(option)
                    }.heightIn(min = 48.dp).semantics { selected = active },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = active, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(option)
                    }
                }
            }
            separateDates -> CompactDates(range, today, close, apply)
            else -> CustomDates(range, today, close, apply)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable private fun DatePanel(
    title: String, close: () -> Unit, apply: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit
) {
    Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
        Column(Modifier.widthIn(min = 280.dp, max = 512.dp).padding(20.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Title(title)
                Spacer(Modifier.height(12.dp))
                content()
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = close) { Text("Cancel") }
                if (apply != null) Button(onClick = apply) { Text("Apply dates") }
            }
        }
    }
}

// The full Material calendar needs seven columns. Keep both dates and
// actions reachable on narrow displays and at large text scales.
@Composable private fun CompactDates(
    range: ReportRange, today: LocalDate, close: () -> Unit, select: (String) -> Unit
) {
    val context = LocalContext.current
    var from by rememberSaveable { mutableStateOf(range.from.toString()) }
    var through by rememberSaveable { mutableStateOf(range.through.toString()) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val start = LocalDate.parse(from)
    val end = LocalDate.parse(through)
    DatePanel("Custom date range", close, { select("$from/$through") }) {
        for ((name, value) in listOf("From" to start, "Through" to end)) {
            TextButton(onClick = { editing = name }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Note(name)
                    Text(ReportRange(value, value).label)
                }
            }
        }
    }
    editing?.let { field ->
        DisposableEffect(field, context, today) {
            val first = field == "From"
            val date = if (first) start else end
            val zone = java.time.ZoneId.systemDefault()
            val dialog = android.app.DatePickerDialog(context, { _, y, m, d ->
                val value = LocalDate.of(y, m + 1, d)
                if (first) {
                    from = value.toString()
                    if (value > end) through = from
                } else {
                    through = value.toString()
                    if (value < start) from = through
                }
            }, date.year, date.monthValue - 1, date.dayOfMonth)
            dialog.datePicker.minDate = LocalDate.of(1970, 1, 1).start(zone)
            dialog.datePicker.maxDate = today.start(zone)
            dialog.setOnDismissListener { editing = null }
            dialog.show()
            onDispose {
                dialog.setOnDismissListener(null)
                dialog.dismiss()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun CustomDates(
    range: ReportRange, today: LocalDate, close: () -> Unit, select: (String) -> Unit
) {
    // Material date picker times are UTC calendar dates, even in non-UTC locales.
    val available = remember(today) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.start(ZoneOffset.UTC)
        }
    }
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = range.from.start(ZoneOffset.UTC),
        initialSelectedEndDateMillis = range.through.start(ZoneOffset.UTC),
        yearRange = 1970..today.year, selectableDates = available
    )
    Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = close) { Text("Cancel") }
                val start = state.selectedStartDateMillis
                val end = state.selectedEndDateMillis
                Button(enabled = start != null && end != null, onClick = {
                    fun date(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
                    if (start != null && end != null) select("${date(start)}/${date(end)}")
                }) { Text("Apply dates") }
            }
            DateRangePicker(state = state, modifier = Modifier.weight(1f), title = null)
        }
    }
}

@Composable fun Split(wide: Boolean, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) { first() }
        Column(Modifier.weight(1f)) { second() }
    } else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { first(); second() }
}
