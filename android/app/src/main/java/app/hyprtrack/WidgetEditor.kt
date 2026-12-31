package app.hyprtrack

import android.appwidget.AppWidgetManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.roundToInt

private val widgetThemes = buildMap {
    put("app", "App theme")
    put("light", "Light")
    put("dark", "Dark")
    put("amoled", "AMOLED")
    if (Build.VERSION.SDK_INT >= 31) put("dynamic", "Material You")
}
private val widgetStyles = mapOf("detailed" to "Detailed", "simple" to "Simple")
private val WidgetLook.style get() = if (plain) "simple" else "detailed"
private data class WidgetCopy(val id: Int, val look: WidgetLook?)

@Composable internal fun AddWidgetButton(kind: WidgetKind) {
    val context = LocalContext.current
    FilledTonalButton(
        onClick = { context.openWidgetEditor(kind) },
        modifier = Modifier.testTag("widget-add-${kind.name}").semantics {
            contentDescription = "Add ${kind.label} widget"
        },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Add widget")
    }
}

@Composable internal fun WidgetOptions(s: State) {
    val context = LocalContext.current
    val manager = remember(context) { AppWidgetManager.getInstance(context) }
    val version = resumeVersion()
    val canPin = remember(manager, version) { manager.isRequestPinAppWidgetSupported }
    val kinds = remember(s.focusEnabled) {
        WidgetKind.entries.filter { it != WidgetKind.Focus || s.focusEnabled }
    }
    var refresh by remember { mutableIntStateOf(0) }
    val copies by produceState<Map<WidgetKind, List<WidgetCopy>>>(emptyMap(), context, kinds, version, refresh) {
        value = withContext(Dispatchers.IO) {
            kinds.associateWith { kind ->
                manager.getAppWidgetIds(kind.component(context)).sorted().mapNotNull { id ->
                    try {
                        WidgetCopy(id, context.widgetLook(id))
                    } catch (_: IllegalArgumentException) {
                        null // The launcher removed this copy while Glance was loading it.
                    } catch (_: IOException) {
                        WidgetCopy(id, null)
                    }
                }
            }
        }
    }
    Note(if (canPin) "Widgets show activity on this device. Touch and hold a widget on your home screen to resize it."
        else "To add a widget, touch and hold an empty spot on your home screen, then choose Widgets and HyprTrack.")
    Gap(16)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 580.dp * LocalDensity.current.fontScale) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            for (group in kinds.chunked(columns)) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    for (kind in group) Column(Modifier.weight(1f)) {
                        GalleryEntry(kind, copies[kind].orEmpty()) { id ->
                            if (WidgetKind.find(context, id) == kind) context.openWidgetEditor(kind, id)
                            else {
                                refresh++
                                Toast.makeText(context, "This widget was removed.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    if (group.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun GalleryEntry(kind: WidgetKind, copies: List<WidgetCopy>, edit: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Title(kind.label, 20, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 8.dp).semantics { heading() })
        AddWidgetButton(kind)
    }
    Gap(6)
    WidgetStage(kind, WidgetLook(), kind.columns * 84 - 16, 152, Modifier.height(180.dp))
    copies.forEachIndexed { index, (id, look) ->
        val name = if (copies.size == 1) "Edit widget" else "Edit copy ${index + 1}"
        Row(Modifier.fillMaxWidth().testTag("widget-edit-$id").heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "Edit ${kind.label} widget") { edit(id) }
            .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Note(if (look == null) "Appearance unavailable" else
                    "${widgetThemes[look.theme] ?: "App theme"} · ${widgetStyles[look.style]} · ${look.opacity}%")
            }
            Icon(Icons.Default.Edit, null, Modifier.size(20.dp), tint = accent)
        }
    }
}

// A two-tone backdrop makes changes to the widget's background opacity visible.
@Composable private fun WidgetStage(kind: WidgetKind, look: WidgetLook, width: Int, height: Int, modifier: Modifier) {
    val palette = MaterialTheme.colorScheme
    val backdrop = palette.surfaceContainerHigh
    val warm = lerp(backdrop, palette.primary, .22f)
    val cool = lerp(backdrop, palette.secondary, .24f)
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).drawBehind {
        drawRect(backdrop)
        drawCircle(warm, size.width * .55f, Offset(size.width * .12f, size.height * 1.2f))
        drawCircle(cool, size.width * .46f, Offset(size.width, 0f))
    }.padding(14.dp), contentAlignment = Alignment.Center) {
        WidgetPreview(kind, look, width, height, Modifier.sizeIn(maxWidth = width.dp, maxHeight = height.dp)
            .aspectRatio(width.toFloat() / height))
    }
}

private enum class PreviewSize(val width: Int, val height: Int, val label: String) {
    Small(68, 68, "1 by 1"), Square(152, 152, "2 by 2"), Slim(320, 68, "4 by 1"),
    Wide(320, 152, "4 by 2"), Tall(144, 218, "2 by 3")
}

private val lookSaver = Saver<WidgetLook, String>(save = { it.encoded() }, restore = { WidgetLook.decode(it) })

