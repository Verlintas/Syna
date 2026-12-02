package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsPinRotationTest {
    private val oldPin = "aa".repeat(32)
    private val newPin = "bb".repeat(32)
    private val serverId = "11".repeat(16)
    private val otherServerId = "22".repeat(16)

    @Test
    fun normalizesHexFingerprintsForStorageAndComparison() {
        val colonSeparated = oldPin.chunked(2).joinToString(":").uppercase()
        assertEquals(oldPin, normalizeTlsFingerprint(colonSeparated))
        assertEquals(oldPin, normalizeTlsFingerprint("  ${oldPin.uppercase()}  "))
        assertEquals(oldPin, normalizeTlsFingerprint(oldPin.chunked(8).joinToString(" ")))
        assertNull(normalizeTlsFingerprint(null))
        assertNull(normalizeTlsFingerprint(""))
        assertNull(normalizeTlsFingerprint("not-a-fingerprint"))
        assertNull(normalizeTlsFingerprint("aa".repeat(31)))
        assertNull(normalizeTlsFingerprint("zz".repeat(32)))
    }

    @Test
    fun comparesOnlyCompleteSha256Fingerprints() {
        assertTrue(tlsFingerprintsMatch(oldPin, oldPin.uppercase()))
        assertTrue(tlsFingerprintsMatch(oldPin, oldPin.chunked(2).joinToString(":")))
        assertFalse(tlsFingerprintsMatch(oldPin, newPin))
        assertFalse(tlsFingerprintsMatch(oldPin, null))
        assertFalse(tlsFingerprintsMatch("short", "short"))
        assertFalse(tlsFingerprintsMatch(oldPin, "zz".repeat(32)))
    }

    @Test
    fun unchangedCertificateNeedsNoReview() {
        assertEquals(
            TlsPinRotationVerdict.NO_ROTATION,
            tlsPinRotationVerdict(
                storedServerId = serverId,
                observedServerId = serverId,
                helloVerified = true,
                pinnedFingerprint = oldPin,
                observedFingerprint = oldPin,
            ),
        )
    }

    @Test
    fun sameSignedServerIdentityWithNewCertificateIsReviewable() {
        assertEquals(
            TlsPinRotationVerdict.REVIEW_SAME_SERVER,
            tlsPinRotationVerdict(
                storedServerId = serverId,
                observedServerId = serverId.uppercase(),
                helloVerified = true,
                pinnedFingerprint = oldPin,
                observedFingerprint = newPin,
            ),
        )
    }

    @Test
    fun changedServerIdentityIsRefused() {
        assertEquals(
            TlsPinRotationVerdict.REFUSE_DIFFERENT_SERVER,
            tlsPinRotationVerdict(
                storedServerId = serverId,
                observedServerId = otherServerId,
                helloVerified = true,
                pinnedFingerprint = oldPin,
                observedFingerprint = newPin,
            ),
        )
        assertEquals(
            TlsPinRotationVerdict.REFUSE_DIFFERENT_SERVER,
            tlsPinRotationVerdict(
                storedServerId = serverId,
                observedServerId = "",
                helloVerified = true,
                pinnedFingerprint = oldPin,
                observedFingerprint = newPin,
            ),
        )
        assertEquals(
            TlsPinRotationVerdict.REFUSE_DIFFERENT_SERVER,
            tlsPinRotationVerdict(
                storedServerId = "",
                observedServerId = serverId,
                helloVerified = true,
                pinnedFingerprint = oldPin,
                observedFingerprint = newPin,
            ),
        )
    }

    @Test
    fun unverifiedHelloOrMalformedFingerprintIsRefused() {
        assertEquals(
            TlsPinRotationVerdict.REFUSE_UNVERIFIED,
            tlsPinRotationVerdict(
                storedServerId = serverId,
                observedServerId = serverId,
                helloVerified = false,
                pinnedFingerprint = oldPin,
                observedFingerprint = newPin,
            ),
        )
        assertEquals(
            TlsPinRotationVerdict.REFUSE_UNVERIFIED,
            tlsPinRotationVerdict(
                storedServerId = serverId,
                observedServerId = serverId,
                helloVerified = true,
                pinnedFingerprint = "not-a-pin",
                observedFingerprint = newPin,
            ),
        )
        assertEquals(
            TlsPinRotationVerdict.REFUSE_UNVERIFIED,
            tlsPinRotationVerdict(
                storedServerId = serverId,
                observedServerId = serverId,
                helloVerified = true,
                pinnedFingerprint = oldPin,
                observedFingerprint = null,
            ),
        )
    }

    @Test
    fun rePinRequiresExplicitTrustAndTheExactReviewedFingerprint() {
        val request = rotationRequest()
        assertTrue(
            canConfirmTlsPinRotation(
                request = request,
                storedServerId = serverId,
                observedServerId = serverId,
                observedFingerprint = newPin,
                userConfirmed = true,
            ),
        )
        assertFalse(
            canConfirmTlsPinRotation(
                request = request,
                storedServerId = serverId,
                observedServerId = serverId,
                observedFingerprint = newPin,
                userConfirmed = false,
            ),
        )
        assertFalse(
            canConfirmTlsPinRotation(
                request = request,
                storedServerId = serverId,
                observedServerId = serverId,
                observedFingerprint = oldPin,
                userConfirmed = true,
            ),
        )
        assertFalse(
            canConfirmTlsPinRotation(
                request = request,
                storedServerId = serverId,
                observedServerId = serverId,
                observedFingerprint = "cc".repeat(32),
                userConfirmed = true,
            ),
        )
    }

    @Test
    fun rePinIsRefusedWhenTheServerIdChangesOrNeverMatched() {
        val request = rotationRequest()
        assertFalse(
            canConfirmTlsPinRotation(
                request = request,
                storedServerId = otherServerId,
                observedServerId = otherServerId,
                observedFingerprint = newPin,
                userConfirmed = true,
            ),
        )
        assertFalse(
            canConfirmTlsPinRotation(
                request = request,
                storedServerId = serverId,
                observedServerId = otherServerId,
                observedFingerprint = newPin,
                userConfirmed = true,
            ),
        )
        assertFalse(
            canConfirmTlsPinRotation(
                request = request.copy(identityMatches = false),
                storedServerId = serverId,
                observedServerId = serverId,
                observedFingerprint = newPin,
                userConfirmed = true,
            ),
        )
        assertFalse(request.copy(identityMatches = false).canTrust)
        assertTrue(request.canTrust)
    }

    @Test
    fun typedExceptionCarriesThePinnedAndObservedValuesForReview() {
        val failure = TlsPinMismatchException(
            expectedFingerprint = oldPin,
            observedFingerprint = newPin,
            host = "relay.example.test",
            baseUrl = "https://relay.example.test",
        )
        assertEquals(oldPin, failure.expected)
        assertEquals(newPin, failure.observed)
        assertEquals("relay.example.test", failure.host)
        assertEquals("https://relay.example.test", failure.baseUrl)
    }

    @Test
    fun derivesServerIdAndFingerprintFromThePublicKey() {
        val publicKey = ByteArray(32) { 1 }
        assertEquals(
            "4b3f487dfc36ff11339d9e6087a2c40d",
            serverIdFromPublicKey(publicKey),
        )
        assertEquals(
            "ab88607690ebc486f12fe12536df4234",
            serverFingerprintFromPublicKey(publicKey),
        )
        assertNull(serverIdFromPublicKey(ByteArray(31)))
        assertNull(serverFingerprintFromPublicKey(ByteArray(0)))
    }

    @Test
    fun unwrapsTheTypedMismatchFromHandshakeCauses() {
        val failure = TlsPinMismatchException(
            expectedFingerprint = oldPin,
            observedFingerprint = newPin,
            host = "relay.example.test",
            baseUrl = "https://relay.example.test",
        )
        val wrapped = javax.net.ssl.SSLHandshakeException("handshake failed").apply {
            initCause(IllegalStateException("connection failed").apply { initCause(failure) })
        }
        assertSame(failure, findTlsPinMismatchCause(wrapped))
        assertSame(failure, findTlsPinMismatchCause(failure))
        assertNull(findTlsPinMismatchCause(IllegalStateException("not TLS")))
        assertNull(findTlsPinMismatchCause(null))
    }

    private fun rotationRequest() = PinRotationRequest(
        oldTlsFingerprint = oldPin,
        newTlsFingerprint = newPin,
        serverId = serverId,
        observedServerId = serverId,
        serverName = "Home relay",
        host = "relay.example.test",
        baseUrl = "https://relay.example.test",
        identityMatches = true,
    )
}
