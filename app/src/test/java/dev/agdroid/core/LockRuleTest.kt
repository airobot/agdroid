package dev.agdroid.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockRuleTest {
    // замок, который не встал при запуске или после долгого ухода, открыл бы сессии любому
    @Test fun locksOnLaunchAndAfterAMinuteAwayButNotAfterAShortTrip() {
        assertTrue(LockRule.locks(enabled = true, leftAt = null, now = 5))
        assertFalse(LockRule.locks(enabled = true, leftAt = 1_000, now = 1_000 + LockRule.AWAY_MS - 1))
        assertTrue(LockRule.locks(enabled = true, leftAt = 1_000, now = 1_000 + LockRule.AWAY_MS))
        assertFalse(LockRule.locks(enabled = false, leftAt = null, now = 5))
    }
}
