package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockThrottleTest {
    @Test
    fun firstFailuresDoNotStartACooldown() {
        var state = AppLockThrottleState()
        repeat(AppLockThrottle.FREE_ATTEMPTS) {
            state = AppLockThrottle.onFailure(state, nowMs = 1_000)
        }
        assertEquals(AppLockThrottle.FREE_ATTEMPTS, state.failedAttempts)
        assertFalse(state.isLockedOut(1_000))
        assertTrue(AppLockThrottle.canAttempt(state, 1_000))
    }

    @Test
    fun failurePastTheFreeBudgetStartsACooldown() {
        var state = AppLockThrottleState()
        repeat(AppLockThrottle.FREE_ATTEMPTS + 1) {
            state = AppLockThrottle.onFailure(state, nowMs = 1_000)
        }
        assertTrue(state.isLockedOut(1_000))
        assertEquals(AppLockThrottle.BASE_COOLDOWN_MS, state.remainingMs(1_000))
        assertFalse(AppLockThrottle.canAttempt(state, 1_000))
    }

    @Test
    fun cooldownGrowsAndIsCapped() {
        assertEquals(
            AppLockThrottle.BASE_COOLDOWN_MS,
            AppLockThrottle.cooldownFor(AppLockThrottle.FREE_ATTEMPTS + 1),
        )
        assertEquals(
            AppLockThrottle.BASE_COOLDOWN_MS * 2,
            AppLockThrottle.cooldownFor(AppLockThrottle.FREE_ATTEMPTS + 2),
        )
        assertEquals(
            AppLockThrottle.MAX_COOLDOWN_MS,
            AppLockThrottle.cooldownFor(AppLockThrottle.FREE_ATTEMPTS + 30),
        )
    }

    @Test
    fun successClearsTheCounter() {
        val state = AppLockThrottle.onSuccess()
        assertEquals(0, state.failedAttempts)
        assertEquals(0L, state.lockedUntilMs)
    }

    @Test
    fun cooldownExpiresAndAllowsRetry() {
        var state = AppLockThrottleState()
        repeat(AppLockThrottle.FREE_ATTEMPTS + 1) {
            state = AppLockThrottle.onFailure(state, nowMs = 1_000)
        }
        val later = 1_000 + AppLockThrottle.BASE_COOLDOWN_MS
        assertTrue(AppLockThrottle.canAttempt(state, later))
    }

    @Test
    fun afterCooldownDecaysBackToTheFreeBudget() {
        var state = AppLockThrottleState()
        repeat(AppLockThrottle.FREE_ATTEMPTS + 1) {
            state = AppLockThrottle.onFailure(state, nowMs = 1_000)
        }
        val decayed = AppLockThrottle.afterCooldown(
            state,
            nowMs = 1_000 + AppLockThrottle.BASE_COOLDOWN_MS,
        )
        assertEquals(AppLockThrottle.FREE_ATTEMPTS, decayed.failedAttempts)
        assertEquals(0L, decayed.lockedUntilMs)
    }

    @Test
    fun stateBeforeExpiryIsUnchanged() {
        val state = AppLockThrottleState(failedAttempts = 9, lockedUntilMs = 50_000)
        assertEquals(state, AppLockThrottle.afterCooldown(state, nowMs = 10_000))
    }
}