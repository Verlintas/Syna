package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BlobTransferTest {
    private val chunk = BlobTransfer.CHUNK_BYTES.toLong()
    private val tag = BlobTransfer.TAG_BYTES.toLong()

    @Test
    fun sizesMatchTheRustChunkFormat() {
        assertEquals(0, BlobTransfer.chunkCount(0))
        assertEquals(0, BlobTransfer.ciphertextSize(0))
        assertEquals(1, BlobTransfer.chunkCount(1))
        assertEquals(1 + tag, BlobTransfer.ciphertextSize(1))
        assertEquals(1, BlobTransfer.chunkCount(chunk))
        assertEquals(chunk + tag, BlobTransfer.ciphertextSize(chunk))
        assertEquals(2, BlobTransfer.chunkCount(chunk + 1))
        assertEquals(chunk + 1 + 2 * tag, BlobTransfer.ciphertextSize(chunk + 1))
        assertEquals(4, BlobTransfer.chunkCount(chunk * 3 + 5))
        assertEquals(chunk * 3 + 5 + 4 * tag, BlobTransfer.ciphertextSize(chunk * 3 + 5))
        val max = 25L * 1024 * 1024
        assertEquals(100, BlobTransfer.chunkCount(max))
        assertEquals(max + 100 * tag, BlobTransfer.ciphertextSize(max))
    }

    @Test
    fun chunkLengthsAndOffsetsCoverTheCiphertextExactly() {
        val size = chunk * 2 + 9
        var offset = 0L
        for (index in 0 until BlobTransfer.chunkCount(size)) {
            assertEquals(offset, BlobTransfer.ciphertextOffset(index, size))
            val plain = if (index < 2) BlobTransfer.CHUNK_BYTES else 9
            assertEquals(plain, BlobTransfer.plaintextChunkLength(index, size))
            assertEquals(plain + BlobTransfer.TAG_BYTES, BlobTransfer.ciphertextChunkLength(index, size))
            offset += plain + BlobTransfer.TAG_BYTES
        }
        assertEquals(BlobTransfer.ciphertextSize(size), offset)
        assertThrows(IllegalArgumentException::class.java) {
            BlobTransfer.plaintextChunkLength(3, size)
        }
    }

    @Test
    fun progressNeverExceedsOneHundredOrFakesBytes() {
        assertEquals(0, BlobTransfer.uploadPercent(0, 4))
        assertEquals(25, BlobTransfer.uploadPercent(1, 4))
        assertEquals(50, BlobTransfer.uploadPercent(2, 4))
        assertEquals(100, BlobTransfer.uploadPercent(4, 4))
        assertEquals(100, BlobTransfer.uploadPercent(9, 4))
        assertEquals(100, BlobTransfer.uploadPercent(0, 0))
        assertEquals(0, BlobTransfer.downloadPercent(0, 100))
        assertEquals(50, BlobTransfer.downloadPercent(50, 100))
        assertEquals(100, BlobTransfer.downloadPercent(150, 100))
        assertEquals(0, BlobTransfer.downloadPercent(10, 0))
    }

    @Test
    fun resumeUsesOnlyUsablePartialBytes() {
        assertEquals(0, BlobTransfer.resumeOffset(0, 100))
        assertEquals(42, BlobTransfer.resumeOffset(42, 100))
        assertEquals(100, BlobTransfer.resumeOffset(100, 100))
        assertEquals(0, BlobTransfer.resumeOffset(101, 100))
        assertEquals(0, BlobTransfer.resumeOffset(10, 0))
    }

    @Test
    fun statusBitmapAdvancesOnlyAcrossAContiguousPrefix() {
        assertEquals(
            0,
            BlobTransfer.nextChunkAfterStatus(setOf(2, 3), persistedNext = 0, chunkCount = 5),
        )
        assertEquals(
            1,
            BlobTransfer.nextChunkAfterStatus(setOf(0, 2, 3), persistedNext = 0, chunkCount = 5),
        )
        assertEquals(
            3,
            BlobTransfer.nextChunkAfterStatus(setOf(0, 1, 2), persistedNext = 1, chunkCount = 5),
        )
        assertEquals(
            2,
            BlobTransfer.nextChunkAfterStatus(setOf(0, 1), persistedNext = 4, chunkCount = 5),
        )
        assertEquals(
            5,
            BlobTransfer.nextChunkAfterStatus(
                setOf(0, 1, 2, 3, 4),
                persistedNext = 2,
                chunkCount = 5,
            ),
        )
        assertEquals(0, BlobTransfer.nextChunkAfterStatus(setOf(0), 0, 0))
        assertEquals(
            3,
            BlobTransfer.nextChunkAfterStatus(emptySet(), persistedNext = 3, chunkCount = 5),
        )
        assertEquals(2, BlobTransfer.chunksRemaining(3, 5))
        assertEquals(0, BlobTransfer.chunksRemaining(9, 5))
    }

    @Test
    fun pendingUploadStateRoundTripsPerServer() {
        val pending = PendingAttachmentUpload(
            uploadId = "upload1",
            sourceKey = "content://picker/1",
            chatKey = "peer",
            peerIdHex = "ab".repeat(16),
            blobId = "cd".repeat(16),
            uploadToken = "token",
            nextChunk = 3,
            plaintextSize = 300_000,
            ciphertextSize = 300_032,
            plaintextSha256 = "11".repeat(32),
            ciphertextSha256 = "22".repeat(32),
            key = "key",
            noncePrefix = "nonce",
            ciphertextPath = "/tmp/staged",
            mime = "image/png",
            fileName = "photo.png",
            kind = "image",
            mode = "chunk",
            createdAt = 123,
        )
        val state = PersistedServerState(
            serverIdHex = "aa".repeat(16),
            pendingAttachmentUploads = listOf(pending),
        )
        val codec = Json { encodeDefaults = true }
        val decoded = codec.decodeFromString(
            PersistedServerState.serializer(),
            codec.encodeToString(PersistedServerState.serializer(), state),
        )
        assertEquals(listOf(pending), decoded.pendingAttachmentUploads)
        assertEquals(3, decoded.pendingAttachmentUploads.single().nextChunk)
        assertEquals("chunk", decoded.pendingAttachmentUploads.single().mode)
        assertEquals(
            emptyList<PendingAttachmentUpload>(),
            codec.decodeFromString(PersistedServerState.serializer(), "{}")
                .pendingAttachmentUploads,
        )
    }
}
