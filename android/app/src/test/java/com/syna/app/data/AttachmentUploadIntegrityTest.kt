package com.syna.app.data

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentUploadIntegrityTest {
    private val chunk = BlobTransfer.CHUNK_BYTES.toLong()

    @Test
    fun stagingMustMatchBothLengthAndCiphertextHash() {
        val original = ByteArray(4096) { (it % 251).toByte() }
        val file = tempFile(original)
        try {
            val sha256 = MessageDigest.getInstance("SHA-256").digest(original).toHex()
            assertTrue(stagedFileMatches(file, original.size.toLong(), sha256))

            // Same length, one different byte: the old length-only check would
            // have resumed with the wrong ciphertext.
            val corrupted = original.copyOf()
            corrupted[corrupted.size / 2] = (corrupted[corrupted.size / 2] + 1).toByte()
            file.writeBytes(corrupted)
            assertEquals(original.size.toLong(), file.length())
            assertFalse(stagedFileMatches(file, original.size.toLong(), sha256))

            // A changed staging file with a different length is also rejected.
            file.writeBytes(original + byteArrayOf(1))
            assertFalse(stagedFileMatches(file, original.size.toLong(), sha256))
        } finally {
            file.delete()
        }
    }

    @Test
    fun missingStagingOrMalformedHashCannotBeReused() {
        val file = tempFile(byteArrayOf(1, 2, 3))
        try {
            assertFalse(stagedFileMatches(file, 3, "not-a-hash"))
            assertFalse(stagedFileMatches(File(file.parentFile, "absent"), 3, "00".repeat(32)))
            file.delete()
            assertFalse(stagedFileMatches(file, 3, "00".repeat(32)))
        } finally {
            file.delete()
        }
    }

    @Test
    fun onlyExpiredPendingUploadsAreSelectedForCleanup() {
        val now = 1_000_000L
        val ttl = 7_000L
        val stale = pendingUpload("a".repeat(32), createdAt = now - ttl - 1)
        val fresh = pendingUpload("b".repeat(32), createdAt = now - ttl)
        assertEquals(
            setOf(stale.uploadId),
            stalePendingUploadIds(listOf(stale, fresh), now, ttl),
        )
        assertEquals(
            emptySet<String>(),
            stalePendingUploadIds(listOf(fresh), now, ttl),
        )
    }

    @Test
    fun startupSweepSelectsOnlyUnreferencedUploadStagingFiles() {
        assertEquals(
            listOf("orphan"),
            orphanUploadStagingIds(
                fileNames = listOf(
                    ".upload-orphan.ct",
                    ".upload-pending.ct",
                    "abcdef.enc",
                    "abcdef.enc.123.tmp",
                ),
                keepUploadIds = setOf("pending"),
            ),
        )
        assertEquals(
            emptyList<String>(),
            orphanUploadStagingIds(
                fileNames = listOf(".upload-pending.ct"),
                keepUploadIds = setOf("pending"),
            ),
        )
    }

    @Test
    fun missingChunksConflictIsMappedToARetryWithoutClearingPending() {
        val recovery = planBlobCompletionRecovery(
            status = BlobStatusDto(
                state = "reserved",
                receivedChunks = listOf(0, 2),
                chunkCount = 4,
            ),
            errorCode = "missing_chunks",
            chunkCount = 4,
            alreadyRetried = false,
        )
        assertEquals(
            BlobCompletionRecovery.RetryMissing(listOf(1, 3)),
            recovery,
        )
    }

    @Test
    fun conflictOrSecondConflictKeepsThePendingUploadOnFailure() {
        val allChunks = BlobStatusDto(
            state = "reserved",
            receivedChunks = listOf(0, 1, 2, 3),
            chunkCount = 4,
        )
        assertSame(
            BlobCompletionRecovery.RetainPending,
            planBlobCompletionRecovery(
                status = allChunks,
                errorCode = "chunk_conflict",
                chunkCount = 4,
                alreadyRetried = false,
            ),
        )
        assertSame(
            BlobCompletionRecovery.RetainPending,
            planBlobCompletionRecovery(
                status = BlobStatusDto(
                    state = "reserved",
                    receivedChunks = listOf(0, 2),
                    chunkCount = 4,
                ),
                errorCode = "missing_chunks",
                chunkCount = 4,
                alreadyRetried = true,
            ),
        )
        assertSame(
            BlobCompletionRecovery.RetainPending,
            planBlobCompletionRecovery(
                status = allChunks,
                errorCode = "chunk_data_mismatch",
                chunkCount = 4,
                alreadyRetried = false,
            ),
        )
        assertSame(
            BlobCompletionRecovery.RetainPending,
            planBlobCompletionRecovery(
                status = null,
                errorCode = "missing_chunks",
                chunkCount = 4,
                alreadyRetried = false,
            ),
        )
    }

    @Test
    fun committedStatusIsSuccessAndChunkCountMismatchIsNot() {
        assertSame(
            BlobCompletionRecovery.Complete,
            planBlobCompletionRecovery(
                status = BlobStatusDto(
                    state = "committed",
                    receivedChunks = listOf(0),
                    chunkCount = 4,
                    complete = true,
                ),
                errorCode = "chunk_conflict",
                chunkCount = 4,
                alreadyRetried = true,
            ),
        )
        assertSame(
            BlobCompletionRecovery.RetainPending,
            planBlobCompletionRecovery(
                status = BlobStatusDto(
                    state = "reserved",
                    receivedChunks = listOf(0, 1),
                    chunkCount = 16,
                ),
                errorCode = "missing_chunks",
                chunkCount = 4,
                alreadyRetried = false,
            ),
        )
    }

    @Test
    fun emptyCiphertextIsNeverTreatedAsACommittedUpload() {
        assertSame(
            BlobCompletionRecovery.RetainPending,
            planBlobCompletionRecovery(
                status = BlobStatusDto(state = "reserved", chunkCount = 0),
                errorCode = "missing_chunks",
                chunkCount = 0,
                alreadyRetried = false,
            ),
        )
    }

    private fun tempFile(bytes: ByteArray): File =
        File.createTempFile("syna-staging-", ".ct").apply { writeBytes(bytes) }

    private fun pendingUpload(uploadId: String, createdAt: Long): PendingAttachmentUpload =
        PendingAttachmentUpload(
            uploadId = uploadId,
            sourceKey = "content://source",
            chatKey = "peer",
            peerIdHex = "11".repeat(16),
            blobId = "22".repeat(16),
            uploadToken = "token",
            plaintextSize = chunk,
            ciphertextSize = chunk + BlobTransfer.TAG_BYTES,
            plaintextSha256 = "33".repeat(32),
            ciphertextSha256 = "44".repeat(32),
            key = "key",
            noncePrefix = "nonce",
            ciphertextPath = "/tmp/staging",
            mime = "application/octet-stream",
            createdAt = createdAt,
        )
}
