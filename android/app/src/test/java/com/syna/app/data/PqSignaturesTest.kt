package com.syna.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PQ-04: capability negotiation and sticky downgrade decisions (JVM). */
class PqSignaturesTest {
    @Test
    fun capability_token_is_matched_exactly() {
        assertTrue(relayAdvertisesPqSignatures("pq-tls,pqxdh,pq-signatures"))
        assertTrue(relayAdvertisesPqSignatures(" PQ-SIGNATURES "))
        assertFalse(relayAdvertisesPqSignatures("pq-signatures-v2"))
        assertFalse(relayAdvertisesPqSignatures("pq-tls,pqxdh"))
        assertFalse(relayAdvertisesPqSignatures(""))
        assertFalse(relayAdvertisesPqSignatures(null))
    }

    @Test
    fun an_advertising_relay_requires_dual_documents() {
        val decision = choosePqVerification(
            relayCapabilities = "pq-tls,pq-signatures",
            previouslyUpgraded = false,
        )
        assertTrue(decision.requirePqSignatures)
        assertTrue(decision.relayOffers)
        assertTrue(decision.offerCapabilities)
    }

    @Test
    fun a_relay_without_the_capability_keeps_compatibility_mode() {
        val decision = choosePqVerification(
            relayCapabilities = "pq-tls,pqxdh",
            previouslyUpgraded = false,
        )
        assertFalse(decision.requirePqSignatures)
        assertFalse(decision.relayOffers)
        assertFalse(decision.offerCapabilities)
    }

    @Test
    fun a_promoted_relay_stays_promoted_even_after_the_capability_disappears() {
        val decision = choosePqVerification(
            relayCapabilities = "pq-tls,pqxdh",
            previouslyUpgraded = true,
        )
        assertTrue(decision.requirePqSignatures)
        assertFalse(decision.relayOffers)
    }

    @Test
    fun a_v1_peer_is_accepted_until_it_upgrades() {
        assertFalse(pqDowngradeDetected(previouslyUpgraded = false, artifactPqSignatures = false))
        assertFalse(pqDowngradeDetected(previouslyUpgraded = false, artifactPqSignatures = true))
        assertTrue(nextPqUpgraded(previous = false, artifactPqSignatures = true))
        assertFalse(nextPqUpgraded(previous = false, artifactPqSignatures = false))
    }

    @Test
    fun a_v1_artifact_after_a_v2_one_is_a_downgrade() {
        assertTrue(pqDowngradeDetected(previouslyUpgraded = true, artifactPqSignatures = false))
        assertFalse(pqDowngradeDetected(previouslyUpgraded = true, artifactPqSignatures = true))
        assertTrue(nextPqUpgraded(previous = true, artifactPqSignatures = false))
    }
}
