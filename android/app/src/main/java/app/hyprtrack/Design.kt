package app.hyprtrack

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.graphics.drawable.toBitmap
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

@Composable fun HyprTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary=Color(0xffffa371), onPrimary=Color(0xff301400), primaryContainer=Color(0xff49291b),
        onPrimaryContainer=Color(0xffffbc95), background=Color(0xff101114), surface=Color(0xff191a1e),
        onSurface=Color(0xfff6f6f7), onBackground=Color(0xfff6f6f7), onSurfaceVariant=Color(0xffbabcc7),
        outlineVariant=Color(0xff32343c), secondaryContainer=Color(0xff49291b), onSecondaryContainer=Color(0xffffbb93))
    else lightColorScheme(
        primary=Color(0xffb84407), onPrimary=Color.White, primaryContainer=Color(0xffffe8d9),
        onPrimaryContainer=Color(0xff873300), background=Color(0xfff8f8fa), surface=Color.White,
        onSurface=Color(0xff151b29), onBackground=Color(0xff151b29), onSurfaceVariant=Color(0xff565e70),
        outlineVariant=Color(0xffe3e4e9), secondaryContainer=Color(0xffffe8d9), onSecondaryContainer=Color(0xff923709))
    MaterialTheme(colorScheme = scheme, typography = Typography(
        bodyLarge=TextStyle(fontFamily=Outfit,fontSize=16.sp,lineHeight=23.sp),
        bodyMedium=TextStyle(fontFamily=Outfit,fontSize=14.sp,lineHeight=20.sp),
        labelMedium=TextStyle(fontFamily=Outfit,fontWeight=FontWeight.SemiBold,fontSize=12.sp),
        labelLarge=TextStyle(fontFamily=Outfit,fontWeight=FontWeight.SemiBold,fontSize=15.sp),
        headlineSmall=TextStyle(fontFamily=Display,fontWeight=FontWeight.Bold,fontSize=24.sp)
    ), content=content)
}

@Composable fun Title(text: String, size: Int = 23, color: Color = ink, modifier: Modifier = Modifier) =
    Text(text, modifier, color, size.sp, fontWeight=FontWeight.Bold, fontFamily=Display,
        lineHeight=(size * 1.12f).sp, letterSpacing=(-0.025f * size).sp)
@Composable fun Note(text: String, modifier: Modifier = Modifier, color: Color = hint) =
    Text(text, modifier, color= color, fontSize=14.sp, lineHeight=20.sp)
@Composable fun Mark(size: Int = 32) = Image(painterResource(R.drawable.ic_launcher), null, Modifier.size(size.dp))
@Composable fun Gap(size: Int = 12) = Spacer(Modifier.height(size.dp))
@Composable fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(sheet, RoundedCornerShape(22.dp))
        .border(1.dp, divider, RoundedCornerShape(22.dp)).padding(18.dp), content=content)
}

@Composable fun Badge(id: String, name: String) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null,id) {
        value = withContext(Dispatchers.IO) {
            if (id.startsWith('#')) null else runCatching {
                context.packageManager.getApplicationIcon(id).toBitmap(96,96).asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(40.dp).clip(CircleShape).background(tint), contentAlignment=Alignment.Center) {
        bitmap?.let { Image(it,null,Modifier.fillMaxSize()) } ?: Title(name.take(1).uppercase(),18,accent)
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

@Composable fun AppRow(name: String, id: String, value: String, share: Float,
                       detail: String? = null, onClick: (() -> Unit)? = null) {
    val click = if (onClick == null) Modifier else Modifier.clickable(role=Role.Button,onClick=onClick)
    Row(Modifier.fillMaxWidth().then(click).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(13.dp)) {
        Badge(id,name)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(name,Modifier.weight(1f),ink, fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(value,color=ink, fontSize=15.sp, fontWeight=FontWeight.SemiBold)
            }
            Gap(6)
            Meter(share)
            if (detail!=null) { Gap(3); Note(detail) }
        }
    }
}

@Composable fun Glyph(name: String, color: Color) {
    Canvas(Modifier.size(24.dp)) {
        val u = size.width / 24f
        fun line(x: Float,y: Float,xx: Float,yy: Float) =
            drawLine(color, Offset(x*u,y*u),Offset(xx*u,yy*u),u*2,StrokeCap.Round)
        when(name) {
            TODAY -> {
                line(5f,4f,5f,20f);line(19f,4f,19f,20f)
                line(2f,12f,9f,12f);line(9f,12f,11f,7f);line(11f,7f,14f,17f)
                line(14f,17f,16f,12f);line(16f,12f,22f,12f)
            }
            INSIGHTS -> {
                line(4f,14f,4f,20f);line(9f,6f,9f,20f);line(14f,11f,14f,20f);line(19f,3f,19f,20f)
            }
            FLOW -> {
                line(7f,4f,7f,20f);line(3f,16f,7f,20f);line(7f,20f,11f,16f)
                line(17f,4f,17f,20f);line(13f,8f,17f,4f);line(17f,4f,21f,8f)
            }
            FOCUS -> {
                drawCircle(color,u*8,Offset(u*12,u*13),style=Stroke(2*u))
                line(10f,2f,14f,2f);line(12f,13f,15f,9f)
            }
            else -> {
                for (i in 0..2) {
                    val y = (5+i*7).toFloat()
                    val x = if (i==1) 16f else 8f
                    line(3f,y,x-3,y);line(x+3,y,21f,y)
                    drawCircle(color,u*2.4f,Offset(x*u,y*u),style=Stroke(1.8f*u))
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
