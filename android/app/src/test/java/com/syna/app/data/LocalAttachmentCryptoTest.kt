package com.syna.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class LocalAttachmentCryptoTest {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256)
    }.generateKey()

    private val blobId = "ab".repeat(32)
    private val plaintext = "encrypted attachment payload".toByteArray()

    private fun fixedNonce(): ByteArray = ByteArray(LocalAttachmentCrypto.NONCE_LEN) { it.toByte() }

    private fun encrypt(
        id: String = blobId,
        bytes: ByteArray = plaintext,
    ): ByteArray = LocalAttachmentCrypto.encrypt(key, id, bytes, fixedNonce())

    @Test
    fun roundTripsPlaintext() {
        val payload = encrypt()
        val decrypted = LocalAttachmentCrypto.decrypt(key, blobId, payload)
        assertArrayEquals(plaintext, decrypted)
    }

    @Test
    fun writesExpectedHeaderAndNonceLayout() {
        val payload = encrypt()
        val header = payload.copyOfRange(0, LocalAttachmentCrypto.HEADER_LEN)
        assertArrayEquals(
            LocalAttachmentCrypto.MAGIC,
            header.copyOfRange(0, LocalAttachmentCrypto.MAGIC.size),
        )
        assertEquals(
            LocalAttachmentCrypto.FORMAT_VERSION,
            header[LocalAttachmentCrypto.MAGIC.size].toInt() and 0xff,
        )
        assertArrayEquals(
            fixedNonce(),
            payload.copyOfRange(
                LocalAttachmentCrypto.HEADER_LEN,
                LocalAttachmentCrypto.HEADER_LEN + LocalAttachmentCrypto.NONCE_LEN,
            ),
        )
        assertEquals(
            LocalAttachmentCrypto.HEADER_LEN +
                LocalAttachmentCrypto.NONCE_LEN +
                plaintext.size +
                LocalAttachmentCrypto.TAG_LEN,
            payload.size,
        )
    }

    @Test
    fun rejectsUnknownMagic() {
        val payload = encrypt()
        payload[0] = 'X'.code.toByte()
        assertThrows(LocalAttachmentException::class.java) {
            LocalAttachmentCrypto.decrypt(key, blobId, payload)
        }
    }

    @Test
    fun rejectsUnsupportedVersion() {
        val payload = encrypt()
        payload[LocalAttachmentCrypto.MAGIC.size] = 3.toByte()
        assertThrows(LocalAttachmentException::class.java) {
            LocalAttachmentCrypto.decrypt(key, blobId, payload)
        }
    }

    @Test
    fun wrongBlobIdFailsAuthentication() {
        val payload = encrypt()
        val otherBlobId = "cd".repeat(32)
        assertThrows(LocalAttachmentException::class.java) {
            LocalAttachmentCrypto.decrypt(key, otherBlobId, payload)
        }
    }

    @Test
    fun wrongKeyFailsAuthentication() {
        val payload = encrypt()
        val otherKey = KeyGenerator.getInstance("AES").apply {
            init(256)
        }.generateKey()
        assertThrows(LocalAttachmentException::class.java) {
            LocalAttachmentCrypto.decrypt(otherKey, blobId, payload)
        }
    }

    @Test
    fun tamperedCiphertextFailsAuthentication() {
        val payload = encrypt()
        payload[payload.lastIndex] = (payload.last().toInt() xor 0x01).toByte()
        assertThrows(LocalAttachmentException::class.java) {
            LocalAttachmentCrypto.decrypt(key, blobId, payload)
        }
    }

    @Test
    fun tamperedNonceFailsAuthentication() {
        val payload = encrypt()
        payload[LocalAttachmentCrypto.HEADER_LEN] =
            (payload[LocalAttachmentCrypto.HEADER_LEN].toInt() xor 0x01).toByte()
        assertThrows(LocalAttachmentException::class.java) {
            LocalAttachmentCrypto.decrypt(key, blobId, payload)
        }
    }

    @Test
    fun rejectsTruncatedPayloadIncludingMissingTag() {
        val payload = encrypt()
        val truncated = payload.copyOf(
            LocalAttachmentCrypto.HEADER_LEN +
                LocalAttachmentCrypto.NONCE_LEN +
                LocalAttachmentCrypto.TAG_LEN -
                1,
        )
        assertThrows(LocalAttachmentException::class.java) {
            LocalAttachmentCrypto.decrypt(key, blobId, truncated)
        }
    }

    @Test
    fun pruneOpenCacheRemovesOnlyOldCopies() {
        val root = kotlin.io.path.createTempDirectory("syna-attach-test").toFile()
        try {
            val attachments = File(root, "attachments")
            val open = File(root, "open").apply { mkdirs() }
            val old = File(open, "old").apply { writeText("old") }
            val fresh = File(open, "fresh").apply { writeText("fresh") }
            val now = 10_000_000L
            old.setLastModified(now - 2 * 60 * 60 * 1000)
            fresh.setLastModified(now - 1_000)
            val store = LocalAttachmentStore(attachments, open)
            store.pruneOpenCache(now)
            assertFalse(old.exists())
            assertTrue(fresh.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun emptyPlaintextStillProducesTaggedCiphertext() {
        val payload = encrypt(bytes = ByteArray(0))
        assertEquals(
            LocalAttachmentCrypto.HEADER_LEN +
                LocalAttachmentCrypto.NONCE_LEN +
                LocalAttachmentCrypto.TAG_LEN,
            payload.size,
        )
        assertArrayEquals(
            ByteArray(0),
            LocalAttachmentCrypto.decrypt(key, blobId, payload),
        )
    }
}
