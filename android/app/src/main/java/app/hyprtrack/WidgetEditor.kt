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
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.DpSize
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
private data class WidgetCopy(val id: Int, val look: WidgetLook?, val size: DpSize? = null)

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
                        WidgetCopy(id, context.widgetLook(id), context.placementSize(id))
                    } catch (_: IllegalArgumentException) {
                        null // The launcher removed this copy while Glance was loading it.
                    } catch (_: IOException) {
                        WidgetCopy(id, null)
                    }
                }
            }
        }
    }
    Note(if (canPin) "Widgets show activity from this device. Touch and hold one on your home screen to resize it."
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
    WidgetStage(kind, WidgetLook(), kind.defaultPreview.bounds, Modifier.height(180.dp).testTag("widget-gallery-${kind.name}"))
    copies.forEachIndexed { index, (id, look, bounds) ->
        val name = if (copies.size == 1) "Edit widget" else "Edit copy ${index + 1}"
        Row(Modifier.fillMaxWidth().testTag("widget-edit-$id").heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "Edit ${kind.label} widget") { edit(id) }
            .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (look != null) {
                WidgetStage(kind, look, bounds ?: kind.defaultPreview.bounds,
                    Modifier.size(76.dp, 62.dp).testTag("widget-copy-$id").clearAndSetSemantics {},
                    placement = id, compact = true)
            }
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
@Composable private fun WidgetStage(
    kind: WidgetKind, look: WidgetLook, bounds: DpSize, modifier: Modifier,
    placement: Int = AppWidgetManager.INVALID_APPWIDGET_ID, compact: Boolean = false, enlarge: Boolean = false
) {
    val palette = MaterialTheme.colorScheme
    val backdrop = palette.surfaceContainerHigh
    val warm = lerp(backdrop, palette.primary, .22f)
    val cool = lerp(backdrop, palette.secondary, .24f)
    val zoom = if (enlarge) 1.75f else 1f
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(if (compact) 10.dp else 20.dp)).drawBehind {
        drawRect(backdrop)
        drawCircle(warm, size.width * .55f, Offset(size.width * .12f, size.height * 1.2f))
        drawCircle(cool, size.width * .46f, Offset(size.width, 0f))
    }.padding(if (compact) 5.dp else 14.dp), contentAlignment = Alignment.Center) {
        WidgetPreview(kind, look, bounds.width.value.roundToInt(), bounds.height.value.roundToInt(),
            Modifier.sizeIn(maxWidth = bounds.width * zoom, maxHeight = bounds.height * zoom)
                .aspectRatio(bounds.width / bounds.height), placement)
    }
}

private enum class PreviewSize(
    val columns: Int, val rows: Int,
    val bounds: DpSize = DpSize((columns * 84 - 16).dp, (rows * 84 - 16).dp)
) {
    Small(1, 1), Square(2, 2), Standard(3, 2), Wide(4, 2), Slim(4, 1), Tall(2, 3, DpSize(144.dp, 218.dp))
}

private val WidgetKind.defaultPreview get() = PreviewSize.entries.first { it.columns == columns && it.rows == 2 }

