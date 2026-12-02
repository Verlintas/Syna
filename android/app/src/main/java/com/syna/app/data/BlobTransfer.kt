package com.syna.app.data

/**
 * Pure blob chunk, progress, and resume math shared by upload and download.
 *
 * The wire format is fixed by the Rust core: 256 KiB plaintext chunks, each
 * followed by a 16-byte AES-GCM tag. Keeping the arithmetic here lets JVM unit
 * tests cover resume decisions without an Android device or native library.
 */
internal object BlobTransfer {
    const val CHUNK_BYTES = 256 * 1024
    const val TAG_BYTES = 16

    fun chunkCount(plaintextSize: Long): Int {
        require(plaintextSize >= 0) { "Attachment size must not be negative." }
        if (plaintextSize == 0L) return 0
        return ((plaintextSize + CHUNK_BYTES - 1) / CHUNK_BYTES).toInt()
    }

    fun ciphertextSize(plaintextSize: Long): Long {
        require(plaintextSize >= 0) { "Attachment size must not be negative." }
        return plaintextSize + chunkCount(plaintextSize).toLong() * TAG_BYTES
    }

    fun plaintextChunkLength(index: Int, plaintextSize: Long): Int {
        val total = chunkCount(plaintextSize)
        require(index in 0 until total) { "Chunk index is outside the attachment." }
        val start = index.toLong() * CHUNK_BYTES
        return minOf(CHUNK_BYTES.toLong(), plaintextSize - start).toInt()
    }

    fun ciphertextChunkLength(index: Int, plaintextSize: Long): Int =
        plaintextChunkLength(index, plaintextSize) + TAG_BYTES

    /** Byte offset of [index] in the concatenated ciphertext. */
    fun ciphertextOffset(index: Int, plaintextSize: Long): Long {
        val total = chunkCount(plaintextSize)
        require(index in 0..total) { "Chunk index is outside the attachment." }
        var offset = 0L
        for (position in 0 until index) {
            offset += ciphertextChunkLength(position, plaintextSize)
        }
        return offset
    }

    /** Percent of chunks accepted, never rounded up past 100. */
    fun uploadPercent(nextChunk: Int, chunkCount: Int): Int {
        if (chunkCount <= 0) return 100
        return (nextChunk.coerceIn(0, chunkCount) * 100 / chunkCount).coerceIn(0, 100)
    }

    /** Percent of ciphertext bytes received, or 0 when the size is unknown. */
    fun downloadPercent(received: Long, total: Long): Int {
        if (total <= 0) return 0
        return ((received.coerceIn(0, total) * 100) / total).toInt().coerceIn(0, 100)
    }

    /**
     * Offset to resume a partial download from. A partial longer than the
     * expected ciphertext is unusable and restarts from zero.
     */
    fun resumeOffset(partialLength: Long, expectedSize: Long): Long {
        if (expectedSize <= 0 || partialLength <= 0) return 0
        if (partialLength > expectedSize) return 0
        return partialLength
    }

    /**
     * Merges a server status bitmap with the locally persisted next chunk.
     *
     * A non-empty bitmap is authoritative: only its contiguous prefix may be
     * skipped, and a gap moves the counter back so the missing chunk is sent
     * again (chunk PUT is idempotent). An empty bitmap keeps the local counter.
     */
    fun nextChunkAfterStatus(
        received: Set<Int>,
        persistedNext: Int,
        chunkCount: Int,
    ): Int {
        if (chunkCount <= 0) return 0
        if (received.isEmpty()) return persistedNext.coerceIn(0, chunkCount)
        var contiguous = 0
        while (contiguous < chunkCount && contiguous in received) contiguous += 1
        return contiguous
    }

    fun chunksRemaining(nextChunk: Int, chunkCount: Int): Int =
        (chunkCount - nextChunk.coerceIn(0, chunkCount)).coerceAtLeast(0)
}
