package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedMessagesTest {
    private val alice = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val group = "cc".repeat(16)

    private fun attachment() = MessageAttachment(
        blobId = "dd".repeat(16),
        key = "key",
        noncePrefix = "nonce",
        plaintextSize = 12,
        ciphertextSize = 28,
        sha256 = "ee".repeat(32),
        mime = "image/jpeg",
        fileName = "photo.jpg",
    )

    private fun message(
        id: String,
        conversationId: String = bob,
        timestamp: Long = 1,
        kind: String = "text",
        text: String = "hello",
        expiresAt: Long = 0,
        attachment: MessageAttachment? = null,
    ) = ChatMessage(
        id = id,
        peerIdHex = conversationId,
        outgoing = false,
        text = text,
        timestamp = timestamp,
        status = MessageStatus.RECEIVED,
        kind = kind,
        attachment = attachment,
        expiresAt = expiresAt,
    )

    @Test
    fun onlyContentBearingChatRowsCanBePinned() {
        assertTrue(canPinMessage(message("text")))
        assertFalse(canPinMessage(message("blank", text = "   ")))
        assertTrue(canPinMessage(message("image", kind = "image", attachment = attachment())))
        assertTrue(canPinMessage(message("file", kind = "file", attachment = attachment())))
        assertTrue(canPinMessage(message("voice", kind = "voice", attachment = attachment())))
        assertFalse(canPinMessage(message("image-missing", kind = "image")))
        assertFalse(canPinMessage(message("file-missing", kind = "file")))
        assertFalse(canPinMessage(message("voice-missing", kind = "voice")))
        for (control in listOf("reaction", "edit", "profile", "control", "receipt", "typing")) {
            assertFalse(control, canPinMessage(message(control, kind = control)))
        }
    }

    @Test
    fun togglePinsNewestFirstAndUnpinsById() {
        val messages = (0 until 3).map {
            message("m$it", timestamp = it.toLong())
        }
        var state = PersistedState(messages = messages)
        listOf("m0", "m1", "m2").forEach { id ->
            state = state.togglePinnedMessage(bob, id, now = 100)
        }
        assertEquals(listOf("m2", "m1", "m0"), state.pinnedMessageIdsFor(bob))
        assertEquals("m2", state.resolvePinnedMessages(bob, now = 100).first().id)

        state = state.togglePinnedMessage(bob, "m1", now = 100)
        assertEquals(listOf("m2", "m0"), state.pinnedMessageIdsFor(bob))

        state = state.togglePinnedMessage(bob, "m2", now = 100)
        state = state.togglePinnedMessage(bob, "m0", now = 100)
        assertTrue(state.pinnedMessageIdsFor(bob).isEmpty())
        assertFalse(state.pinnedMessageIdsByConversation.containsKey(bob))
    }

    @Test
    fun pinsAreCappedAtTwentyPerConversation() {
        val messages = (0 until 25).map { message("m$it", timestamp = it.toLong()) }
        var state = PersistedState(messages = messages)
        messages.forEach { state = state.togglePinnedMessage(bob, it.id, now = 100) }
        val ids = state.pinnedMessageIdsFor(bob)
        assertEquals(MAX_PINNED_MESSAGES_PER_CONVERSATION, ids.size)
        assertEquals("m24", ids.first())
        assertEquals("m5", ids.last())
        assertEquals(ids.distinct(), ids)
        assertFalse("m4" in ids)
    }

    @Test
    fun toggleRejectsMissingExpiredAndControlRows() {
        val expired = message("expired", expiresAt = 50)
        val control = message("control", kind = "reaction")
        val base = PersistedState(
            messages = listOf(message("live"), expired, control),
            pinnedMessageIdsByConversation = mapOf(bob to listOf("live")),
        )

        assertEquals(base, base.togglePinnedMessage(bob, "missing", now = 100))
        assertEquals(base, base.togglePinnedMessage(bob, "expired", now = 100))
        assertEquals(base, base.togglePinnedMessage(bob, "control", now = 100))
        assertEquals(base, base.togglePinnedMessage(group, "live", now = 100))

        val pinned = base.togglePinnedMessage(bob, "control", now = 1)
        assertEquals(listOf("live"), pinned.pinnedMessageIdsFor(bob))
    }

    @Test
    fun resolveKeepsPinOrderAndSkipsDeadTargets() {
        val state = PersistedState(
            messages = listOf(
                message("older", timestamp = 1),
                message("newer", timestamp = 2),
                message("expired", timestamp = 3, expiresAt = 50),
                message("control", timestamp = 4, kind = "reaction"),
            ),
            pinnedMessageIdsByConversation = mapOf(
                bob to listOf("newer", "expired", "missing", "control", "older"),
            ),
        )
        val resolved = state.resolvePinnedMessages(bob, now = 100)
        assertEquals(listOf("newer", "older"), resolved.map { it.id })
    }

    @Test
    fun pruneDropsDeletedExpiredAndNonPinnablePins() {
        val state = PersistedState(
            messages = listOf(
                message("text"),
                message("image", kind = "image", attachment = attachment()),
                message("expired", expiresAt = 50),
                message("control", kind = "reaction"),
            ),
            pinnedMessageIdsByConversation = mapOf(
                bob to listOf("control", "expired", "text", "missing", "image", "text"),
                group to listOf("missing"),
            ),
        )
        val pruned = state.prunePinnedMessages(now = 100)
        assertEquals(listOf("text", "image"), pruned.pinnedMessageIdsFor(bob))
        assertFalse(pruned.pinnedMessageIdsByConversation.containsKey(group))

        val stillStale = PersistedState(
            messages = listOf(
                message("text"),
                message("image", kind = "image", attachment = attachment()),
            ),
            pinnedMessageIdsByConversation = mapOf(bob to listOf("text", "image")),
        ).withoutLocalMessage("text")
        assertEquals(listOf("image"), stillStale.pinnedMessageIdsFor(bob))
        assertFalse(
            state.hideContactConversation(bob)
                .pinnedMessageIdsByConversation
                .containsKey(bob),
        )
    }

    @Test
    fun pruneTrimsDuplicatesAndOverflowWithoutReordering() {
        val messages = (0 until 25).map { message("m$it", timestamp = it.toLong()) }
        val pins = listOf("m0", "m0") + (1 until 25).map { "m$it" }
        val state = PersistedState(
            messages = messages,
            pinnedMessageIdsByConversation = mapOf(bob to pins),
        )
        val pruned = state.prunePinnedMessages(now = 100).pinnedMessageIdsFor(bob)
        assertEquals(MAX_PINNED_MESSAGES_PER_CONVERSATION, pruned.size)
        assertEquals((0 until MAX_PINNED_MESSAGES_PER_CONVERSATION).map { "m$it" }, pruned)
    }

    @Test
    fun pinsStayScopedToConversationAndServerSnapshot() {
        val state = PersistedState(
            serverIdHex = bob,
            activeServerId = bob,
            messages = listOf(message("one"), message("group-one", conversationId = group)),
            pinnedMessageIdsByConversation = mapOf(bob to listOf("one")),
        ).togglePinnedMessage(group, "group-one", now = 100)
        assertEquals(listOf("one"), state.pinnedMessageIdsFor(bob))
        assertEquals(listOf("group-one"), state.pinnedMessageIdsFor(group))
        assertTrue(state.pinnedMessageIdsFor(alice).isEmpty())

        val snapshot = state.toServerState()
        assertEquals(listOf("one"), snapshot.pinnedMessageIdsByConversation[bob])
        val roundTrip = PersistedState().withServerState(snapshot)
        assertEquals(state.pinnedMessageIdsByConversation, roundTrip.pinnedMessageIdsByConversation)

        val inactive = PersistedServerState(
            serverIdHex = alice,
            pinnedMessageIdsByConversation = mapOf(alice to listOf("old")),
        )
        val switched = state.copy(serverStates = mapOf(alice to inactive))
            .withServerState(inactive)
        assertEquals(listOf("old"), switched.pinnedMessageIdsFor(alice))
        assertTrue(switched.pinnedMessageIdsFor(bob).isEmpty())
    }

    @Test
    fun restoreActiveServerKeepsEachServersPins() {
        val active = PersistedServerState(
            serverIdHex = bob,
            serverUrl = "https://bob.test",
            pinnedMessageIdsByConversation = mapOf(bob to listOf("one")),
        )
        val state = PersistedState(
            activeServerId = bob,
            serverStates = mapOf(bob to active),
        )
        val restored = state.restoreActiveServer(now = 100)
        assertEquals(bob, restored.serverIdHex)
        assertEquals(listOf("one"), restored.pinnedMessageIdsFor(bob))
    }

    @Test
    fun legacyJsonDecodesEmptyPins() {
        val codec = Json { ignoreUnknownKeys = true }
        val state = codec.decodeFromString<PersistedState>("""{"version":2}""")
        assertTrue(state.pinnedMessageIdsByConversation.isEmpty())
        assertTrue(state.pinnedMessageIdsFor(bob).isEmpty())
        assertNull(state.pinnedMessageIdsByConversation[bob])

        val server = codec.decodeFromString<PersistedServerState>(
            """{"serverUrl":"https://relay.test"}""",
        )
        assertTrue(server.pinnedMessageIdsByConversation.isEmpty())
    }

    @Test
    fun pinsRoundTripThroughJsonWithServerSnapshots() {
        val codec = Json { ignoreUnknownKeys = true }
        val state = PersistedState(
            serverIdHex = bob,
            activeServerId = bob,
            pinnedMessageIdsByConversation = mapOf(bob to listOf("one", "two")),
            serverStates = mapOf(
                alice to PersistedServerState(
                    serverIdHex = alice,
                    pinnedMessageIdsByConversation = mapOf(alice to listOf("old")),
                ),
            ),
        )
        val decoded = codec.decodeFromString(
            PersistedState.serializer(),
            codec.encodeToString(PersistedState.serializer(), state),
        )
        assertEquals(state.pinnedMessageIdsByConversation, decoded.pinnedMessageIdsByConversation)
        assertEquals(
            listOf("old"),
            decoded.serverStates[alice]?.pinnedMessageIdsByConversation?.get(alice),
        )
    }
}
