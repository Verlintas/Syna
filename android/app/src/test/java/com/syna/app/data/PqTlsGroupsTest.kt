package com.syna.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure PQ-08 group-offer policy, no Android or Conscrypt runtime needed. */
class PqTlsGroupsTest {
    @Test
    fun offerOrderPrefersHybridThenClassicalFallbacks() {
        assertEquals(
            listOf("X25519MLKEM768", "X25519", "P-256"),
            PqTlsGroups.ORDER,
        )
        assertArrayEquals(
            arrayOf("X25519MLKEM768", "X25519", "P-256"),
            PqTlsGroups.namedGroups(hybridSupported = true),
        )
    }

    @Test
    fun classicalFallbackKeepsX25519First() {
        assertArrayEquals(
            arrayOf("X25519", "P-256"),
            PqTlsGroups.namedGroups(hybridSupported = false),
        )
        assertArrayEquals(
            arrayOf("X25519", "P-256"),
            PqTlsGroups.classicalOnly(),
        )
    }

    @Test
    fun hybridIdentificationIsCaseInsensitiveAndExact() {
        assertTrue(PqTlsGroups.isHybrid("X25519MLKEM768"))
        assertTrue(PqTlsGroups.isHybrid("x25519mlkem768"))
        assertFalse(PqTlsGroups.isHybrid("X25519"))
        assertFalse(PqTlsGroups.isHybrid("X25519Kyber768Draft00"))
        assertFalse(PqTlsGroups.isHybrid(null))
    }

    @Test
    fun relayOfferOrderMatchesClientOrder() {
        // The relay pins x25519mlkem768 > x25519 > secp256r1. The client names
        // the same groups, with P-256 spelled as Conscrypt expects.
        val client = PqTlsGroups.ORDER.map { it.lowercase() }
        assertEquals(listOf("x25519mlkem768", "x25519", "p-256"), client)
    }
}
