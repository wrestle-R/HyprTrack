package app.hyprtrack

import android.content.pm.ApplicationInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class SettingsIndexUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val routes = mutableListOf<String>()

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        assumeTrue(ui.activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        ui.setContent {
            val density = Density(LocalDensity.current.density, 2f)
            CompositionLocalProvider(LocalDensity provides density) {
                HyprTheme {
                    Box(Modifier.safeDrawingPadding().size(320.dp, 410.dp)) {
                        SettingsPage(State()) { routes.add(it) }
                    }
                }
            }
        }
    }

    @Test fun allDestinationsHaveOneReachableTouchTargetAtDoubleTextSize() {
        for (label in listOf("Connected devices", "Connection preferences", "Appearance", "Widgets",
            "Notifications", "Focus and wellbeing", "Tracking", "Classify apps", "Permissions", "Application exclusions",
            "Storage and retention", "Privacy", "Data export and import", "Troubleshooting", "About and updates")) {
            ui.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
        }
        ui.onNodeWithText("Tracking").assertTextContains("Usage Access is off")
    }

    @Test fun searchFindsBothConnectionRoutesByTheirHiddenKeywords() {
        val search = ui.onNode(hasSetTextAction()).assertHeightIsAtLeast(48.dp)
        for ((query, label) in listOf("qr desktop" to "Connected devices", "wifi local" to "Connection preferences")) {
            search.performScrollTo().performTextInput(query)
            search.performImeAction()
            ui.onNodeWithText("Appearance").assertDoesNotExist()
            ui.onNodeWithText(label).performScrollTo().assertIsDisplayed().performTouchInput { click() }
            ui.onNodeWithContentDescription("Clear search").performScrollTo().performClick()
            ui.onNodeWithText("Appearance").assertExists()
        }
        ui.runOnIdle { assertEquals(listOf("Connect", "Connection"), routes) }
    }
}
