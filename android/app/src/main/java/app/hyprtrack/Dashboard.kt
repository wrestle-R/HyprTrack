package app.hyprtrack

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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

private val tabs = listOf(TODAY, INSIGHTS, FLOW, MORE)
private val tabPairs = tabs.chunked(2)
private val reports = listOf(TODAY, INSIGHTS, FLOW, APPS)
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
    val settings = rememberSaveableStateHolder()
    val wrapped = wrappedAvailable(s, prefs.getBoolean("wrappedPreview", false))
    val current = when {
        page == FOCUS && !s.focusEnabled -> MORE
        page == WRAPPED && !wrapped -> MORE
        page in tabs || page in listOf(APPS, FOCUS, WRAPPED, "Connect", "Connection", "Scan", "Limits") -> page
        else -> TODAY
    }
    LaunchedEffect(s.ready, setup, current, page) {
        if (s.ready && !setup && page != current) go(current)
    }
    // A Top apps widget opens Activity directly, without a preceding tab click.
    var parent by rememberSaveable { mutableStateOf(if (page == APPS) TODAY else MORE) }
    val selectedTab = if (current in tabs) current else parent
    val navigate: (String) -> Unit = { destination ->
        if (destination !in tabs) parent = if (current in tabs) current else MORE
        go(destination)
    }
    val back: () -> Unit = { go(if (setup || current in tabs) TODAY else parent) }
    val connecting = current == "Connect" || current == "Scan" || current == "Connection"
    BackHandler(!setup && current != TODAY || connecting, back)
    Surface(Modifier.fillMaxSize(), color = base) {
        when {
            !s.ready && (setup || current !in reports) -> Box(
                Modifier.safeDrawingPadding().padding(16.dp)
            ) { ReportPending() }
            connecting -> ConnectPage(current == "Scan", back, preferences = current == "Connection")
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
                val compactPicker = compact || maxHeight < 275.dp * scale ||
                    (current == APPS && maxWidth < 400.dp * scale)
                val pad = if (rail && maxWidth >= 800.dp) 24.dp else 16.dp
                val haptics = LocalHapticFeedback.current
                val selectTab: (String) -> Unit = {
                    if (it != current && prefs.getBoolean("haptics", true))
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    if (it != current) settings.removeState(MORE)
                    navigate(it)
                }
                Column {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        if (rail) DashboardNavigation(true, selectedTab, selectTab)
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                            Column(Modifier.widthIn(max = if (wide) 1100.dp else 680.dp).fillMaxSize()
                                .padding(horizontal = pad)) {
                                val showingDetail = remember(current) { mutableStateOf(false) }
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (current !in tabs && !showingDetail.value) IconButton(onClick = back) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                                    } else if (!rail && !compact && current == TODAY) Mark(28)
                                    Title(if (current == TODAY) "HyprTrack" else tabName(current),
                                        if (compact) 19 else 22, modifier = Modifier.weight(1f))
                                    if (current in reports) RangeButton(stored, range, s.today, compactPicker) {
                                        requestedPeriod = null
                                        prefs.edit().putString("range", it).apply()
                                    }
                                    if (current in reports && s.refreshing) CircularProgressIndicator(
                                        Modifier.padding(13.dp).size(22.dp), strokeWidth = 2.dp)
                                    else if (current in reports) IconButton(onClick = { app.scope.launch { app.refresh(force = true) } }) {
                                        Icon(Icons.Default.Refresh, "Refresh report", tint = hint)
                                    }
                                }
                                if (!s.ready) ReportPending()
                                else if (current in reports) {
                                    // A phone app stays selected while a new date range loads.
                                    // Keep only its id in memory, outside the range subscription.
                                    val phoneApp = remember(current) { mutableStateOf<String?>(null) }
                                    DeviceReport(s, range.from, range.through) { state, days, remote ->
                                        val registry = if (remote) null else LocalSaveableStateRegistry.current
                                        CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                                            // Return to the same place in Today after browsing All apps.
                                            // Keep that position inside the active source and range.
                                            val overview = if (current == TODAY || current == APPS)
                                                key(range) { rememberLazyListState() } else null
                                            key(current, remote, if (remote) range else null) {
                                                ReportBody(current, state, days, range, remote, wide, wrapped,
                                                    phoneApp, showingDetail, overview, navigate)
                                            }
                                        }
                                    }
                                } else if (current == MORE) {
                                    settings.SaveableStateProvider(MORE) { SettingsPage(s, navigate) }
                                } else key(current) {
                                    var edit by remember { mutableStateOf<String?>(null) }
                                    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding,
                                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                        s.problem?.let { item { Note(it, color = accent) } }
                                        item {
                                            if (current == FOCUS) FocusPage(s, wide) { edit = it }
                                            else LimitsPage(s) { edit = it }
                                        }
                                    }
                                    edit?.let { LimitDialog(s, it) { edit = null } }
                                }
                            }
                        }
                    }
                    if (!rail) DashboardNavigation(false, selectedTab, selectTab)
                }
            }
        }
    }
}

