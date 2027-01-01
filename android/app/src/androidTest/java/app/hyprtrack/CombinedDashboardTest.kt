package app.hyprtrack

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

class CombinedDashboardTest {
    @get:Rule val ui = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val date = LocalDate.of(2026, 7, 16)
    private val range = ReportRange(date, date)
    private val zone = ZoneOffset.UTC

    // One timetable drives the rankings, the daily total and all 24 chart columns.
    private fun at(time: String) = date.atTime(LocalTime.parse(time)).toInstant(zone).toEpochMilli()
    private fun visit(id: String, start: String, end: String) = AppSession(id, at(start), at(end))
    private val day = Day(date, zoneId = zone.id, coverageFrom = date.start(zone),
        coverageThrough = date.plusDays(1).start(zone))
    private val phone = day.withSessions(listOf(
        visit("radio", "06:52", "07:05"), visit("maps", "07:23", "07:42"),
        visit("chat", "08:05", "08:16"), visit("post", "08:38", "08:46"),
        visit("chat", "09:34", "09:40"), visit("chat", "10:23", "10:30"),
        visit("chat", "11:48", "11:54"), visit("maps", "12:30", "12:47"),
        visit("recipes", "13:22", "13:30"), visit("chat", "14:19", "14:30"),
        visit("chat", "15:22", "15:33"), visit("radio", "16:12", "16:20"),
        visit("maps", "17:24", "17:44"), visit("chat", "18:41", "18:49"),
        visit("chat", "20:31", "20:43"), visit("radio", "21:50", "22:10"),
        visit("chat", "22:30", "22:43")
    )).copy(networks = 1, traffic = mapOf(
        "chat" to Transfer(286_000_000, 54_000_000), "maps" to Transfer(118_000_000, 2_000_000),
        "radio" to Transfer(39_000_000, 1_000_000)
    ))
    private val desktop = day.withSessions(listOf(
        visit("desktop:mail", "08:40", "09:10"), visit("desktop:studio", "09:10", "10:26"),
        visit("desktop:web", "10:34", "11:21"), visit("desktop:studio", "11:21", "12:07"),
        visit("desktop:team", "12:10", "12:32"), visit("desktop:web", "13:26", "14:07"),
        visit("desktop:studio", "14:07", "15:18"), visit("desktop:mail", "15:36", "16:02"),
        visit("desktop:web", "16:02", "16:49"), visit("desktop:code", "16:55", "17:30"),
        visit("desktop:code", "18:36", "19:12"), visit("desktop:studio", "20:14", "20:59")
    )).copy(networks = 4, traffic = mapOf(
        "desktop:studio" to Transfer(1_640_000_000, 420_000_000),
        "desktop:web" to Transfer(968_000_000, 72_000_000)
    ))
    private fun Day.spans() = requireNotNull(sessions).map { Span(it.start, it.end) }
    private val source = DesktopSource("studio", listOf(desktop.copy(sessions = null,
        sessionCounts = emptyMap(), appHours = emptyMap())), listOf(phone), 0)
    private val series = requireNotNull(combinedSeries(listOf(phone), source.days,
        phone.spans(), desktop.spans(), zone, date, date))
    private val totals = overlapOf(phone.total, desktop.total, phone.spans(), desktop.spans())
    private val state = State(ready = true, allowed = true, today = date.plusDays(1),
        updated = date.plusDays(1).start(zone),
        days = listOf(mergeDesktopDay(source.days.single(), phone, includeSessions = false)),
        labels = mapOf("chat" to "Ripple Chat", "maps" to "Trail Maps", "radio" to "Wave Radio",
            "post" to "Postcard", "recipes" to "Pantry", "desktop:studio" to "Lumen Studio",
            "desktop:web" to "Orbit Browser", "desktop:code" to "Cedar Code",
            "desktop:team" to "Relay Chat", "desktop:mail" to "Finch Mail"))

