package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthTransportPolicyTest {
    private val pin = "ab".repeat(32)

    @Test
    fun theDefaultClientUsesTheExporterWhenTheRelayAdvertisesIt() {
        val decision = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "pq-tls,tls-exporter,group-checkpoint",
            debugOverride = false,
        )
        assertEquals(AuthTransport.RUST, decision.transport)
        assertEquals(AuthTransportReason.RELAY_ADVERTISES, decision.reason)
        assertTrue(decision.usesRustTransport)
    }

    @Test
    fun theDefaultClientKeepsOkHttpWhenTheRelayDoesNotAdvertise() {
        val decision = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "pq-tls,group-checkpoint",
            debugOverride = false,
        )
        assertEquals(AuthTransport.OKHTTP, decision.transport)
        assertEquals(AuthTransportReason.RELAY_DOES_NOT_ADVERTISE, decision.reason)
        assertFalse(decision.usesRustTransport)

        // A near match must not flip the default: only the exact capability
        // proves that the relay recomputes and verifies the exporter.
        val nearMatch = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "tls-exporter-v2",
            debugOverride = false,
        )
        assertEquals(AuthTransport.OKHTTP, nearMatch.transport)
        assertEquals(AuthTransportReason.RELAY_DOES_NOT_ADVERTISE, nearMatch.reason)
    }

    @Test
    fun theDebugOverrideForcesRustForADebugBuild() {
        val decision = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "",
            debugOverride = true,
        )
        assertEquals(AuthTransport.RUST, decision.transport)
        assertEquals(AuthTransportReason.DEBUG_OVERRIDE, decision.reason)
    }

    @Test
    fun theOverrideStillRequiresTlsAndAPin() {
        val plainHttp = chooseAuthTransport(
            isHttps = false,
            pinnedFingerprint = pin,
            relayCapabilities = "tls-exporter",
            debugOverride = true,
        )
        assertEquals(AuthTransport.OKHTTP, plainHttp.transport)
        assertEquals(AuthTransportReason.NO_TLS, plainHttp.reason)

        for (missing in listOf(null, "", "  ", "not-hex", "ab".repeat(31))) {
            val noPin = chooseAuthTransport(
                isHttps = true,
                pinnedFingerprint = missing,
                relayCapabilities = "tls-exporter",
                debugOverride = true,
            )
            assertEquals(AuthTransport.OKHTTP, noPin.transport)
            assertEquals(AuthTransportReason.NO_PINNED_FINGERPRINT, noPin.reason)
        }
    }

    @Test
    fun aColonSeparatedFingerprintNormalizes() {
        val colonPin = pin.chunked(2).joinToString(":")
        val decision = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = colonPin,
            relayCapabilities = "tls-exporter",
            debugOverride = false,
        )
        assertEquals(AuthTransport.RUST, decision.transport)
    }

    @Test
    fun theCapabilityTokenMustMatchExactly() {
        assertTrue(relayAdvertisesTlsExporter("pq-tls,tls-exporter,group-checkpoint"))
        assertTrue(relayAdvertisesTlsExporter(" tls-exporter "))
        assertTrue(relayAdvertisesTlsExporter("TLS-EXPORTER"))
        assertFalse(relayAdvertisesTlsExporter("tls-exporter-v2"))
        assertFalse(relayAdvertisesTlsExporter("notls-exporter"))
        assertFalse(relayAdvertisesTlsExporter(""))
        assertFalse(relayAdvertisesTlsExporter(null))
    }
}