@Composable internal fun DashboardNavigation(rail: Boolean, selected: String, select: (String) -> Unit) {
    val scale = LocalDensity.current.fontScale
    if (rail) {
        BoxWithConstraints(Modifier.width((76.dp * scale).coerceIn(88.dp, 144.dp)).fillMaxHeight()) {
            val short = maxHeight < 384.dp * scale.coerceAtLeast(1f)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).selectableGroup(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = if (short) Arrangement.Center else Arrangement.spacedBy(8.dp)) {
                if (!short) {
                    Gap(8)
                    Mark()
                    Gap(4)
                }
                for (tab in tabs) {
                    DashboardTab(tab, selected == tab, select, Modifier.fillMaxWidth(), short)
                }
            }
        }
        VerticalDivider(color = divider)
    } else {
        // The longest label takes just over 51 dp in Outfit at normal size.
        // Keep the user's text size and move the icons beside their labels
        // when four columns would split a word.
        val dock = RoundedCornerShape(28.dp)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp).selectableGroup()) {
            if (maxWidth < 55.dp * tabs.size * scale + 30.dp) {
                // Give the two-column layout the entire width at large type.
                Column {
                    for (pair in tabPairs) Row(Modifier.fillMaxWidth()) {
                        for (tab in pair) DashboardTab(tab, selected == tab, select, Modifier.weight(1f), beside = true)
                    }
                }
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                .clip(dock).background(sheet).border(1.dp, divider, dock).padding(5.dp)) {
                for (tab in tabs) DashboardTab(tab, selected == tab, select, Modifier.weight(1f))
            }
        }
    }
}

