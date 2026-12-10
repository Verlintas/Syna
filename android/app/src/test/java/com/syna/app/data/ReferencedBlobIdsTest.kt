package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReferencedBlobIdsTest {
    @Test
    fun collectsActiveAndInactiveServerAttachmentsPlusUploads() {
        val active = ChatMessage(
            id = "active",
            peerIdHex = "peer",
            outgoing = false,
            text = "",
            timestamp = 1,
            status = MessageStatus.SENT,
            kind = "image",
            attachment = attachment("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
        )
        val inactive = ChatMessage(
            id = "inactive",
            peerIdHex = "peer2",
            outgoing = true,
            text = "",
            timestamp = 2,
            status = MessageStatus.SENT,
            kind = "file",
            attachment = attachment("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"),
        )
        val state = PersistedState(
            messages = listOf(active),
            pendingAttachmentUploads = listOf(upload("cccccccccccccccccccccccccccccccc")),
            serverStates = linkedMapOf(
                "other" to PersistedServerState(
                    serverUrl = "https://other.test",
                    serverName = "Other",
                    messages = listOf(inactive),
                    pendingAttachmentUploads = listOf(
                        upload("dddddddddddddddddddddddddddddddd"),
                    ),
                ),
            ),
        )

        assertEquals(
            setOf(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                "cccccccccccccccccccccccccccccccc",
                "dddddddddddddddddddddddddddddddd",
            ),
            referencedBlobIds(state),
        )
    }

    @Test
    fun emptyStateReferencesNothing() {
        assertEquals(emptySet<String>(), referencedBlobIds(PersistedState()))
    }

    private fun attachment(blobId: String): MessageAttachment = MessageAttachment(
        blobId = blobId,
        key = "key",
        noncePrefix = "nonce",
        plaintextSize = 1,
        ciphertextSize = 2,
        sha256 = "hash",
        mime = "image/png",
        fileName = "photo.png",
        downloadState = "ready",
    )

    private fun upload(blobId: String): PendingAttachmentUpload = PendingAttachmentUpload(
        uploadId = blobId,
        sourceKey = "content://attachment/$blobId",
        chatKey = "peer",
        peerIdHex = "peer",
        blobId = blobId,
        uploadToken = "token",
        plaintextSize = 1,
        ciphertextSize = 2,
        plaintextSha256 = "00",
        ciphertextSha256 = "11",
        key = "key",
        noncePrefix = "nonce",
        ciphertextPath = "/tmp/$blobId.ct",
        mime = "image/png",
        fileName = "photo.png",
    )
}
