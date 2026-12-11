package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthTransportPolicyTest {
    private val pin = "ab".repeat(32)

    @Test
    fun theDefaultKeepsOkHttpEvenWhenTheRelayAdvertisesTheCapability() {
        val decision = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "pq-tls,tls-exporter,group-checkpoint",
            clientEnabled = false,
            debugOverride = false,
        )
        assertEquals(AuthTransport.OKHTTP, decision.transport)
        assertEquals(AuthTransportReason.CLIENT_FLAG_OFF, decision.reason)
        assertFalse(decision.usesRustTransport)
    }

    @Test
    fun theRustTransportIsSelectedOnlyWhenTheFlagAndTheCapabilityAgree() {
        val advertised = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "pq-tls,tls-exporter,group-checkpoint",
            clientEnabled = true,
            debugOverride = false,
        )
        assertEquals(AuthTransport.RUST, advertised.transport)
        assertEquals(AuthTransportReason.RELAY_ADVERTISES, advertised.reason)

        val notAdvertised = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "pq-tls,group-checkpoint",
            clientEnabled = true,
            debugOverride = false,
        )
        assertEquals(AuthTransport.OKHTTP, notAdvertised.transport)
        assertEquals(AuthTransportReason.RELAY_DOES_NOT_ADVERTISE, notAdvertised.reason)
    }

    @Test
    fun theDebugOverrideForcesRustForADebugBuild() {
        val decision = chooseAuthTransport(
            isHttps = true,
            pinnedFingerprint = pin,
            relayCapabilities = "",
            clientEnabled = false,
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
            clientEnabled = true,
            debugOverride = true,
        )
        assertEquals(AuthTransport.OKHTTP, plainHttp.transport)
        assertEquals(AuthTransportReason.NO_TLS, plainHttp.reason)

        for (missing in listOf(null, "", "  ", "not-hex", "ab".repeat(31))) {
            val noPin = chooseAuthTransport(
                isHttps = true,
                pinnedFingerprint = missing,
                relayCapabilities = "tls-exporter",
                clientEnabled = true,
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
            clientEnabled = true,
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