@Composable private fun DashboardTab(
    tab: String, active: Boolean, select: (String) -> Unit, modifier: Modifier,
    short: Boolean = false, beside: Boolean = false
) {
    val color = if (active) MaterialTheme.colorScheme.onPrimary else hint
    val highlight = if (active) accent else Color.Transparent
    val labelWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
    val target = modifier.testTag("tab-$tab").clip(RoundedCornerShape(23.dp)).background(highlight)
        .selectable(active, role = Role.Tab) { select(tab) }
    if (beside) {
        Row(target.heightIn(min = 52.dp).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Glyph(tab, color, 20)
            Text(tab, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                color = color, fontWeight = labelWeight, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Column(target
        .heightIn(min = if (short) 52.dp else 62.dp)
        .padding(vertical = if (short) 2.dp else 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = if (short) Arrangement.Center else Arrangement.Top) {
        Box(Modifier.size(42.dp, 25.dp),
            contentAlignment = Alignment.Center) {
            Glyph(tab, color)
        }
        Gap(3)
        Text(tab, Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelMedium, color = color,
            fontWeight = labelWeight, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private val listPadding = PaddingValues(top = 6.dp, bottom = 28.dp)

// A new report has no values until its own source and date range have loaded.
// Always show a static status, including when animations are disabled.
@Composable internal fun ReportPending() {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(listPadding)) {
        Panel {
            Note("Loading report…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Gap()
            Spacer(Modifier.fillMaxWidth(.38f).height(30.dp).background(divider, MaterialTheme.shapes.small))
            Gap(16)
            Spacer(Modifier.fillMaxWidth().height(96.dp).background(base, MaterialTheme.shapes.medium))
        }
    }
}

@Composable internal fun ReportBody(
    page: String, s: State, days: List<Day>, range: ReportRange, remote: Boolean,
    wide: Boolean, wrapped: Boolean, phoneApp: MutableState<String?>,
    showingDetail: MutableState<Boolean>? = null, overview: LazyListState? = null, go: (String) -> Unit
) {
    val app = LocalContext.current.tracker
    val version = prefVersion()
    val activity = remember(range) { ActivityFilters(app.prefs) }
    val flowFilters = remember(range) { FlowFilters(app.prefs) }
    val list = if (page == TODAY && overview != null) overview else key(range) { rememberLazyListState() }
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
    val selectedInterval = remember(range, LocalCombinedSeries.current != null) { mutableIntStateOf(-1) }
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
        // AppDetail owns Back while visible, including in a live peer report.
        if (page == APPS && showingDetail != null) DisposableEffect(showingDetail) {
            showingDetail.value = true
            onDispose { showingDetail.value = false }
        }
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
        CombinedDashboard(s, range, devices, combined, LocalCombinedSeries.current, wide, inspect, go,
            list = list, selection = selectedInterval)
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
    val hasUsage = report.days.any { it.hasUsageReading }
    val saved = hasUsage || report.days.any { it.hasTraffic || it.focusMs > 0 }
    val denied = !remote && !s.allowed
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The outer column has already taken the app bar, source picker and navigation insets.
        val plotHeight = (maxHeight - 180.dp * LocalDensity.current.fontScale).coerceIn(76.dp, 136.dp)
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = listPadding,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!remote) {
                s.problem?.let { item { Note(it, color = MaterialTheme.colorScheme.error) } }
                if (denied) item { AccessCard(range, saved) }
            }
            when (page) {
                TODAY -> {
                    if (!denied || hasUsage) item {
                        key(range) { Overview(s, report, range, previous, priorNote, categories, remote, wide, inspect, go, plotHeight) }
                    } else item { ActivityEntry { go(APPS) } }
                    item { DashboardStats(s, report, range, categories, remote, wide, go) }
                }
                INSIGHTS -> if (!denied || hasUsage) item {
                    key(range) { Insights(s, report, range, previous, priorNote, remote, wide) }
                }
                APPS -> applications(effective, report, range, categories, activity, remote, inspect, history, combined)
                FLOW -> dataflow(s, report, range, past, flowFilters, remote, wide, inspect)
            }
            if (wrapped && !remote && page in listOf(TODAY, INSIGHTS)) item { WrappedLink { go(WRAPPED) } }
            if (!remote && s.allowed && page == APPS && activity.view == "Apps") item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AddWidgetButton(WidgetKind.Apps) }
            }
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
            else -> CustomDates(range, today, separateDates, close, apply)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable private fun DatePanel(
    title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit
) {
    Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
        Column(Modifier.widthIn(min = 280.dp, max = 512.dp).padding(20.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Title(title)
                Spacer(Modifier.height(12.dp))
                content()
            }
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = close, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
        }
    }
}

// Calendar milliseconds always represent the UTC date, irrespective of the
// phone's time zone. Native DatePickerDialog, by contrast, uses local midnight.
private fun Long.pickerDate() = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable internal fun CustomDates(
    range: ReportRange, today: LocalDate, compact: Boolean, close: () -> Unit, select: (String) -> Unit
) {
    val available = remember(today) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.start(ZoneOffset.UTC)
        }
    }
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = range.from.start(ZoneOffset.UTC),
        initialSelectedEndDateMillis = range.through.start(ZoneOffset.UTC),
        initialDisplayedMonthMillis = range.firstCalendarMonth.start(ZoneOffset.UTC),
        yearRange = 1970..today.year, selectableDates = available
    )
    var typing by rememberSaveable { mutableStateOf(false) }
    var from by rememberSaveable { mutableStateOf("") }
    var through by rememberSaveable { mutableStateOf("") }
    val start = state.selectedStartDateMillis?.pickerDate()
    val end = state.selectedEndDateMillis?.pickerDate()
    val draft = if (typing) ReportRange.custom(from, through, today)
        else if (start != null && end != null && end <= today) ReportRange(start, end) else null
    val summary = draft?.label ?: when {
        typing -> "Enter two valid dates"
        start != null -> "From ${start.shortName()} · Select an end date"
        else -> "Select a start date"
    }
    fun toggleMode() {
        if (!typing) {
            from = start?.toString().orEmpty()
            through = end?.toString().orEmpty()
        } else if (draft != null) {
            state.setSelection(draft.from.start(ZoneOffset.UTC), draft.through.start(ZoneOffset.UTC))
            state.displayedMonthMillis = draft.firstCalendarMonth.start(ZoneOffset.UTC)
        }
        typing = !typing
    }
    val calendar = !compact && !typing
    Surface(if (compact) Modifier.widthIn(max = 512.dp) else Modifier.fillMaxSize().safeDrawingPadding(),
        shape = if (compact) AlertDialogDefaults.shape else androidx.compose.ui.graphics.RectangleShape) {
        Column(Modifier.imePadding()) {
            val actions: @Composable () -> Unit = {
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = close) { Text("Cancel") }
                    Button(enabled = draft != null, onClick = {
                        if (draft != null) select("${draft.from}/${draft.through}")
                    }) { Text("Apply dates") }
                }
            }
            if (calendar) actions()
            Column(if (calendar) Modifier else Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Title(summary, 19, modifier = Modifier.padding(vertical = 12.dp).padding(end = 8.dp))
                    TextButton(onClick = ::toggleMode) {
                        Text(if (!typing) "Enter dates" else if (draft == null) "Discard edits" else "Calendar")
                    }
                }
                if (typing) DateFields(from, through, today, { from = it }, { through = it })
                else if (compact) CompactDates(start, end, today) { first, last ->
                    state.setSelection(first.start(ZoneOffset.UTC), last?.start(ZoneOffset.UTC))
                    state.displayedMonthMillis = ReportRange(first, last ?: first).firstCalendarMonth.start(ZoneOffset.UTC)
                }
                if (!calendar) actions()
            }
            if (calendar) DateRangePicker(state = state, modifier = Modifier.weight(1f),
                title = null, headline = null, showModeToggle = false)
        }
    }
}

