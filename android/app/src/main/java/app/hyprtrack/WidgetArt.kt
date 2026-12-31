package app.hyprtrack

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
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
) {
    private val colors = hyprScheme(context, if (look.theme == "app") settings.theme else look.theme,
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    private val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    private val paper = colors.surface.toArgb()
    private val ink = colors.onSurface.toArgb()
    private val muted = colors.onSurfaceVariant.toArgb()
    private val accent = colors.primary.toArgb()
    private val teal = colors.secondary.toArgb()
    private val track = colors.outlineVariant.toArgb()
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

    fun canStart(w: Float, h: Float) = data.startMinutes != null && w >= 130f && h >= 60f

    fun draw(canvas: Canvas, w: Float, h: Float) = with(canvas) {
        val radius = min(24f, min(w, h) * .30f)
        fill(ColorUtils.setAlphaComponent(paper, (255 * look.opacity / 100).coerceIn(0, 255)))
        drawRoundRect(0f, 0f, w, h, radius, radius, paint)
        val pad = min(20f, min(w, h) * .115f).coerceAtLeast(5f)
        val area = RectF(pad, pad, w - pad, h - pad)
        if (w < 111f && h >= 168f && !look.plain && !data.notice) {
            column(area)
        } else if (w < 111f || h < 55f || (w < 134f && h < 92f && !canStart(w,h))) {
            compact(area)
        } else if (data.notice) {
            summary(area, centered = w < 190f || h > w)
        } else if (kind == WidgetKind.Apps) {
            ranking(area)
        } else if (kind == WidgetKind.Focus) {
            focus(area, w, h)
        } else if (!look.plain && kind == WidgetKind.Goal) {
            goal(area)
        } else if (!look.plain && kind == WidgetKind.Network) {
            network(area)
        } else if (!look.plain && data.bins.isNotEmpty()) {
            history(area)
        } else {
            summary(area, centered = w < 214f || h > w)
        }
    }

    private fun fill(color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
    }

    /** y is the optical center. Reserve a complete line before drawing any optional text. */
    private fun Canvas.text(value: String, x: Float, y: Float, width: Float, size: Float,
        color: Int = ink, font: Typeface = body, align: Paint.Align = Paint.Align.LEFT, shrink: Boolean = true) {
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
        val numeric = font == display && value.any { it.isDigit() }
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
        val withIcon = a.width() >= 96f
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
        if (showStamp) text(data.stamp, a.right, y, noteSize * 5.6f, noteSize, if (data.stale) accent else muted,
            body, Paint.Align.RIGHT)
        else if (data.stale) {
            fill(accent)
            drawCircle(a.right, y - 5f, 2.5f, paint)
        }
    }

    // A one-column strip has room for more than a centered tile. Keep time and units
    // legible by stacking the parts and using the lower half for the relevant detail.
    private fun Canvas.column(a: RectF) {
        val cx = a.centerX()
        val width = a.width()
        val height = a.height()
        if (kind == WidgetKind.Apps) {
            val rows = data.apps.take((height / 76f).toInt().coerceIn(1,4))
            val row = min(94f, height / rows.size)
            val first = a.centerY() - row * rows.size / 2f
            rows.forEachIndexed { i, item ->
                val y = first + (i + .5f)*row
                badge(item, cx, y-19f, min(30f,width*.62f), i)
                center(item.label, cx, y+6f, width, min(12f,noteSize), muted, bold)
                center(item.time, cx, y+23f, width, min(17f*scale,width*.4f))
            }
            return
        }
        val foot = if (data.bins.isNotEmpty()) min(93f,height*.32f) else
            if (kind == WidgetKind.Network && data.footer.isNotEmpty()) 68f else 42f
        val main = min(127f, height-foot)
        val top = a.centerY() - (main+foot)/2
        symbol(cx,top+12f,22f)
        val label = if (data.end > 0) "Ends" else if (data.stale) "Stale" else kind.short
        center(label,cx,top+35f,width, min(14f,labelSize), muted, bold)
        val parts = data.value.split(' ',limit = 2)
        val line = min((main - 52f) / parts.size, 28f)
        val start = top+45f+(main-45f-line*parts.size)/2
        parts.forEachIndexed { i, part ->
            center(part, cx, start+(i+.5f)*line, width,line)
        }
        val y = top + main
        if (data.bins.isNotEmpty()) {
            chart(RectF(a.left,y+4f,a.right,y+foot-4f))
        } else {
            val rows = listOf(data.detail,data.footer).filter { it.isNotBlank() }.take(if (foot > 48f) 2 else 1)
            rows.forEachIndexed { i, row ->
                val centerY = y + (i + .5f) * foot / rows.size
                val network = kind == WidgetKind.Network && rows.size == 2
                val labelText = if (network) row.substringBefore(' ') else row.substringAfterLast(' ')
                val number = if (network) row.substringAfter(' ') else row.substringBeforeLast(' ',"")
                center(labelText,cx,centerY - 7f,width,12f,if (i == 0) accent else teal,bold)
                center(number,cx,centerY + 7f,width,13f,ink,bold)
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
            data.end > 0 -> "Ends"
            data.stale -> "Stale"
            else -> kind.short
        }
        val size = min(a.height() * .38f, 22f * scale)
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
        val second = if (data.stale) "Last " + data.stamp else data.detail
        if (!centered && a.width() >= 208f && a.width() >= h * 1.85f && second.isNotBlank()) {
            val split = a.left + a.width() * .53f
            val left = RectF(a.left, a.top, split - 8f, a.bottom)
            val size = min(44f * scale, max(14f, (h - labelSize - 7f) * .78f))
            header(left,a.centerY() - size*.55f, showTime = false)
            text(data.value,left.left,a.centerY()+labelSize*.70f,left.width(),size,ink,display)
            val last = data.footer.takeIf { it.isNotBlank() && it != second }
            val dy = if (last != null) min(h*.20f,noteSize*.83f) else 0f
            text(second,a.right,a.centerY()-dy,a.right-split,noteSize,muted,bold,Paint.Align.RIGHT)
            if (last != null) text(last,a.right,a.centerY()+dy,a.right-split,noteSize,muted,body,Paint.Align.RIGHT)
            return
        }
        val extra = second.isNotBlank() && h >= labelSize + noteSize + 43f
        val footer = extra && data.footer.isNotEmpty() && data.footer != second && h >= labelSize + noteSize * 2 + 80
        val label = if (data.title.isBlank()) 0f else labelSize + 8f
        val space = h - label - (if (extra) noteSize + 7f else 0f) - (if (footer) noteSize + 4f else 0f)
        val size = min((if (data.notice) 27f else 52f) * scale, max(15f, space * .83f))
        val y = a.centerY() - (if (extra) (noteSize + 7f) / 2f else 0f) -
            (if (footer) (noteSize + 4f) / 2f else 0f) + label / 2f
        val x = if (centered) a.centerX() else a.left
        val align = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
        header(a, y - size * .58f - label / 2, centered, !data.stale)
        text(data.value, x, y, a.width(), size, ink, display, align)
        if (extra) text(second, x, y + size * .6f + noteSize * .8f, a.width(), noteSize, muted, bold, align)
        if (footer) text(data.footer, x, y + size * .6f + noteSize * 2.1f + 3, a.width(), noteSize, muted, body, align)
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
        val bottom = a.bottom - if (showLabels) label + 6f else 0f
        val span = bottom - a.top
        val period = if (week || a.width() >= 170f) 1 else if (a.width() >= 105f) 2 else 3
        val series = if (period == 1) data.bins else data.bins.chunked(period).map { part ->
            part.filterNotNull().takeIf { it.isNotEmpty() }?.sum()
        }
        val top = series.maxOf { it ?: 0 }.coerceAtLeast(1)
        val step = a.width() / series.size
        val bw = (step * (if (week) .7f else .64f)).coerceIn(1.6f, 36f)
        val selected = if (week) series.lastIndex else series.indexOf(top)
        val full = if (pickups) teal else accent
        // Each visible dot means one pickup. If a bin cannot fit, use bars throughout.
        val dot = min(bw, 6f)
        val dots = pickups && span >= 26f && dot >= 3f && top <= ((span + 1.6f) / (dot + 1.6f)).toInt()
        series.forEachIndexed { index, amount ->
            val x = a.left + (index + .5f) * step
            val observed = amount != null
            val focus = index == selected
            val fraction = (amount ?: 0L).toFloat() / top
            val high = max(min(3f, bw), fraction * span)
            val color = when {
                !observed || amount == 0L -> track
                focus -> full
                week -> ColorUtils.blendARGB(paper, accent, .43f)
                else -> ColorUtils.blendARGB(paper, full, .38f + fraction * .44f)
            }
            fill(color)
            when {
                !observed -> drawCircle(x,bottom-1.5f,1.25f,paint)
                amount == 0L -> drawCircle(x,bottom-1.5f,1.25f,paint)
                dots -> repeat(requireNotNull(amount).toInt()) { k ->
                    drawCircle(x, bottom - dot/2f - k * (dot+1.6f), dot/2f,paint)
                }
                else -> {
                    val r = min(bw * .48f, if (week) 6f else 4f)
                    drawRoundRect(x - bw/2f, bottom - high, x + bw/2f, bottom, r, r, paint)
                    if (!week && focus && amount != 0L && high > 11f && bw >= 4f) {
                        fill(ink)
                        drawCircle(x, bottom - high + bw.coerceAtMost(7f) / 2f, min(3.5f, bw / 2f), paint)
                    }
                }
            }
            if (showLabels && week) {
                val name = data.labels[index]
                val short = if (step < label * 2.6f) name.take(1) else name
                center(if (observed) short else "–", x, a.bottom-label*.5f, step-1f, label, if (focus) ink else muted, bold)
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
        val color = if (ratio > 1) colors.error.toArgb() else accent
        val side = a.width() >= a.height() * 1.48f && a.width() >= 161f
        val r = if (side) min(a.height()*.46f, a.width()*.214f) else
            min(a.width() * .455f, (a.height() - noteSize - 5f) * .484f)
        if (r < 19f) { summary(a,false); return }
        val cx = if (side) a.right - r - 1f else a.centerX()
        val cy = if (side) a.centerY() else a.top + r + (a.height() - r*2 - noteSize - 5f) * .4f
        val weight = (r * .18f).coerceIn(4.5f, 14f)
        val radius = r - weight / 2
        val ring = RectF(cx-radius, cy-radius, cx+radius,cy+radius)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = weight
        paint.color = track
        drawArc(ring, 128f, 284f, false, paint)
        if (ratio > 0) {
            paint.color = color
            drawArc(ring,128f, 284f * min(1f,ratio),false,paint)
        }
        if (side) {
            val left = RectF(a.left,a.top,cx-r-10f,a.bottom)
            summary(left,false)
            symbol(cx,cy, r*.87f,color)
        } else {
            val label = r >= 41f
            if (label) center("Goal",cx,cy-r*.35f,r*1.35f,min(noteSize,r*.26f),muted,bold)
            center(data.value,cx,cy+if (label) r*.09f else 0f,r*1.41f,min(r*.55f,48f*scale))
            symbol(cx,cy+radius*.83f,min(23f,r*.39f),color)
            center(data.detail,cx,cy+r + noteSize*.52f,a.width(),noteSize,if (ratio > 1) color else ink,bold)
        }
    }

    private fun Canvas.network(a: RectF) {
        val share = data.fraction
        val split = a.width() >= 239f && a.width() >= a.height() * 2f
        val legend = data.footer.isNotEmpty()
        if ((!split && a.height() < 91f) || !legend) { summary(a, a.width() < 155); return }
        val labelsSideBySide = !split && a.width() >= 216f * min(scale,1.28f)
        val gap = min(13f, a.height() * .07f)
        val row = noteSize + 6f
        val both = a.height() > 162f && !split
        val stacked = a.width() < 198f
        val reserve = if (both) row * (if (stacked) 2 else 1) + 5f else 0f
        val details = if (split) RectF(a.left + a.width() * .49f, a.top, a.right, a.bottom) else
            RectF(a.left, a.bottom - (if (labelsSideBySide) row else row*2) - reserve - gap - 9f, a.right, a.bottom)
        val heading = if (split) RectF(a.left, a.top, details.left-10f,a.bottom) else
            RectF(a.left,a.top,a.right,details.top - gap)
        if (heading.height() < 43) { summary(a,true); return }
        val size = min(heading.height() * .54f, 46f * scale)
        val center = heading.centerY()
        header(heading,center - size * .57f)
        text(data.value,heading.left, center + labelSize*.6f + 2f,heading.width(),size,ink,display)
        val trackTop = details.top + if (split) (details.height() - 2*row - gap - 9f - reserve)/2 else 0f
        val edge = details.left + details.width() * (share ?: 0f)
        fun segment(left: Float,right: Float,color: Int) {
            if (right > left) {
                fill(color)
                drawRoundRect(left,trackTop,right,trackTop + 9f,4f,4f,paint)
            }
        }
        if (share != null) {
            segment(details.left,edge - if (share < 1f) 1f else 0f,accent)
            segment(edge + if (share > 0f) 1f else 0f,details.right,teal)
        } else segment(details.left,details.right,track)
        val span = if (labelsSideBySide) details.width() / 2f else details.width()
        listOf(data.detail, data.footer).forEachIndexed { i, entry ->
            val x = details.left + if (labelsSideBySide) i*span else 0f
            val y = trackTop + 9 + gap + row*.5f + if (labelsSideBySide) 0f else row*i
            fill(if (i == 0) accent else teal)
            drawCircle(x + 3.5f, y, 3.5f, paint)
            text(entry,x+13f,y,span-15f,noteSize,ink,bold)
        }
        if (both) {
            val space = if (stacked) a.width() else a.width() * .49f
            val line = a.bottom - noteSize/2f
            text(data.labels[0], a.left, line - if (stacked) row else 0f, space,noteSize,muted)
            text(data.labels[1], if (stacked) a.left else a.right, line,space,noteSize,muted,body,
                if (stacked) Paint.Align.LEFT else Paint.Align.RIGHT)
        }
    }
private fun Canvas.badge(app: WidgetApp, x: Float, y: Float, size: Float, index: Int) {
        val icon = icons[app.id]
        val color = if (index % 2 == 0) accent else teal
        val radius = size / 2
        if (icon == null) {
            fill(ColorUtils.blendARGB(paper, color, .14f))
            drawCircle(x,y,radius,paint)
            val initial = app.label.take(Character.charCount(app.label.codePointAt(0))).uppercase()
            center(initial,x,y,size*.84f,size*.57f,color)
        } else {
            withSave {
                clipPath(Path().apply { addCircle(x,y,radius,Path.Direction.CW) })
                fill(ink)
                drawBitmap(icon,null,RectF(x-radius,y-radius,x+radius,y+radius),paint)
            }
        }
    }

    private fun Canvas.ranking(a: RectF) {
        val head = labelSize + 7f
        val available = a.height() - head
        val wide = a.width() >= 167f
        val minimum = (if (wide) 30f else 44f) * min(scale,1.45f)
        val maxRows = (available / minimum).toInt().coerceAtLeast(1)
        val rows = data.apps.take(if (look.plain) 1 else maxRows)
        val row = min(available / rows.size, if (wide) 55f else 66f)
        val first = a.centerY() - (head + row * rows.size) / 2f
        if (rows.size == 1 && (look.plain || !wide) && a.height() >= 84f) {
            val app = rows.first()
            val cx = a.centerX()
            val cy = a.centerY()
            val icon = min(48f,a.height() * .33f)
            badge(app,cx,cy-icon*.77f,icon,0)
            center(app.label,cx,cy+noteSize*.45f,a.width(),labelSize,ink,bold)
            center(app.time,cx,cy + noteSize*1.56f + min(14f, a.height()*.067f),a.width(),min(32f,a.height()*.22f))
            return
        }
        header(a,first+labelSize*.5f)
        rows.forEachIndexed { i, app ->
            val y = first + head + (i+.5f) * row
            val icon = min(row * .68f,30f)
            badge(app,a.left+icon/2,y,icon,i)
            val left = a.left + icon + 9f
            val line = wide && row > 33 && !look.plain
            val stacked = !wide && row >= 33f
            val base = if (stacked) y-8f else if (line) y-5f else y
            val stamp = if (stacked) 0f else min(a.width() * .44f, noteSize * 4.6f)
            text(app.label,left,base,a.right-left-stamp, min(labelSize+1f,row*.42f),ink,bold,shrink=false)
            if (stacked) text(app.time,left,y+8,a.right-left,min(noteSize,13f),muted)
            else text(app.time,a.right,base,stamp - 2f,noteSize,muted,bold,Paint.Align.RIGHT)
            if (line) {
                val top = y + 6.5f
                fill(track)
                drawRoundRect(left,top,a.right,top+4f,2f,2f,paint)
                fill(if (i == 0) accent else ColorUtils.blendARGB(paper,accent,.58f))
                drawRoundRect(left,top,left+max(3f,(a.right-left)*app.fraction.coerceIn(0f,1f)),top+4f,2f,2f,paint)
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
                center(data.detail,a.centerX(),y+offset,a.width(),noteSize,muted,bold)
            } else if (!look.plain && a.height() >= 96f && labelArea.width() >= 100f) {
                val dial = min(labelArea.height()*.42f, labelArea.width()*.44f)
                val cx = labelArea.centerX()
                repeat(60) { i ->
                    val angle = i * PI / 30.0
                    val outer = dial
                    val inner = dial - (if (i % 5 == 0) dial*.15f else dial*.072f)
                    val dx = sin(angle).toFloat()
                    val dy = -cos(angle).toFloat()
                    stroke(if (i < (data.startMinutes ?: 0)) accent else track,
                        cx+dx*outer,y+dy*outer,cx+dx*inner,y+dy*inner, if (i%5==0) 2.1f else 1.25f)
                }
                center("Focus",cx,y - dial*.29f,dial*1.24f,min(noteSize,dial*.28f),muted,bold)
                center(data.value,cx,y+dial*.145f,dial*1.35f,dial*.54f)
            } else summary(labelArea,false)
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
            summary(RectF(a.left,a.top,x-r-12f,a.bottom),false)
        } else summary(a,true)
    }
}

internal fun Context.widgetIcons(reading: WidgetReading): Map<String, Bitmap> = buildMap {
    for (app in reading.apps) {
        try {
            put(app.id, packageManager.getApplicationIcon(app.id).toBitmap(96,96))
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            // Uninstalled, renamed or invisible on this Android version. Use its initial.
        } catch (_: SecurityException) {
            // Managed profiles can deny icon access.
        }
    }
}
