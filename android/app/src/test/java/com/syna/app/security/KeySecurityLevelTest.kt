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
    fun everyPlatformSecurityLevelMapsToTheRightClass() {
        // KeyProperties.SECURITY_LEVEL_* (API 31+) and the "none" sentinel.
        val expected = mapOf(
            KeySecurityLevel.LEVEL_STRONGBOX to KeySecurityLevel.STRONGBOX,
            KeySecurityLevel.LEVEL_TRUSTED_ENVIRONMENT to KeySecurityLevel.TEE,
            KeySecurityLevel.LEVEL_SOFTWARE to KeySecurityLevel.SOFTWARE,
            KeySecurityLevel.LEVEL_NONE to KeySecurityLevel.UNKNOWN,
        )
        for ((raw, level) in expected) {
            assertEquals("level $raw", level, KeySecurityLevel.fromSecurityLevel(raw))
        }
        assertEquals(KeySecurityLevel.UNKNOWN, KeySecurityLevel.fromSecurityLevel(-2))
        assertEquals(KeySecurityLevel.UNKNOWN, KeySecurityLevel.fromSecurityLevel(3))
    }

    @Test
    fun unknownInAMixedSetIsTheWeakestReport() {
        // An unreadable level is treated as the weakest possible report: Syna
        // never claims hardware backing it could not confirm.
        assertEquals(
            "Not available",
            summarizeKeyLevels(
                listOf(KeySecurityLevel.STRONGBOX, KeySecurityLevel.UNKNOWN),
            ),
        )
        assertEquals(
            "Not available",
            summarizeKeyLevels(
                listOf(KeySecurityLevel.SOFTWARE, KeySecurityLevel.UNKNOWN),
            ),
        )
        assertEquals(
            "Software-backed",
            summarizeKeyLevels(
                listOf(KeySecurityLevel.STRONGBOX, KeySecurityLevel.SOFTWARE),
            ),
        )
    }

    @Test
    fun hardwareBackedOnlyForTeeAndStrongBox() {
        assertTrue(KeySecurityLevel.STRONGBOX.hardwareBacked)
        assertTrue(KeySecurityLevel.TEE.hardwareBacked)
        assertFalse(KeySecurityLevel.SOFTWARE.hardwareBacked)
        assertFalse(KeySecurityLevel.UNKNOWN.hardwareBacked)
    }

    @Test
    fun teeOnlyDeviceReportsHardwareBackedTee() {
        val level = KeySecurityLevel.fromSecurityLevel(KeySecurityLevel.LEVEL_TRUSTED_ENVIRONMENT)
        assertEquals(KeySecurityLevel.TEE, level)
        assertTrue(level.hardwareBacked)
        assertEquals("Hardware-backed (TEE)", level.encryptionSummary)
    }

    @Test
    fun strongBoxDeviceReportsTheStrongBoxClass() {
        val level = KeySecurityLevel.fromSecurityLevel(KeySecurityLevel.LEVEL_STRONGBOX)
        assertEquals(KeySecurityLevel.STRONGBOX, level)
        assertTrue(level.hardwareBacked)
        assertEquals("Hardware-backed (StrongBox)", level.encryptionSummary)
    }

    @Test
    fun softwareBackedKeyIsReportedAsSoftware() {
        val level = KeySecurityLevel.fromSecureHardwareFlag(false)
        assertEquals(KeySecurityLevel.SOFTWARE, level)
        assertFalse(level.hardwareBacked)
        assertEquals("Software-backed", summarizeKeyLevels(listOf(level)))
    }

    @Test
    fun encryptionSummaryNamesTheBackingExplicitly() {
        assertTrue(KeySecurityLevel.STRONGBOX.encryptionSummary.contains("StrongBox"))
        assertTrue(KeySecurityLevel.TEE.encryptionSummary.contains("TEE"))
        assertTrue(KeySecurityLevel.SOFTWARE.encryptionSummary.contains("Software"))
    }
}
