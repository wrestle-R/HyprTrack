package app.hyprtrack

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter

val tabs = listOf(TODAY,INSIGHTS,FLOW,FOCUS,MORE)
fun android.content.Context.askUsage() {
    launchSafely(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,Uri.parse("package:$packageName")),
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
}

@Composable fun Dashboard(s: State, page: String, go: (String) -> Unit) = HyprTheme {
    val app = LocalContext.current.tracker
    var skipped by rememberSaveable { mutableStateOf(app.prefs.getBoolean("intro",false)) }
    var selected by rememberSaveable { mutableStateOf(1) }
    var edit by rememberSaveable { mutableStateOf<String?>(null) }
    val report = remember(s.days,s.today,selected) {
        Report(List(selected) { i ->
            val d = s.today.minusDays((selected - i - 1).toLong())
            s.days.find { it.date == d } ?: Day(d)
        })
    }
    val navigate: (String) -> Unit = { destination ->
        if (destination==TODAY) selected=1
        go(destination)
    }
    BackHandler(page != TODAY) { go(if (page == WRAPPED) MORE else TODAY) }
    Surface(Modifier.fillMaxSize(),color=base) {
        when {
            !s.ready -> Box(contentAlignment=Alignment.Center) { CircularProgressIndicator() }
            !s.allowed && !skipped && page != FOCUS -> Intro {
                skipped=true
                app.prefs.edit().putBoolean("intro", true).apply()
                go(FOCUS)
            }
            page==WRAPPED -> WrappedPage(s) { go(MORE) }
            else -> BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val rail = maxWidth >= 680.dp
                val wide = maxWidth >= 920.dp
                Column {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        if (rail) NavigationRail(containerColor=sheet) {
                            Gap(8);Mark(); Gap(18)
                            tabs.forEach { tab ->
                                val chosen = page == tab || (page == APPS && tab == TODAY)
                                NavigationRailItem(chosen,{navigate(tab)},
                                    {Glyph(tab,if (chosen) accent else hint)},label={Text(tab)})
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight(),horizontalAlignment=Alignment.CenterHorizontally) {
                            Row(Modifier.widthIn(max=1100.dp).fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),
                                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                if (page==APPS) IconButton(onClick={go(TODAY)}) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack,"Back to summary")
                                } else if (!rail) Mark()
                                Title(if (page==TODAY) "HyprTrack" else page,24,modifier=Modifier.weight(1f))
                                if (s.refreshing) CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp),strokeWidth=2.dp)
                                else IconButton(onClick={app.scope.launch { app.refresh(force=true) }}) {
                                    Icon(Icons.Default.Refresh,"Refresh report",tint=hint)
                                }
                            }
                            key(page) {
                                val pad = if (rail) 24.dp else 16.dp
                                LazyColumn(Modifier.widthIn(max=if(wide) 1100.dp else 680.dp).fillMaxWidth(),
                                    verticalArrangement=Arrangement.spacedBy(14.dp),
                                    contentPadding=PaddingValues(start=pad,end=pad,top=4.dp,bottom=28.dp)) {
                                    if (s.problem!=null) item { Note(s.problem,color=accent) }
                                    if (!s.allowed && page !in listOf(FOCUS,MORE)) item { AccessCard() }
                                    if (s.allowed || s.days.isNotEmpty() || page in listOf(FOCUS,MORE)) {
                                        if (page in listOf(TODAY, INSIGHTS, FLOW, APPS)) item {
                                            Period(selected) { selected=it }
                                        }
                                        when(page) {
                                            TODAY -> {
                                                item {
                                                    Split(wide, {
                                                        Overview(report,s,selected)
                                                    }, {
                                                        Panel {
                                                            Header("Top apps","All apps") { go(APPS) }
                                                            if (report.apps.isEmpty()) Note("Use an app for a while, then refresh to see it here.")
                                                            report.apps.take(5).forEach { (id,ms) ->
                                                                AppRow(s.label(id),id,duration(ms),ms.toFloat()/report.total,
                                                                    s.limits[id]?.let {"Daily limit · $it min"}) { edit=id }
                                                            }
                                                        }
                                                    })
                                                }
                                                item { SummaryLinks(s,report,go) }
                                                item { WrappedLink { go(WRAPPED) } }
                                            }
                                            INSIGHTS -> {
                                                item { Insights(report,wide) }
                                                item { WrappedLink { go(WRAPPED) } }
                                            }
                                            APPS -> applications(s,report) { edit=it }
                                            FLOW -> dataflow(s,report)
                                            FOCUS -> item { FocusPage(s,wide) { edit=it } }
                                            MORE -> item { SettingsPage(s,go) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!rail) NavigationBar(containerColor=sheet,windowInsets=WindowInsets(0,0,0,0)) {
                        tabs.forEach { tab ->
                            val chosen = page==tab || (page==APPS && tab==TODAY)
                            NavigationBarItem(chosen,{navigate(tab)},
                                {Glyph(tab,if(chosen) accent else hint)},
                                label={Text(tab,fontSize=11.sp,maxLines=1)})
                        }
                    }
                }
            }
        }
        edit?.let { id -> LimitDialog(s,id) { edit=null } }
    }
}

