package com.syna.app.data

import com.syna.core.verifyServerHelloV2

/**
 * The app's single relay-hello verification path (PQ-04/PQ-05).
 *
 * [SynaRepository] calls this for every `GET /v1/server` response, and the
 * PQ-05 device probe calls the same function so a measured device result is
 * evidence about the shipped path, not about a reimplementation in a test.
 *
 * When [requirePqSignatures] is true the relay negotiated `pq-signatures`, so a
 * response without ML-DSA-65 material is a downgrade and is refused before any
 * signature is checked. Otherwise the Rust side verifies the classic Ed25519
 * transcript, or both signatures when `pq_server_pub` is present.
 *
 * @return true when the relay is promoted to v2 (both signatures verified).
 */
fun verifyRelayHelloCore(
    info: ServerInfoDto,
    actualFingerprint: String,
    signature: ByteArray,
    clientChallengeHex: String?,
    requirePqSignatures: Boolean,
): Boolean {
    if (requirePqSignatures && (info.pqServerPub == null || info.pqHelloSig == null)) {
        throw IllegalStateException(
            "The relay offered PQ signatures but sent a v1 hello.",
        )
    }
    return verifyServerHelloV2(
        serverPub = info.serverPub.hexToBytes(),
        serverId = info.serverId.hexToBytes(),
        nonce = info.nonce.hexToBytes(),
        tlsFingerprintHex = actualFingerprint,
        challengeHex = clientChallengeHex.orEmpty(),
        pqServerPub = info.pqServerPub?.hexToBytes() ?: ByteArray(0),
        signature = signature,
        pqSignature = info.pqHelloSig?.hexToBytes() ?: ByteArray(0),
        requirePqSignatures = requirePqSignatures,
    )
}
