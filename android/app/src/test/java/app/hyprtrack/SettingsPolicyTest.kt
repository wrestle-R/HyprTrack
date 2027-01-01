package app.hyprtrack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsPolicyTest {
    @Test fun storageTotalsNeverAddCacheOrDatabaseTwiceOrTreatMissingSizesAsZero() {
        val complete = StorageUse(app = 100L, data = 80L, cache = 10L, history = 20L, journals = 5L)
        assertEquals(180L, complete.total)
        assertEquals(45L, complete.other)
        assertEquals(0L, complete.copy(data = 35L).other)
        assertNull(complete.copy(data = 34L).total)
        assertNull(complete.copy(data = 34L).other)
        assertNull(complete.copy(data = null).total)
        assertNull(complete.copy(cache = null).total)
        assertNull(complete.copy(app = null).total)
        assertNull(complete.copy(app = null, data = null, cache = null).other)
    }

    @Test fun reminderStatusReflectsBlockedChannelsOnlyForEnabledFeatures() {
        fun access(enabled: Boolean = true, policy: Boolean = false, limitsMuted: Boolean = false,
            focus: Boolean = false, focusMuted: Boolean = false) =
            reminderAccess(enabled, policy, limitsMuted, focus, focusMuted)

        assertEquals(ReminderAccess.Off, access(enabled = false))
        assertEquals(ReminderAccess.Restricted, access(enabled = false, policy = true))
        assertEquals(ReminderAccess.On, access(focusMuted = true))
        assertEquals(ReminderAccess.Muted, access(limitsMuted = true))
        assertEquals(ReminderAccess.FocusMuted, access(focus = true, focusMuted = true))
        assertEquals(ReminderAccess.LimitsMuted, access(focus = true, limitsMuted = true))
        assertEquals(ReminderAccess.Muted, access(focus = true, limitsMuted = true, focusMuted = true))
    }

    @Test fun speechDistinguishesChosenLengthFromTimeRemaining() {
        assertEquals("Session length, 1 minute", focusTimeDescription(60L, running = false))
        assertEquals("Session length, 180 minutes", focusTimeDescription(10800L, running = false))
        assertEquals("2 minutes remaining", focusTimeDescription(120L, running = true))
        assertEquals("1 minute, 1 second remaining", focusTimeDescription(61L, running = true))
        assertEquals("1 second remaining", focusTimeDescription(1L, running = true))
        assertEquals("0 seconds remaining", focusTimeDescription(0L, running = true))
    }
}
