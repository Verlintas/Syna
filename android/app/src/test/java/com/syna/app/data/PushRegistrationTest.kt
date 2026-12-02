package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PushRegistrationTest {
    @Test
    fun acceptsPublicHttpsEndpoints() {
        for (endpoint in listOf(
            "https://push.example.com/up/abc",
            "https://push.example.com:8443/up/abc?topic=1",
            "https://8.8.8.8/up",
            "https://[2001:4860:4860::8888]/up",
        )) {
            assertNotNull(endpoint, validateUnifiedPushEndpoint(endpoint))
        }
    }

    @Test
    fun rejectsUnsafeOrUnsupportedEndpoints() {
        for (endpoint in listOf(
            "",
            "http://push.example.com/up",
            "https://user:secret@push.example.com/up",
            "https://push.example.com/up#fragment",
            "https://localhost/up",
            "https://push.localhost/up",
            "https://printer.local/up",
            "https://metadata.google.internal/up",
            "https://127.0.0.1/up",
            "https://10.0.0.1/up",
            "https://172.16.0.1/up",
            "https://192.168.1.1/up",
            "https://169.254.169.254/latest/meta-data",
            "https://[::1]/up",
            "https://[fe80::1]/up",
            "https://[fc00::1]/up",
            "https://[64:ff9b::7f00:1]/up",
        )) {
            assertNull(endpoint, validateUnifiedPushEndpoint(endpoint))
        }
        val prefix = "https://push.example.com/"
        val tooLong = prefix + "a".repeat(MAX_UNIFIED_PUSH_ENDPOINT_LENGTH)
        assertNull(validateUnifiedPushEndpoint(tooLong))
    }

    @Test
    fun fallbackStatusIsShownWhenNoDistributorIsAvailable() {
        val unavailable = PushRegistrationState(PushRegistrationPhase.UNAVAILABLE)
        assertEquals(
            "Push unavailable — foreground service in use",
            unavailable.settingsMessage,
        )
        assertTrue(unavailable.usesForegroundFallback)

        val failed = PushRegistrationState(PushRegistrationPhase.FAILED)
        assertEquals(
            "Push unavailable — foreground service in use",
            failed.settingsMessage,
        )
        assertTrue(failed.usesForegroundFallback)
    }

    @Test
    fun activeStatusNamesTheDistributorWithoutTheEndpoint() {
        val active = PushRegistrationState(
            phase = PushRegistrationPhase.ACTIVE,
            distributor = "io.heckel.ntfy",
        )
        assertEquals("Push notifications active via Ntfy", active.settingsMessage)
        assertFalse(active.settingsMessage.contains("https://"))
        assertFalse(active.usesForegroundFallback)

        val unknown = PushRegistrationState(phase = PushRegistrationPhase.ACTIVE)
        assertEquals("Push notifications active via UnifiedPush", unknown.settingsMessage)
    }

    @Test
    fun registeringStillUsesTheForegroundFallback() {
        val registering = PushRegistrationState(
            phase = PushRegistrationPhase.REGISTERING,
            distributor = "io.heckel.ntfy",
        )
        assertEquals("Registering push notifications…", registering.settingsMessage)
        assertTrue(registering.usesForegroundFallback)
    }
}
