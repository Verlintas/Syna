package com.syna.app.ui

import com.syna.app.data.TlsPinSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsPinLabelsTest {
    private val pin = "aa".repeat(32)

    @Test
    fun eachPinSourceHasAnHonestLabel() {
        val expected = mapOf(
            TlsPinSource.SCANNED to "Scanned from invite",
            TlsPinSource.FIRST_USE to "First use — unverified certificate",
            TlsPinSource.ROTATION to "Changed certificate — reviewed",
            TlsPinSource.ADDRESS_CHANGE to "Address changed — reviewed",
            TlsPinSource.NONE to "Certificate recorded — source unknown",
        )
        expected.forEach { (source, title) ->
            val label = tlsPinTrustLabel(source, pin, isHttps = true)
            assertEquals(title, label.title)
            assertTrue(label.detail.contains("out of band"))
            assertFalse(label.title.contains("Pinned", ignoreCase = true))
            assertFalse(label.title.contains("TLS 1.3"))
            assertFalse(label.title.equals("Verified", ignoreCase = true))
        }
    }

    @Test
    fun firstUseAndMissingPinsAreNotCalledPinnedOrVerified() {
        val firstUse = tlsPinTrustLabel(TlsPinSource.FIRST_USE, pin, isHttps = true)
        assertTrue(firstUse.title.contains("unverified", ignoreCase = true))
        assertTrue(firstUse.detail.contains("not proof", ignoreCase = true))

        val noPin = tlsPinTrustLabel(TlsPinSource.NONE, "", isHttps = true)
        assertEquals("No certificate pin", noPin.title)

        val plainHttp = tlsPinTrustLabel(TlsPinSource.NONE, "", isHttps = false)
        assertEquals("Plain HTTP — no certificate pin", plainHttp.title)
        assertFalse(plainHttp.title.contains("Pinned", ignoreCase = true))
    }

    @Test
    fun transportSummaryUsesTheSameProvenance() {
        assertEquals(
            "HTTPS · Scanned from invite",
            tlsPinTransportSummary(TlsPinSource.SCANNED, pin, isHttps = true),
        )
        assertEquals(
            "HTTPS · First use — unverified certificate",
            tlsPinTransportSummary(TlsPinSource.FIRST_USE, pin, isHttps = true),
        )
        assertEquals(
            "HTTPS · No certificate pin",
            tlsPinTransportSummary(TlsPinSource.NONE, "", isHttps = true),
        )
        assertEquals(
            "Plain HTTP · no transport encryption",
            tlsPinTransportSummary(TlsPinSource.NONE, pin, isHttps = false),
        )
    }
}