    private var dark by mutableStateOf(false)
    private var verified by mutableStateOf(true)
    private var labels by mutableStateOf(state.labels)
    private val inspected = mutableListOf<String>()
    private val destinations = mutableListOf<String>()
    private val choices = mutableListOf<Pair<Int, Boolean>>()

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        // The test host has no live report, paired peer or persisted theme changes.
        ui.setContent {
            HyprTheme {
                MaterialTheme(colorScheme = hyprScheme(app, if (dark) "dark" else "light", dark)) {
                    Surface(Modifier.fillMaxSize(), color = base) { ReportScreen() }
                }
            }
        }
    }

    @Composable private fun ReportScreen() {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().testTag("report-screen"),
            contentAlignment = Alignment.TopCenter) {
            val scale = LocalDensity.current.fontScale
            val compact = maxWidth < 360.dp * scale
            val wide = maxWidth >= 920.dp && scale < 1.5f
            val pad = if (maxWidth >= 800.dp) 24.dp else 16.dp
            Column(Modifier.widthIn(max = if (wide) 1100.dp else 680.dp).fillMaxSize()
                .padding(horizontal = pad)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!compact) Mark(28)
                    Title("HyprTrack", if (compact) 19 else 22, modifier = Modifier.weight(1f))
                    Note(if (compact) date.shortDate() else range.label)
                }
                DeviceTabs(phone = false, both = true, names = listOf("Studio laptop"), selected = 0) { index, both ->
                    choices += index to both
                }
                CombinedDashboard(state.copy(labels = labels), range, source,
                    if (verified) totals else Overlap(phone.total, desktop.total, null, null),
                    series.takeIf { verified }, wide, inspect = { inspected += it }, go = { destinations += it })
            }
        }
    }

    private fun reportList() = ui.onNode(hasScrollToIndexAction() and
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    private fun reveal(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        reportList().performScrollToNode(matcher)
        return ui.onNode(matcher).performScrollTo().assertIsDisplayed()
    }

    private fun checkDeviceTimes() {
        ui.onNode(hasText("Phone") and hasText("3h 18m")).assertIsDisplayed()
        ui.onNode(hasText("Desktop") and hasText("8h 42m")).assertIsDisplayed()
    }

    @Test fun sharedTimeCountsOnceAndTappingAnHourCanBeReset() {
        assertEquals(24, series.size)
        assertEquals(Overlap(198 * MINUTE, 522 * MINUTE, 72 * MINUTE, 648 * MINUTE), totals)
        assertEquals(totals, Overlap(series.sumOf { it.phone }, series.sumOf { it.desktop },
            series.sumOf { requireNotNull(it.simultaneous) }, series.sumOf { requireNotNull(it.combined) }))
        ui.onNodeWithTag("combined-total").assertIsDisplayed().assertTextEquals("10h 48m")
        ui.onNodeWithText("1h 12m of shared time", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("2h 6m phone only, 1h 12m both, 7h 30m desktop only").assertIsDisplayed()
        val root = ui.onNodeWithTag("report-screen").getUnclippedBoundsInRoot()
        for (name in listOf("This phone", "Studio laptop", "Combined")) {
            val tab = ui.onNode(hasText(name) and hasClickAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
            check(tab.left >= root.left && tab.right <= root.right) { "Clipped device switch" }
        }
        checkDeviceTimes()
        ui.onNodeWithTag("combined-incomplete").assertDoesNotExist()
        captureBoth("overview")

        val chart = reveal(hasTestTag("combined-chart")).assertIsNotSelected()
        ui.onNodeWithTag("combined-reset").assertDoesNotExist()
        chart.performTouchInput { click(Offset(width * 17.5f / 24, centerY)) }
        chart.assertIsSelected().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            "5 PM to 6 PM, 44m total, 14m phone only, 6m both, 24m desktop only"))
        reveal(hasText(hourWindow(17)))
        reveal(hasText("Desktop only"))
        ui.onNode(hasText("Phone only") and hasText("14m")).assertIsDisplayed()
        ui.onNode(hasText("Both") and hasText("6m")).assertIsDisplayed()
        ui.onNode(hasText("Desktop only") and hasText("24m")).assertIsDisplayed()
        val viewport = reportList().getUnclippedBoundsInRoot()
        val heading = ui.onNodeWithText("By hour").assertIsDisplayed().getUnclippedBoundsInRoot()
        val lastKey = ui.onNode(hasText("Desktop only") and hasText("24m")).getUnclippedBoundsInRoot()
        check(heading.top >= viewport.top - 1.dp && lastKey.bottom <= viewport.bottom + 1.dp) {
            "Selected hour must show its heading and all three readings together"
        }
        captureBoth("hour")
        // A theme change should preserve the hour under inspection.
        ui.onNode(hasText("Both") and hasText("6m")).assertIsDisplayed()
        reveal(hasTestTag("combined-reset")).performClick()
        ui.onNodeWithTag("combined-reset").assertDoesNotExist()
        ui.onNodeWithText(hourWindow(17)).assertDoesNotExist()
        chart.assertIsNotSelected()
        ui.onNode(hasText("Both") and hasText("1h 12m")).assertExists()
    }

    @Test fun emptyHourStaysSelectedAcrossScrollingUntilReset() {
        val target = hasTestTag("combined-chart")
        reveal(target).performTouchInput { click(Offset(width * .5f / 24, centerY)) }
        reveal(hasText("Details"))
        reveal(target).assertIsSelected().assert(SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, "12 AM to 1 AM, 0m total, 0m phone only, 0m both, 0m desktop only"))
        reveal(hasTestTag("combined-reset")).performClick()
        ui.onNode(target).assertIsNotSelected()
        ui.onNodeWithText("Day total").assertExists()
    }

    @Test fun identicalAppNamesAnnounceTheirSourceAndOpenDifferentDetails() {
        ui.runOnIdle { labels = labels + mapOf("chat" to "Browser", "desktop:studio" to "Browser") }
        val browser = hasText("Browser") and hasClickAction()
        reveal(browser and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            "This phone · Read only")).assertTextContains("1h 25m").performClick()
        reveal(browser and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            "Desktop · Read only")).assertTextContains("3h 58m").performClick()
        ui.runOnIdle { assertEquals(listOf("chat", "desktop:studio"), inspected) }
    }

    @Test fun rankingsRouteEachAppToItsOwnDevice() {
        // On a wide display the heading can fit at the bottom of Overview
        // while the app rows are still offscreen. Approach it from below.
        reveal(hasText("Details"))
        reveal(hasText("All apps"))
        ui.onNodeWithTag("combined-app-phone-0").assertIsDisplayed()
        captureBoth("details")
        reveal(hasTestTag("combined-app-phone-0")).assertTextContains("Ripple Chat")
            .assertTextContains("1h 25m").performClick()
        reveal(hasTestTag("combined-app-desktop-0")).assertTextContains("Lumen Studio")
            .assertTextContains("3h 58m").performClick()
        ui.runOnIdle { assertEquals(listOf("chat", "desktop:studio"), inspected) }
        reveal(hasText("All apps")).performClick()
        reveal(hasText(formatBytes(3_600_000_000L)))
        reveal(hasText("Details")).performClick()
        ui.runOnIdle { assertEquals(listOf(APPS, FLOW), destinations) }

        ui.onNode(hasText("Combined") and hasClickAction()).assertIsSelected().performClick()
        ui.onNode(hasText("This phone") and hasClickAction()).performClick()
        ui.onNode(hasText("Studio laptop") and hasClickAction()).performClick()
        ui.runOnIdle { assertEquals(listOf(0 to true, -1 to false, 0 to false), choices) }
    }

    @Test fun missingIntervalsRemoveThePreviouslyVerifiedTotal() {
        ui.onNodeWithTag("combined-total").assertIsDisplayed()
        ui.runOnIdle { verified = false }
        ui.onNodeWithTag("combined-incomplete").assertIsDisplayed()
        ui.onNodeWithTag("combined-total").assertDoesNotExist()
        ui.onNodeWithTag("combined-chart").assertDoesNotExist()
        ui.onNodeWithText("10h 48m").assertDoesNotExist()
        ui.onNodeWithText("12h").assertDoesNotExist()
        checkDeviceTimes()
        captureBoth("unavailable")
    }

    private fun captureBoth(name: String) {
        val directory = File(app.filesDir, "combined")
        check(directory.isDirectory || directory.mkdirs())
        for (night in listOf(false, true)) {
            ui.runOnIdle { dark = night }
            ui.waitForIdle()
            val bitmap = ui.onNodeWithTag("report-screen").captureCommittedImage().asAndroidBitmap()
            try {
                val background = bitmap.getPixel(bitmap.width / 2, 2)
                assertEquals("Unexpected report background for $name", night, Color.luminance(background) < .5f)
                val file = File(directory, if (night) "$name-dark.png" else "$name.png")
                file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
        }
    }
}