@Composable private fun DateFields(
    from: String, through: String, today: LocalDate, changeFrom: (String) -> Unit, changeThrough: (String) -> Unit
) {
    val focus = LocalFocusManager.current
    val start = from.reportDate()
    val end = through.reportDate()
    val reversed = start != null && end != null && end < start
    @Composable fun field(label: String, raw: String, first: Boolean, modifier: Modifier) {
        val parsed = if (first) start else end
        val error = when {
            parsed == null && raw.length >= 10 -> "Enter a valid date"
            parsed != null && parsed.year < 1970 -> "Choose 1970 or later"
            parsed != null && parsed > today -> "Choose today or earlier"
            !first && reversed -> "End date precedes start date"
            else -> null
        }
        OutlinedTextField(raw, { value ->
            if (value.length <= 32) {
                if (first) changeFrom(value) else changeThrough(value)
            }
        }, modifier,
            label = { Text(label) }, singleLine = true, isError = error != null,
            supportingText = { Text(error ?: "YYYY-MM-DD") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii,
                imeAction = if (first) ImeAction.Next else ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (maxWidth < 320.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                field("Start date", from, true, Modifier.fillMaxWidth())
                field("End date", through, false, Modifier.fillMaxWidth())
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            field("Start date", from, true, Modifier.weight(1f))
            field("End date", through, false, Modifier.weight(1f))
        }
    }
}

@Composable private fun CompactDates(
    start: LocalDate?, end: LocalDate?, today: LocalDate, change: (LocalDate, LocalDate?) -> Unit
) {
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    for ((name, value) in listOf("From" to start, "Through" to end)) {
        TextButton(onClick = { editing = name }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Note(name)
                Text(if (value != null) ReportRange(value, value).label else "Choose a date")
            }
        }
    }
    editing?.let { field ->
        DisposableEffect(field, context, today) {
            val first = field == "From"
            val date = (if (first) start else end) ?: start ?: today
            val zone = java.time.ZoneId.systemDefault()
            val dialog = android.app.DatePickerDialog(context, { _, y, m, d ->
                val value = LocalDate.of(y, m + 1, d)
                if (first) change(value, end?.takeIf { it >= value })
                else change(start?.takeIf { it <= value } ?: value, value)
            }, date.year, date.monthValue - 1, date.dayOfMonth)
            dialog.datePicker.minDate = (if (!first && start != null) start else LocalDate.of(1970, 1, 1)).start(zone)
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

@Composable fun Split(wide: Boolean, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) { first() }
        Column(Modifier.weight(1f)) { second() }
    } else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { first(); second() }
}
