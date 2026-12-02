package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupLinkTest {
    private val fingerprint = "ab".repeat(32)

    @Test
    fun parsesEncodedSetupLink() {
        val link = parseSetupLink(
            "syna://setup?url=https%3A%2F%2Frelay.example.test%3A8443&code=abcde12345&mode=setup&fp=$fingerprint",
        )
        assertEquals("https://relay.example.test:8443", link?.serverUrl)
        assertEquals("abcde12345", link?.code)
        assertTrue(link?.setupMode == true)
        assertEquals(fingerprint, link?.tlsFingerprint)
    }

    @Test
    fun parsesInviteWithoutFingerprint() {
        val link = parseSetupLink(
            "syna://setup?url=http%3A%2F%2F10.0.2.2%3A8443&code=invite123&mode=invite",
        )
        assertEquals("http://10.0.2.2:8443", link?.serverUrl)
        assertFalse(link?.setupMode == true)
        assertNull(link?.tlsFingerprint)
    }

    @Test
    fun rejectsWrongSchemeOrMissingFields() {
        assertNull(parseSetupLink("https://relay.example.test"))
        assertNull(parseSetupLink("syna://other?url=https%3A%2F%2Frelay.example.test&code=abcde12345"))
        assertNull(parseSetupLink("syna://setup?code=abcde12345"))
        assertNull(parseSetupLink("syna://setup?url=ftp%3A%2F%2Frelay&code=abcde12345"))
        assertNull(parseSetupLink("syna://setup?url=https%3A%2F%2Frelay&code=abc"))
    }

    @Test
    fun rejectsMalformedFingerprint() {
        assertNull(
            parseSetupLink(
                "syna://setup?url=https%3A%2F%2Frelay.example.test&code=abcde12345&fp=nothex",
            ),
        )
    }

    @Test
    fun buildsAndParsesInviteLinkWithId() {
        val inviteId = "cd".repeat(16)
        val link = buildSetupLink(
            serverUrl = "https://relay.example.test:9443/",
            code = "ABCDE12345",
            setupMode = false,
            tlsFingerprint = fingerprint,
            inviteId = inviteId,
        )
        val parsed = parseSetupLink(link)
        assertEquals("https://relay.example.test:9443", parsed?.serverUrl)
        assertEquals("ABCDE12345", parsed?.code)
        assertFalse(parsed?.setupMode == true)
        assertEquals(fingerprint, parsed?.tlsFingerprint)
        assertEquals(inviteId, parsed?.inviteId)
    }
}
