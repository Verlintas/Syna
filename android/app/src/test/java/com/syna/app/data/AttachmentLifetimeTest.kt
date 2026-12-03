package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentLifetimeTest {
    private val blobId = "00112233445566778899aabbccddeeff"

    @Test
    fun blobSharedByForwardedMessagesStaysReferenced() {
        val attachment = attachment(blobId)
        val state = PersistedState(
            messages = listOf(message("original", attachment)),
            serverStates = linkedMapOf(
                "other" to PersistedServerState(
                    serverUrl = "https://other.test",
                    serverName = "Other",
                    messages = listOf(message("forwarded", attachment)),
                ),
            ),
        )

        assertTrue(localBlobIsReferenced(state, blobId))
        assertFalse(localBlobIsReferenced(state, "ffeeddccbbaa99887766554433221100"))
    }

    @Test
    fun pendingUploadsOnInactiveServersKeepTheirStagingFiles() {
        val state = PersistedState(
            pendingAttachmentUploads = listOf(pending("active-upload")),
            serverStates = linkedMapOf(
                "other" to PersistedServerState(
                    serverUrl = "https://other.test",
                    serverName = "Other",
                    pendingAttachmentUploads = listOf(pending("inactive-upload")),
                ),
            ),
        )

        assertEquals(
            setOf("active-upload", "inactive-upload"),
            pendingUploadStagingIds(state),
        )
        assertTrue(
            localBlobIsReferenced(
                state,
                state.serverStates.getValue("other").pendingAttachmentUploads.single().blobId,
            ),
        )
    }

    private fun attachment(blobId: String): MessageAttachment = MessageAttachment(
        blobId = blobId,
        key = "key",
        noncePrefix = "nonce",
        plaintextSize = 10,
        ciphertextSize = 20,
        sha256 = "hash",
        mime = "image/png",
        fileName = "photo.png",
        downloadState = "ready",
    )

    private fun message(id: String, attachment: MessageAttachment): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = "peer",
        outgoing = true,
        text = "",
        timestamp = 1,
        status = MessageStatus.SENT,
        kind = "image",
        attachment = attachment,
    )

    private fun pending(uploadId: String): PendingAttachmentUpload = PendingAttachmentUpload(
        uploadId = uploadId,
        sourceKey = "content://attachment/$uploadId",
        chatKey = "peer",
        peerIdHex = "peer",
        blobId = "$uploadId-blob",
        uploadToken = "token",
        plaintextSize = 1024,
        ciphertextSize = 1040,
        plaintextSha256 = "00",
        ciphertextSha256 = "11",
        key = "key",
        noncePrefix = "nonce",
        ciphertextPath = "/tmp/$uploadId.ct",
        mime = "image/jpeg",
        fileName = "photo.jpg",
    )
}
