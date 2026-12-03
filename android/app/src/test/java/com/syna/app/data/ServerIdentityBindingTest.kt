package com.syna.app.data

import java.io.ByteArrayOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerIdentityBindingTest {
    @Test
    fun derivesTheIdentityFromTheKeyAndAcceptsMatchingStoredValues() {
        val keyPair = newKeyPair()
        val publicKey = rawPublicKey(keyPair)
        val serverId = serverIdFromPublicKey(publicKey)
            ?: error("server id derivation failed")
        val fingerprint = serverFingerprintFromPublicKey(publicKey)
            ?: error("fingerprint derivation failed")

        requireServerIdentityBinding(
            serverPublicKey = publicKey,
            declaredServerId = serverId,
            declaredFingerprint = fingerprint,
            storedServerId = serverId.uppercase(),
            storedFingerprint = fingerprint,
        )
        requireServerPublicKeyIdentity(
            serverPublicKey = publicKey,
            expectedServerId = serverId,
            expectedFingerprint = fingerprint,
        )
    }

    @Test
    fun helloSignedByADifferentKeyWithCopiedStoredIdsIsRejected() {
        val trusted = newKeyPair()
        val trustedPublicKey = rawPublicKey(trusted)
        val storedServerId = serverIdFromPublicKey(trustedPublicKey)
            ?: error("server id derivation failed")
        val storedFingerprint = serverFingerprintFromPublicKey(trustedPublicKey)
            ?: error("fingerprint derivation failed")

        // The attacker controls the pinned TLS certificate but not the trusted
        // Ed25519 key. A fresh key signs a hello that copies the saved fields.
        val attacker = newKeyPair()
        val attackerPublicKey = rawPublicKey(attacker)
        val nonce = ByteArray(32) { 7 }
        val tlsFingerprint = ByteArray(32) { 3 }
        val signature = sign(
            attacker,
            serverHelloMessage(
                serverId = storedServerId.hexToBytes(),
                serverPublicKey = attackerPublicKey,
                nonce = nonce,
                tlsFingerprint = tlsFingerprint,
            ),
        )
        // The copied hello is a cryptographically valid signature by the new
        // key; only deriving the identity from that key distinguishes it.
        assertTrue(
            verify(
                attackerPublicKey,
                serverHelloMessage(
                    serverId = storedServerId.hexToBytes(),
                    serverPublicKey = attackerPublicKey,
                    nonce = nonce,
                    tlsFingerprint = tlsFingerprint,
                ),
                signature,
            ),
        )
        assertThrows(IllegalStateException::class.java) {
            requireServerIdentityBinding(
                serverPublicKey = attackerPublicKey,
                declaredServerId = storedServerId,
                declaredFingerprint = storedFingerprint,
                storedServerId = storedServerId,
                storedFingerprint = storedFingerprint,
            )
        }
        assertThrows(IllegalStateException::class.java) {
            requireServerPublicKeyIdentity(
                serverPublicKey = attackerPublicKey,
                expectedServerId = storedServerId,
                expectedFingerprint = storedFingerprint,
            )
        }
    }

    @Test
    fun storedIdentityMismatchIsRejected() {
        val current = newKeyPair()
        val other = newKeyPair()
        val currentPublic = rawPublicKey(current)
        val otherPublic = rawPublicKey(other)
        val currentId = serverIdFromPublicKey(currentPublic)!!
        val currentFingerprint = serverFingerprintFromPublicKey(currentPublic)!!
        val otherId = serverIdFromPublicKey(otherPublic)!!
        val otherFingerprint = serverFingerprintFromPublicKey(otherPublic)!!

        assertThrows(IllegalStateException::class.java) {
            requireServerIdentityBinding(
                serverPublicKey = currentPublic,
                declaredServerId = currentId,
                declaredFingerprint = currentFingerprint,
                storedServerId = otherId,
                storedFingerprint = currentFingerprint,
            )
        }
        assertThrows(IllegalStateException::class.java) {
            requireServerIdentityBinding(
                serverPublicKey = currentPublic,
                declaredServerId = currentId,
                declaredFingerprint = currentFingerprint,
                storedServerId = currentId,
                storedFingerprint = otherFingerprint,
            )
        }
    }

    @Test
    fun declaredIdentityMustMatchTheKeyAndAddingAServerSkipsOnlyTheStoredPair() {
        val keyPair = newKeyPair()
        val publicKey = rawPublicKey(keyPair)
        val serverId = serverIdFromPublicKey(publicKey)!!
        val fingerprint = serverFingerprintFromPublicKey(publicKey)!!

        assertThrows(IllegalStateException::class.java) {
            requireServerIdentityBinding(
                serverPublicKey = publicKey,
                declaredServerId = serverId,
                declaredFingerprint = "00".repeat(16),
                storedServerId = serverId,
                storedFingerprint = fingerprint,
            )
        }
        // First-use/add-server has no stored identity yet, but the key must
        // still match the fields the server signed.
        requireServerIdentityBinding(
            serverPublicKey = publicKey,
            declaredServerId = serverId,
            declaredFingerprint = fingerprint,
            storedServerId = "",
            storedFingerprint = "",
            allowServerChange = true,
        )
        assertThrows(IllegalStateException::class.java) {
            requireServerIdentityBinding(
                serverPublicKey = publicKey,
                declaredServerId = "11".repeat(16),
                declaredFingerprint = fingerprint,
                storedServerId = "",
                storedFingerprint = "",
                allowServerChange = true,
            )
        }
    }

    @Test
    fun connectPolicyAllowsOnlyPristineFirstClaimOrExplicitAdd() {
        assertTrue(
            allowServerIdentityChangeForConnect(
                storedServerId = "",
                storedFingerprint = "",
                addingServer = false,
            ),
        )
        assertTrue(
            allowServerIdentityChangeForConnect(
                storedServerId = "11".repeat(16),
                storedFingerprint = "22".repeat(16),
                addingServer = true,
            ),
        )
        assertFalse(
            allowServerIdentityChangeForConnect(
                storedServerId = "11".repeat(16),
                storedFingerprint = "22".repeat(16),
                addingServer = false,
            ),
        )
        assertFalse(
            allowServerIdentityChangeForConnect(
                storedServerId = "11".repeat(16),
                storedFingerprint = "",
                addingServer = false,
            ),
        )
        assertFalse(
            allowServerIdentityChangeForConnect(
                storedServerId = "",
                storedFingerprint = "22".repeat(16),
                addingServer = false,
            ),
        )
    }

    @Test
    fun malformedPublicKeysAreRejected() {
        assertEquals(null, serverIdFromPublicKey(ByteArray(31)))
        assertEquals(null, serverFingerprintFromPublicKey(ByteArray(33)))
        assertThrows(IllegalStateException::class.java) {
            requireServerIdentityBinding(
                serverPublicKey = ByteArray(31),
                declaredServerId = "11".repeat(16),
                declaredFingerprint = "22".repeat(16),
                storedServerId = "11".repeat(16),
                storedFingerprint = "22".repeat(16),
            )
        }
    }

    private fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    /** Java encodes Ed25519 public keys as SPKI; the last 32 bytes are raw. */
    private fun rawPublicKey(keyPair: KeyPair): ByteArray {
        val encoded = keyPair.public.encoded
        assertEquals(12 + 32, encoded.size)
        return encoded.copyOfRange(encoded.size - 32, encoded.size)
    }

    private fun sign(keyPair: KeyPair, message: ByteArray): ByteArray {
        val signature = Signature.getInstance("Ed25519")
        signature.initSign(keyPair.private)
        signature.update(message)
        return signature.sign()
    }

    private fun verify(publicKey: ByteArray, message: ByteArray, signatureBytes: ByteArray): Boolean {
        val signature = Signature.getInstance("Ed25519")
        signature.initVerify(
            java.security.KeyFactory.getInstance("Ed25519").generatePublic(
                java.security.spec.X509EncodedKeySpec(
                    byteArrayOf(
                        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65,
                        0x70, 0x03, 0x21, 0x00,
                    ) + publicKey,
                ),
            ),
        )
        signature.update(message)
        return signature.verify(signatureBytes)
    }

    private fun serverHelloMessage(
        serverId: ByteArray,
        serverPublicKey: ByteArray,
        nonce: ByteArray,
        tlsFingerprint: ByteArray,
    ): ByteArray {
        val payload = ByteArrayOutputStream()
        // Canonical CBOR text map sorted by encoded key length: nonce,
        // server_id, server_pub, tls_fingerprint.
        payload.write(0xa4)
        writeText(payload, "nonce")
        writeBytes(payload, nonce)
        writeText(payload, "server_id")
        writeBytes(payload, serverId)
        writeText(payload, "server_pub")
        writeBytes(payload, serverPublicKey)
        writeText(payload, "tls_fingerprint")
        writeBytes(payload, tlsFingerprint)
        val payloadBytes = payload.toByteArray()
        return "Syna/v0.1/server-hello".toByteArray(Charsets.UTF_8) +
            byteArrayOf(0) +
            payloadBytes
    }

    private fun writeText(output: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size < 24)
        output.write(0x60 + bytes.size)
        output.write(bytes)
    }

    private fun writeBytes(output: ByteArrayOutputStream, value: ByteArray) {
        if (value.size < 24) {
            output.write(0x40 + value.size)
        } else {
            require(value.size < 256)
            output.write(0x58)
            output.write(value.size)
        }
        output.write(value)
    }
}
