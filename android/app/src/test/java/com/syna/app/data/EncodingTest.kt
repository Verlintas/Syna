package com.syna.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class EncodingTest {
    @Test
    fun hexRoundTrip() {
        val bytes = ByteArray(64) { (it * 7).toByte() }
        assertArrayEquals(bytes, bytes.toHex().hexToBytes())
        assertEquals("00ff", byteArrayOf(0, -1).toHex())
    }

    @Test
    fun base64UrlIsUnpaddedAndRoundTrips() {
        val bytes = ByteArray(32) { it.toByte() }
        val encoded = bytes.toBase64Url()
        assertEquals(false, encoded.contains('='))
        assertArrayEquals(bytes, encoded.base64UrlBytes())
    }

    @Test
    fun invalidHexIsRejected() {
        runCatching { "xyz".hexToBytes() }.onSuccess { error("expected failure") }
        runCatching { "zz".hexToBytes() }.onSuccess { error("expected failure") }
    }

    @Test
    fun initialsHandleOneAndManyWords() {
        assertEquals("ME", initialsFor("Mei"))
        assertEquals("MR", initialsFor("Mei Ren"))
        assertEquals("?", initialsFor("  "))
        assertNotEquals("", initialsFor("Syna"))
    }

    @Test
    fun randomBytesDiffer() {
        assertNotEquals(secureRandomBytes(32).toHex(), secureRandomBytes(32).toHex())
    }
}
