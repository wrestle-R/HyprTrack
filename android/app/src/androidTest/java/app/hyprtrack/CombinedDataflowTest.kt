package app.hyprtrack

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class CombinedDataflowTest {
    @get:Rule val ui = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val date = LocalDate.of(2026, 7, 16)
    private val inspected = mutableListOf<String>()

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    private fun show(phone: List<Day>?, desktop: List<Day>) {
        val source = DesktopSource("fixture", desktop, phone, 0)
        val days = desktop.map { day -> mergeDesktopDay(day, phone?.find { it.date == day.date }, false) }
        val report = Report(days)
        val state = State(days = days, today = days.last().date,
            labels = mapOf("web" to "Browser", "desktop:web" to "Browser"))
        val range = ReportRange(date, days.last().date)
        val filters = FlowFilters(app.getSharedPreferences("dataflow-test", Context.MODE_PRIVATE))
        filters.source = "Mobile"
        ui.setContent {
            HyprTheme {
                CompositionLocalProvider(LocalDesktopSource provides source, LocalSaveableStateRegistry provides null) {
                    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().testTag("dataflow")) {
                        dataflow(state, report, range, null, filters, remote = true, wide = false) { inspected += it }
                    }
                }
            }
        }
    }

    private fun reveal(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.onNodeWithTag("dataflow").performScrollToNode(matcher)
        return ui.onNode(matcher).performScrollTo().assertIsDisplayed()
    }

    @Test fun differentDatesDoNotImplyBothDevicesReportedEveryDay() {
        val next = date.plusDays(1)
        val phone = Day(next, networks = 3, traffic = mapOf("web" to Transfer(80, 20)),
            wifi = mapOf("web" to Transfer(60, 10)), mobile = mapOf("web" to Transfer(20, 10)),
            networkThrough = next.start(ZoneOffset.UTC) + MINUTE, zoneId = "UTC")
        val desktop = Day(date, networks = 4, traffic = mapOf("desktop:web" to Transfer(200, 40)))
        show(listOf(phone), listOf(desktop, Day(next)))

        reveal(hasText("Partial total"))
        reveal(hasText(formatBytes(340)))
        reveal(hasText(formatBytes(280)))
        reveal(hasText(formatBytes(60)))
        reveal(hasText("Phone 1 of 2", substring = true) and hasText("Desktop 1 of 2", substring = true))
        ui.onNodeWithText("days measured", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Last reading", substring = true).assertDoesNotExist()
        for (section in listOf("Partial total", "Apps & services")) {
            reveal(hasText(section))
            ui.onNodeWithText("Wi-Fi").assertDoesNotExist()
            ui.onNodeWithText("Mobile").assertDoesNotExist()
        }
        ui.onNodeWithText("archived apps", substring = true).assertDoesNotExist()
        val browser = hasClickAction() and hasText("Browser")
        reveal(browser and hasText("Phone ·", substring = true)).assertTextContains(formatBytes(100)).performClick()
        reveal(browser and hasText("Desktop ·", substring = true)).assertTextContains(formatBytes(240)).performClick()
        ui.runOnIdle { assertEquals(listOf("web", "desktop:web"), inspected) }
    }

    @Test fun emptyPhoneHistoryDoesNotImplyZeroTraffic() {
        show(emptyList(), listOf(Day(date, networks = 4)))
        reveal(hasText("Partial total"))
        reveal(hasText("No reading"))
        reveal(hasText("Phone 0 of 1", substring = true) and hasText("Desktop 1 of 1", substring = true))
        ui.onNodeWithText("Unavailable").assertDoesNotExist()
    }

    @Test fun measuredZeroCountsForCoverage() {
        val desktop = Day(date, networks = 4, traffic = mapOf("desktop:web" to Transfer(200, 40)))
        show(listOf(Day(date, networks = 1, wifi = emptyMap())), listOf(desktop))
        reveal(hasText(formatBytes(0)))
        reveal(hasText("Phone 1 of 1", substring = true) and hasText("Desktop 1 of 1", substring = true))
        ui.onNodeWithText("No reading").assertDoesNotExist()
        ui.onNodeWithText("Partial total").assertDoesNotExist()
    }

    @Test fun desktopAloneKeepsItsOwnCoverage() {
        show(null, listOf(Day(date, networks = 4)))
        reveal(hasText("1 of 1 days measured", substring = true))
        ui.onNodeWithText("Partial total").assertDoesNotExist()
        ui.onNodeWithText("Phone").assertDoesNotExist()
    }

    @Test fun openingAnAppFromDataflowShowsTransfersFirstAndKeepsTheReportReadOnly() {
        val id = "desktop:web"
        val days = listOf(Day(date, apps = mapOf(id to 4 * MINUTE),
            networks = 4, traffic = mapOf(id to Transfer(800, 201))))
        val state = State(days = days, today = date, labels = mapOf(id to "Browser"))
        ui.setContent {
            HyprTheme {
                CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                    AppDetail(state, Report(days), ReportRange(date, date), id, null,
                        remote = true, wide = false, networkFirst = true) {}
                }
            }
        }
        ui.onNodeWithText("Data usage").assertIsDisplayed()
        ui.onNodeWithText(formatBytes(1001)).assertIsDisplayed()
        ui.onNodeWithText("Desktop · Read only").assertIsDisplayed()
        ui.onNodeWithText("Daily average").assertDoesNotExist()
        ui.onNodeWithText("Add limit").assertDoesNotExist()
    }
}
