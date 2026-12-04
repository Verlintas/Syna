package dev.syna.servergui.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SetupQrTest {
    private val fingerprint = "ab".repeat(32)

    @Test
    fun buildsEncodedSetupLink() {
        val payload = buildSetupQrPayload(
            "https://192.168.1.20:8443/",
            "abcde12345",
            setupMode = true,
            tlsFingerprint = fingerprint,
        )
        assertEquals(
            "syna://setup?url=https%3A%2F%2F192.168.1.20%3A8443&code=abcde12345&mode=setup&fp=$fingerprint",
            payload,
        )
    }

    @Test
    fun buildsInviteWithoutFingerprint() {
        assertEquals(
            "syna://setup?url=http%3A%2F%2F10.0.2.2%3A8443&code=invite123&mode=invite",
            buildSetupQrPayload("http://10.0.2.2:8443", "invite123", false, null),
        )
        assertEquals(
            "syna://setup?url=http%3A%2F%2F10.0.2.2%3A8443&code=invite123&mode=invite",
            buildSetupQrPayload("http://10.0.2.2:8443", "invite123", false, fingerprint),
        )
    }

    @Test
    fun rejectsInvalidInput() {
        assertNull(buildSetupQrPayload("", "abcde12345", true, null))
        assertNull(buildSetupQrPayload("ftp://relay", "abcde12345", true, null))
        assertNull(buildSetupQrPayload("https://relay", "", true, null))
        assertNull(
            buildSetupQrPayload(
                "https://user:secret@relay.example",
                "abcde12345",
                true,
                null,
            ),
        )
    }

    @Test
    fun acceptsAnUpperCaseSchemeWithoutTreatingItAsCleartext() {
        val payload = buildSetupQrPayload(
            "HTTPS://relay.example:8443",
            "abcde12345",
            true,
            fingerprint,
        )
        assertEquals(
            "syna://setup?url=HTTPS%3A%2F%2Frelay.example%3A8443" +
                "&code=abcde12345&mode=setup&fp=$fingerprint",
            payload,
        )
    }
}
