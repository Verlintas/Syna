package com.syna.app.data

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentNamespaceTest {
    private val serverA = "aa".repeat(16)
    private val serverB = "bb".repeat(16)
    private val blobId = "00112233445566778899aabbccddeeff"
    private val otherBlobId = "ffeeddccbbaa99887766554433221100"

    @Test
    fun blobsAreStoredUnderTheirServerDirectory() {
        val root = kotlin.io.path.createTempDirectory("syna-attach-ns").toFile()
        try {
            val attachments = File(root, "attachments")
            val store = LocalAttachmentStore(attachments, File(root, "open"))
            val pathA = store.encryptedPath(serverA, blobId)
            val pathB = store.encryptedPath(serverB, blobId)
            assertEquals(
                File(File(attachments, serverA), "$blobId.enc").absolutePath,
                pathA.absolutePath,
            )
            assertFalse(pathA.absolutePath == pathB.absolutePath)
            assertTrue(pathA.absolutePath.contains(serverA))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun beginPutRefusesToOverwriteAnExistingNamespacedBlob() {
        val root = kotlin.io.path.createTempDirectory("syna-attach-collision").toFile()
        try {
            val attachments = File(root, "attachments")
            val store = LocalAttachmentStore(attachments, File(root, "open"))
            val target = store.encryptedPath(serverA, blobId)
            target.parentFile?.mkdirs()
            target.writeBytes(byteArrayOf(1, 2, 3))
            assertThrows(LocalAttachmentException::class.java) {
                store.beginPut(blobId, 3, serverA)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sameBlobIdOnAnotherServerIsNotTreatedAsAnExistingAttachment() {
        val root = kotlin.io.path.createTempDirectory("syna-attach-scope").toFile()
        try {
            val attachments = File(root, "attachments")
            val store = LocalAttachmentStore(attachments, File(root, "open"))
            val target = store.encryptedPath(serverA, blobId)
            target.parentFile?.mkdirs()
            target.writeBytes(ByteArray(64))
            assertTrue(store.has(blobId, serverA))
            assertFalse(store.has(blobId, serverB))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun wipingOneServerLeavesAnotherServersSameBlobUntouched() {
        val root = kotlin.io.path.createTempDirectory("syna-attach-wipe").toFile()
        try {
            val attachments = File(root, "attachments")
            val store = LocalAttachmentStore(attachments, File(root, "open"))
            val pathA = store.encryptedPath(serverA, blobId)
            val pathB = store.encryptedPath(serverB, blobId)
            pathA.parentFile?.mkdirs()
            pathB.parentFile?.mkdirs()
            pathA.writeBytes(byteArrayOf(1))
            pathB.writeBytes(byteArrayOf(2))
            store.wipeServer(serverA)
            assertFalse(pathA.exists())
            assertTrue(pathB.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun referencesAreScopedToTheServerBeingDeleted() {
        val state = PersistedState(
            serverIdHex = serverA,
            messages = listOf(message("a-message", blobId)),
            serverStates = linkedMapOf(
                serverB to PersistedServerState(
                    messages = listOf(message("b-message", blobId)),
                ),
            ),
        )
        assertTrue(localBlobIsReferenced(state, blobId))
        assertTrue(localBlobIsReferenced(state, blobId, serverA))
        assertTrue(localBlobIsReferenced(state, blobId, serverB))

        val onlyB = state.copy(
            messages = emptyList(),
            pendingAttachmentUploads = emptyList(),
        )
        assertFalse(localBlobIsReferenced(onlyB, blobId, serverA))
        assertTrue(localBlobIsReferenced(onlyB, blobId, serverB))
    }

    @Test
    fun discardingAPendingUploadCannotDeleteABlobAStoredMessageStillNeeds() {
        val state = PersistedState(
            serverIdHex = serverA,
            messages = listOf(message("sent", blobId)),
            pendingAttachmentUploads = listOf(pending("22".repeat(32)).copy(blobId = blobId)),
        )
        assertTrue(localBlobIsReferenced(state, blobId, serverA))
        // This is the state after discardPendingUploadLocallyLocked removes the
        // pending row but before it decides whether the local blob may go.
        val afterDiscard = state.copy(pendingAttachmentUploads = emptyList())
        assertTrue(localBlobIsReferenced(afterDiscard, blobId, serverA))
    }

    @Test
    fun sameUriAndSizeWithDifferentBytesCannotReuseThePendingUpload() {
        val first = "0123456789".toByteArray()
        val second = "9876543210".toByteArray()
        assertEquals(first.size, second.size)
        val firstHash = MessageDigest.getInstance("SHA-256").digest(first).toHex()
        val secondHash = MessageDigest.getInstance("SHA-256").digest(second).toHex()
        assertFalse(firstHash == secondHash)

        val upload = pending(firstHash)
        assertTrue(
            pendingUploadSourceMatches(
                upload = upload,
                sourceKey = upload.sourceKey,
                chatKey = upload.chatKey,
                plaintextSize = first.size.toLong(),
                sourceContentSha256 = firstHash,
            ),
        )
        assertFalse(
            pendingUploadSourceMatches(
                upload = upload,
                sourceKey = upload.sourceKey,
                chatKey = upload.chatKey,
                plaintextSize = second.size.toLong(),
                sourceContentSha256 = secondHash,
            ),
        )
        // A row written before source hashes existed must never be resumed.
        assertFalse(
            pendingUploadSourceMatches(
                upload = pending(""),
                sourceKey = upload.sourceKey,
                chatKey = upload.chatKey,
                plaintextSize = first.size.toLong(),
                sourceContentSha256 = firstHash,
            ),
        )
    }

    @Test
    fun oldPendingUploadJsonDefaultsToAnUnreusableEmptyHash() {
        val json = """
            {
              "uploadId":"upload-1",
              "sourceKey":"content://source",
              "chatKey":"peer",
              "peerIdHex":"peer",
              "blobId":"$blobId",
              "uploadToken":"token",
              "plaintextSize":10,
              "ciphertextSize":26,
              "plaintextSha256":"00",
              "ciphertextSha256":"11",
              "key":"key",
              "noncePrefix":"nonce",
              "ciphertextPath":"/tmp/staging",
              "mime":"image/jpeg"
            }
        """.trimIndent()
        val decoded = stateStorageCodec.decodeFromString(
            PendingAttachmentUpload.serializer(),
            json,
        )
        assertEquals("", decoded.sourceContentSha256)
        assertFalse(
            pendingUploadSourceMatches(
                upload = decoded,
                sourceKey = decoded.sourceKey,
                chatKey = decoded.chatKey,
                plaintextSize = decoded.plaintextSize,
                sourceContentSha256 = "22".repeat(32),
            ),
        )
    }

    private fun message(id: String, blobId: String): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = "peer",
        outgoing = true,
        text = "",
        timestamp = 1,
        status = MessageStatus.SENT,
        kind = "image",
        attachment = MessageAttachment(
            blobId = blobId,
            key = "key",
            noncePrefix = "nonce",
            plaintextSize = 1,
            ciphertextSize = 2,
            sha256 = "hash",
            mime = "image/jpeg",
        ),
    )

    private fun pending(sourceContentSha256: String): PendingAttachmentUpload =
        PendingAttachmentUpload(
            uploadId = "upload-1",
            sourceKey = "content://source",
            sourceContentSha256 = sourceContentSha256,
            chatKey = "peer",
            peerIdHex = "peer",
            blobId = blobId,
            uploadToken = "token",
            plaintextSize = 10,
            ciphertextSize = 26,
            plaintextSha256 = "00",
            ciphertextSha256 = "11",
            key = "key",
            noncePrefix = "nonce",
            ciphertextPath = "/tmp/staging",
            mime = "image/jpeg",
        )
}
