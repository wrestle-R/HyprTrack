package app.hyprtrack

import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch

private val themes = linkedMapOf(
    "system" to "Follow system", "original" to "Original HyprTrack",
    "light" to "Light", "dark" to "Dark", "amoled" to "AMOLED", "dynamic" to "Material You"
)

internal fun Tracker.themeKey(): String = prefs.getString("theme", null)
    ?.takeIf { it in themes && (it != "dynamic" || Build.VERSION.SDK_INT >= 31) } ?: "system"

internal fun Tracker.themeName() = themes.getValue(themeKey())

private val lightScheme = lightColorScheme(
    primary = Color(0xffb84407), onPrimary = Color.White, primaryContainer = Color(0xffffe8d9),
    onPrimaryContainer = Color(0xff873300), background = Color(0xfff8f8fa), surface = Color.White,
    onSurface = Color(0xff151b29), onBackground = Color(0xff151b29), onSurfaceVariant = Color(0xff565e70),
    outline = Color(0xff737987), outlineVariant = Color(0xffe3e4e9), secondary = Color(0xff236c6a),
    secondaryContainer = Color(0xffffe8d9), onSecondaryContainer = Color(0xff923709)
)

private val darkScheme = darkColorScheme(
    primary = Color(0xffffa371), onPrimary = Color(0xff301400), primaryContainer = Color(0xff49291b),
    onPrimaryContainer = Color(0xffffbc95), background = Color(0xff101114), surface = Color(0xff191a1e),
    onSurface = Color(0xfff6f6f7), onBackground = Color(0xfff6f6f7), onSurfaceVariant = Color(0xffbabcc7),
    outline = Color(0xff8e929e), outlineVariant = Color(0xff36383f), secondary = Color(0xff81d0c6),
    secondaryContainer = Color(0xff49291b), onSecondaryContainer = Color(0xffffbb93)
)

// Use the same neutral ramps on panels, text fields, menus and dialog surfaces.
private fun ColorScheme.neutrals(): ColorScheme {
    fun level(amount: Float) = lerp(surface, onSurface, amount)
    return copy(
        surfaceTint = primary, surfaceVariant = level(.09f),
        surfaceContainerLowest = background, surfaceContainerLow = level(.02f),
        surfaceContainer = level(.04f), surfaceContainerHigh = level(.065f),
        surfaceContainerHighest = level(.11f), surfaceBright = level(.09f), surfaceDim = background,
        inverseSurface = onSurface, inverseOnSurface = surface, inversePrimary = onPrimaryContainer
    )
}

private val light = lightScheme.neutrals()
private val dark = darkScheme.neutrals()
private val oled = darkScheme.copy(
    background = Color.Black, surface = Color.Black, outlineVariant = Color(0xff353535)
).neutrals()
private val desktopLight = lightScheme.copy(
    background = Color.White, primary = Color(0xffa44714), onSurface = Color(0xff111827),
    primaryContainer = Color(0xfff9e9dd), onSurfaceVariant = Color(0xff545b67)
).neutrals()
private val desktopDark = darkScheme.copy(
    background = Color(0xff121113), surface = Color(0xff171717), primary = Color(0xffe99359),
    onSurface = Color(0xffe8e8e8), onSurfaceVariant = Color(0xffb2b2b2), outlineVariant = Color(0xff383838)
).neutrals()

@Composable private fun themeScheme(key: String): ColorScheme {
    val night = isSystemInDarkTheme()
    val context = LocalContext.current
    return remember(context, key, night, LocalConfiguration.current) { hyprScheme(context, key, night) }
}

