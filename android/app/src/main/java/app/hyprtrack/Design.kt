package app.hyprtrack

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

val Display = FontFamily(Font(R.font.display,FontWeight.Bold))
val Outfit = FontFamily(Font(R.font.body), Font(R.font.emphasis,FontWeight.SemiBold))
val ink @Composable get() = MaterialTheme.colorScheme.onSurface
val hint @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val accent @Composable get() = MaterialTheme.colorScheme.primary
val tint @Composable get() = MaterialTheme.colorScheme.primaryContainer
val divider @Composable get() = MaterialTheme.colorScheme.outlineVariant
val sheet @Composable get() = MaterialTheme.colorScheme.surface
val base @Composable get() = MaterialTheme.colorScheme.background

@Composable fun Title(text: String, size: Int = 23, color: Color = ink, modifier: Modifier = Modifier) =
    Text(text, modifier, color, size.sp, fontWeight=FontWeight.Bold, fontFamily=Display,
        lineHeight=(size * 1.12f).sp, letterSpacing=(-0.025f * size).sp)
@Composable fun Note(text: String, modifier: Modifier = Modifier, color: Color = hint) =
    Text(text, modifier, color= color, fontSize=14.sp, lineHeight=20.sp)
@Composable fun Mark(size: Int = 32) = Image(painterResource(R.drawable.ic_launcher), null, Modifier.size(size.dp))
@Composable fun Gap(size: Int = 12) = Spacer(Modifier.height(size.dp))
@Composable fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(sheet, RoundedCornerShape(16.dp))
        .border(1.dp, divider, RoundedCornerShape(16.dp)).padding(18.dp), content=content)
}

@Composable internal fun ReportTab(
    label: String, active: Boolean, compact: Boolean, modifier: Modifier, onSelect: () -> Unit
) {
    Box(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
        .background(if (active) sheet else Color.Transparent)
        .selectable(active, role = Role.Tab, onClick = onSelect)
        .padding(horizontal = if (compact) 2.dp else 4.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center) {
        Text(label, Modifier.fillMaxWidth(), fontSize = if (compact) 12.sp else 14.sp,
            fontWeight = FontWeight.SemiBold, lineHeight = if (compact) 15.sp else 18.sp,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (active) accent else hint)
    }
}

@Composable fun Badge(id: String, name: String) {
    val identities by LocalContext.current.tracker.identities.collectAsState()
    // Reset immediately on a row rebind. A previous app's icon must never appear
    // next to the new name while its own lookup is in flight.
    key(id, identities) {
        val bitmap by produceState<ImageBitmap?>(null) {
            if (isPhonePackage(id)) value = withContext(Dispatchers.IO) {
                identities.icon(id)?.asImageBitmap()
            }
        }
        val image = bitmap
        if (image != null) Image(image, null, Modifier.size(40.dp))
        else BadgeFallback(id, name, identities.isHome(id))
    }
}

@Composable private fun BadgeFallback(id: String, name: String, home: Boolean) {
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (Math.floorMod(id.hashCode(), 3)) {
        0 -> colors.primaryContainer to colors.onPrimaryContainer
        1 -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.tertiaryContainer to colors.onTertiaryContainer
    }
    Box(Modifier.size(40.dp).background(background, CircleShape).clearAndSetSemantics {},
        contentAlignment = Alignment.Center) {
        when (badgeKind(id, home)) {
            BadgeKind.HOME -> Icon(Icons.Default.Home, null, tint = foreground)
            BadgeKind.SYSTEM -> Icon(Icons.Default.Settings, null, tint = foreground)
            BadgeKind.SHARED -> Icon(Icons.Default.Share, null, tint = foreground)
            BadgeKind.ARCHIVE -> Canvas(Modifier.size(22.dp)) {
                val u = size.width / 22
                drawRoundRect(foreground, Offset(3*u, 6*u), Size(16*u, 13*u), CornerRadius(2*u), style = Stroke(2*u))
                drawRoundRect(foreground, Offset(u, 2*u), Size(20*u, 5*u), CornerRadius(u))
                drawLine(foreground, Offset(9*u, 11*u), Offset(13*u, 11*u), 2*u, StrokeCap.Round)
            }
            BadgeKind.DESKTOP -> Canvas(Modifier.size(22.dp)) {
                val u = size.width / 22
                drawRoundRect(foreground, Offset(u, 3*u), Size(20*u, 13*u), CornerRadius(2*u), style = Stroke(2*u))
                drawLine(foreground, Offset(11*u, 16*u), Offset(11*u, 19*u), 2*u)
                drawLine(foreground, Offset(6*u, 19*u), Offset(16*u, 19*u), 2*u, StrokeCap.Round)
            }
            BadgeKind.LETTERS -> Text(badgeLetters(id, name), color = foreground,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) { Note(label); Gap(3); Title(value,21) }
}

@Composable fun Header(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
        Title(text,20, modifier=Modifier.weight(1f))
        if (action != null) TextButton(onClick=onAction) { Text(action) }
    }
}

@Composable fun Meter(value: Float, color: Color = accent) {
    val ratio = value.coerceIn(0f,1f)
    Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(divider).progressSemantics(ratio)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(ratio).background(color,CircleShape))
    }
}