@Composable fun Intro(skip: () -> Unit) {
    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize().safeDrawingPadding(),contentAlignment=Alignment.Center) {
        Column(Modifier.widthIn(max=510.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(26.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Mark(38);Title("HyprTrack",23)
            }
            Gap(42)
            Title("Where did the\nday go?",46)
            Gap()
            Text("See your screen time by app and hour, set daily limits and make room for focus.",color=hint)
            Gap(28)
            Panel {
                Row(horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.Bottom,
                    modifier=Modifier.fillMaxWidth().height(76.dp)) {
                    listOf(6,9,6,4,5,5,8,13,29,40,61,49,26,36,53,66,45,20,13,26,41,30,13,8).forEachIndexed { i,h ->
                        Box(Modifier.weight(1f).height(h.dp).background(if(i in 8..16) accent else accent.copy(alpha=.34f), RoundedCornerShape(3.dp)))
                    }
                }
                Gap(18);Title("Usage Access",20);Gap(5)
                Note("Android shares app names, activity times and available data totals. HyprTrack keeps them on this device.")
                Gap(12)
                Note("In Settings, select HyprTrack and turn on usage access. Return here to see your report.")
            }
            Gap(20)
            Button(onClick={ctx.askUsage()},modifier=Modifier.fillMaxWidth().heightIn(min=54.dp)) { Text("Allow Usage Access") }
            TextButton(onClick=skip,modifier=Modifier.fillMaxWidth()) { Text("Use focus without access") }
            Gap(8); Note("No account, ads or internet connection required.")
        }
    }
}

@Composable fun AccessCard() {
    val context = LocalContext.current
    Panel {
        Title("Tracking is off",20)
        Note("Turn on Usage Access for new reports. Any saved totals stay on this device.")
        Gap()
        Button(onClick={context.askUsage()}) { Text("Allow Usage Access") }
    }
}

@Composable fun Split(wide: Boolean, first: @Composable ()->Unit, second: @Composable ()->Unit) {
    if (wide) Row(horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)){first()}
        Column(Modifier.weight(1f)){second()}
    } else Column(verticalArrangement=Arrangement.spacedBy(14.dp)) { first(); second() }
}

@Composable fun Period(days: Int, select: (Int)->Unit) {
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(divider.copy(alpha=.53f)).padding(4.dp)) {
        listOf(1,7,30).forEach { n ->
            val chosen = n == days
            Box(Modifier.weight(1f).clip(CircleShape).background(if(chosen) sheet else Color.Transparent)
                .clickable(role=Role.RadioButton) {select(n)}.semantics { selected=chosen }.heightIn(min=43.dp),
                contentAlignment=Alignment.Center) {
                Text(if (n==1) "Today" else "$n days", color=if(chosen) accent else hint,
                    fontWeight=FontWeight.SemiBold, fontSize=14.sp)
            }
        }
    }
}

fun LocalDate.shortName() = format(DateTimeFormatter.ofPattern("EEE, d MMM"))