private val lookSaver = Saver<WidgetLook, String>(save = { it.encoded() }, restore = { WidgetLook.decode(it) })

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun WidgetEditor(
    kind: WidgetKind, initial: WidgetLook, editing: Boolean, saving: Boolean, error: String?,
    onCancel: () -> Unit, onSave: (WidgetLook) -> Unit, actualSize: DpSize? = null,
    placement: Int = AppWidgetManager.INVALID_APPWIDGET_ID
) {
    var look by rememberSaveable(kind, placement, initial, stateSaver = lookSaver) {
        mutableStateOf(if (initial.theme in widgetThemes) initial else initial.copy(theme = "app"))
    }
    val current = actualSize?.takeIf {
        editing && it != DpSize.Unspecified &&
            it.width.value in 1f..Float.MAX_VALUE && it.height.value in 1f..Float.MAX_VALUE
    }
    // A null preset shows the launcher's bounds, which need not match any standard grid.
    var preset by rememberSaveable(kind, placement) { mutableStateOf<PreviewSize?>(null) }
    val size = if (current == null) preset ?: kind.defaultPreview else preset
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentAlignment = Alignment.TopCenter) {
        val split = maxWidth >= 640.dp || (maxWidth > maxHeight && maxWidth >= 536.dp)
        val keepPreview = !split && maxWidth >= 292.dp && maxHeight >= 636.dp * maxOf(1f, LocalDensity.current.fontScale)
        val previewHeight = (if (split) maxHeight - 132.dp else maxHeight * .31f).coerceIn(180.dp, 246.dp)
        val preview: @Composable () -> Unit = {
            Gap(14)
            Title("${kind.label} widget", 23, modifier = Modifier.semantics { heading() })
            Gap(14)
            WidgetStage(kind, look, size?.bounds ?: requireNotNull(current),
                Modifier.height(previewHeight).testTag("widget-preview"), placement, enlarge = size == PreviewSize.Small)
            Gap(8)
            val dimensions = if (size == null) "Current size" else "${size.columns} × ${size.rows}"
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Preview · $dimensions", modifier = Modifier.padding(end = 8.dp)
                    .testTag("widget-preview-size").semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = if (size == null) "Preview, current size"
                            else "Preview, ${size.columns} by ${size.rows} cells"
                    }, color = ink, style = MaterialTheme.typography.labelLarge)
                Note("Resize on home screen")
            }
            Gap(4)
            PreviewSizes(size, current != null) { preset = it }
        }
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            // Use spare height above the actions. On shorter screens the actions scroll with the form.
            Column(modifier.fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.SpaceBetween) {
                Column {
                    if (!split && !keepPreview) preview()
                    Gap(16)
                    WidgetControls(look, !saving) { look = it }
                }
                Column {
                    Gap(12)
                    if (error != null) {
                        Note(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error)
                        Gap(8)
                    }
                    EditorActions(editing, saving, onCancel) { onSave(look) }
                    Gap(12)
                }
            }
        }
        if (split) {
            Row(Modifier.widthIn(max = 960.dp).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { preview() }
                controls(Modifier.weight(1f))
            }
        } else {
            Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
                if (keepPreview) preview()
                controls(Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun PreviewSizes(selected: PreviewSize?, hasCurrent: Boolean, choose: (PreviewSize?) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val choices = if (hasCurrent) listOf<PreviewSize?>(null) + PreviewSize.entries else PreviewSize.entries
        val count = choices.size
        FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween,
            maxItemsInEachRow = if (maxWidth >= 48.dp * count) count else (count + 1) / 2) {
            for (shape in choices) {
                val active = shape == selected
                val color = if (active) accent else hint
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (active) tint else Color.Transparent)
                    .testTag("widget-size-${shape?.name?.lowercase() ?: "current"}")
                    .semantics {
                        contentDescription = if (shape == null) "Current size" else
                            "${shape.name} preview, ${shape.columns} by ${shape.rows}"
                    }
                    .selectable(active, role = Role.RadioButton) { choose(shape) },
                    contentAlignment = Alignment.Center) {
                    if (shape == null) Icon(Icons.Default.Home, null, tint = color)
                    else {
                        val bounds = shape.bounds
                        val scale = if (shape == PreviewSize.Small) .18f else 26.dp / maxOf(bounds.width, bounds.height)
                        Box(Modifier.size(bounds.width * scale, bounds.height * scale)
                            .border(if (active) 2.dp else 1.5.dp, color, RoundedCornerShape(3.dp)))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun WidgetControls(look: WidgetLook, enabled: Boolean, update: (WidgetLook) -> Unit) {
    Text("Theme", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((key, label) in widgetThemes) {
            val active = key == look.theme
            FilterChip(active, { update(look.copy(theme = key)) }, { Text(label) }, enabled = enabled,
                modifier = Modifier.testTag("widget-theme-$key").semantics {
                    role = Role.RadioButton
                    selected = active
                    if (key == "app") stateDescription = "Follows the app theme"
                },
                border = if (active) null else BorderStroke(1.dp, divider),
                leadingIcon = { ThemeSwatch(key, active) })
        }
    }
    Gap(14)
    Text("Style", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    Gap(8)
    StyleChoices(look.style, enabled) { update(look.copy(plain = it == "simple")) }
    Gap(20)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Background opacity", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text("${look.opacity}%", color = accent, style = MaterialTheme.typography.titleMedium)
    }
    Slider(value = look.opacity.toFloat(), onValueChange = { update(look.copy(opacity = it.roundToInt())) },
        enabled = enabled, valueRange = WidgetLook.MIN_OPACITY.toFloat()..100f, steps = 99 - WidgetLook.MIN_OPACITY,
        colors = SliderDefaults.colors(
            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
            disabledActiveTickColor = Color.Transparent, disabledInactiveTickColor = Color.Transparent
        ),
        modifier = Modifier.testTag("widget-opacity").semantics {
            contentDescription = "Background opacity"
            stateDescription = "${look.opacity}%"
        })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun StyleChoices(selected: String, enabled: Boolean, choose: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().selectableGroup().alpha(if (enabled) 1f else .38f)
        .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp)).padding(4.dp),
        maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.3f) 1 else 2) {
        for ((key, label) in widgetStyles) {
            val active = key == selected
            val color = if (active) accent else hint
            val shape = RoundedCornerShape(12.dp)
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                .then(if (active) Modifier.background(sheet).border(1.5.dp, accent, shape) else Modifier)
                .testTag("widget-style-$key")
                .selectable(active, enabled = enabled, role = Role.RadioButton) { choose(key) }
                .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                StyleIcon(key == "simple", color)
                Text(label, color = color, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable private fun StyleIcon(simple: Boolean, color: Color) {
    Canvas(Modifier.size(20.dp, 16.dp)) {
        val stroke = 3.dp.toPx()
        if (simple) {
            drawLine(color, Offset(stroke / 2, size.height * .3f), Offset(size.width - stroke / 2, size.height * .3f),
                stroke, StrokeCap.Round)
            drawLine(color, Offset(stroke / 2, size.height * .75f), Offset(size.width * .6f, size.height * .75f),
                stroke, StrokeCap.Round)
        } else {
            val bottom = size.height - stroke / 2
            listOf(.4f, 1f, .6f, .8f).forEachIndexed { i, fraction ->
                val x = (i + .5f) * size.width / 4
                drawLine(color, Offset(x, bottom), Offset(x, bottom - (size.height - stroke) * fraction),
                    stroke, StrokeCap.Round)
            }
        }
    }
}

@Composable private fun ThemeSwatch(key: String, selected: Boolean) {
    val context = LocalContext.current
    val night = isSystemInDarkTheme()
    val colors = if (key == "app") MaterialTheme.colorScheme else
        remember(context, key, night, LocalConfiguration.current) { hyprScheme(context, key, night) }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (key == "app") {
            // Linked rings mean the widget follows the app, even when both swatches are light.
            val strokeColor = LocalContentColor.current
            Canvas(Modifier.size(20.dp)) {
                val ring = Stroke(1.7.dp.toPx())
                drawCircle(strokeColor, size.width * .27f, Offset(size.width * .33f, center.y), style = ring)
                drawCircle(strokeColor, size.width * .27f, Offset(size.width * .67f, center.y), style = ring)
            }
            if (selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp))
        } else Box(Modifier.size(20.dp).background(colors.surface, CircleShape).border(1.dp, divider, CircleShape),
            contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = colors.onSurface)
            else Box(Modifier.size(9.dp).background(colors.primary, CircleShape))
        }
    }
}

@Composable private fun EditorActions(editing: Boolean, saving: Boolean, cancel: () -> Unit, save: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically) {
        val padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        TextButton(cancel, Modifier.testTag("widget-cancel").weight(1f, fill = false), enabled = !saving,
            contentPadding = padding) { Text("Cancel") }
        Button(save, Modifier.testTag("widget-save").weight(1f, fill = false), enabled = !saving,
            contentPadding = padding) {
            Text(when {
                saving -> "Saving…"
                editing -> "Save"
                else -> "Add"
            })
        }
    }
}