@Composable fun AppRow(name: String, id: String, value: String, share: Float?,
                       detail: String? = null, modifier: Modifier = Modifier, meterColor: Color = accent,
                       onClick: (() -> Unit)? = null) {
    val click = if (onClick == null) Modifier else Modifier.clickable(role=Role.Button,onClick=onClick)
    Row(modifier.fillMaxWidth().then(click).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(13.dp)) {
        Badge(id,name)
        Column(Modifier.weight(1f)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stack = maxWidth < 175.dp * LocalDensity.current.fontScale
                val valueWidth = maxWidth * .55f
                if (stack) Column(Modifier.fillMaxWidth()) {
                    Text(name, color = ink, fontWeight = FontWeight.SemiBold)
                    Text(value, Modifier.align(Alignment.End), color = ink, style = MaterialTheme.typography.labelLarge)
                } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(name, Modifier.weight(1f).alignByBaseline(), ink, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(value, Modifier.alignByBaseline().widthIn(max = valueWidth), color = ink,
                        style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End)
                }
            }
            if (share != null) {
                Gap(6)
                Meter(share, meterColor)
            }
            if (detail!=null) { Gap(3); Note(detail) }
        }
    }
}

@Composable fun Glyph(name: String, color: Color, sizeDp: Int = 24) {
    Canvas(Modifier.size(sizeDp.dp)) {
        val stroke = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.width / 24f, pivot = Offset.Zero) {
            fun line(x: Float, y: Float, endX: Float, endY: Float) =
                drawLine(color, Offset(x, y), Offset(endX, endY), stroke.width, StrokeCap.Round)
            fun outline(path: Path.() -> Unit) = drawPath(Path().apply(path), color, style = stroke)
            when (name) {
                TODAY -> {
                    // The pulse crosses both stems of HyprTrack's H.
                    line(5.5f, 3.5f, 5.5f, 20.5f)
                    line(18.5f, 3.5f, 18.5f, 20.5f)
                    outline {
                        moveTo(2f, 12.5f)
                        lineTo(9f, 12.5f)
                        lineTo(11f, 7.5f)
                        lineTo(14f, 17f)
                        lineTo(16f, 12.5f)
                        lineTo(22f, 12.5f)
                    }
                }
                INSIGHTS -> {
                    outline {
                        moveTo(9f, 17f)
                        cubicTo(9f, 14f, 5f, 13.5f, 5f, 9f)
                        cubicTo(5f, 5.1f, 8.1f, 2f, 12f, 2f)
                        cubicTo(15.9f, 2f, 19f, 5.1f, 19f, 9f)
                        cubicTo(19f, 13.5f, 15f, 14f, 15f, 17f)
                        close()
                    }
                    line(10f, 21f, 14f, 21f)
                    line(12f, 17f, 12f, 12f)
                    line(10f, 10f, 12f, 12f)
                    line(14f, 10f, 12f, 12f)
                }
                FLOW -> {
                    line(7f, 4f, 7f, 20f)
                    line(3f, 16f, 7f, 20f)
                    line(7f, 20f, 11f, 16f)
                    line(17f, 4f, 17f, 20f)
                    line(13f, 8f, 17f, 4f)
                    line(17f, 4f, 21f, 8f)
                }
                APPS -> {
                    for (x in listOf(3f, 14f)) for (y in listOf(3f, 14f)) {
                        drawRoundRect(color, Offset(x, y), Size(7f, 7f), CornerRadius(1.7f), style = stroke)
                    }
                }
                FOCUS -> {
                    drawCircle(color, 8f, Offset(12f, 13f), style = stroke)
                    line(10f, 2f, 14f, 2f)
                    line(12f, 13f, 15f, 9f)
                }
                else -> {
                    for (i in 0..2) {
                        val y = 5f + i * 7f
                        val x = if (i == 1) 16f else 8f
                        line(3f, y, x - 2.5f, y)
                        line(x + 2.5f, y, 21f, y)
                        drawCircle(color, 2.5f, Offset(x, y), style = stroke)
                    }
                }
            }
        }
    }
}

fun formatBytes(n: Long): String {
    var amount = n.toDouble()
    var i = 0
    val units = listOf("B","KB","MB","GB","TB","PB")
    while (amount >= 1000 && i < units.lastIndex) { amount /= 1000; i++ }
    return String.format(Locale.getDefault(), if (i == 0 || amount >= 100) "%.0f %s" else "%.1f %s",amount,units[i])
}
fun Context.launchSafely(intent: Intent, fallback: Intent? = null) {
    try { startActivity(intent) }
    catch (_: RuntimeException) {
        if (fallback != null) launchSafely(fallback)
        else Toast.makeText(this,"This action isn't available on this device.",Toast.LENGTH_LONG).show()
    }
}
