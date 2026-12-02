package com.syna.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * JVM-level coverage for the row envelope. The Android Keystore itself and the
 * SQLite tables need an instrumented test; the cipher is the same AES-GCM
 * transformation, just with a plain JVM key here.
 */
class EncryptedStateRowsTest {
    private val cipher = AesGcmStateRowCipher(newKey())

    @Test
    fun sealedRowRoundTripsAndContainsNoPlaintext() {
        val plaintext = """{"serverName":"Syna","draftsByPeer":{"aaaa":"secret draft"}}"""
            .toByteArray(Charsets.UTF_8)
        val aad = StateRowAad.server(STATE_DB_SCHEMA_VERSION, "abcd")

        val sealed = cipher.seal(plaintext, aad)

        assertArrayEquals(plaintext, cipher.open(sealed, aad))
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("secret draft"))
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("serverName"))
    }

    @Test
    fun aDifferentServerIdCannotOpenTheRow() {
        val sealed = cipher.seal(
            "value".toByteArray(Charsets.UTF_8),
            StateRowAad.server(STATE_DB_SCHEMA_VERSION, "aaaa"),
        )

        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(sealed, StateRowAad.server(STATE_DB_SCHEMA_VERSION, "bbbb"))
        }
    }

    @Test
    fun schemaVersionIsBoundToTheRow() {
        val sealed = cipher.seal(
            "value".toByteArray(Charsets.UTF_8),
            StateRowAad.meta(STATE_DB_SCHEMA_VERSION),
        )

        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(sealed, StateRowAad.meta(STATE_DB_SCHEMA_VERSION + 1))
        }
    }

    @Test
    fun metaAndServerRowsUseDifferentAadDomains() {
        val sealed = cipher.seal(
            "value".toByteArray(Charsets.UTF_8),
            StateRowAad.meta(STATE_DB_SCHEMA_VERSION),
        )

        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(sealed, StateRowAad.server(STATE_DB_SCHEMA_VERSION, STATE_DB_META_KEY))
        }
        assertFalse(
            StateRowAad.meta(STATE_DB_SCHEMA_VERSION)
                .contentEquals(StateRowAad.server(STATE_DB_SCHEMA_VERSION, STATE_DB_META_KEY)),
        )
    }

    @Test
    fun anotherKeyCannotOpenTheRow() {
        val aad = StateRowAad.server(STATE_DB_SCHEMA_VERSION, "abcd")
        val sealed = cipher.seal("value".toByteArray(Charsets.UTF_8), aad)
        val other = AesGcmStateRowCipher(newKey())

        assertThrows(GeneralSecurityException::class.java) {
            other.open(sealed, aad)
        }
    }

    @Test
    fun tamperedOrTruncatedRowsAreRejected() {
        val aad = StateRowAad.server(STATE_DB_SCHEMA_VERSION, "abcd")
        val sealed = cipher.seal("value".toByteArray(Charsets.UTF_8), aad)

        val tampered = sealed.copyOf()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0x01).toByte()
        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(tampered, aad)
        }

        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(sealed.copyOf(sealed.size - 1), aad)
        }
        assertThrows(SecureStoreException::class.java) {
            cipher.open(sealed.copyOf(20), aad)
        }

        val wrongMagic = sealed.copyOf()
        wrongMagic[0] = 'X'.code.toByte()
        assertThrows(SecureStoreException::class.java) {
            cipher.open(wrongMagic, aad)
        }
    }

    @Test
    fun aadIsDeterministicAndIncludesTheRowKey() {
        assertArrayEquals(
            StateRowAad.server(1, "abcd"),
            StateRowAad.server(1, "abcd"),
        )
        assertFalse(
            StateRowAad.server(1, "abcd")
                .contentEquals(StateRowAad.server(1, "abce")),
        )
        assertTrue(
            String(StateRowAad.server(1, "abcd"), Charsets.UTF_8).contains("abcd"),
        )
    }

    @Test
    fun persistedMessageRowsUseTheMessageAadVersionNotTheSchemaVersion() {
        val aad = StateRowAad.messageRow("server-a", "message-a")

        assertArrayEquals(
            StateRowAad.message(STATE_MESSAGE_AAD_VERSION, "server-a", "message-a"),
            aad,
        )
        assertFalse(
            aad.contentEquals(
                StateRowAad.message(STATE_DB_SCHEMA_VERSION, "server-a", "message-a"),
            ),
        )
    }

    @Test
    fun messageAadBindsServerAndMessageIds() {
        val aad = StateRowAad.message(STATE_MESSAGE_AAD_VERSION, "server-a", "message-a")
        assertArrayEquals(
            aad,
            StateRowAad.message(STATE_MESSAGE_AAD_VERSION, "server-a", "message-a"),
        )
        assertFalse(aad.contentEquals(
            StateRowAad.message(STATE_MESSAGE_AAD_VERSION, "server-b", "message-a"),
        ))
        assertFalse(aad.contentEquals(
            StateRowAad.message(STATE_MESSAGE_AAD_VERSION, "server-a", "message-b"),
        ))
        assertFalse(aad.contentEquals(
            StateRowAad.message(STATE_MESSAGE_AAD_VERSION + 1, "server-a", "message-a"),
        ))
        assertTrue(String(aad, Charsets.UTF_8).contains("server-a\u0000message-a"))

        val sealed = cipher.seal("message".toByteArray(Charsets.UTF_8), aad)
        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(
                sealed,
                StateRowAad.message(STATE_MESSAGE_AAD_VERSION, "server-b", "message-a"),
            )
        }
        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(
                sealed,
                StateRowAad.message(STATE_MESSAGE_AAD_VERSION, "server-a", "message-b"),
            )
        }
        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(
                sealed,
                StateRowAad.server(STATE_MESSAGE_AAD_VERSION, "server-a\u0000message-a"),
            )
        }
    }

    private fun newKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
}
