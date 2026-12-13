package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityDiagnosticsTest {
    @Test
    fun summaryNamesEncryptionAndWarnings() {
        val ui = SecurityDiagnosticsUi(
            keyProtection = "Software-backed",
            keySecurityLevel = KeySecurityLevel.SOFTWARE,
            postureWarnings = listOf("Test signing keys", "Old security patch"),
            patchBelowFloor = true,
        )
        val summary = ui.summary()
        assertTrue(summary.contains("Software-backed"))
        assertTrue(summary.contains("2 posture warnings"))
        assertTrue(summary.contains("old security patch"))
        assertFalse(ui.hardwareBacked)
    }

    @Test
    fun hardwareBackedComesFromTheWeakestLevel() {
        val ui = SecurityDiagnosticsUi(
            keyProtection = KeySecurityLevel.TEE.encryptionSummary,
            keySecurityLevel = KeySecurityLevel.TEE,
        )
        assertTrue(ui.hardwareBacked)
        assertTrue(ui.summary().contains("Hardware-backed (TEE)"))
    }

    @Test
    fun unknownIsNotHardwareBacked() {
        val ui = SecurityDiagnosticsUi(keySecurityLevel = KeySecurityLevel.UNKNOWN)
        assertFalse(ui.hardwareBacked)
        assertEquals("Encryption: Not available", ui.summary())
    }

    @Test
    fun noWarningsProducesAPlainSummary() {
        val ui = SecurityDiagnosticsUi(
            keyProtection = "Hardware-backed (StrongBox)",
            keySecurityLevel = KeySecurityLevel.STRONGBOX,
        )
        assertEquals("Encryption: Hardware-backed (StrongBox)", ui.summary())
    }

    @Test
    fun unauditedIsTheDefaultSoTheUiCannotImplyAReview() {
        assertTrue(SecurityDiagnosticsUi().unaudited)
    }

    @Test
    fun blindIndexLineAppearsOnlyWhenTheLocalIndexIsMigrated() {
        val legacy = SecurityDiagnosticsUi(keyProtection = "Hardware-backed")
        assertFalse(legacy.summary().contains("blind-indexed"))

        val migrated = SecurityDiagnosticsUi(
            keyProtection = "Hardware-backed",
            localIndexBlindIndexed = true,
        )
        assertTrue(migrated.summary().contains("local index: blind-indexed"))
    }

    @Test
    fun summaryStatesWhetherTheRelayIdentityIsPqSigned() {
        val classical = SecurityDiagnosticsUi(relayPqSigned = false).summary()
        assertTrue(classical.contains("relay identity: classical only"))
        assertFalse(classical.contains("PQ-signed"))

        val pq = SecurityDiagnosticsUi(relayPqSigned = true).summary()
        assertTrue(pq.contains("relay identity: PQ-signed"))
        // The line is about the relay identity, not the message payload.
        assertFalse(pq.contains("messages"))
    }

    @Test
    fun summaryReportsTheLiveSessionSuite() {
        val classical = SecurityDiagnosticsUi(sessionSuites = listOf(1)).summary()
        assertTrue(classical.contains("session: classic"))
        assertFalse(classical.contains("PQXDH"))

        val pq = SecurityDiagnosticsUi(sessionSuites = listOf(1, 2)).summary()
        assertTrue(pq.contains("session: PQXDH (suite 2)"))
    }
}
