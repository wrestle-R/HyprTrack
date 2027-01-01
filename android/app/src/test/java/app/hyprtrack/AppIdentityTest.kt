package app.hyprtrack

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class AppIdentityTest {
    private val launcher = "com.nothing.launcher"

    @Test fun launcherUsesTheDeviceNameFirstAndOnlyExactIdsGetKnownNames() {
        val local = State(labels = mapOf(launcher to "  Écran d’accueil  "))
        assertEquals("Écran d’accueil", local.label(launcher))
        for (placeholder in listOf("", "  ", launcher, "$launcher.MainActivity")) {
            assertEquals("Nothing Launcher", State(labels = mapOf(launcher to placeholder)).label(launcher))
        }
        assertEquals("Nothing Launcher", State().label(launcher))
        assertEquals(BadgeKind.HOME, badgeKind(launcher))
        assertEquals(BadgeKind.HOME, badgeKind("org.example.startpage", home = true))
        assertEquals(BadgeKind.LETTERS, badgeKind("com.example.launcher"))
        assertEquals("com.example.launcher", State().label("com.example.launcher"))
        assertEquals("com.nothing.launcher.beta", State().label("com.nothing.launcher.beta"))
        assertEquals("NL", badgeLetters(launcher, State().label(launcher)))
    }

    @Test fun missingAppsKeepTheirIdentityAndAvoidPackagePrefixInitials() {
        val removed = "com.example.reader"
        assertEquals(removed, State().label(removed))
        assertEquals("RE", badgeLetters(removed, removed))
        assertEquals("FN", badgeLetters(removed, "Field Notes"))
        assertEquals("📚R", badgeLetters(removed, "📚 Reader"))
        assertEquals("?", badgeLetters("", ""))
        val service = State(observedLabels = mapOf(removed to "Reader"))
        assertEquals("Reader", service.label(removed))
        assertFalse(removed in service.labels)
        assertEquals("Books", service.copy(labels = mapOf(removed to "Books")).label(removed))
    }

    @Test fun remoteAndGroupedRowsNeverProbeLocalPackages() {
        val remote = "desktop:$launcher"
        val names = State(labels = mapOf(remote to "Studio", "#shared" to "Invalid"))
        assertEquals("Studio", names.label(remote))
        assertEquals("Shared app identities", names.label("#shared"))
        assertEquals("System and unidentified", names.label("#other"))
        assertEquals("Archived apps", names.label(ARCHIVE))
        val cache = PackageCache<String>(4)
        var calls = 0
        for ((id, kind) in mapOf(remote to BadgeKind.DESKTOP, "#remote" to BadgeKind.DESKTOP,
            ARCHIVE to BadgeKind.ARCHIVE, "#other" to BadgeKind.SYSTEM, "#shared" to BadgeKind.SHARED)) {
            assertEquals(kind, badgeKind(id))
            assertNull(cache.load(id) { calls++; "Unexpected package lookup" })
        }
        assertEquals(0, calls)
        assertFalse(isPhonePackage("com.invalid/path"))
        assertTrue(isPhonePackage("android"))
    }

    @Test fun deniedAndSuccessfulLookupsAreCachedAndBounded() {
        var calls = 0
        val cache = PackageCache<String>(2)
        repeat(3) {
            assertNull(cache.load("com.example.hidden") { calls++; throw SecurityException() })
            assertEquals("Reader", cache.load("com.example.reader") { calls++; "Reader" })
        }
        assertEquals(2, calls)
        cache.load("com.example.third") { "Third" }
        assertEquals("Reader", cache.load("com.example.reader") { calls++; "Changed" })
        assertEquals("Now visible", cache.load("com.example.hidden") { calls++; "Now visible" })
        assertEquals(3, calls)
        cache.clear()
        assertEquals("New resource", cache.load("com.example.reader") { "New resource" })
    }

    @Test fun topAppsWidgetKeepsIdsAndOnlyExposesVisibleReadings() {
        val today = LocalDate.of(2026, 6, 8)
        val now = today.start(ZoneId.systemDefault()) + 12 * 60 * MINUTE
        val day = Day(today, apps = mapOf(launcher to 5 * MINUTE, "#other" to MINUTE,
            "desktop:$launcher" to MINUTE, "com.example.hidden" to MINUTE), coverageThrough = now)
        val state = State(today = today, ready = true, allowed = true, days = listOf(day),
            excluded = setOf("com.example.hidden"))
        val settings = WidgetSettings("app", 0, 25, 0, 0, now, 1f)
        val reading = readWidget(WidgetKind.Apps, state, settings)
        assertEquals(launcher, reading.apps.single().id)
        assertEquals("Nothing Launcher", reading.apps.single().label)
        assertTrue("Nothing Launcher" in reading.description)
        val locked = readWidget(WidgetKind.Apps, state, settings, hidden = true)
        assertTrue(locked.apps.isEmpty())
        assertFalse("Nothing Launcher" in locked.description)
        assertTrue(readWidget(WidgetKind.Apps, state.copy(allowed = false), settings).apps.isEmpty())
    }
}
