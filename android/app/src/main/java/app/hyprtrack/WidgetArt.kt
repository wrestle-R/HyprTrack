package app.hyprtrack

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The launcher and the editor share a drawing surface. Launcher fonts vary and RemoteViews
 * cannot load our typefaces. Only the final, bounded raster crosses the process boundary.
 * Interaction and accessibility remain native, with a separate target to start Focus.
 */
internal class WidgetArt(
    context: Context,
    private val data: WidgetReading,
    private val look: WidgetLook,
    settings: WidgetSettings,
    private val icons: Map<String, Bitmap> = emptyMap(),
    private val allowStart: Boolean = true,
) {
    private val colors = hyprScheme(context, if (look.theme == "app") settings.theme else look.theme,
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    private val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    private val paper = colors.surface.toArgb()
    private val ink = colors.onSurface.toArgb()
    private val background = ColorUtils.setAlphaComponent(paper, 255 * look.opacity / 100)
    // The launcher wallpaper is unknown. Check the least favorable backdrop for this theme.
    private val worstPaper = ColorUtils.compositeColors(background,
        if (ColorUtils.calculateLuminance(ink) < ColorUtils.calculateLuminance(paper)) Color.BLACK else Color.WHITE)
    private fun readable(color: Int, minimum: Double = 4.5, surface: Int = worstPaper): Int {
        if (ColorUtils.calculateContrast(color, surface) >= minimum) return color
        for (i in 1..10) {
            val mixed = ColorUtils.blendARGB(color, ink, i * .1f)
            if (ColorUtils.calculateContrast(mixed, surface) >= minimum) return mixed
        }
        return ink
    }
    private val muted = readable(colors.onSurfaceVariant.toArgb())
    private val accent = colors.primary.toArgb()
    private val teal = colors.secondary.toArgb()
    private val track = colors.outlineVariant.toArgb()
    private val strongAccent = readable(accent)
    private val bar = readable(accent, 3.0)
    private val pickupBar = readable(teal, 3.0)
    private val body = context.resources.getFont(R.font.body)
    private val bold = context.resources.getFont(R.font.emphasis)
    private val display = context.resources.getFont(R.font.display)
    private val scale = settings.fontScale.coerceIn(.85f, 2f)
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val kind get() = data.kind

    /** Cap total bitmap allocation across all alternative sizes of one RemoteViews. */
    fun bitmap(width: Float, height: Float, density: Float, alternatives: Int = 1): Bitmap {
        val w = width.coerceIn(32f, 1200f)
        val h = height.coerceIn(32f, 1200f)
        val maxPixels = 760_000f / alternatives.coerceAtLeast(1)
        val d = min(density, sqrt(maxPixels / (w * h)))
        val out = createBitmap((w * d).roundToInt().coerceAtLeast(1),
            (h * d).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            scale(out.width / w, out.height / h)
            draw(this, w, h)
        }
        return out
    }

    fun canStart(w: Float, h: Float) = allowStart && kind == WidgetKind.Focus && !data.notice &&
        data.startMinutes != null && data.end == 0L && w >= 130f && h >= 60f

    fun draw(canvas: Canvas, w: Float, h: Float) = with(canvas) {
        val radius = min(24f, min(w, h) * .30f)
        fill(background)
        drawRoundRect(0f, 0f, w, h, radius, radius, paint)
        val pad = min(20f, min(w, h) * .115f).coerceAtLeast(5f)
        val area = RectF(pad, pad, w - pad, h - pad)
        if (!data.notice && kind == WidgetKind.Goal) {
            goal(area)
        } else if (!data.notice && kind == WidgetKind.Screen && look.plain && (w < 134f || h < 55f)) {
            simpleScreen(area)
        } else if (!data.notice && kind == WidgetKind.Focus) {
            focus(area, w, h)
        } else if (w < 111f && h >= 168f && !look.plain && !data.notice) {
            column(area)
        } else if (w < 111f || h < 55f || (w < 134f && h < 92f && !canStart(w,h))) {
            compact(area)
        } else if (data.notice) {
            summary(area, centered = w < 190f || h > w)
        } else if (kind == WidgetKind.Apps) {
            ranking(area)
        } else if (!look.plain && kind == WidgetKind.Network) {
            network(area)
        } else if (!look.plain && data.bins.isNotEmpty()) {
            history(area)
        } else {
            summary(area, centered = area.width() < 184f || area.height() > area.width() * 1.35f)
        }
    }

    private fun fill(color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
    }

    private fun measure(value: String, size: Float, font: Typeface): Float {
        paint.typeface = font
        paint.textSize = size
        paint.textScaleX = 1f
        paint.letterSpacing = if (font == display) -.022f else 0f
        return paint.measureText(value)
    }

    /** y is the optical center. Reserve a complete line before drawing any optional text. */
    private fun Canvas.text(value: String, x: Float, y: Float, width: Float, size: Float,
        color: Int = ink, font: Typeface = body, align: Paint.Align = Paint.Align.LEFT, shrink: Boolean = true,
        keep: Boolean = false) {
        if (width <= 0 || value.isEmpty()) return
        fill(color)
        paint.typeface = font
        paint.textSize = size
        paint.textScaleX = 1f
        paint.letterSpacing = if (font == display) -.022f else 0f
        paint.textAlign = align
        if (shrink) {
            // Bitmap-backed launcher canvases can round glyph advances differently
            // after a font-size change. Measure the fitted run before deciding it fits.
            repeat(2) {
                val need = paint.measureText(value)
                if (need > width) paint.textSize = max(min(10f, size), paint.textSize * width / need * .975f)
            }
        }
        // Keep the unit with a numeric value, even for the smallest grid at 200% font scale.
        val measured = paint.measureText(value)
        val numeric = keep || (font == display && value.any { it.isDigit() })
        if (numeric && measured > width) paint.textScaleX = width / measured
        val str = if (!numeric && measured > width)
            TextUtils.ellipsize(value, paint, width, TextUtils.TruncateAt.END).toString() else value
        drawText(str, x, y - (paint.ascent() + paint.descent()) / 2f, paint)
        paint.textScaleX = 1f
    }

    private fun Canvas.center(value: String, x: Float, y: Float, width: Float, size: Float,
        color: Int = ink, face: Typeface = display) = text(value, x, y, width, size, color, face, Paint.Align.CENTER)

    private fun Canvas.stroke(color: Int, x: Float, y: Float, x2: Float, y2: Float, weight: Float) {
        paint.strokeWidth = weight
        paint.strokeCap = Paint.Cap.ROUND
        fill(color)
        drawLine(x, y, x2, y2, paint)
    }

    private fun Canvas.symbol(x: Float, y: Float, size: Float, color: Int = accent) {
        withSave {
            translate(x - size / 2, y - size / 2)
            scale(size / 24, size / 24)
            fun line(a: Int,b: Int,c: Int,d: Int) = stroke(color,a.toFloat(),b.toFloat(),c.toFloat(),d.toFloat(),2.15f)
            fun circle(cx: Float, cy: Float, r: Float) {
                paint.color = color
                paint.strokeWidth = 2.15f
                paint.style = Paint.Style.STROKE
                drawCircle(cx, cy, r, paint)
            }
            when (kind) {
                WidgetKind.Screen -> {
                    line(4,3,4,21); line(20,3,20,21); line(1,12,9,12)
                    line(9,12,11,7); line(11,7,14,17); line(14,17,16,12); line(16,12,23,12)
                }
                WidgetKind.Goal -> {
                    circle(12f,12f,9f); circle(12f,12f,4f)
                    fill(color); drawCircle(12f,12f,1.2f,paint)
                }
                WidgetKind.Apps -> {
                    fill(color)
                    for (i in listOf(3f,13f)) for (j in listOf(3f,13f)) drawRoundRect(i,j,i+8f,j+8f,2.3f,2.3f,paint)
                }
                WidgetKind.Week -> {
                    line(4,20,4,14); line(9,20,9,7); line(14,20,14,11); line(19,20,19,3)
                }
                WidgetKind.Pickups -> {
                    circle(12f,18f,.5f)
                    paint.style = Paint.Style.STROKE
                    drawRoundRect(5.5f,2f,18.5f,22f,3f,3f,paint)
                    line(10,5,14,5)
                }
                WidgetKind.Network -> {
                    line(7,3,7,20); line(3,16,7,20); line(7,20,11,16)
                    line(17,21,17,4); line(13,8,17,4); line(17,4,21,8)
                }
                WidgetKind.Focus -> {
                    circle(12f,13.5f,8f); line(12,13,15,10); line(10,2,14,2)
                }
            }
        }
    }

    private val labelSize get() = min(18f, 13f * scale)
    private val noteSize get() = min(16f, 12f * scale)
    private fun Canvas.header(a: RectF, y: Float, centered: Boolean = false, showTime: Boolean = true) {
        if (data.title.isEmpty()) return
        val showStamp = showTime && !centered && data.stamp.isNotBlank() && a.width() >= 188f * min(1.25f,scale)
        val withIcon = a.width() >= 96f && !(look.plain && kind == WidgetKind.Screen)
        val title = if (a.width() < 100f && data.end <= 0L) kind.short else data.title
        val width = a.width() - (if (showStamp) noteSize * 5.8f else 0f)
        val icon = if (withIcon) labelSize + 9f else 0f
        val short = min(labelSize, max(11f, a.height() / 4f))
        paint.typeface = bold
        paint.textSize = short
        paint.letterSpacing = 0f
        val x = if (centered) a.left + max(0f, (width - icon - paint.measureText(title)) * .5f) else a.left
        if (withIcon) symbol(x + labelSize * .55f, y, labelSize + 2f)
        text(title, x + icon, y, width-icon, short, ink, bold)
        if (showStamp) text(data.stamp, a.right, y, noteSize * 5.6f, noteSize, if (data.stale) strongAccent else muted,
            body, Paint.Align.RIGHT)
        else if (data.stale) {
            fill(accent)
            drawCircle(a.right, y - 5f, 2.5f, paint)
        }
    }

    // The one-cell preview and a 1×4 placement share a width. Let height buy a
    // second line of digits before fitting a duration into that narrow width.
    private fun Canvas.simpleScreen(a: RectF) {
        val width = a.width()
        val height = a.height()
        val label = if (data.stale) "Stale" else "Today"
        val showLabel = height >= 36f
        val lines = if (height >= 94f && width < 114f) data.value.split(' ') else listOf(data.value)
        val note = data.detail.takeIf { height >= 136f && it.isNotBlank() &&
            measure(it, 10f, bold) <= width }
        val gap = min(14f, height * .075f)
        val caption = min(noteSize, height * .24f)
        val top = if (showLabel) caption + gap else 0f
        val bottom = if (note != null) noteSize + gap else 0f
        val desired = min(if (height < 80f) 20f else 54f * scale,
            min((height - top - bottom) / lines.size / 1.12f, width * .82f))
        val longest = lines.maxOf { measure(it, desired, display) }
        val size = desired * min(1f, width / longest)
        val line = size * 1.12f
        val y = a.centerY() - (line * lines.size + top + bottom) / 2
        if (showLabel) center(label, a.centerX(), y + caption / 2, width, caption, muted, bold)
        lines.forEachIndexed { i, part ->
            center(part, a.centerX(), y + top + (i + .5f) * line, width, size)
        }
        if (note != null) center(note, a.centerX(), y + top + line * lines.size + gap + noteSize / 2,
            width, noteSize, muted, bold)
    }

    // A one-column strip has room for more than a centered tile. Keep time and units
    // legible by stacking the parts and using the lower half for the relevant detail.
    private fun Canvas.column(a: RectF) {
        val cx = a.centerX()
        val width = a.width()
        val height = a.height()
        if (kind == WidgetKind.Apps) {
            val rows = data.apps.take((height / (64f + noteSize * 1.5f)).toInt().coerceIn(1,4))
            val row = min(94f, height / rows.size)
            val first = a.centerY() - row * rows.size / 2f
            rows.forEachIndexed { i, item ->
                val y = first + (i + .5f)*row
                badge(item, cx, y-19f, min(30f,width*.62f), i)
                text(item.label, cx, y + 7f, width, noteSize, muted, bold, Paint.Align.CENTER, shrink = false)
                center(item.time, cx, y + 28f, width, min(21f, min(17f * scale, width * .4f)))
            }
            return
        }
        val foot = if (data.bins.isNotEmpty()) min(114f,height*.36f) else
            if (kind == WidgetKind.Network && data.footer.isNotEmpty()) 68f else 42f
        val main = min(127f, height-foot)
        val top = a.centerY() - (main+foot)/2
        symbol(cx,top+12f,22f)
        val label = if (data.stale) "Stale" else kind.short
        center(label,cx,top+35f,width, min(14f,labelSize), muted, bold)
        val parts = if (kind == WidgetKind.Network) listOf(data.value) else data.value.split(' ',limit = 2)
        val line = min((main - 52f) / parts.size, 28f)
        val start = top+45f+(main-45f-line*parts.size)/2
        parts.forEachIndexed { i, part ->
            center(part, cx, start+(i+.5f)*line, width,line)
        }
        val y = top + main
        if (data.bins.isNotEmpty()) {
            val unlocks = kind == WidgetKind.Pickups && data.detail != "Today" && foot >= 72f
            if (unlocks) text(data.detail, cx, y + noteSize / 2, width, noteSize,
                muted, bold, Paint.Align.CENTER, keep = true)
            chart(RectF(a.left, y + if (unlocks) noteSize + 8f else 4f, a.right, y + foot - 4f))
        } else {
            val rows = listOf(data.detail,data.footer).filter { it.isNotBlank() }.take(if (foot > 48f) 2 else 1)
            rows.forEachIndexed { i, row ->
                val centerY = y + (i + .5f) * foot / rows.size
                val network = kind == WidgetKind.Network && rows.size == 2
                val labelText = if (network) row.substringBefore(' ') else row.substringAfterLast(' ')
                val number = if (network) row.substringAfter(' ') else row.substringBeforeLast(' ',"")
                center(labelText,cx,centerY - 7f,width,12f,if (i == 0) strongAccent else readable(teal),bold)
                text(number,cx,centerY + 7f,width,13f,ink,bold,Paint.Align.CENTER,keep = true)
            }
        }
    }

    private fun Canvas.compact(a: RectF) {
        val cx = a.centerX()
        val cy = a.centerY()
        val tall = a.height() >= 87f
        val value = if (data.notice && a.width() < 72 && data.value != "HyprTrack")
            when (data.value) {
                "Set up" -> "Set up"
                "Refresh" -> "Refresh"
                "Set goal" -> "Goal"
                else -> "—"
            } else data.value
        val extra = when {
            data.apps.isNotEmpty() -> data.apps.first().label
            data.stale -> "Stale"
            else -> kind.short
        }
        val size = if (tall) min(25f, 22f * scale) else min(a.height() * .38f, 22f * scale)
        if (!data.title.isBlank() && a.height() > 32) {
            if (data.apps.isNotEmpty()) badge(data.apps.first(), cx, cy - if (tall) 25f else a.height() * .25f,
                min(25f, a.height() * .40f),0)
            else symbol(cx, cy - if (tall) 25f else a.height() * .25f, min(22f,a.height() * .40f))
        }
        val compactValue = if (a.width() < 54f && !data.notice) value.replace(" ", "") else value
        center(compactValue, cx, cy + if (tall || data.title.isEmpty()) 0f else a.height() * .21f, a.width(), size)
        if (tall && data.title.isNotEmpty()) center(extra, cx, cy + 21f, a.width(), noteSize, muted, bold)
        if (data.stale && !tall) { fill(accent); drawCircle(a.right - 2f, a.top + 2f, 2f, paint) }
    }

    private fun Canvas.summary(a: RectF, centered: Boolean) {
        val h = a.height()
        val second = when {
            data.stale -> "Last " + data.stamp
            kind == WidgetKind.Week && data.bins.contains(null) -> data.footer
            else -> data.detail
        }
        if (!centered && a.width() >= 208f && a.width() >= h * 1.85f && second.isNotBlank()) {
            val split = a.left + a.width() * .53f
            val left = RectF(a.left, a.top, split - 8f, a.bottom)
            val size = min(44f * scale, max(14f, (h - labelSize - 7f) * .78f))
            header(left,a.centerY() - size*.55f, showTime = false)
            text(data.value,left.left,a.centerY()+labelSize*.70f,left.width(),size,ink,display)
            val last = data.footer.takeIf { it.isNotBlank() && it != second && !(kind == WidgetKind.Network && data.stale) }
            val dy = if (last != null) min(h*.20f,noteSize*.83f) else 0f
            text(second,a.right,a.centerY()-dy,a.right-split,noteSize,muted,bold,Paint.Align.RIGHT,keep=true)
            if (last != null) text(last,a.right,a.centerY()+dy,a.right-split,noteSize,muted,body,Paint.Align.RIGHT,keep=true)
            return
        }
        val extra = second.isNotBlank() && h >= labelSize + noteSize + 43f
        val reserve = if (kind == WidgetKind.Network) 52f else 80f
        val footer = extra && data.footer.isNotEmpty() && data.footer != second &&
            !(kind == WidgetKind.Network && data.stale) && h >= labelSize + noteSize * 2 + reserve
        val label = if (data.title.isBlank()) 0f else labelSize + 8f
        val space = h - label - (if (extra) noteSize + 7f else 0f) - (if (footer) noteSize + 4f else 0f)
        val size = min((if (data.notice) 27f else 52f) * scale, max(15f, space * .83f))
        val y = a.centerY() - (if (extra) (noteSize + 7f) / 2f else 0f) -
            (if (footer) (noteSize + 4f) / 2f else 0f) + label / 2f
        val x = if (centered) a.centerX() else a.left
        val align = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
        header(a, y - size * .58f - label / 2, centered, !data.stale)
        text(data.value, x, y, a.width(), size, ink, display, align)
        if (extra) text(second, x, y + size * .6f + noteSize * .8f, a.width(), noteSize, muted, bold, align, keep = !data.notice)
        if (footer) text(data.footer, x, y + size * .6f + noteSize * 2.1f + 3, a.width(), noteSize, muted, body, align, keep = true)
    }

    private fun Canvas.history(a: RectF) {
        val weekly = kind == WidgetKind.Week
        val side = a.width() >= 218f && a.width() >= a.height() * 2.20f
        if (side) {
            val split = a.left + a.width() * .44f
            summary(RectF(a.left, a.top, split - 9f, a.bottom), false)
            chart(RectF(split, a.top + 2f, a.right, a.bottom - 2f))
            return
        }
        val h = a.height()
        if (h < labelSize + 59) { summary(a, true); return }
        val spacious = h >= 141f
        val labelHeight = labelSize + if (spacious) 11f else 6f
        val valueSize = min((if (spacious) 46f else 34f) * scale, max(18f, (h - labelHeight) * .44f))
        val line = a.top + labelHeight + valueSize * .5f
        header(a, a.top + labelSize * .58f)
        val sub = when {
            weekly && data.bins.contains(null) -> data.footer
            else -> data.detail
        }
        val beside = sub.isNotEmpty() && a.width() >= 244 * scale.coerceAtMost(1.25f)
        val under = !beside && spacious && sub.isNotEmpty()
        text(data.value, a.left, line, a.width() * if (beside) .56f else 1f, valueSize, ink, display)
        if (beside) text(sub, a.right, line + valueSize * .15f, a.width() * .42f, noteSize, muted, bold, Paint.Align.RIGHT)
        if (under) text(sub, a.left, line + valueSize * .64f + noteSize/2f, a.width(), noteSize, muted)
        val top = line + valueSize * .63f + (if (under) noteSize + 4f else 0f) + if (spacious) 12f else 4f
        chart(RectF(a.left, top, a.right, a.bottom))
    }

    private fun Canvas.chart(a: RectF) {
        if (a.height() <= 6 || a.width() < 28f) return
        val week = kind == WidgetKind.Week
        val pickups = kind == WidgetKind.Pickups
        val showLabels = a.width() >= 87f && (a.height() >= 53f || (week && a.height() >= 36f))
        val label = min(noteSize, if (week) a.width() / 9f else a.width() / 9.8f).coerceAtLeast(9f)
        val bottom = a.bottom - (if (showLabels) label + 6f else 0f) - (if (week) 5f else 0f)
        // Keep the same hour as the spoken peak. Grouped bins can move the peak
        // and would turn an unobserved hour into part of a measured one.
        val series = data.bins
        val peak = series.peakIndex()
        val top = peak?.let { series[it] } ?: 1L
        val step = a.width() / series.size
        // Fit the whole week as one axis. Mixing "M", "Tue" and "W"
        // makes the chart look uneven at common four-column widths.
        val weekdayWidth = step - 2f
        val longest = if (week && showLabels) data.labels.maxOf { measure(it, label, bold) } else 0f
        val weekdaySize = if (longest > weekdayWidth) label * weekdayWidth / longest * .97f else label
        val initials = weekdaySize < min(9f, label)
        val bw = min(36f, step * if (week) .7f else .67f)
        val marker = min(3.25f, step * .36f)
        val markPeak = peak != null && bottom - a.top >= 14 && marker >= 1f
        val span = bottom - a.top - if (markPeak) marker * 2 + 2f else 0f
        val full = if (pickups) pickupBar else bar
        val dot = min(bw, 6f)
        val dots = pickups && span >= 26f && dot >= 3f && top <= ((span + 1.6f) / (dot + 1.6f)).toInt()
        val normal = readable(ColorUtils.blendARGB(paper, full, .72f), 3.0)
        series.forEachIndexed { index, amount ->
            val slot = if (rtl && week) series.lastIndex - index else index
            val x = a.left + (slot + .5f) * step
            val today = week && index == series.lastIndex
            val high = when {
                amount == null || amount <= 0 -> 0f
                dots -> amount * (dot + 1.6f) - 1.6f
                else -> min(span, max(if (pickups) 5f else 3f, amount.toFloat() / top * span))
            }
            fill(if (index == peak) full else normal)
            when {
                amount == null -> Unit
                amount == 0L -> {
                    fill(muted)
                    drawRect(x - bw * .44f, bottom - 1.4f, x + bw * .44f, bottom, paint)
                }
                dots -> repeat(amount.toInt()) { k ->
                    drawCircle(x, bottom - dot / 2f - k * (dot + 1.6f), dot / 2f, paint)
                }
                else -> {
                    val r = min(bw * .48f, if (week) 6f else 4f)
                    drawRoundRect(x - bw / 2f, bottom - high, x + bw / 2f, bottom, r, r, paint)
                }
            }
            if (markPeak && index == peak) {
                fill(ink)
                drawCircle(x, bottom - high - 2f - marker, marker, paint)
            }
            if (today) stroke(ink, x - bw * .35f, bottom + 3f, x + bw * .35f, bottom + 3f, 2f)
            if (showLabels && week) {
                val name = data.labels[index]
                val short = if (initials) name.take(1) else name
                center(short, x, a.bottom - label * .5f, weekdayWidth,
                    if (initials) label else weekdaySize, if (today) ink else muted, bold)
            }
        }
        if (showLabels && !week) {
            val y = a.bottom - label * .5f
            text("12 AM",a.left,y,a.width()*.31f,label,muted)
            if (a.width() > 135) center("12 PM",a.centerX(),y,a.width()*.32f,label,muted,body)
            text("11 PM",a.right,y,a.width()*.31f,label,muted,body,Paint.Align.RIGHT)
        }
    }

    private fun Canvas.goal(a: RectF) {
        val ratio = data.fraction ?: 0f
        val color = if (ratio > 1) readable(colors.error.toArgb()) else bar
        val h = a.height()
        val caption = min(noteSize, h * .32f)
        val gap = min(10f, h * .08f)
        val diameter = min(a.width(), h - caption * 1.25f - gap)
        val ring = !look.plain && diameter >= 76f
        val statusColor = if (ratio > 1) color else ink
        if (!ring) {
            val label = if (h >= 76f) labelSize + 6f else 0f
            val footer = if (h >= 128f && a.width() >= 100f) noteSize + 6f else 0f
            val size = min(52f * scale, min(a.width() * .49f,
                (h - label - footer - caption * 1.2f - gap) * .83f))
            val y = a.centerY() + (label - footer - caption * 1.2f - gap) / 2
            if (label > 0f) center("Goal", a.centerX(), y - size * .6f - label / 2,
                a.width(), labelSize, muted, bold)
            center(data.value, a.centerX(), y, a.width(), size)
            val status = y + size * .6f + gap + caption * .6f
            text(data.detail, a.centerX(), status, a.width(), caption, statusColor, bold, Paint.Align.CENTER, keep = true)
            if (footer > 0f) text(data.footer, a.centerX(), status + footer, a.width(), noteSize,
                muted, body, Paint.Align.CENTER, keep = true)
            return
        }
        val side = a.width() >= diameter + 144f
        val radius = diameter / 2
        val cx = if (side) a.right - radius else a.centerX()
        val cy = a.centerY() - (caption * 1.25f + gap) / 2
        val weight = (radius * .16f).coerceIn(4f, 14f)
        val r = radius - weight / 2
        val bounds = RectF(cx - r, cy - r, cx + r, cy + r)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = weight
        paint.color = track
        drawArc(bounds, 128f, 284f, false, paint)
        if (ratio > 0) {
            paint.color = color
            drawArc(bounds, 128f, 284f * min(1f, ratio), false, paint)
        }
        if (side) {
            val left = RectF(a.left, a.top, cx - radius - 12f, a.bottom)
            header(left, a.centerY() - labelSize, showTime = false)
            text(data.footer, left.left, a.centerY() + labelSize, left.width(), noteSize, muted, bold, keep = true)
        } else {
            center("Goal", cx, cy - radius * .44f, radius * 1.2f, min(noteSize, radius * .25f), muted, bold)
        }
        center(data.value, cx, cy, radius * 1.46f, min(radius * .55f, 48f * scale))
        if (radius >= 52f) symbol(cx, cy + radius * .65f, min(23f, radius * .35f), color)
        text(data.detail, cx, cy + radius + gap + caption * .625f, if (side) diameter else a.width(),
            caption, statusColor, bold, Paint.Align.CENTER, keep = true)
    }

    private fun Canvas.network(a: RectF) {
        val share = data.fraction
        val split = a.width() >= 239f && a.width() >= a.height() * 2f
        val row = noteSize * 1.35f + 3f
        val gap = min(10f, a.height() * .06f)
        val legend = listOf(data.detail, data.footer)
        val horizontal = !split && legend.all { measure(it, noteSize, bold) + 19f <= a.width() / 2 }
        val bands = if (horizontal) 1 else 2
        val strip = if (share == null) 0f else 8f + gap
        val primary = row * bands + strip
        val stacked = data.labels.any { measure(it, noteSize, body) + 10f > a.width() / 2 }
        val secondary = gap + (if (stacked) 2 else 1) * row
        val both = !split && a.height() >= primary + secondary + gap + 69f
        val block = primary + if (both) secondary else 0f
        if (split && a.height() < primary || !split && a.height() < block + gap + 43f) {
            summary(a, a.width() < 155f)
            return
        }
        val details = if (split) RectF(a.left + a.width() * .46f, a.centerY() - block / 2, a.right, a.centerY() + block / 2)
            else RectF(a.left, a.bottom - block, a.right, a.bottom)
        val heading = if (split) RectF(a.left, a.top, details.left - 10f, a.bottom) else
            RectF(a.left, a.top, a.right, details.top - gap)
        val size = min(heading.height() * .54f, 46f * scale)
        header(heading, heading.centerY() - size * .57f)
        text(data.value, heading.left, heading.centerY() + labelSize * .6f + 2f, heading.width(), size, ink, display)
        if (share != null) {
            val edge = details.left + details.width() * share
            fun segment(left: Float, right: Float, color: Int) {
                if (right <= left) return
                fill(color)
                drawRoundRect(left, details.top, right, details.top + 8f, 4f, 4f, paint)
            }
            segment(details.left, edge - if (share < 1f) 1f else 0f, bar)
            segment(edge + if (share > 0f) 1f else 0f, details.right, pickupBar)
        }
        val span = if (horizontal) details.width() / 2f else details.width()
        legend.forEachIndexed { i, entry ->
            val x = details.left + if (horizontal) i * span else 0f
            val y = details.top + strip + row * .5f + if (horizontal) 0f else row * i
            if (share != null) {
                fill(if (i == 0) bar else pickupBar)
                drawCircle(x + 3.5f, y, 3.5f, paint)
            }
            val inset = if (share == null) 0f else 13f
            text(entry, x + inset, y, span - inset - 2f, noteSize, ink, bold, keep = true)
        }
        if (both) {
            val width = if (stacked) a.width() else a.width() * .49f
            val y = a.bottom - row / 2
            text(data.labels[0], a.left, y - if (stacked) row else 0f, width, noteSize, muted, keep = true)
            text(data.labels[1], if (stacked) a.left else a.right, y, width, noteSize, muted,
                body, if (stacked) Paint.Align.LEFT else Paint.Align.RIGHT, keep = true)
        }
    }

    private fun Canvas.badge(app: WidgetApp, x: Float, y: Float, size: Float, index: Int) {
        val icon = icons[app.id]
        val color = if (index % 2 == 0) accent else teal
        val radius = size / 2
        if (icon == null) {
            val background = ColorUtils.blendARGB(paper, color, .14f)
            fill(background)
            drawCircle(x,y,radius,paint)
            fill(readable(color, surface = background))
            val u = size / 32
            if (badgeKind(app.id) == BadgeKind.HOME) {
                drawPath(Path().apply {
                    moveTo(x - 10*u, y - u)
                    lineTo(x, y - 9*u)
                    lineTo(x + 10*u, y - u)
                    lineTo(x + 7*u, y - u)
                    lineTo(x + 7*u, y + 8*u)
                    lineTo(x + 2*u, y + 8*u)
                    lineTo(x + 2*u, y + 2*u)
                    lineTo(x - 2*u, y + 2*u)
                    lineTo(x - 2*u, y + 8*u)
                    lineTo(x - 7*u, y + 8*u)
                    lineTo(x - 7*u, y - u)
                    close()
                }, paint)
            } else {
                for (i in 0..3) {
                    val left = x + (if (i % 2 == 0) -8 else 1) * u
                    val top = y + (if (i < 2) -8 else 1) * u
                    drawRoundRect(left, top, left + 7*u, top + 7*u, 2*u, 2*u, paint)
                }
            }
        } else {
            fill(ink)
            drawBitmap(icon,null,RectF(x-radius,y-radius,x+radius,y+radius),paint)
        }
    }

    private fun Canvas.ranking(a: RectF) {
        val head = labelSize + 7f
        val available = a.height() - head
        val wide = a.width() >= 167f
        val minimum = if (wide) labelSize + 18f else labelSize + noteSize + 16f
        val count = if (look.plain) 1 else (available / minimum).toInt().coerceAtLeast(1)
        val rows = data.apps.take(count)
        if (rows.size == 1 && (look.plain || !wide) && a.height() >= 84f) {
            val app = rows.first()
            val cx = a.centerX()
            val cy = a.centerY()
            val icon = min(48f, a.height() * .32f)
            val size = min(32f, a.height() * .22f)
            val top = cy - (icon + labelSize + size + 12f) / 2
            badge(app, cx, top + icon / 2, icon, 0)
            text(app.label, cx, top + icon + 6f + labelSize / 2, a.width(), labelSize, ink, bold,
                Paint.Align.CENTER, shrink = false)
            center(app.time, cx, top + icon + labelSize + 12f + size / 2, a.width(), size)
            return
        }
        val row = min(available / rows.size, if (wide) 55f else 66f)
        val first = a.centerY() - (head + row * rows.size) / 2f
        val showHeader = row >= labelSize + 3f
        val durationWidth = rows.maxOf { measure(it.time, noteSize, bold) } + 2f
        val icon = min(row * .68f, 30f)
        val left = a.left + icon + 8f
        val stacked = !wide && row >= labelSize + noteSize + 8f
        val line = wide && row >= labelSize + 20f && !look.plain
        val nameWidth = a.right - left - if (stacked) 0f else durationWidth + 7f
        if (showHeader) header(a, first + labelSize * .5f)
        rows.forEachIndexed { i, app ->
            val y = if (showHeader) first + head + (i + .5f) * row else a.centerY()
            val base = y - when {
                stacked -> (noteSize + 4f) * .5f
                line -> 5f
                else -> 0f
            }
            if (nameWidth >= labelSize) {
                badge(app, a.left + icon / 2, y, icon, i)
                text(app.label, left, base, nameWidth, labelSize, ink, bold, shrink = false)
            } else {
                text(app.label, a.left, base, a.width() - durationWidth - 6f, labelSize, ink, bold, shrink = false)
            }
            if (stacked) text(app.time, left, y + (labelSize + 4f) * .5f, a.right - left, noteSize, muted, bold, keep = true)
            else text(app.time, a.right, base, durationWidth, noteSize, muted, bold, Paint.Align.RIGHT, keep = true)
            if (line) {
                val top = base + labelSize * .65f + 3f
                fill(track)
                drawRoundRect(left, top, a.right, top + 4f, 2f, 2f, paint)
                fill(if (i == 0) bar else pickupBar)
                drawRoundRect(left, top, left + max(3f, (a.right - left) * app.fraction.coerceIn(0f, 1f)),
                    top + 4f, 2f, 2f, paint)
            }
        }
    }

    private fun Canvas.focus(a: RectF, w: Float, h: Float) {
        val play = canStart(w,h)
        if (play) {
            // The native play target occupies the last 60dp. Keep the report tap separate.
            val center = if (rtl) 36f else w - 36f
            val y = h/2
            fill(accent)
            drawCircle(center,y,21f,paint)
            fill(colors.onPrimary.toArgb())
            drawPath(Path().apply {
                moveTo(center-5f,y-8f); lineTo(center+8f,y); lineTo(center-5f,y+8f); close()
            },paint)
            val labelArea = if (rtl) RectF(center + 29f, a.top, a.right, a.bottom)
                else RectF(a.left, a.top, center - 29f, a.bottom)
            if (labelArea.width() < 100f && a.height() >= 86f) {
                // Both supporting lines span the full square, clear of the centered play button.
                val offset = min(a.height() / 2f - noteSize * .6f, 54f)
                header(a, y - offset, centered = true)
                center(data.value,labelArea.centerX(),y,labelArea.width(), min(36f*scale, labelArea.width()*.48f))
                text(data.detail,a.centerX(),y+offset,a.width(),noteSize,muted,bold,Paint.Align.CENTER,keep=true)
            } else if (!look.plain && a.height() >= 106f && labelArea.width() >= 100f) {
                focusDial(labelArea)
            } else if (labelArea.width() > 188f && a.height() < 82f) {
                val split = labelArea.left + labelArea.width() * .46f
                focusTime(RectF(labelArea.left, a.top, split - 6f, a.bottom))
                text(data.detail, split, y, labelArea.right - split, noteSize, muted, bold, keep = true)
            } else focusTime(labelArea)
        } else if (!look.plain && a.width() >= 192f && a.height() >= 72f && data.end > 0) {
            val r = min(a.width()*.18f,a.height()*.43f)
            val x = a.right - r
            val y = a.centerY()
            fill(ColorUtils.blendARGB(paper,accent,.14f))
            drawCircle(x,y,r,paint)
            val end = Instant.ofEpochMilli(data.end).atZone(ZoneId.systemDefault())
            fun hand(minutes: Float, length: Float, color: Int) {
                val a = minutes * PI / 30.0
                stroke(color,x,y,x+r*length*sin(a).toFloat(),y-r*length*cos(a).toFloat(),r*.095f)
            }
            hand(end.hour * 5f + end.minute/12f,.47f,ink)
            hand(end.minute.toFloat(),.74f,accent)
            focusTime(RectF(a.left,a.top,x-r-12f,a.bottom))
        } else if (!look.plain && data.startMinutes != null && a.height() >= 106f && a.width() >= 100f) {
            focusDial(a)
        } else focusTime(a)
    }

    private fun Canvas.focusDial(a: RectF) {
        val dial = min(a.height() * .5f - noteSize * 1.4f, a.width() * .44f)
        val cx = a.centerX()
        val cy = a.centerY()
        repeat(60) { i ->
            val angle = i * PI / 30.0
            val inner = dial - (if (i % 5 == 0) dial * .15f else dial * .072f)
            val dx = sin(angle).toFloat()
            val dy = -cos(angle).toFloat()
            stroke(if (i < (data.startMinutes ?: 0)) accent else track,
                cx + dx * dial, cy + dy * dial, cx + dx * inner, cy + dy * inner,
                if (i % 5 == 0) 2.1f else 1.25f)
        }
        center("Focus", cx, cy - dial * .29f, dial * 1.24f, min(noteSize, dial * .28f), muted, bold)
        center(data.value, cx, cy + dial * .145f, dial * 1.35f, dial * .54f)
        text(data.detail, cx, cy + dial + noteSize * .8f, a.width(), noteSize, muted, bold,
            Paint.Align.CENTER, keep = true)
    }

    private fun Canvas.focusTime(a: RectF) {
        val title = if (data.end > 0 && a.width() < 88f) "Ends" else data.title
        val heading = min(labelSize, a.height() * .31f)
        val showDone = a.height() >= 80f
        val done = if (showDone) noteSize * 1.3f + 5f else 0f
        val size = min(42f * scale, min(a.width() * .48f, (a.height() - done - heading * 1.25f) * .80f))
        val y = a.centerY() + (heading * 1.25f - done) * .5f
        text(title, a.centerX(), y - size * .6f - heading * .62f, a.width(), heading,
            muted, bold, Paint.Align.CENTER, keep = true)
        center(data.value, a.centerX(), y, a.width(), size)
        if (showDone) {
            val line = y + size * .6f + done * .5f
            if (a.width() < 80f && a.height() >= 116f) {
                center(data.detail.substringBeforeLast(' '), a.centerX(), line, a.width(), noteSize, muted, bold)
                text("completed", a.centerX(), line + noteSize * 1.3f, a.width(),
                    noteSize, muted, bold, Paint.Align.CENTER, keep = true)
            } else text(data.detail, a.centerX(), line, a.width(), noteSize, muted, bold, Paint.Align.CENTER, keep = true)
        }
    }
}

internal fun Context.widgetIcons(reading: WidgetReading): Map<String, Bitmap> = buildMap {
    val identities = tracker.identities.value
    for (app in reading.apps) identities.icon(app.id)?.let { put(app.id, it) }
}
