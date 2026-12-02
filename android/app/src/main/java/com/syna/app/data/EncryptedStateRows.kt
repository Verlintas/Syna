package com.syna.app.data

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals/opens one database row. The production implementation wraps the
 * non-exportable Android Keystore state key; tests use a plain AES key.
 */
internal interface StateRowCipher {
    fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray

    fun open(sealed: ByteArray, aad: ByteArray): ByteArray
}

/**
 * AES-256-GCM row encryption using the same key as the legacy `state.bin`.
 *
 * The blob is `MAGIC | row-format-version | nonce | ciphertext+tag`. The row
 * key, table kind, and the row-format schema version are passed as AAD, so a
 * row cannot be replayed under another server id, peer, or table, or read by a
 * future schema using the same key. Snapshot tables copy the sealed bytes
 * unchanged and therefore intentionally share the same AAD domain as their
 * live table.
 */
internal class AesGcmStateRowCipher(private val key: SecretKey) : StateRowCipher {
    override fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val nonce = cipher.iv
        if (nonce.size != NONCE_LEN) {
            throw SecureStoreException("The Keystore produced an unexpected GCM nonce length.")
        }
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(HEADER_LEN + nonce.size + ciphertext.size)
            .put(MAGIC)
            .put(ROW_FORMAT_VERSION.toByte())
            .put(nonce)
            .put(ciphertext)
            .array()
    }

    override fun open(sealed: ByteArray, aad: ByteArray): ByteArray {
        if (sealed.size < HEADER_LEN + NONCE_LEN + TAG_LEN) {
            throw SecureStoreException("The encrypted state row is truncated.")
        }
        val buffer = ByteBuffer.wrap(sealed)
        val magic = ByteArray(MAGIC.size).also { buffer.get(it) }
        if (!magic.contentEquals(MAGIC)) {
            throw SecureStoreException("The encrypted state row has an unknown format.")
        }
        val version = buffer.get().toInt() and 0xff
        if (version != ROW_FORMAT_VERSION) {
            throw SecureStoreException("Unsupported encrypted state row version $version.")
        }
        val nonce = ByteArray(NONCE_LEN).also { buffer.get(it) }
        val ciphertext = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val TAG_LEN = TAG_BITS / 8
        const val NONCE_LEN = 12
        const val ROW_FORMAT_VERSION = 1
        val MAGIC = byteArrayOf(
            'S'.code.toByte(),
            'Y'.code.toByte(),
            'N'.code.toByte(),
            'D'.code.toByte(),
        )
        const val HEADER_LEN = 5
    }
}

/**
 * Additional authenticated data for a row. The meta key, server id, or
 * `serverId\u0000messageId` row key is included verbatim; the row-format
 * version prevents a future layout from being opened by this one. These bytes
 * are never stored. Meta/server rows use the persistent
 * [STATE_META_SERVER_AAD_VERSION] and message rows use
 * [STATE_MESSAGE_AAD_VERSION], not the database schema version: schema 3 only
 * keyed the clear hash and must not invalidate v2 ciphertexts.
 */
internal object StateRowAad {
    fun meta(schemaVersion: Int, metaKey: String = STATE_DB_META_KEY): ByteArray =
        build("meta", metaKey, schemaVersion)

    fun server(schemaVersion: Int, serverId: String): ByteArray =
        build("server", serverId, schemaVersion)

    /**
     * Message rows bind both ids because `message_id` is only unique within a
     * server. The embedded NUL is the row-key separator required by the layout;
     * Syna message and server ids are hexadecimal and cannot contain it.
     */
    fun message(schemaVersion: Int, serverId: String, messageId: String): ByteArray =
        build("message", "$serverId\u0000$messageId", schemaVersion)

    /**
     * The only AAD constructor persisted message rows may use. Keeping the
     * version out of call sites prevents a schema bump from silently writing
     * rows that the reader (bound to [STATE_MESSAGE_AAD_VERSION]) cannot open.
     */
    fun messageRow(serverId: String, messageId: String): ByteArray =
        message(STATE_MESSAGE_AAD_VERSION, serverId, messageId)

    private fun build(kind: String, rowKey: String, schemaVersion: Int): ByteArray =
        "SynaStateRow\u0000$kind\u0000$schemaVersion\u0000$rowKey".toByteArray(Charsets.UTF_8)
}
