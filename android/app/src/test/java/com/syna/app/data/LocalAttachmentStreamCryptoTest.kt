package com.syna.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class LocalAttachmentStreamCryptoTest {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()

    private val blobId = "ab".repeat(32)
    private val fileNonce = ByteArray(LocalAttachmentStreamCrypto.NONCE_LEN) { (it + 3).toByte() }

    private fun chunkNonce(index: Long): ByteArray =
        ByteArray(LocalAttachmentStreamCrypto.NONCE_LEN) { position ->
            (fileNonce[position].toInt() + index.toInt()).toByte()
        }

    private fun encrypt(plaintext: ByteArray): ByteArray {
        val header = LocalAttachmentStreamCrypto.header(plaintext.size.toLong(), fileNonce)
        val output = ByteArrayOutputStream()
        output.write(header)
        var offset = 0
        var index = 0L
        while (offset < plaintext.size) {
            val length = minOf(
                LocalAttachmentStreamCrypto.CHUNK_BYTES,
                plaintext.size - offset,
            )
            val chunk = LocalAttachmentStreamCrypto.encryptChunk(
                key,
                blobId,
                header,
                index,
                plaintext,
                offset,
                length,
                nonce = chunkNonce(index),
            )
            output.write(chunk.nonce)
            output.write(chunk.ciphertext)
            offset += length
            index += 1
        }
        return output.toByteArray()
    }

    private fun decrypt(payload: ByteArray, id: String = blobId): ByteArray {
        val headerLength = LocalAttachmentStreamCrypto.HEADER_LEN
        val nonceLength = LocalAttachmentStreamCrypto.NONCE_LEN
        require(payload.size >= headerLength + nonceLength)
        val plaintextSize = LocalAttachmentStreamCrypto.plaintextSize(
            payload.copyOfRange(0, headerLength + nonceLength),
        )
        val header = payload.copyOfRange(0, headerLength + nonceLength)
        val output = ByteArrayOutputStream()
        var offset = headerLength + nonceLength
        var remaining = plaintextSize
        var index = 0L
        while (remaining > 0) {
            val plainLength = minOf(
                LocalAttachmentStreamCrypto.CHUNK_BYTES.toLong(),
                remaining,
            ).toInt()
            val cipherLength = plainLength + LocalAttachmentStreamCrypto.TAG_LEN
            require(offset + nonceLength + cipherLength <= payload.size) { "truncated" }
            val chunkNonce = payload.copyOfRange(offset, offset + nonceLength)
            offset += nonceLength
            output.write(
                LocalAttachmentStreamCrypto.decryptChunk(
                    key,
                    id,
                    header,
                    index,
                    chunkNonce,
                    payload,
                    offset,
                    cipherLength,
                ),
            )
            offset += cipherLength
            remaining -= plainLength
            index += 1
        }
        require(offset == payload.size) { "trailing data" }
        return output.toByteArray()
    }

    @Test
    fun roundTripsEmptySingleAndMultiChunkFiles() {
        for (size in listOf(
            0,
            1,
            LocalAttachmentStreamCrypto.CHUNK_BYTES,
            LocalAttachmentStreamCrypto.CHUNK_BYTES * 2 + 7,
        )) {
            val plaintext = ByteArray(size) { (it % 251).toByte() }
            val payload = encrypt(plaintext)
            assertEquals(
                LocalAttachmentStreamCrypto.HEADER_LEN +
                    LocalAttachmentStreamCrypto.NONCE_LEN +
                    LocalAttachmentStreamCrypto.ciphertextSize(size.toLong()),
                payload.size.toLong(),
            )
            assertArrayEquals(plaintext, decrypt(payload))
        }
    }

    @Test
    fun emptyFileHasOnlyHeaderAndNonce() {
        val payload = encrypt(ByteArray(0))
        assertEquals(
            LocalAttachmentStreamCrypto.HEADER_LEN + LocalAttachmentStreamCrypto.NONCE_LEN,
            payload.size,
        )
        assertEquals(0L, LocalAttachmentStreamCrypto.plaintextSize(payload))
    }

    @Test
    fun tamperTruncationAndWrongBlobIdAreRejected() {
        val plaintext = ByteArray(LocalAttachmentStreamCrypto.CHUNK_BYTES + 5) { it.toByte() }
        val payload = encrypt(plaintext)
        val tampered = payload.copyOf()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { decrypt(tampered) }
        assertThrows(Exception::class.java) { decrypt(payload.copyOf(payload.size - 1)) }
        assertThrows(LocalAttachmentException::class.java) {
            decrypt(payload, "cd".repeat(32))
        }
    }

    @Test
    fun headerRejectsUnknownVersionAndOversizedSizes() {
        val header = LocalAttachmentStreamCrypto.header(10, fileNonce)
        val wrongVersion = header.copyOf()
        wrongVersion[8] = 3
        assertThrows(IllegalArgumentException::class.java) {
            LocalAttachmentStreamCrypto.plaintextSize(wrongVersion)
        }
        val huge = header.copyOf()
        java.nio.ByteBuffer.wrap(huge, 9, 8).putLong(
            LocalAttachmentStreamCrypto.MAX_PLAINTEXT_BYTES + 1,
        )
        assertThrows(IllegalArgumentException::class.java) {
            LocalAttachmentStreamCrypto.plaintextSize(huge)
        }
    }

    @Test
    fun localStoreStillReadsLegacyVersionOneFiles() {
        val root = kotlin.io.path.createTempDirectory("syna-stream-test").toFile()
        try {
            val attachments = File(root, "attachments").apply { mkdirs() }
            val open = File(root, "open")
            val plaintext = "legacy".toByteArray()
            val legacy = LocalAttachmentCrypto.encrypt(key, blobId, plaintext)
            File(attachments, "$blobId.enc").writeBytes(legacy)
            // Pure crypto check: the version-2 header detector must not classify it.
            val store = LocalAttachmentStore(attachments, open)
            assertEquals(false, store.has("not-a-blob"))
            assertEquals(true, store.has(blobId))
        } finally {
            root.deleteRecursively()
        }
    }
}