// Launcher surfaces use exactly the same neutral ramps and wallpaper colors as the app.
internal fun hyprScheme(context: android.content.Context, key: String, night: Boolean): ColorScheme =
    when (key) {
        "light" -> light
        "dark" -> dark
        "amoled" -> oled
        "original" -> if (night) desktopDark else desktopLight
        "dynamic" -> if (Build.VERSION.SDK_INT >= 31) {
            if (night) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (night) dark else light
        else -> if (night) dark else light
    }

private val type = Typography(
    bodyLarge = TextStyle(fontFamily=Outfit, fontSize=16.sp, lineHeight=23.sp),
    bodyMedium = TextStyle(fontFamily=Outfit, fontSize=14.sp, lineHeight=20.sp),
    bodySmall = TextStyle(fontFamily=Outfit, fontSize=12.sp, lineHeight=17.sp),
    labelSmall = TextStyle(fontFamily=Outfit, fontWeight=FontWeight.SemiBold, fontSize=11.sp, lineHeight=15.sp),
    labelMedium = TextStyle(fontFamily=Outfit, fontWeight=FontWeight.SemiBold, fontSize=12.sp, lineHeight=17.sp),
    labelLarge = TextStyle(fontFamily=Outfit, fontWeight=FontWeight.SemiBold, fontSize=15.sp, lineHeight=20.sp),
    titleMedium = TextStyle(fontFamily=Outfit, fontWeight=FontWeight.SemiBold, fontSize=16.sp, lineHeight=22.sp),
    titleLarge = TextStyle(fontFamily=Display, fontWeight=FontWeight.Bold, fontSize=21.sp, lineHeight=26.sp),
    headlineSmall = TextStyle(fontFamily=Display, fontWeight=FontWeight.Bold, fontSize=24.sp, lineHeight=29.sp)
)

private object SilentFeedback : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

@Composable fun HyprTheme(content: @Composable () -> Unit) {
    val app = LocalContext.current.tracker
    prefVersion()
    val scheme = themeScheme(app.themeKey())
    val window = LocalActivity.current?.window
    val view = LocalView.current
    val lightBars = scheme.background.luminance() > .5f
    if (window != null) DisposableEffect(window, view, lightBars) {
        val bars = WindowCompat.getInsetsController(window, view)
        val oldStatus = bars.isAppearanceLightStatusBars
        val oldNavigation = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = lightBars
        bars.isAppearanceLightNavigationBars = lightBars
        onDispose {
            bars.isAppearanceLightStatusBars = oldStatus
            bars.isAppearanceLightNavigationBars = oldNavigation
        }
    }
    val feedback = if (app.prefs.getBoolean("haptics", true)) LocalHapticFeedback.current else SilentFeedback
    CompositionLocalProvider(LocalHapticFeedback provides feedback) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}

@Composable internal fun ThemeChoices(compact: Boolean = true) {
    val app = LocalContext.current.tracker
    prefVersion()
    val chosen = app.themeKey()
    val feedback = LocalHapticFeedback.current
    Note(when (chosen) {
        "original" -> "The desktop palette follows your system's light or dark setting."
        "light" -> "Light stays on even when your system switches to dark."
        "dark" -> "Dark stays on even when your system switches to light."
        "amoled" -> "AMOLED keeps the dashboard and panels black."
        "dynamic" -> "Material You follows your wallpaper colors and system appearance."
        else -> "Follow system switches between Light and Dark with your device."
    }, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Gap(12)
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val cols = (maxWidth.value / (136f * LocalDensity.current.fontScale)).toInt().coerceIn(1, 3)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            themes.entries.chunked(cols).forEach { group ->
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    group.forEach { (key, label) ->
                        val chosenHere = chosen == key
                        val shape = RoundedCornerShape(13.dp)
                        val available = key != "dynamic" || Build.VERSION.SDK_INT >= 31
                        Column(Modifier.weight(1f).fillMaxHeight().clip(shape).background(sheet)
                            .border(if (chosenHere) 2.dp else 1.dp, if (chosenHere) accent else divider, shape)
                            .selectable(chosenHere, enabled = available, role = Role.RadioButton) {
                                if (!chosenHere) {
                                    feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    app.prefs.edit().putString("theme", key).apply()
                                    app.scope.launch { app.refresh() }
                                }
                            }.padding(9.dp)) {
                            if (available) ThemePreview(themeScheme(key), key == "system", if (compact) 30.dp else 55.dp)
                            else Note("Requires Android 12 or later")
                            Gap(7)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(label, Modifier.weight(1f), color = ink, style = MaterialTheme.typography.bodyMedium)
                                if (chosenHere) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = accent)
                            }
                        }
                    }
                    repeat(cols - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

// Keep the bars aligned across the light and dark halves of Follow system.
@Composable private fun ThemePreview(colors: ColorScheme, split: Boolean, height: Dp) {
    Canvas(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(7.dp))) {
        fun DrawScope.sample(scheme: ColorScheme) {
            drawRect(scheme.background)
            val u = size.width / 11f
            val w = u * .84f
            drawRoundRect(scheme.onSurface, Offset(u, size.height * .14f), Size(4*u, 3.dp.toPx()), CornerRadius(3f))
            listOf(.32f, .6f, .43f, .78f, .95f, .52f, .68f).forEachIndexed { i, fraction ->
                val h = size.height * .59f * fraction
                drawRoundRect(scheme.primary, Offset(u + i * u * 1.35f, size.height * .87f - h),
                    Size(w, h), CornerRadius(w/5))
            }
        }
        if (split) {
            clipRect(right = size.width / 2) { sample(light) }
            clipRect(left = size.width / 2) { sample(dark) }
        } else sample(colors)
    }
}
