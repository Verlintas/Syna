package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the MET-13 envelope-selection policy.
 *
 * The Rust core is the authority for per-envelope layout; these pin the client
 * decision so a relay or peer capability change cannot silently downgrade a
 * chat to plaintext headers.
 */
class HeaderConfidentialityTest {
    @Test
    fun capabilityTokenIsExact() {
        assertTrue(relayAdvertisesHeaderConfidentiality("header-confidentiality"))
        assertTrue(
            relayAdvertisesHeaderConfidentiality(
                "pq-signatures, header-confidentiality, session-rekey",
            ),
        )
        assertTrue(relayAdvertisesHeaderConfidentiality("HEADER-CONFIDENTIALITY"))
        assertFalse(relayAdvertisesHeaderConfidentiality("header-confidentiality-v2"))
        assertFalse(relayAdvertisesHeaderConfidentiality("header"))
        assertFalse(relayAdvertisesHeaderConfidentiality(null))
        assertFalse(relayAdvertisesHeaderConfidentiality(""))
    }

    @Test
    fun firstSessionUsesV2OnlyWhenTheRelayOffersIt() {
        assertEquals(
            HeaderConfidentialityDecision(useV2 = true, refuseLegacy = false),
            chooseHeaderConfidentiality(relayOffers = true, previouslyUpgraded = false),
        )
        assertEquals(
            HeaderConfidentialityDecision(useV2 = false, refuseLegacy = false),
            chooseHeaderConfidentiality(relayOffers = false, previouslyUpgraded = false),
        )
    }

    @Test
    fun establishedV2RefusesASilentRelayDowngrade() {
        assertEquals(
            HeaderConfidentialityDecision(useV2 = true, refuseLegacy = false),
            chooseHeaderConfidentiality(relayOffers = true, previouslyUpgraded = true),
        )
        val downgraded = chooseHeaderConfidentiality(
            relayOffers = false,
            previouslyUpgraded = true,
        )
        assertFalse(downgraded.useV2)
        assertTrue(downgraded.refuseLegacy)
    }

    @Test
    fun v1EnvelopeForAV2SessionIsADowngrade() {
        assertTrue(envelopeVersionDowngradeDetected(sessionIsV2 = true, envelopeIsV2 = false))
        assertFalse(envelopeVersionDowngradeDetected(sessionIsV2 = true, envelopeIsV2 = true))
        assertFalse(envelopeVersionDowngradeDetected(sessionIsV2 = false, envelopeIsV2 = false))
        // A v2 init may upgrade a v1 session through the explicit replacement
        // path; it is not a downgrade.
        assertFalse(envelopeVersionDowngradeDetected(sessionIsV2 = false, envelopeIsV2 = true))
    }

    @Test
    fun replacementNeverDowngradesAnEstablishedV2Session() {
        assertTrue(initReplacementAllowed(existingSessionIsV2 = false, initIsV2 = false))
        assertTrue(initReplacementAllowed(existingSessionIsV2 = false, initIsV2 = true))
        assertTrue(initReplacementAllowed(existingSessionIsV2 = true, initIsV2 = true))
        assertFalse(initReplacementAllowed(existingSessionIsV2 = true, initIsV2 = false))
    }

    @Test
    fun clientOffersTheCapabilityThatTheRelayGatesOn() {
        assertTrue(
            relayAdvertisesHeaderConfidentiality(CLIENT_CAPABILITIES),
        )
        assertTrue(
            relayAdvertisesPqSignatures(CLIENT_CAPABILITIES),
        )
    }
}
