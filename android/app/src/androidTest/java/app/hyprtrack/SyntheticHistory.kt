package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId

// Only used by JourneysTest after its disposable/debug checks. No installed
// package names, notification records or Android activity events are inputs.
internal object SyntheticHistory {
    const val NOTES = "org.example.notes"
    private const val READER = "org.example.reader"
    private const val MUSIC = "org.example.music"
    private const val MAPS = "org.example.maps"
    private const val MESSAGES = "org.example.messages"

    val labels = mapOf(
        NOTES to "Field Notes", READER to "Bookshelf", MUSIC to "Wave Radio",
        MAPS to "City Atlas", MESSAGES to "Postcard"
    )

    fun seed(app: Tracker, days: Int, wellbeing: Boolean = false) {
        val today = app.state.value.today
        val prefs = app.prefs.edit()
            .putBoolean("wrappedPreview", true)
            .putString("category:$NOTES", "Writing")
            .putString("class:$NOTES", "Productive")
            .putString("class:$READER", "Productive")
            .putString("class:$MUSIC", "Entertainment")
            .putString("class:$MAPS", "Neutral")
            .putString("class:$MESSAGES", "Distracting")
        if (wellbeing) prefs.putInt("goalMinutes", 240).putInt("dataGoalMB", 5000)
        check(prefs.commit())
        Ledger(app).use { db ->
            repeat(days) { age ->
                val date = today.minusDays(age.toLong())
                writeDay(db, date, age)
                if (wellbeing && age % 3 != 1) {
                    val start = date.atTime(10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    db.addFocus(start, date, if (age % 4 == 0) 50 * MINUTE else 25 * MINUTE)
                }
            }
        }
    }

    private fun writeDay(db: Ledger, date: LocalDate, age: Int) {
        val zone = ZoneId.systemDefault()
        val start = date.start(zone)
        val end = if (age == 0) date.atTime(22, 35).atZone(zone).toInstant().toEpochMilli()
            else date.plusDays(1).start(zone)
        val variation = age * 7 % 13
        val weekend = date.dayOfWeek.value >= 6
        val events = sequence {
            suspend fun SequenceScope<Event>.session(hour: Int, id: String, minutes: Int) {
                val at = date.atTime(hour, 5).atZone(zone).toInstant().toEpochMilli()
                val stop = at + minutes * MINUTE
                yield(Event(at, Change.WAKE))
                yield(Event(at, Change.HIDDEN))
                yield(Event(at, Change.OPEN, id))
                yield(Event(stop, Change.CLOSE, id))
                yield(Event(stop, Change.GUARD))
                yield(Event(stop, Change.SLEEP))
            }
            yield(Event(start, Change.SLEEP))
            session(7, MESSAGES, 6 + variation)
            session(8, MAPS, if (weekend) 8 else 23)
            session(9, NOTES, 37 + variation)
            session(11, MESSAGES, 10)
            session(12, READER, 24 - variation)
            session(14, NOTES, if (weekend) 17 else 29)
            session(16, MUSIC, 13 + variation)
            session(18, MAPS, 14)
            session(19, MESSAGES, 9)
            session(20, READER, if (weekend) 33 else 18)
            session(22, MUSIC, 11)
        }
        val day = usage(date, zone, end, events)
        fun mb(down: Int, up: Int) = Transfer(down * 1_000_000L, up * 1_000_000L)
        val wifi = mapOf(
            MUSIC to mb(184 + variation * 8, 4), READER to mb(35, 2),
            MESSAGES to mb(48, 19), NOTES to mb(13, 7)
        )
        val mobile = mapOf(MAPS to mb(42, 3), MUSIC to mb(85, 1), MESSAGES to mb(11 + variation, 6))
        val totals = (wifi.keys + mobile.keys).associateWith {
            (wifi[it] ?: Transfer()) + (mobile[it] ?: Transfer())
        }
        db.replace(day, NetworkDay(3, totals, wifi, mobile, start, end))
    }
}
