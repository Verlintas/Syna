package com.syna.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockPolicyTest {
    @Test
    fun configurationChangesNeverRecordABackgroundLeave() {
        assertTrue(AppLockPolicy.shouldRecordBackground(enabled = true, changingConfigurations = false))
        assertFalse(AppLockPolicy.shouldRecordBackground(enabled = true, changingConfigurations = true))
        assertFalse(AppLockPolicy.shouldRecordBackground(enabled = false, changingConfigurations = false))
    }

    @Test
    fun immediateTimeoutLocksAfterRealBackground() {
        assertTrue(
            AppLockPolicy.shouldLockAfterBackground(
                nowElapsed = 10_000,
                leftAtElapsed = 9_000,
                unlockedAtElapsed = 1_000,
                timeoutMs = 0,
                enabled = true,
            ),
        )
    }

    @Test
    fun timeoutDoesNotLockBeforeItExpires() {
        assertFalse(
            AppLockPolicy.shouldLockAfterBackground(
                nowElapsed = 31_000,
                leftAtElapsed = 10_000,
                unlockedAtElapsed = 1_000,
                timeoutMs = 60_000,
                enabled = true,
            ),
        )
        assertTrue(
            AppLockPolicy.shouldLockAfterBackground(
                nowElapsed = 70_000,
                leftAtElapsed = 10_000,
                unlockedAtElapsed = 1_000,
                timeoutMs = 60_000,
                enabled = true,
            ),
        )
    }

    @Test
    fun credentialPromptStopDoesNotImmediatelyRelock() {
        assertFalse(
            AppLockPolicy.shouldLockAfterBackground(
                nowElapsed = 12_000,
                leftAtElapsed = 11_000,
                unlockedAtElapsed = 11_500,
                timeoutMs = 0,
                enabled = true,
            ),
        )
    }

    @Test
    fun disabledOrNoRecordedLeaveDoesNotLock() {
        assertFalse(
            AppLockPolicy.shouldLockAfterBackground(
                nowElapsed = 20_000,
                leftAtElapsed = 0,
                unlockedAtElapsed = 1_000,
                timeoutMs = 0,
                enabled = true,
            ),
        )
        assertFalse(
            AppLockPolicy.shouldLockAfterBackground(
                nowElapsed = 20_000,
                leftAtElapsed = 10_000,
                unlockedAtElapsed = 1_000,
                timeoutMs = 0,
                enabled = false,
            ),
        )
    }
}
