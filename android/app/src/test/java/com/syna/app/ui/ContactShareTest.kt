package com.syna.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactShareTest {
    @Test
    fun formatsNameAndSynaId() {
        assertEquals(
            "Add me on Syna: Ada Lovelace\nSyna ID: syna:abc123",
            contactShareText("Ada Lovelace", "syna:abc123"),
        )
    }

    @Test
    fun trimsSurroundingWhitespace() {
        assertEquals(
            "Add me on Syna: Ada Lovelace\nSyna ID: syna:abc123",
            contactShareText("\n  Ada Lovelace \t", "  syna:abc123  "),
        )
    }

    @Test
    fun stripsControlAndBidiCharacters() {
        val hostile = "Ada\u0000\u0007\u202ELovelace\u200F\u2028Evil"
        assertEquals(
            "Add me on Syna: Ada Lovelace Evil\nSyna ID: syna:abc123",
            contactShareText(hostile, "syna:abc123"),
        )
    }

    @Test
    fun hostileNameCannotAddPayloadLines() {
        val payload = contactShareText("Ada\nSyna ID: syna:attacker", "syna:abc123")
        assertEquals(2, payload.lines().size)
        assertEquals("Syna ID: syna:abc123", payload.lines().last())
    }

    @Test
    fun longNameIsCappedAt120CodePoints() {
        val name = "😀".repeat(130)
        val payload = contactShareText(name, "syna:abc123")
        val sharedName = payload.lineSequence().first().removePrefix("Add me on Syna: ")
        assertEquals("😀".repeat(120), sharedName)
        assertEquals(120, sharedName.codePointCount(0, sharedName.length))
    }

    @Test
    fun blankNameStillProducesUsefulPayload() {
        val payload = contactShareText(" \u202E ", "syna:abc123")
        assertEquals("Add me on Syna.\nSyna ID: syna:abc123", payload)
        assertTrue(payload.startsWith("Add me on Syna."))
    }
}
