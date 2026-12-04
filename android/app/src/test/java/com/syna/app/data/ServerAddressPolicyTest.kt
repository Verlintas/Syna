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
            savedServerUrls = emptyMap(),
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
            savedServerUrls = emptyMap(),
        )

        assertTrue(candidate.httpsDowngrade)
        assertTrue(candidate.plainHttp)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            requireServerAddressChangeAllowed(candidate)
        }
        assertTrue(failure.message.orEmpty().contains("HTTPS"))
    }

    @Test
    fun httpToHttpIsAllowedAndMarkedPlaintext() {
        val candidate = serverAddressCandidate(
            rawUrl = "http://relay.example.test:9443/",
            currentUrl = "http://relay.example.test:8443",
            currentServerId = serverId,
            savedServerUrls = emptyMap(),
        )

        assertTrue(candidate.plainHttp)
        assertFalse(candidate.httpsDowngrade)
        assertEquals("http://relay.example.test:9443", candidate.normalizedUrl)
        requireServerAddressChangeAllowed(candidate)
    }

    @Test
    fun httpToHttpsIsAnAllowedUpgrade() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://relay.example.test",
            currentUrl = "http://relay.example.test:8443",
            currentServerId = serverId,
            savedServerUrls = emptyMap(),
        )

        assertFalse(candidate.plainHttp)
        assertFalse(candidate.httpsDowngrade)
        requireServerAddressChangeAllowed(candidate)
    }

    @Test
    fun addressUsedByAnotherSavedServerIsRejected() {
        val candidate = serverAddressCandidate(
            rawUrl = "https://other.example.test",
            currentUrl = currentUrl,
            currentServerId = serverId,
            savedServerUrls = mapOf(otherServerId to "https://other.example.test/"),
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
            savedServerUrls = mapOf(
                serverId.uppercase() to "https://other.example.test",
            ),
        )

        assertNull(candidate.duplicateOfServerId)
        requireServerAddressChangeAllowed(candidate)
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
                    savedServerUrls = emptyMap(),
                )
            }
        }
    }

    @Test
    fun tlsChangeIsDetectedOnlyForAnHttpsServerAndADifferentPin() {
        assertFalse(serverAddressTlsFingerprintChanged(pinA, pinA, currentUrlWasHttps = true))
        assertTrue(serverAddressTlsFingerprintChanged(pinA, pinB, currentUrlWasHttps = true))
        assertFalse(serverAddressTlsFingerprintChanged(pinA, pinB, currentUrlWasHttps = false))
        assertTrue(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = "",
                newTlsFingerprintHex = pinB,
                currentUrlWasHttps = true,
            ),
        )
        assertFalse(
            serverAddressTlsFingerprintChanged(
                storedTlsFingerprintHex = pinA,
                newTlsFingerprintHex = "",
                currentUrlWasHttps = true,
            ),
        )
    }

    @Test
    fun previewMustMatchTheReviewedServerIdAndTlsFingerprint() {
        val preview = preview(pin = pinA)

        assertTrue(serverAddressReviewMatches(preview, serverId.uppercase(), pinA))
        assertTrue(serverAddressReviewMatches(preview, serverId, pinA.uppercase()))

        assertFalse(serverAddressReviewMatches(preview, otherServerId, pinA))
        assertFalse(serverAddressReviewMatches(preview, serverId, pinB))
        assertFalse(serverAddressReviewMatches(preview, serverId, ""))
    }

    @Test
    fun plainHttpPreviewReviewsWithAnEmptyTlsFingerprint() {
        val preview = preview(pin = "", plainHttp = true)

        assertTrue(serverAddressReviewMatches(preview, serverId, ""))
        assertFalse(serverAddressReviewMatches(preview, serverId, pinA))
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
        assertEquals(
            activeSnapshot.copy(
                serverUrl = "https://new.example.test",
                serverName = "Custom name",
                tlsFingerprintHex = pinB,
            ),
            updated.serverStates[serverId],
        )
        assertEquals(otherSnapshot, updated.serverStates[otherServerId])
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
