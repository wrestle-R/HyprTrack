package app.hyprtrack

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

internal fun wallTime(minutes: Int): LocalTime = LocalTime.ofSecondOfDay(minutes * 60L)

internal data class ReminderWindow(val due: LocalDate?, val next: Long)

// Build every occurrence from its local date. Adding 24 hours would move a daily
// reminder by an hour at a daylight-saving transition.
internal fun reminderWindow(now: ZonedDateTime, minutes: Int, weekdays: Boolean, since: Long): ReminderWindow {
    val time = wallTime(minutes)
    val stamp = now.toInstant().toEpochMilli()
    var due: LocalDate? = null
    for (offset in -1L..3L) {
        val date = now.toLocalDate().plusDays(offset)
        if (weekdays && date.dayOfWeek.value > 5) continue
        val event = date.atTime(time).atZone(now.zone).toInstant().toEpochMilli()
        if (event > stamp) return ReminderWindow(due, event)
        if (event >= since && stamp - event < 60 * MINUTE) due = date
    }
    error("A weekday must occur within three days")
}

internal data class BedtimeUsage(val date: LocalDate, val used: Long?, val partial: Boolean)

// Only intersect actual foreground sessions with the selected interval. An
// archived daily total cannot tell us how much happened during the night.
internal fun bedtimeUsage(
    days: List<Day>, now: ZonedDateTime, bedtime: Int, wake: Int
): List<BedtimeUsage> {
    require(bedtime != wake)
    val last = now.toLocalDate().let { if (now.toLocalTime() < wallTime(bedtime)) it.minusDays(1) else it }
    val stamp = now.toInstant().toEpochMilli()
    return (0L..6L).map { back ->
        val date = last.minusDays(back)
        val next = if (wake < bedtime) date.plusDays(1) else date
        val from = date.atTime(wallTime(bedtime)).atZone(now.zone).toInstant().toEpochMilli()
        val end = next.atTime(wallTime(wake)).atZone(now.zone).toInstant().toEpochMilli()
        val through = minOf(end, stamp)
        var ms = 0L
        var covered = 0L
        for (day in days) {
            val sessions = day.sessions ?: continue
            val zone = ZoneId.of(day.zoneId)
            val start = maxOf(from, day.date.start(zone))
            val stop = minOf(through, day.date.plusDays(1).start(zone))
            if (stop <= start) continue
            ms += sessions.sumOf {
                (minOf(stop, it.end) - maxOf(start, it.start)).coerceAtLeast(0)
            }
            if (day.coverageFrom != null && day.coverageThrough != null) {
                covered += (minOf(stop, day.coverageThrough) - maxOf(start, day.coverageFrom)).coerceAtLeast(0)
            }
        }
        BedtimeUsage(date, ms.takeIf { covered > 0 || ms > 0 }, covered < end - from)
    }
}

internal fun dataWarning(mobileBytes: Long, goalMB: Int): Int? {
    if (goalMB <= 0) return null
    val bytes = goalMB * 1_000_000L
    return when {
        mobileBytes >= bytes -> 100
        mobileBytes >= bytes * 4 / 5 -> 80
        else -> null
    }
}

internal data class PomodoroBreak(val round: Int, val remaining: Long)

internal fun pomodoroBreak(completed: Int, short: Int, long: Int, late: Long): PomodoroBreak {
    val round = (completed.coerceAtLeast(0) % 4) + 1
    val duration = (if (round == 4) long else short).coerceIn(1, 60) * MINUTE
    return PomodoroBreak(round, duration - late.coerceIn(0L, duration))
}

internal fun focusMinutes(minutes: Long) = if (minutes == 1L) "1 minute" else "$minutes minutes"

internal fun focusTimeDescription(seconds: Long, running: Boolean): String {
    val minutes = seconds / 60
    val remainder = seconds % 60
    if (!running) return "Session length, ${focusMinutes(minutes)}"
    val partial = if (remainder == 1L) "1 second" else "$remainder seconds"
    return when {
        minutes == 0L -> "$partial remaining"
        remainder == 0L -> "${focusMinutes(minutes)} remaining"
        else -> "${focusMinutes(minutes)}, $partial remaining"
    }
}
