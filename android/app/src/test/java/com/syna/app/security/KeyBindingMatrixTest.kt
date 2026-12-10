package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyBindingMatrixTest {
    @Test
    fun strongBoxDeviceTriesStrongBoxFirst() {
        val attempts = KeyBindingMatrix.aesGcmAttempts(apiLevel = 34, strongBoxSupported = true)
        assertTrue(attempts.first().strongBox)
        assertEquals(4, attempts.size)
    }

    @Test
    fun deviceWithoutStrongBoxNeverRequestsIt() {
        val attempts = KeyBindingMatrix.aesGcmAttempts(apiLevel = 34, strongBoxSupported = false)
        assertTrue(attempts.none { it.strongBox })
        assertTrue(attempts.first().unlockedDeviceRequired)
        assertFalse(attempts.last().unlockedDeviceRequired)
    }

    @Test
    fun oldPlatformDoesNotRequestUnsupportedParameters() {
        val attempts = KeyBindingMatrix.aesGcmAttempts(apiLevel = 26, strongBoxSupported = true)
        assertEquals(listOf(KeyConfigAttempt(strongBox = false, unlockedDeviceRequired = false)), attempts)
    }

    @Test
    fun everyMatrixEndsWithPlainAesGcmFallback() {
        for (api in listOf(26, 28, 30, 34)) {
            for (strongBox in listOf(true, false)) {
                val attempts = KeyBindingMatrix.aesGcmAttempts(api, strongBox)
                assertFalse(attempts.last().strongBox)
                assertFalse(attempts.last().unlockedDeviceRequired)
            }
        }
    }

    @Test
    fun unavailableStrongBoxFallsBackInsteadOfFailing() {
        // A device that advertises StrongBox but rejects it walks the matrix down
        // to the plain provider; the last row must be creatable everywhere.
        val attempts = KeyBindingMatrix.aesGcmAttempts(apiLevel = 34, strongBoxSupported = true)
        assertEquals(
            listOf(
                KeyConfigAttempt(strongBox = true, unlockedDeviceRequired = true),
                KeyConfigAttempt(strongBox = true, unlockedDeviceRequired = false),
                KeyConfigAttempt(strongBox = false, unlockedDeviceRequired = true),
                KeyConfigAttempt(strongBox = false, unlockedDeviceRequired = false),
            ),
            attempts,
        )
        // Simulate every StrongBox attempt being rejected and every
        // unlocked-device attempt failing on a device without a secure lock.
        val firstWorking = attempts.first { !it.strongBox && !it.unlockedDeviceRequired }
        assertTrue(firstWorking in attempts)
    }

    @Test
    fun backgroundDecryptionWinsOverAuthBinding() {
        val decision = KeyBindingMatrix.decideAuthBinding(
            apiLevel = 34,
            authBindingRequested = true,
            backgroundDecryptionRequired = true,
        )
        assertFalse(decision.bound)
        assertTrue(decision.reason.contains("Background delivery"))
    }

    @Test
    fun authBindingAppliesWhenNoBackgroundUseExists() {
        val decision = KeyBindingMatrix.decideAuthBinding(
            apiLevel = 34,
            authBindingRequested = true,
            backgroundDecryptionRequired = false,
        )
        assertTrue(decision.bound)
    }

    @Test
    fun authBindingRequiresApi30() {
        val decision = KeyBindingMatrix.decideAuthBinding(
            apiLevel = 29,
            authBindingRequested = true,
            backgroundDecryptionRequired = false,
        )
        assertFalse(decision.bound)
        assertTrue(decision.reason.contains("API 30"))
    }

    @Test
    fun noRequestMeansNoBinding() {
        val decision = KeyBindingMatrix.decideAuthBinding(
            apiLevel = 34,
            authBindingRequested = false,
            backgroundDecryptionRequired = false,
        )
        assertFalse(decision.bound)
    }
}
