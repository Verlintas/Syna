package com.syna.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditMessageTest {
    private val self = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val groupId = "cc".repeat(16)
    private val protocolId = "12".repeat(16)

    private fun message(
        id: String = "message-1",
        peer: String = bob,
        outgoing: Boolean = true,
        text: String = "hello",
        kind: String = "text",
        protocolId: String? = this.protocolId,
        groupIdHex: String? = null,
        serverSeq: Long? = null,
        expiresAt: Long = 0,
        burnAfterReadMs: Long = 0,
        editedAt: Long? = null,
    ) = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = text,
        timestamp = 1_000,
        status = MessageStatus.SENT,
        protocolId = protocolId,
        kind = kind,
        attachment = if (kind == "image") {
            MessageAttachment(
                blobId = "dd".repeat(16),
                key = "ee".repeat(32),
                noncePrefix = "ff".repeat(4),
                plaintextSize = 3,
                ciphertextSize = 19,
                sha256 = "11".repeat(32),
                mime = "image/jpeg",
            )
        } else {
            null
        },
        groupIdHex = groupIdHex,
        senderIdHex = if (outgoing) self else peer,
        serverSeq = serverSeq,
        expiresAt = expiresAt,
        burnAfterReadMs = burnAfterReadMs,
        editedAt = editedAt,
    )

    @Test
    fun editedMarkerOnlyAppearsAfterAnEdit() {
        assertNull(message(editedAt = null).editedMarker())
        assertNull(message(editedAt = 0).editedMarker())
        assertEquals(EDITED_MARKER, message(editedAt = 42).editedMarker())
        assertEquals("edited", EDITED_MARKER)
    }

    @Test
    fun editabilityRequiresOwnUnexpiredTextWithStableTarget() {
        assertTrue(message().isEditableOnThisDevice(now = 2_000))
        assertFalse(message(outgoing = false).isEditableOnThisDevice(now = 2_000))
        assertFalse(message(kind = "image").isEditableOnThisDevice(now = 2_000))
        assertFalse(
            message(protocolId = null, id = "not-a-hex-id").isEditableOnThisDevice(now = 2_000),
        )
        assertFalse(
            message(expiresAt = 1_500).isEditableOnThisDevice(now = 2_000),
        )
        assertFalse(message(text = "   ").isEditableOnThisDevice(now = 2_000))
        // Group edits unlock once the send response supplies the sequence.
        assertFalse(
            message(
                peer = groupId,
                groupIdHex = groupId,
                protocolId = null,
                id = "uuid",
            ).isEditableOnThisDevice(now = 2_000),
        )
        assertTrue(
            message(
                peer = groupId,
                groupIdHex = groupId,
                protocolId = null,
                id = "uuid",
                serverSeq = 7,
            ).isEditableOnThisDevice(now = 2_000),
        )
    }

    @Test
    fun editTextValidationMatchesMessageBounds() {
        assertNull(editMessageTextError("hello"))
        assertEquals("Write a message first.", editMessageTextError(" "))
        assertTrue(isValidEditText("a".repeat(MAX_EDIT_TEXT_SCALARS)))
        assertFalse(isValidEditText("a".repeat(MAX_EDIT_TEXT_SCALARS + 1)))
        assertTrue(isValidEditText("é".repeat(MAX_EDIT_TEXT_BYTES / 2)))
        // 4,000 four-byte scalars are exactly the byte limit.
        assertTrue(isValidEditText("😀".repeat(MAX_EDIT_TEXT_BYTES / 4)))
        assertFalse(isValidEditText("😀".repeat(MAX_EDIT_TEXT_BYTES / 4 + 1)))
        assertFalse(isValidEditText(""))
        assertEquals(
            "Messages are limited to 8000 characters and 16000 bytes.",
            editMessageTextError("a".repeat(MAX_EDIT_TEXT_SCALARS + 1)),
        )
    }

    @Test
    fun editedAtDefaultsForLegacyMessagesAndRoundTrips() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<ChatMessage>(
            """{"id":"m","peerIdHex":"$bob","outgoing":true,"text":"hi","timestamp":1,"status":"SENT"}""",
        )
        assertNull(legacy.editedAt)
        assertNull(legacy.editedMarker())

        val edited = message(editedAt = 9_876)
        val decoded = json.decodeFromString(
            ChatMessage.serializer(),
            json.encodeToString(ChatMessage.serializer(), edited),
        )
        assertEquals(9_876L, decoded.editedAt)
        assertEquals(EDITED_MARKER, decoded.editedMarker())
    }

    @Test
    fun editQueueAndMessageStateRoundTripPerServer() {
        val edited = message(editedAt = 500)
        val state = PersistedState(
            serverIdHex = "dd".repeat(16),
            messages = listOf(edited),
            pendingEdits = listOf(
                PendingEdit(
                    id = "pending-edit",
                    chatIdHex = bob,
                    targetRef = protocolId,
                    text = "corrected",
                    envelopeId = "ee".repeat(16),
                    envelope = "ZW52",
                ),
            ),
        )
        val serverState = state.toServerState()
        assertEquals(1, serverState.pendingEdits.size)
        assertEquals(500L, serverState.messages.single().editedAt)

        val restored = PersistedState(
            serverIdHex = "ff".repeat(16),
        ).withServerState(serverState)
        assertEquals("pending-edit", restored.pendingEdits.single().id)
        assertEquals(500L, restored.messages.single().editedAt)

        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(
            PersistedState.serializer(),
            json.encodeToString(PersistedState.serializer(), state),
        )
        assertEquals(1, decoded.pendingEdits.size)
        assertEquals(500L, decoded.messages.single().editedAt)
        assertTrue(
            json.decodeFromString<PersistedState>("""{"version":2}""")
                .pendingEdits.isEmpty(),
        )
    }

    @Test
    fun pruningDropsDeletedExpiredAndForeignQueuesButKeepsLiveTargets() {
        val live = message(editedAt = 10)
        val expired = message(id = "expired", protocolId = "34".repeat(16), expiresAt = 1_500)
        val incoming = message(
            id = "incoming",
            outgoing = false,
            protocolId = "56".repeat(16),
        )
        val groupLive = message(
            id = "mls:$groupId:7",
            peer = groupId,
            groupIdHex = groupId,
            protocolId = null,
            serverSeq = 7,
        )
        val groupQueued = PendingEdit(
            id = "group-edit",
            chatIdHex = groupId,
            targetRef = "mls:$groupId:7",
            text = "fixed",
            kind = "mls",
            ciphertext = "ZW52",
            epoch = 3,
            messageId = "77".repeat(16),
        )
        val pending = listOf(
            PendingEdit(
                id = "live",
                chatIdHex = bob,
                targetRef = protocolId,
                text = "fixed",
                envelopeId = "88".repeat(16),
                envelope = "ZW52",
            ),
            PendingEdit(
                id = "deleted",
                chatIdHex = bob,
                targetRef = "34".repeat(16),
                text = "gone",
            ),
            PendingEdit(
                id = "expired",
                chatIdHex = bob,
                targetRef = "34".repeat(16),
                text = "gone",
            ),
            PendingEdit(
                id = "incoming",
                chatIdHex = bob,
                targetRef = "56".repeat(16),
                text = "nope",
            ),
            groupQueued,
        )
        val kept = prunePendingEdits(
            messages = listOf(live, expired, incoming, groupLive),
            pendingEdits = pending,
            now = 2_000,
        )
        assertEquals(setOf("live", "group-edit"), kept.map { it.id }.toSet())

        val deletedState = PersistedState(
            messages = listOf(live, expired),
            pendingEdits = pending,
        ).withoutLocalMessage("message-1")
        assertTrue(deletedState.pendingEdits.none { it.targetRef == protocolId })
    }
}
