package app.hyprtrack

import kotlin.math.min

// Artwork and touch coordinates use the same two panes. Stack them on a phone,
// or put the caption beside the illustration in a short window.
internal class StoryStage(w: Float, h: Float) {
    val wide = w > h * 1.16f
    val width = if (wide) 720f else 360f
    val scale = min(w / width, h / if (wide) 270f else 480f)
    val height = if (scale <= 0f) 0f else min(h / scale, if (wide) 420f else 676f)
    val left = (w - width * scale) / 2
    val top = (h - height * scale) / 2
    val artY = height * if (wide) .5f else .27f
    val textY = height * if (wide) .5f else .755f

    fun barAt(chapter: Chapter, x: Float, y: Float): Int? {
        val count = chapter.barCount
        if (count == 0 || scale <= 0) return null
        val u = (x - left) / scale
        val v = (y - top) / scale - artY
        if (u !in 12f..348f || v !in -110f..112f) return null
        return ((u - 18f) * count / 324f).toInt().coerceIn(0, count-1)
    }
}

internal val Chapter.barCount get() = when (this) {
    Chapter.MONTHS -> 12
    Chapter.CLOCK -> 24
    else -> 0
}
