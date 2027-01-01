package app.hyprtrack

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.time.LocalDate
import java.time.ZoneId

// Compiled only into the network-free walkthrough package. No connectivity
// state is created. Use the real charts, reducer, navigation and date controls.
private fun sampleDesktop(date: LocalDate, zone: ZoneId): Day {
    val shift = date.dayOfYear % 9
    fun use(id: String, h: Int, m: Int, length: Int): AppSession {
        val at = date.atTime(h,m).atZone(zone).toInstant().toEpochMilli()
        return AppSession("desktop:$id", at, at + length * MINUTE)
    }
    return Day(date, zoneId = zone.id, networks = 4, traffic = mapOf(
        "desktop:studio" to Transfer(780_000_000, 120_000_000),
        "desktop:web" to Transfer(610_000_000, 81_000_000)
    )).withSessions(listOf(
        use("mail", 8, 18, 31), use("studio", 9, 10 + shift, 86),
        use("web", 10, 54, 48), use("studio", 11, 46, 41),
        use("web", 13, 28, 57), use("code", 14, 46, 89 - shift),
        use("studio", 16, 29, 67), use("mail", 18, 3, 20),
        use("code", 19, 45, 45 + shift)
    ))
}

@Composable internal fun WalkthroughReport(s: State, from: LocalDate, through: LocalDate,
    content: @Composable (State,List<Day>,Boolean) -> Unit) {
    val range = remember(from, through) { ReportRange(from, through) }
    var index by remember { mutableIntStateOf(-1) }
    var both by remember { mutableStateOf(false) }
    val rows = observedDays(range) ?: return ReportPending()
    val desktop = remember(rows) { rows.map { sampleDesktop(it.date, ZoneId.systemDefault()) } }
    Column(Modifier.fillMaxSize()) {
        DeviceTabs(index < 0, both, listOf("Demo laptop"), index) { selected, together ->
            index = selected
            both = together
        }
        if (index < 0) {
            content(s, rows, false)
            return@Column
        }
        val phone = rows.takeIf { both }
        val mapped = remember(phone,desktop) {
            val local = phone.orEmpty().associateBy { it.date }
            desktop.map { mergeDesktopDay(it, local[it.date], includeSessions = false) }
        }
        val series = remember(phone,desktop,range) {
            fun spans(days: List<Day>) = days.flatMap { d -> d.sessions.orEmpty().map { Span(it.start,it.end) } }
            if (phone == null) null else combinedSeries(phone, desktop, spans(phone), spans(desktop),
                ZoneId.systemDefault(), from, through)
        }
        val overlap = if (!both) null else Overlap(rows.sumOf { it.total }, desktop.sumOf { it.total },
            series?.sumOf { it.simultaneous!! }, series?.sumOf { it.combined!! })
        val source = DesktopSource("walkthrough", desktop, phone, 0, "Demo laptop")
        val labels = s.labels + mapOf("desktop:studio" to "Lumen Studio", "desktop:web" to "Orbit Browser",
            "desktop:mail" to "Finch Mail", "desktop:code" to "Cedar Code")
        CompositionLocalProvider(LocalDesktopSource provides source, LocalOverlap provides overlap,
            LocalCombinedSeries provides series) {
            content(s.copy(days = mapped, labels = labels, limits = emptyMap()), mapped, true)
        }
    }
}
