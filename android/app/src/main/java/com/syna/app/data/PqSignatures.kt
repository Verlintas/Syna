package com.syna.app.data

/**
 * PQ-04 capability negotiation and sticky downgrade policy.
 *
 * The relay gates v2 (dual-signed) documents on the `pq-signatures` capability
 * it advertises in `GET /v1/server`. This file is the only place that decides
 * whether the client demands a dual-signed artifact; the cryptography itself
 * stays in Rust behind the FFI (`verify*V2`). Kotlin never verifies an
 * ML-DSA-65 signature by hand.
 */

/** Capability token that enables composite Ed25519 + ML-DSA-65 documents. */
const val PQ_SIGNATURES_CAPABILITY = "pq-signatures"

/** Request header that offers the client's capabilities to the relay. */
const val SYNA_CAPABILITIES_HEADER = "X-Syna-Capabilities"

/**
 * Capabilities this client build offers on every request.
 *
 * A relay that does not advertise the capability keeps serving v1; a relay that
 * does gets the offer and answers with v2 encodings. The offer is additive, so
 * an old relay ignores it and old clients never send it.
 */
const val CLIENT_CAPABILITIES =
    "$PQ_SIGNATURES_CAPABILITY,$HEADER_CONFIDENTIALITY_CAPABILITY"

/**
 * True only for the exact `pq-signatures` token in a comma-separated relay
 * capability list.
 *
 * The comparison is token-exact: `pq-signatures-v2` or a lookalike must not
 * flip the client onto the composite path.
 */
fun relayAdvertisesPqSignatures(capabilities: String?): Boolean =
    capabilities
        ?.split(',')
        ?.asSequence()
        ?.map { it.trim() }
        ?.any { it.equals(PQ_SIGNATURES_CAPABILITY, ignoreCase = true) }
        ?: false

/** One verification decision with the state that produced it. */
data class PqVerificationDecision(
    /** Reject a v1 artifact instead of accepting it in compatibility mode. */
    val requirePqSignatures: Boolean,
    /** Whether the relay advertised the capability in this response. */
    val relayOffers: Boolean,
) {
    /** The client offers its capability so the relay can answer with v2. */
    val offerCapabilities: Boolean get() = relayOffers
}

/**
 * Chooses how the client verifies the relay's own documents (hello, profile).
 *
 * Once a v2 document was accepted the state is sticky: a relay that stops
 * offering the capability, or answers with a v1 document, is refused instead of
 * being silently downgraded. Before that, the relay's own advertisement decides.
 */
fun choosePqVerification(
    relayCapabilities: String?,
    previouslyUpgraded: Boolean,
): PqVerificationDecision {
    val relayOffers = relayAdvertisesPqSignatures(relayCapabilities)
    return PqVerificationDecision(
        requirePqSignatures = previouslyUpgraded || relayOffers,
        relayOffers = relayOffers,
    )
}

/**
 * Whether [artifactPqSignatures] is a downgrade for a peer that already showed
 * a composite artifact.
 *
 * A peer starts in compatibility mode (v1 is fine). After the first v2
 * identity document or prekey bundle, every later v1 artifact is a downgrade,
 * even if it carries a higher profile version.
 */
fun pqDowngradeDetected(
    previouslyUpgraded: Boolean,
    artifactPqSignatures: Boolean,
): Boolean = previouslyUpgraded && !artifactPqSignatures

/** Next sticky state for a peer after accepting an artifact. */
fun nextPqUpgraded(previous: Boolean, artifactPqSignatures: Boolean): Boolean =
    previous || artifactPqSignatures
