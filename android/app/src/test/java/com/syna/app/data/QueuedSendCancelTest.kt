package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuedSendCancelTest {
    private val serverId = "11".repeat(16)
    private val otherServerId = "22".repeat(16)
    private val peerId = "33".repeat(16)
    private val groupId = "44".repeat(16)
    private val targetProtocol = "aa".repeat(16)
    private val otherProtocol = "bb".repeat(16)
    private val targetBlob = "55".repeat(16)
    private val otherBlob = "66".repeat(16)

    @Test
    fun cancellingADirectQueuedMessageRemovesOnlyItsOutboxState() {
        val sessions = listOf(
            SessionRecord(peerId, "session-id", "advanced-ratchet-state", updatedAt = 5),
        )
        val target = directMessage("target", MessageStatus.QUEUED, targetProtocol)
            .copy(attachment = attachment(targetBlob))
        val other = directMessage("other", MessageStatus.SENT, otherProtocol)
        val state = PersistedState(
            activeServerId = serverId,
            serverIdHex = serverId,
            messages = listOf(target, other),
            sessions = sessions,
            mlsState = "mls-state",
            pendingSends = listOf(
                PendingSend("target", peerId, peerId, "env-target", "cipher"),
                PendingSend("target", peerId, peerId, "env-target-2", "cipher"),
                PendingSend("other", peerId, peerId, "env-other", "cipher"),
            ),
            pendingReactions = listOf(
                pendingReaction("r1", "target", "mls:unused:$targetProtocol", "direct"),
                pendingReaction("r2", "other", "mls:unused:$otherProtocol", "direct"),
                pendingReaction("r3", "target", targetProtocol, "direct"),
                pendingReaction("r4", "other", otherProtocol, "direct"),
                pendingReaction(
                    "r5",
                    "target",
                    targetProtocol,
                    "direct",
                    chatId = "99".repeat(16),
                ),
            ),
            pendingEdits = listOf(
                pendingEdit("e1", targetProtocol, "target text"),
                pendingEdit("e2", otherProtocol, "other text"),
            ),
            pendingAttachmentUploads = listOf(
                pendingUpload("upload-target", targetBlob, peerId, null),
                pendingUpload("upload-other", otherBlob, peerId, null),
            ),
        )

        val result = state.cancelQueuedSend("target", expectedServerId = serverId)

        assertTrue(result is QueuedSendCancelResult.Cancelled)
        val cancelled = result as QueuedSendCancelResult.Cancelled
        assertEquals(MessageStatus.CANCELLED, cancelled.state.messages.first { it.id == "target" }.status)
        assertEquals(MessageStatus.SENT, cancelled.state.messages.first { it.id == "other" }.status)
        assertEquals(listOf("env-other"), cancelled.state.pendingSends.map { it.envelopeId })
        // The target's stable reaction target is its protocol id, not the
        // local UUID. Only queued controls for that exact reference are gone.
        assertEquals(
            listOf("r1", "r2", "r4", "r5"),
            cancelled.state.pendingReactions.map { it.id },
        )
        assertEquals(listOf("e2"), cancelled.state.pendingEdits.map { it.id })
        assertEquals(
            listOf("upload-other"),
            cancelled.state.pendingAttachmentUploads.map { it.uploadId },
        )
        assertEquals(listOf("upload-target"), cancelled.discardedUploads.map { it.uploadId })
        assertSame(sessions, cancelled.state.sessions)
        assertEquals("mls-state", cancelled.state.mlsState)
        assertTrue(localBlobIsReferenced(cancelled.state, targetBlob))
        assertTrue(localBlobIsReferenced(cancelled.state, otherBlob))
        assertEquals(
            "That message is no longer available.",
            queuedSendCancelMessage(QueuedSendCancelRejection.NOT_FOUND),
        )
    }

    @Test
    fun cancellingAGroupQueuedMessageLeavesHandshakeEntriesAlone() {
        val target = groupMessage("group-target", MessageStatus.QUEUED, targetProtocol)
        val other = groupMessage("group-other", MessageStatus.QUEUED, otherProtocol)
        val state = PersistedState(
            activeServerId = serverId,
            serverIdHex = serverId,
            messages = listOf(target, other),
            mlsState = "group-mls-state",
            pendingSends = listOf(
                PendingSend("group-target", groupId, "77".repeat(16), "fanout-target", "cipher"),
                PendingSend("group-other", groupId, "77".repeat(16), "fanout-other", "cipher"),
            ),
            pendingMlsSends = listOf(
                PendingMlsSend(groupId, "application", null, targetProtocol, "cipher", 3),
                PendingMlsSend(groupId, "application", null, otherProtocol, "cipher", 3),
                PendingMlsSend(groupId, "commit", null, "commit-id", "cipher", 4),
                PendingMlsSend(groupId, "welcome", "88".repeat(16), "welcome-id", "cipher", 4),
            ),
        )

        val result = state.cancelQueuedSend("group-target")

        assertTrue(result is QueuedSendCancelResult.Cancelled)
        val cancelled = result as QueuedSendCancelResult.Cancelled
        assertEquals(
            MessageStatus.CANCELLED,
            cancelled.state.messages.first { it.id == "group-target" }.status,
        )
        assertEquals(
            MessageStatus.QUEUED,
            cancelled.state.messages.first { it.id == "group-other" }.status,
        )
        assertEquals(listOf("fanout-other"), cancelled.state.pendingSends.map { it.envelopeId })
        assertEquals(
            listOf(otherProtocol, "commit-id", "welcome-id"),
            cancelled.state.pendingMlsSends.map { it.messageId },
        )
        assertEquals("group-mls-state", cancelled.state.mlsState)
    }

    @Test
    fun wrongServerUnknownIdAndNonQueuedMessagesAreRejected() {
        val target = directMessage("target", MessageStatus.QUEUED, targetProtocol)
        val state = PersistedState(
            activeServerId = serverId,
            serverIdHex = serverId,
            messages = listOf(
                target,
                directMessage("sending", MessageStatus.SENDING, otherProtocol),
                directMessage("failed", MessageStatus.FAILED, otherProtocol),
                directMessage("incoming", MessageStatus.RECEIVED, otherProtocol, outgoing = false),
            ),
            pendingSends = listOf(
                PendingSend("target", peerId, peerId, "env-target", "cipher"),
                PendingSend("sending", peerId, peerId, "env-sending", "cipher"),
            ),
        )

        assertEquals(
            QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.WRONG_SERVER),
            state.cancelQueuedSend("target", expectedServerId = otherServerId),
        )
        assertEquals(
            QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.NOT_FOUND),
            state.cancelQueuedSend("missing"),
        )
        assertEquals(
            QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.NOT_QUEUED),
            state.cancelQueuedSend("failed"),
        )
        assertEquals(
            QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.NOT_QUEUED),
            state.cancelQueuedSend("incoming"),
        )
        assertEquals(
            QueuedSendCancelResult.Rejected(QueuedSendCancelRejection.IN_FLIGHT),
            state.cancelQueuedSend("sending"),
        )
        // In-flight state is untouched.
        assertTrue(state.pendingSends.any { it.messageId == "sending" })
        assertEquals(
            MessageStatus.SENDING,
            state.messages.first { it.id == "sending" }.status,
        )
        assertFalse(state.messages.any { it.status == MessageStatus.CANCELLED })
        assertEquals(
            "This message is already sending and can no longer be cancelled.",
            queuedSendCancelMessage(QueuedSendCancelRejection.IN_FLIGHT),
        )
    }

    @Test
    fun cancelledStatusSerializesAndOldStatusesStillDecode() {
        val cancelled = directMessage("target", MessageStatus.CANCELLED, targetProtocol)
        val json = stateStorageCodec.encodeToString(ChatMessage.serializer(), cancelled)
        assertTrue(json.contains("\"status\":\"CANCELLED\""))
        assertEquals(
            MessageStatus.CANCELLED,
            stateStorageCodec.decodeFromString(ChatMessage.serializer(), json).status,
        )
        val old = """
            {
              "id":"old","peerIdHex":"$peerId","outgoing":true,"text":"queued",
              "timestamp":1,"status":"QUEUED"
            }
        """.trimIndent()
        assertEquals(
            MessageStatus.QUEUED,
            stateStorageCodec.decodeFromString(ChatMessage.serializer(), old).status,
        )
    }

    private fun directMessage(
        id: String,
        status: MessageStatus,
        protocolId: String,
        outgoing: Boolean = true,
    ) = ChatMessage(
        id = id,
        peerIdHex = peerId,
        outgoing = outgoing,
        text = id,
        timestamp = 1,
        status = status,
        protocolId = protocolId,
    )

    private fun groupMessage(
        id: String,
        status: MessageStatus,
        protocolId: String,
    ) = ChatMessage(
        id = id,
        peerIdHex = groupId,
        outgoing = true,
        text = id,
        timestamp = 1,
        status = status,
        groupIdHex = groupId,
        protocolId = protocolId,
    )

    private fun attachment(blobId: String) = MessageAttachment(
        blobId = blobId,
        key = "key",
        noncePrefix = "nonce",
        plaintextSize = 4,
        ciphertextSize = 20,
        sha256 = "sha",
        mime = "image/png",
    )

    private fun pendingReaction(
        id: String,
        messageId: String,
        targetRef: String,
        kind: String,
        chatId: String = peerId,
    ) = PendingReaction(
        id = id,
        chatIdHex = chatId,
        targetRef = targetRef,
        emoji = "👍",
        kind = kind,
        messageId = messageId,
    )

    private fun pendingEdit(id: String, targetRef: String, text: String) = PendingEdit(
        id = id,
        chatIdHex = peerId,
        targetRef = targetRef,
        text = text,
    )

    private fun pendingUpload(
        uploadId: String,
        blobId: String,
        peer: String,
        group: String?,
    ) = PendingAttachmentUpload(
        uploadId = uploadId,
        sourceKey = "content://$uploadId",
        chatKey = group?.let { "group:$it" } ?: peer,
        peerIdHex = peer,
        groupIdHex = group,
        blobId = blobId,
        uploadToken = "token",
        plaintextSize = 4,
        ciphertextSize = 20,
        plaintextSha256 = "aa",
        ciphertextSha256 = "bb",
        key = "key",
        noncePrefix = "nonce",
        ciphertextPath = "/tmp/$uploadId.ct",
        mime = "image/png",
    )
}
