package app.hyprtrack

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable fun SetupPage(s: State, go: (String) -> Unit, finish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(step > 0) { step-- }
    val steps = rememberSaveableStateHolder()
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        val pad = if (maxWidth < 360.dp) 16.dp else 24.dp
        val viewport = maxHeight
        val stacked = maxWidth - pad * 2 < 230.dp * LocalDensity.current.fontScale
        steps.SaveableStateProvider(step) {
            // Save the offset per step, but never reuse the previous step's
            // scrolling layer. Its pixels can survive a semantics-only change.
            val scroll = rememberScrollState()
            key(step) {
                // One scroll range, including Back and both pairing actions. On a tall screen
                // the extra space centers the instructions and places the actions at the foot.
                Layout(modifier = Modifier.widthIn(max = 568.dp).fillMaxWidth().verticalScroll(scroll)
                    .heightIn(min = viewport).padding(horizontal = pad, vertical = 10.dp), content = {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (step > 0) IconButton(onClick = { step-- }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Previous step")
                        } else Mark(36)
                        if (stacked) {
                            Column(Modifier.weight(1f)) {
                                Title("HyprTrack", 21)
                                Note("Step ${step + 1} of 4")
                            }
                        } else {
                            Title("HyprTrack", 23, modifier = Modifier.weight(1f))
                            Note("${step + 1} / 4", Modifier.clearAndSetSemantics { contentDescription = "Step ${step + 1} of 4" })
                        }
                    }
                    Box { if (step == 0) WelcomeArt() }
                    Column(Modifier.fillMaxWidth()) {
                        when (step) {
                            0 -> Welcome()
                            1 -> {
                                SetupTitle("Choose what to allow")
                                Gap(8)
                                Text("Both permissions are optional. You can change them later in Settings.", color = hint)
                                Gap(20)
                                UsagePermission(s)
                                Gap(16)
                                HorizontalDivider(color = divider)
                                Gap(16)
                                NotificationPermission()
                                Gap(12)
                                Note("Android schedules updates in the background. You can keep battery optimization on.")
                            }
                            2 -> PairingIntro()
                            else -> SetupPreferences(s)
                        }
                    }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val action = Modifier.fillMaxWidth().heightIn(min = 54.dp)
                        Button(onClick = {
                            when (step) {
                                2 -> {
                                    // Preserve the preferences step while Connect handles camera access.
                                    step = 3
                                    go("Scan")
                                }
                                3 -> {
                                    for (page in 0..3) steps.removeState(page)
                                    step = 0
                                    finish()
                                }
                                else -> step++
                            }
                        }, modifier = action, shape = RoundedCornerShape(16.dp)) {
                            Text(when (step) {
                                0 -> "Get started"
                                1 -> "Continue"
                                2 -> "Scan desktop QR code"
                                else -> "Finish setup"
                            })
                        }
                        if (step == 2) OutlinedButton(onClick = { step++ }, modifier = action,
                            shape = RoundedCornerShape(16.dp)) { Text("Skip for now") }
                    }
                }) { parts, constraints ->
                    val natural = constraints.copy(minHeight = 0)
                    val header = parts[0].measure(natural)
                    val body = parts[2].measure(natural)
                    val actions = parts[3].measure(natural)
                    val gap = 18.dp.roundToPx()
                    val artGap = if (step == 0) 12.dp.roundToPx() else 0
                    val fixed = header.height + body.height + actions.height + 2 * gap + artGap
                    val artHeight = (constraints.minHeight - fixed).coerceIn(44.dp.roundToPx(), 108.dp.roundToPx())
                    val art = parts[1].measure(natural.copy(maxHeight = artHeight))
                    val height = maxOf(constraints.minHeight, fixed + art.height)
                    val y = header.height + gap + (height - fixed - art.height) / 2
                    layout(constraints.maxWidth, height) {
                        header.placeRelative(0, 0)
                        art.placeRelative(0, y)
                        body.placeRelative(0, y + art.height + artGap)
                        actions.placeRelative(0, height - actions.height)
                    }
                }
            }
        }
    }
}

@Composable private fun SetupTitle(label: String, size: Int = 30) =
    Title(label, size, modifier = Modifier.semantics { heading() })

