package app.hyprtrack

import android.content.pm.ApplicationInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.hyprtrack.WidgetKind.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class WidgetSpeechTest {
    private val date = LocalDate.of(2026, 7, 19)
    private val now = date.atTime(13, 20).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val settings = WidgetSettings("light", 240 * MINUTE, 25, 0, 0, now, 1f)
    private val day = Day(date, apps = mapOf("notes" to 194 * MINUTE),
        hours = List(24) { hour ->
            when (hour) {
                in 4..8 -> 30 * MINUTE
                9 -> 37 * MINUTE
                10 -> 7 * MINUTE
                else -> 0L
            }
        },
        pickups = 1, unlocks = 1, pickupHours = List(24) { if (it == 9) 1 else 0 },
        wifi = mapOf("#shared" to Transfer(80, 20)), networkThrough = now, focusMs = 15 * MINUTE)
    private val state = State(ready = true, allowed = true, today = date, updated = now,
        days = listOf(day), labels = mapOf("notes" to "Field Notes"), focusEnabled = true)

    @Before fun disposableOnly() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("disposable") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(BuildConfig.DEBUG && app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    @Test fun hourlyChartsSpeakEachPeakOnceWithItsUnit() {
        for (goal in listOf(settings.goal, 0L)) {
            val text = readWidget(Screen, state, settings.copy(goal = goal)).description
            assertTrue(text.contains("Screen time today, 3h 14m"))
            assertEquals(goal > 0, text.contains("Goal 4h"))
            assertEquals(1, Regex("Peak ").findAll(text).count())
            assertTrue(text.contains("Peak ${hourLabel(9)}, 37m"))
        }
        val pickups = readWidget(Pickups, state, settings).description
        assertTrue(pickups.contains("1 pickup today. 1 unlock"))
        assertEquals(1, Regex("Peak ").findAll(pickups).count())
        assertTrue(pickups.contains("Peak ${hourLabel(9)}, 1 pickup"))
        assertFalse(pickups.contains("1 pickups"))
    }

    @Test fun readingsIdentifyTheMetricAndMissingCoverage() {
        val goal = readWidget(Goal, state, settings).description
        assertTrue(goal.contains("Daily screen time goal, 80% used"))
        assertTrue(goal.contains("46m left"))
        val week = readWidget(Week, state, settings).description
        assertTrue(week.contains("Screen time over the last 7 days"))
        assertTrue(week.contains("1 of 7 days recorded"))
        val network = readWidget(Network, state, settings).description
        assertTrue(network.contains("Data used today, ${formatBytes(100)}"))
        assertTrue(network.contains("Mobile unavailable"))
        assertFalse(network.contains("#shared"))
        val idle = readWidget(Focus, state.copy(allowed = false), settings).description
        assertTrue(idle.contains("Focus preset, 25m"))
        assertTrue(idle.contains("15m completed today"))
        val end = now + 3 * MINUTE
        val rest = readWidget(Focus, state, settings.copy(breakEnd = end)).description
        assertTrue(rest.contains("Break ends at ${clock(end)}"))
    }

    @Test fun topAppSharesIncludeUnlistedPhoneAppsAndIgnorePrivateEntries() {
        val apps = (1..7).associate { "other$it" to MINUTE } + ("notes" to 17 * MINUTE)
        val privateApps = listOf("excluded", "#shared", "desktop:mail").associateWith { 90 * MINUTE }
        val local = state.copy(excluded = setOf("excluded"), days = listOf(day.copy(apps = apps)))
        val mixed = local.copy(days = listOf(day.copy(apps = apps + privateApps)),
            labels = local.labels + privateApps.mapValues { "Private ${it.key}" })
        val top = readWidget(Apps, mixed, settings)
        assertTrue(top.description.contains("Field Notes 17m"))
        assertFalse(top.description.contains("Private"))
        assertEquals(17f / 24, top.apps.first().fraction, .0001f)
        assertEquals(readWidget(Apps, local, settings), top)
    }

    @Test fun staleMissingDeniedAndHiddenReadingsStayDistinctFromZero() {
        val zero = state.copy(days = listOf(Day(date, sessions = emptyList(), pickups = 0,
            wifi = emptyMap(), mobile = emptyMap(), networkThrough = now)))
        assertTrue(readWidget(Screen, zero, settings).description.contains("Screen time today, 0m"))
        assertTrue(readWidget(Pickups, zero, settings).description.contains("0 pickups today"))
        assertTrue(readWidget(Network, zero, settings).description.contains("Mobile ${formatBytes(0)}"))
        for (kind in WidgetKind.entries) {
            assertEquals("HyprTrack", readWidget(kind, state, settings, hidden = true).description)
            if (kind == Focus) continue
            val denied = readWidget(kind, state.copy(allowed = false), settings).description
            assertTrue(denied.contains("Allow Usage Access"))
            val missing = readWidget(kind, state.copy(days = emptyList()), settings).description
            val measured = readWidget(kind, zero, settings).description
            assertNotEquals(denied, missing)
            assertNotEquals(missing, measured)
            assertFalse(measured.contains("Peak "))
            val stale = readWidget(kind, zero, settings.copy(now = now + 150 * MINUTE)).description
            assertTrue(stale.contains("Last reading ${clock(now)}"))
        }
    }
}