@Composable internal fun WidgetEditor(
    kind: WidgetKind, initial: WidgetLook, editing: Boolean, saving: Boolean, error: String?,
    onCancel: () -> Unit, onSave: (WidgetLook) -> Unit
) {
    var look by rememberSaveable(kind, initial, stateSaver = lookSaver) {
        mutableStateOf(if (initial.theme in widgetThemes) initial else initial.copy(theme = "app"))
    }
    var size by rememberSaveable(kind) {
        mutableStateOf(if (kind.columns == 2) PreviewSize.Square else PreviewSize.Wide)
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 640.dp || (maxWidth > maxHeight && maxWidth >= 536.dp)
        val previewHeight = (if (split) maxHeight - 132.dp else maxHeight * .31f).coerceIn(170.dp, 246.dp)
        val preview: @Composable () -> Unit = {
            Gap(14)
            Title("${kind.label} widget", 23, modifier = Modifier.semantics { heading() })
            Gap(14)
            WidgetStage(kind, look, size.width, size.height, Modifier.height(previewHeight).testTag("widget-preview"))
            Gap(6)
            PreviewSizes(size) { size = it }
        }
        val controls: @Composable () -> Unit = {
            Gap(16)
            WidgetControls(look, !saving) { look = it }
            if (error != null) Note(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error)
            Gap(8)
            EditorActions(editing, saving, onCancel) { onSave(look) }
            Gap(10)
        }
        if (split) {
            Row(Modifier.widthIn(max = 960.dp).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { preview() }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { controls() }
            }
        } else if (maxHeight >= 560.dp && maxWidth >= 256.dp) {
            Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
                preview()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { controls() }
            }
        } else {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { preview(); controls() }
        }
    }
}

@Composable private fun PreviewSizes(selected: PreviewSize, choose: (PreviewSize) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (shape in PreviewSize.entries) {
            val active = shape == selected
            val color = if (active) accent else hint
            val scale = if (shape == PreviewSize.Small) .18f else 26f / maxOf(shape.width, shape.height)
            Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                .background(if (active) tint else sheet)
                .testTag("widget-size-${shape.name.lowercase()}")
                .semantics { contentDescription = "${shape.name} preview, ${shape.label}" }
                .selectable(active, role = Role.RadioButton) { choose(shape) },
                contentAlignment = Alignment.Center) {
                Box(Modifier.size((shape.width * scale).dp, (shape.height * scale).dp)
                    .border(if (active) 2.dp else 1.5.dp, color, RoundedCornerShape(3.dp)))
            }
        }
    }
}

@Composable private fun WidgetControls(look: WidgetLook, enabled: Boolean, update: (WidgetLook) -> Unit) {
    WidgetChoices("Theme", widgetThemes, look.theme, enabled) { update(look.copy(theme = it)) }
    Gap(8)
    WidgetChoices("Style", widgetStyles, look.style, enabled) { update(look.copy(plain = it == "simple")) }
    Gap(10)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Background opacity", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text("${look.opacity}%", color = accent, style = MaterialTheme.typography.titleMedium)
    }
    Slider(value = look.opacity.toFloat(), onValueChange = { update(look.copy(opacity = it.roundToInt())) },
        enabled = enabled, valueRange = WidgetLook.MIN_OPACITY.toFloat()..100f, steps = 99 - WidgetLook.MIN_OPACITY,
        modifier = Modifier.testTag("widget-opacity").semantics {
            contentDescription = "Background opacity"
            stateDescription = "${look.opacity}%"
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun WidgetChoices(
    title: String, items: Map<String, String>, selected: String, enabled: Boolean, choose: (String) -> Unit
) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((key, label) in items) {
            val active = key == selected
            FilterChip(active, { choose(key) }, { Text(label) }, enabled = enabled,
                modifier = Modifier.testTag("widget-${title.lowercase()}-$key").semantics {
                    role = Role.RadioButton
                    this.selected = active
                },
                leadingIcon = {
                    if (key in widgetThemes) ThemeSwatch(key, active)
                    else RadioButton(active, null, Modifier.size(18.dp), enabled = enabled)
                })
        }
    }
}

@Composable private fun ThemeSwatch(key: String, selected: Boolean) {
    val context = LocalContext.current
    val night = isSystemInDarkTheme()
    val colors = if (key == "app") MaterialTheme.colorScheme else
        remember(context, key, night, LocalConfiguration.current) { hyprScheme(context, key, night) }
    Box(Modifier.size(20.dp).background(colors.surface, CircleShape).border(1.dp, divider, CircleShape),
        contentAlignment = Alignment.Center) {
        if (selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = colors.onSurface)
        else Box(Modifier.size(9.dp).background(colors.primary, CircleShape))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun EditorActions(editing: Boolean, saving: Boolean, cancel: () -> Unit, save: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
        TextButton(cancel, Modifier.testTag("widget-cancel"), enabled = !saving) { Text("Cancel") }
        Button(save, Modifier.testTag("widget-save"), enabled = !saving) {
            Text(when {
                saving -> "Saving…"
                editing -> "Save changes"
                else -> "Add widget"
            })
        }
    }
}
