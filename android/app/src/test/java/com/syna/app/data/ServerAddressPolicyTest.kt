package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressPolicyTest {
    private val serverId = "00112233445566778899aabbccddeeff"
    private val otherServerId = "ffeeddccbbaa99887766554433221100"
    private val currentUrl = "https://relay.example.test"
    private val pinA = "a".repeat(64)
    private val pinB = "b".repeat(64)

    @Test
    fun sameAddressAfterNormalizationIsRejected() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://relay.example.test/",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = emptyMap(),
        )

        assertTrue(candidate.sameAsCurrent)
        assertFalse(candidate.httpsDowngrade)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("already uses"))
    }

    @Test
    fun httpsToPlainHttpIsRejected() {
        val candidate = serverAddressCandidate(
            rawUrl = "http://relay.example.test",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = emptyMap(),
        )

        assertTrue(candidate.httpsDowngrade)
        assertTrue(candidate.plainHttp)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("plain HTTP"))
        assertTrue(failure.message.orEmpty().contains("HTTPS"))
    }

    @Test
    fun plainHttpTargetIsRejectedEvenWhenCurrentServerIsHttps() {
        val candidate = serverAddressCandidate(
            rawUrl = "http://relay.example.test:9443",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = emptyMap(),
        )

        assertTrue(candidate.plainHttp)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("unsupported"))
        assertTrue(failure.message.orEmpty().contains("HTTPS"))
    }

    @Test
    fun plainHttpCurrentServerCannotChangeAddressInPlace() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://relay.example.test",
            currentUrl = "http://relay.example.test:8443",
            currentServerId = serverId,
            savedServers = emptyMap(),
        )

        assertTrue(candidate.currentPlainHttp)
        assertFalse(candidate.httpsDowngrade)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("cannot be changed in place"))
        assertTrue(failure.message.orEmpty().contains("debug build"))
    }

    @Test
    fun plainHttpToPlainHttpIsRejectedAsUnsupported() {
        val candidate = serverAddressCandidate(
            rawUrl = "http://relay.example.test:9443/",
            currentUrl = "http://relay.example.test:8443",
            currentServerId = serverId,
            savedServers = emptyMap(),
        )

        assertTrue(candidate.plainHttp)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("cannot be changed in place"))
    }

    @Test
    fun httpToHttpsIsRejectedForALegacyHttpServer() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://relay.example.test",
            currentUrl = "http://relay.example.test:8443",
            currentServerId = serverId,
            savedServers = emptyMap(),
        )

        assertFalse(candidate.plainHttp)
        assertFalse(candidate.httpsDowngrade)
        assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
    }

    @Test
    fun addressUsedByAnotherSavedServerIsRejected() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://other.example.test",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = mapOf(
                otherServerId to PersistedServerState(
                    serverIdHex = otherServerId,
                    serverUrl = "https://other.example.test/",
                ),
            ),
        )

        assertEquals(otherServerId, candidate.duplicateOfServerId)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("another saved server"))
    }

    @Test
    fun staleSnapshotOfTheActiveServerIsNotADuplicate() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://other.example.test",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = mapOf(
                serverId.uppercase() to PersistedServerState(
                    serverIdHex = serverId,
                    serverUrl = "https://other.example.test",
                ),
            ),
        )

        assertNull(candidate.duplicateOfServerId)
        assertNull(candidate.duplicateActiveIdKey)
        requireServerAddressChangeAllowed(candidate)
    }

    @Test
    fun sameServerIdUnderASecondNamedKeyIsRejected() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://new.example.test",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = mapOf(
                "legacy-active-key" to PersistedServerState(
                    serverIdHex = serverId.uppercase(),
                    serverUrl = "https://new.example.test",
                ),
            ),
        )

        assertEquals("legacy-active-key", candidate.duplicateActiveIdKey)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("Another saved server"))
        assertTrue(failure.message.orEmpty().contains("different key"))
    }

    @Test
    fun blankSnapshotKeyWithTheActiveIdIsNotADuplicate() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://new.example.test",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = mapOf(
                "" to PersistedServerState(
                    serverIdHex = serverId,
                    serverUrl = "https://new.example.test",
                ),
            ),
        )

        assertNull(candidate.duplicateOfServerId)
        assertNull(candidate.duplicateActiveIdKey)
        requireServerAddressChangeAllowed(candidate)
    }

    @Test
    fun blankSnapshotKeyWithoutAnIdIsTreatedAsAnotherServer() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://new.example.test",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServers = mapOf(
                "" to PersistedServerState(serverUrl = "https://new.example.test"),
            ),
        )

        assertEquals("", candidate.duplicateOfServerId)
        assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
    }

    @Test
    fun pathQueryAndFragmentAreRejectedByNormalization() {
        listOf(
            "https://relay.example.test/syna",
            "https://relay.example.test?x=1",
            "https://relay.example.test#fragment",
        ).forEach { input ->
            assertThrows(IllegalArgumentException::class.java) {
                serverAddressCandidate(
                    rawUrl = input,
                    currentUrl = currentUrl,
                    currentServerId = serverId,
                    savedServers = emptyMap(),
                )
            }
        }
    }

    @Test
    fun tlsChangeIsDetectedOnlyForAnHttpsServerAndADifferentPin() {
        assertFalse(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = pinA,
                newTlsFingerprintHex = pinA,
                currentServerUrl = "https://old.example.test",
                newServerUrl = "https://new.example.test",
            ),
        )
        assertTrue(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = pinA,
                newTlsFingerprintHex = pinB,
                currentServerUrl = "https://old.example.test",
                newServerUrl = "https://new.example.test",
            ),
        )
        assertFalse(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = "",
                newTlsFingerprintHex = pinB,
                currentServerUrl = "http://old.example.test",
                newServerUrl = "https://new.example.test",
            ),
        )
        assertTrue(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = "",
                newTlsFingerprintHex = pinB,
                currentServerUrl = "https://old.example.test",
                newServerUrl = "https://new.example.test",
            ),
        )
    }

    @Test
    fun tlsChangeFailsClosedForMalformedPinsAndLegacyHttpState() {
        // Blank or malformed new fingerprints for an HTTPS target are changes.
        listOf("", "not-a-fingerprint", "ab".repeat(31)).forEach { malformed ->
            assertTrue(
                serverAddressTlsFingerprintChanged(
                    storedTlsFingerprintHex = pinA,
                    newTlsFingerprintHex = malformed,
                    currentServerUrl = "https://old.example.test",
                    newServerUrl = "https://new.example.test",
                ),
            )
        }
        // A stored pin is reviewed even when the saved URL is legacy HTTP.
        assertTrue(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = pinA,
                newTlsFingerprintHex = pinA,
                currentServerUrl = "http://old.example.test",
                newServerUrl = "https://new.example.test",
            ),
        )
        // The current scheme is recognized case-insensitively.
        assertFalse(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = pinA,
                newTlsFingerprintHex = pinA.uppercase(),
                currentServerUrl = "HTTPS://OLD.EXAMPLE.TEST",
                newServerUrl = "HTTPS://NEW.EXAMPLE.TEST",
            ),
        )
    }

    @Test
    fun previewMustMatchTheReviewedUrlServerIdAndTlsFingerprint() {
        val preview = preview(pin = pinA)

        assertTrue(
            serverAddressReviewMatches(
                preview,
                preview.serverUrl,
                serverId.uppercase(),
                pinA,
            ),
        )
        assertTrue(
            serverAddressReviewMatches(
                preview,
                "https://new.example.test/",
                serverId,
                pinA.uppercase(),
            ),
        )

        assertFalse(serverAddressReviewMatches(preview, "https://changed.example.test", serverId, pinA))
        assertFalse(serverAddressReviewMatches(preview, preview.serverUrl, otherServerId, pinA))
        assertFalse(serverAddressReviewMatches(preview, preview.serverUrl, serverId, pinB))
        assertFalse(serverAddressReviewMatches(preview, preview.serverUrl, serverId, ""))
        assertFalse(serverAddressReviewMatches(preview, "", serverId, pinA))
    }

    @Test
    fun plainHttpPreviewCanNeverSatisfyAnAddressReview() {
        val preview = preview(pin = "", plainHttp = true)

        assertFalse(serverAddressReviewMatches(preview, preview.serverUrl, serverId, ""))
        assertFalse(serverAddressReviewMatches(preview, preview.serverUrl, serverId, pinA))
    }

    @Test
    fun repeatedApplyToTheSameAddressIsANoOp() {
        assertTrue(
            serverAddressChangeIsNoOp(
                currentServerUrl = currentUrl,
                currentServerIdHex = serverId,
                currentTlsFingerprintHex = pinA,
                expectedServerUrl = "https://relay.example.test/",
                expectedServerIdHex = serverId.uppercase(),
                expectedTlsFingerprintHex = pinA.uppercase(),
            ),
        )
        assertFalse(
            serverAddressChangeIsNoOp(
                currentServerUrl = currentUrl,
                currentServerIdHex = serverId,
                currentTlsFingerprintHex = pinA,
                expectedServerUrl = "https://changed.example.test",
                expectedServerIdHex = serverId,
                expectedTlsFingerprintHex = pinA,
            ),
        )
        assertFalse(
            serverAddressChangeIsNoOp(
                currentServerUrl = currentUrl,
                currentServerIdHex = serverId,
                currentTlsFingerprintHex = pinA,
                expectedServerUrl = currentUrl,
                expectedServerIdHex = otherServerId,
                expectedTlsFingerprintHex = pinA,
            ),
        )
        assertFalse(
            serverAddressChangeIsNoOp(
                currentServerUrl = currentUrl,
                currentServerIdHex = serverId,
                currentTlsFingerprintHex = pinA,
                expectedServerUrl = currentUrl,
                expectedServerIdHex = serverId,
                expectedTlsFingerprintHex = pinB,
            ),
        )
        assertFalse(
            serverAddressChangeIsNoOp(
                currentServerUrl = "http://relay.example.test",
                currentServerIdHex = serverId,
                currentTlsFingerprintHex = "",
                expectedServerUrl = "http://relay.example.test",
                expectedServerIdHex = serverId,
                expectedTlsFingerprintHex = "",
            ),
        )
    }

    @Test
    fun identityMatchesOnlyWhenStoredServerIdentityIsPreserved() {
        assertTrue(preview(pin = pinA).identityMatches)
        assertFalse(preview(pin = pinA, serverId = otherServerId).identityMatches)
        assertFalse(
            preview(pin = pinA, serverFingerprint = "ff").identityMatches,
        )
    }

    @Test
    fun applyingAddressPreservesHistoryAndUpdatesOnlyTheMatchingSnapshot() {
        val message = ChatMessage(
            id = "message-1",
            peerIdHex = "peer",
            outgoing = true,
            text = "hello",
            timestamp = 1,
            status = MessageStatus.SENT,
        )
        val contact = Contact(
            synaIdHex = "peer",
            synaIdHuman = "syna:peer",
            displayName = "Peer",
            verified = true,
        )
        val activeSnapshot = PersistedServerState(
            serverUrl = "https://old.example.test",
            serverName = "Custom name",
            serverIdHex = serverId,
            serverFingerprintHex = "aa",
            tlsFingerprintHex = pinA,
            tlsPinSource = TlsPinSource.SCANNED,
            token = "token",
            contacts = listOf(contact),
            messages = listOf(message),
        )
        val otherSnapshot = PersistedServerState(
            serverUrl = "https://other.example.test",
            serverName = "Other",
            serverIdHex = otherServerId,
            serverFingerprintHex = "bb",
            tlsFingerprintHex = pinB,
        )
        val state = PersistedState(
            activeServerId = serverId,
            serverUrl = "https://old.example.test",
            serverName = "Custom name",
            serverIdHex = serverId,
            serverFingerprintHex = "aa",
            tlsFingerprintHex = pinA,
            tlsPinSource = TlsPinSource.SCANNED,
            token = "token",
            contacts = listOf(contact),
            messages = listOf(message),
            draftsByPeer = mapOf("peer" to "unsent draft"),
            pinnedMessageIdsByConversation = mapOf("peer" to listOf("message-1")),
            lastProcessedSeq = 7,
            lastAckedSeq = 6,
            serverStates = mapOf(
                serverId to activeSnapshot,
                otherServerId to otherSnapshot,
            ),
        )

        val updated = state.withServerAddressChange(
            newServerUrl = "https://new.example.test",
            newServerName = "Custom name",
            newTlsFingerprintHex = pinB,
        )

        assertEquals("https://new.example.test", updated.serverUrl)
        assertEquals(pinB, updated.tlsFingerprintHex)
        // A different certificate was accepted through the address-change
        // review, so its provenance replaces the old scan provenance.
        assertEquals(TlsPinSource.ADDRESS_CHANGE, updated.tlsPinSource)
        assertEquals("Custom name", updated.serverName)
        assertEquals(serverId, updated.serverIdHex)
        assertEquals("aa", updated.serverFingerprintHex)
        assertEquals("token", updated.token)
        assertEquals(state.contacts, updated.contacts)
        assertEquals(state.messages, updated.messages)
        assertEquals(state.draftsByPeer, updated.draftsByPeer)
        assertEquals(
            state.pinnedMessageIdsByConversation,
            updated.pinnedMessageIdsByConversation,
        )
        assertEquals(7, updated.lastProcessedSeq)
        assertEquals(6, updated.lastAckedSeq)
        assertTrue(updated.inviteLinksMayBeStale)
        assertTrue(updated.serverStates.getValue(serverId).inviteLinksMayBeStale)
        assertEquals(
            activeSnapshot.copy(
                serverUrl = "https://new.example.test",
                serverName = "Custom name",
                tlsFingerprintHex = pinB,
                tlsPinSource = TlsPinSource.ADDRESS_CHANGE,
                inviteLinksMayBeStale = true,
            ),
            updated.serverStates[serverId],
        )
        assertEquals(otherSnapshot, updated.serverStates[otherServerId])
    }

    @Test
    fun addressChangeMergesEverySnapshotOfTheActiveServer() {
        val otherSnapshot = PersistedServerState(
            serverUrl = "https://other.example.test",
            serverIdHex = otherServerId,
            serverFingerprintHex = "bb",
            tlsFingerprintHex = pinB,
        )
        val state = PersistedState(
            activeServerId = serverId.uppercase(),
            serverUrl = "https://old.example.test",
            serverIdHex = serverId,
            serverFingerprintHex = "aa",
            tlsFingerprintHex = pinA,
            serverStates = mapOf(
                serverId.uppercase() to PersistedServerState(
                    serverUrl = "https://old.example.test",
                    serverIdHex = serverId,
                    serverFingerprintHex = "aa",
                    tlsFingerprintHex = pinA,
                    token = "primary-token",
                ),
                "legacy-active-key" to PersistedServerState(
                    serverUrl = "https://old.example.test",
                    serverIdHex = serverId,
                    serverFingerprintHex = "aa",
                    tlsFingerprintHex = pinA,
                ),
                "" to PersistedServerState(
                    serverUrl = "https://old.example.test",
                    serverIdHex = serverId.uppercase(),
                    serverFingerprintHex = "aa",
                    tlsFingerprintHex = pinA,
                ),
                otherServerId to otherSnapshot,
            ),
        )

        val updated = state.withServerAddressChange(
            newServerUrl = "https://new.example.test",
            newServerName = "Moved server",
            newTlsFingerprintHex = pinB,
        )

        val activeKeys = updated.serverStates.filterKeys {
            it.equals(serverId, ignoreCase = true) ||
                updated.serverStates.getValue(it).serverIdHex.equals(serverId, ignoreCase = true)
        }
        assertEquals(setOf(serverId), activeKeys.keys)
        assertEquals("https://new.example.test", activeKeys.getValue(serverId).serverUrl)
        assertEquals("primary-token", activeKeys.getValue(serverId).token)
        assertEquals(pinB, activeKeys.getValue(serverId).tlsFingerprintHex)
        assertEquals(otherSnapshot, updated.serverStates[otherServerId])
        assertFalse(updated.serverStates.containsKey("legacy-active-key"))
        assertFalse(updated.serverStates.containsKey(""))
    }

    @Test
    fun pushCleanupTargetRequiresAnAddressAndToken() {
        assertNull(pushRegistrationCleanupTarget("", pinA, "token"))
        assertNull(pushRegistrationCleanupTarget("https://old.example.test", pinA, " "))
        assertNull(pushRegistrationCleanupTarget(null, null, null))
        val target = pushRegistrationCleanupTarget(
            " https://old.example.test ",
            pinA,
            " token ",
        )
        assertEquals("https://old.example.test", target?.serverUrl)
        assertEquals(pinA, target?.tlsFingerprintHex)
        assertEquals("token", target?.token)
    }

    private fun preview(
        pin: String,
        plainHttp: Boolean = false,
        serverId: String = this.serverId,
        serverFingerprint: String = "aa",
    ) = ServerAddressPreview(
        serverUrl = "https://new.example.test",
        serverIdHex = serverId,
        storedServerIdHex = this.serverId,
        serverFingerprintHex = serverFingerprint,
        storedServerFingerprintHex = "aa",
        storedTlsFingerprintHex = if (plainHttp) "" else pinA,
        tlsFingerprintHex = pin,
        tlsChanged = false,
        plainHttp = plainHttp,
        serverName = "Test server",
    )
}
