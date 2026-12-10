package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeySecurityLevelTest {
    @Test
    fun strongBoxIsTheOnlyStrongBoxClassifiedLevel() {
        assertEquals(
            KeySecurityLevel.STRONGBOX,
            KeySecurityLevel.fromSecurityLevel(KeySecurityLevel.LEVEL_STRONGBOX),
        )
        assertEquals(
            KeySecurityLevel.TEE,
            KeySecurityLevel.fromSecurityLevel(KeySecurityLevel.LEVEL_TRUSTED_ENVIRONMENT),
        )
        assertEquals(
            KeySecurityLevel.SOFTWARE,
            KeySecurityLevel.fromSecurityLevel(KeySecurityLevel.LEVEL_SOFTWARE),
        )
    }

    @Test
    fun unknownLevelIsNotTreatedAsHardware() {
        val level = KeySecurityLevel.fromSecurityLevel(42)
        assertEquals(KeySecurityLevel.UNKNOWN, level)
        assertFalse(level.hardwareBacked)
    }

    @Test
    fun legacySecureHardwareFlagMeansTee() {
        assertEquals(KeySecurityLevel.TEE, KeySecurityLevel.fromSecureHardwareFlag(true))
        assertEquals(KeySecurityLevel.SOFTWARE, KeySecurityLevel.fromSecureHardwareFlag(false))
    }

    @Test
    fun summaryReportsTheWeakestKey() {
        assertEquals(
            "Hardware-backed (StrongBox)",
            summarizeKeyLevels(
                listOf(KeySecurityLevel.STRONGBOX, KeySecurityLevel.STRONGBOX),
            ),
        )
        assertEquals(
            "Hardware-backed (TEE)",
            summarizeKeyLevels(
                listOf(KeySecurityLevel.STRONGBOX, KeySecurityLevel.TEE),
            ),
        )
        assertEquals(
            "Software-backed",
            summarizeKeyLevels(
                listOf(KeySecurityLevel.STRONGBOX, KeySecurityLevel.TEE, KeySecurityLevel.SOFTWARE),
            ),
        )
    }

    @Test
    fun emptySetReportsUnknownInsteadOfClaimingProtection() {
        assertEquals("Not available", summarizeKeyLevels(emptyList()))
    }

    @Test
    fun encryptionSummaryNamesTheBackingExplicitly() {
        assertTrue(KeySecurityLevel.STRONGBOX.encryptionSummary.contains("StrongBox"))
        assertTrue(KeySecurityLevel.TEE.encryptionSummary.contains("TEE"))
        assertTrue(KeySecurityLevel.SOFTWARE.encryptionSummary.contains("Software"))
    }
}
