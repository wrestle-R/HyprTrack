package app.hyprtrack

data class Overlap(val phone: Long, val desktop: Long, val simultaneous: Long?, val combined: Long?)

internal data class Span(val start: Long, val end: Long) {
    init { require(end > start) }
}

// Merge end-exclusive epoch ranges. Touching boundaries have zero overlap,
// and duplicated or concurrent app callbacks cannot inflate a device total.
internal fun unionDuration(spans: List<Span>): Long {
    var end = Long.MIN_VALUE
    var total = 0L
    for (span in spans.sortedBy { it.start }) {
        if (span.end <= end) continue
        total += span.end - maxOf(end, span.start)
        end = span.end
    }
    return total
}

internal fun overlapOf(phone: Long, desktop: Long, local: List<Span>?, other: List<Span>?): Overlap {
    if (local == null || other == null || unionDuration(local) != phone || unionDuration(other) != desktop)
        return Overlap(phone, desktop, null, null)
    val combined = unionDuration(local + other)
    return Overlap(phone, desktop, phone + desktop - combined, combined)
}