@Composable private fun WelcomeArt() {
    val prefs = LocalContext.current.tracker.prefs
    val animate = !prefs.getBoolean("reduceMotion", false) && ValueAnimator.areAnimatorsEnabled()
    val trace = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) {
        if (animate) trace.animateTo(1f, tween(850)) else trace.snapTo(1f)
    }
    val signal = accent
    val bars = ink
    val stroke = divider
    Canvas(Modifier.fillMaxWidth().height(108.dp)) {
        val u = size.height / 108f
        val middle = size.width / 2
        val y = size.height / 2
        for (i in -18..18) {
            val x = middle + i * 12 * u
            if (x in 0f..size.width && (i < -4 || i > 4)) {
                val h = if (i % 4 == 0) 15f * u else 8f * u
                drawLine(stroke, Offset(x, y - h), Offset(x, y + h), 2 * u, StrokeCap.Round)
            }
        }
        for (x in listOf(middle - 21*u, middle + 21*u)) {
            drawLine(bars, Offset(x, y - 29*u), Offset(x, y + 29*u), 7*u, StrokeCap.Round)
        }
        val pulse = Path().apply {
            moveTo(0f, y)
            lineTo(middle - 10*u, y)
            lineTo(middle - 3*u, y - 16*u)
            lineTo(middle + 7*u, y + 16*u)
            lineTo(middle + 14*u, y)
            lineTo(size.width, y)
        }
        val length = PathMeasure().apply { setPath(pulse, false) }
        val drawn = Path()
        length.getSegment(0f, length.length * trace.value, drawn, true)
        drawPath(drawn, signal, style = Stroke(5*u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable private fun Welcome() {
    SetupTitle("Where did the day go?", 36)
    Gap(10)
    Text("See how much time you spend in each app, when you pick up your phone and how much data you use.", color = hint)
    Gap(30)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Filled.Lock, null, Modifier.size(21.dp), tint = accent)
        Column {
            Text("Your history stays on your devices", style = MaterialTheme.typography.titleMedium)
            Gap(5)
            Note("HyprTrack works offline. You can pair a desktop to view its reports or use this device on its own.")
        }
    }
}

@Composable private fun PairingIntro() {
    SetupTitle("Connect your desktop")
    Gap(10)
    Text("See your laptop's activity alongside this device. Each device keeps its own history.", color = hint)
    Gap(22)
    Column(Modifier.fillMaxWidth().background(sheet, RoundedCornerShape(16.dp)).padding(18.dp)) {
        Text("On your computer", style = MaterialTheme.typography.titleMedium)
        Gap(4)
        Note("Open HyprTrack Connect and show the pairing code. Scan it here, then check the device name before you confirm.")
        Gap(16)
        Text("On this device", style = MaterialTheme.typography.titleMedium)
        Gap(4)
        Note("The scanner needs camera access. Connect uses the network to request reports while both devices are available.")
    }
    Gap(16)
    Note("Paired devices can view reports while your laptop is locked. Android may pause background connections.")
    Gap(8)
    Note("You can pair later in Settings under Connected devices.")
}

@Composable private fun SetupPreferences(s: State) {
    val app = LocalContext.current.tracker
    prefVersion()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    SetupTitle("Make it yours")
    Gap(6)
    Note("These choices apply to this device. You can change them in Settings.")
    Gap(18)
    SettingAction("Appearance", app.themeName()) { open = "Appearance" }
    HorizontalDivider(color = divider)
    SettingAction("Application exclusions", exclusionSummary(s)) { open = "apps" }
    HorizontalDivider(color = divider)
    GoalSettings(dailyOnly = true)
    HorizontalDivider(color = divider)
    SettingAction("Storage and retention", s.retention.displayName()) { open = "Storage and retention" }
    Gap(8)
    Note(if (s.allowed) "Usage Access is on. Reports will update when Android provides activity."
        else "Usage Access is off. You can enable tracking from Today.")
    val close = { open = null }
    when (val section = open) {
        null -> Unit
        "apps" -> ExclusionPicker(s, close)
        else -> AlertDialog(onDismissRequest = close,
            title = { Title(section, 22) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when (section) {
                        "Appearance" -> ThemeChoices()
                        else -> RetentionChoices(s)
                    }
                }
            }, confirmButton = { TextButton(onClick = close) { Text("Done") } })
    }
}

internal fun exclusionSummary(s: State) = when (s.excluded.size) {
    0 -> "Excluding an app deletes its local history."
    1 -> "1 app excluded. New exclusions delete local history."
    else -> "${s.excluded.size} apps excluded. New exclusions delete local history."
}
