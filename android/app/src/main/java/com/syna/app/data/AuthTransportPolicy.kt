package com.syna.app.data

/**
 * Which client stack carries the `GET /v1/server` + `POST /v1/auth` exchange.
 *
 * [RUST] uses `core::transport` through `ffi::RustTransport`, which owns the
 * TLS 1.3 connection and derives a real RFC 9266 exporter from it (SRV-01,
 * ADR 0005 stage 4). [OKHTTP] is the compatibility path: JSSE owns TLS and the
 * transcript's `tls_exporter` field carries the pinned certificate fingerprint.
 * It is selected only for relays that do not advertise `tls-exporter`, for
 * plain-HTTP development, or while no pinned fingerprint is known.
 */
enum class AuthTransport {
    OKHTTP,
    RUST,
}

/** Stable reason codes for logs, diagnostics, and tests. */
enum class AuthTransportReason {
    /** The server URL is plain HTTP, so there is no TLS channel to bind. */
    NO_TLS,

    /** No usable pinned SHA-256 fingerprint is available yet. */
    NO_PINNED_FINGERPRINT,

    /** The relay does not advertise `tls-exporter`, so it keeps the legacy binding. */
    RELAY_DOES_NOT_ADVERTISE,

    /** The relay advertises `tls-exporter`, so auth binds to the live channel. */
    RELAY_ADVERTISES,

    /** A debug build forced the Rust transport for local testing. */
    DEBUG_OVERRIDE,
}

/** One transport decision with the reason that produced it. */
data class AuthTransportDecision(
    val transport: AuthTransport,
    val reason: AuthTransportReason,
) {
    val usesRustTransport: Boolean get() = transport == AuthTransport.RUST
}

/** Capability a relay must advertise before its exporter can be trusted. */
const val TLS_EXPORTER_CAPABILITY = "tls-exporter"

/**
 * True only for the exact `tls-exporter` token in a comma-separated
 * `GET /v1/server` capability list.
 *
 * The comparison is deliberately token-exact: a relay that advertises
 * `tls-exporter-v2` or an unrelated capability must not flip the client onto
 * the Rust transport.
 */
fun relayAdvertisesTlsExporter(capabilities: String?): Boolean =
    capabilities
        ?.split(',')
        ?.asSequence()
        ?.map { it.trim() }
        ?.any { it.equals(TLS_EXPORTER_CAPABILITY, ignoreCase = true) }
        ?: false

/**
 * Chooses the auth transport without changing the wire format.
 *
 * The Rust stack is the default whenever authentication can be bound to the
 * TLS channel: the URL is HTTPS, a pinned SHA-256 fingerprint is known, and the
 * relay advertises the exact `tls-exporter` capability. The relay advertises
 * that capability only when its own rustls listener can recompute and verify
 * the exporter, so the advertisement cannot outrun the verifier.
 *
 * A relay that does not advertise the capability keeps the OkHttp fingerprint
 * binding. That is what lets old relays (and a deployment behind a TLS
 * terminator) keep working without a version gate: the client follows the
 * relay's capability, and only the relays that can verify an exporter receive
 * one.
 *
 * [debugOverride] exists only so debug builds and tests can exercise the Rust
 * path against a relay that does not advertise the capability yet; a release
 * build must never set it.
 */
fun chooseAuthTransport(
    isHttps: Boolean,
    pinnedFingerprint: String?,
    relayCapabilities: String?,
    debugOverride: Boolean,
): AuthTransportDecision {
    if (!isHttps) {
        return AuthTransportDecision(AuthTransport.OKHTTP, AuthTransportReason.NO_TLS)
    }
    if (normalizeTlsFingerprint(pinnedFingerprint) == null) {
        return AuthTransportDecision(
            AuthTransport.OKHTTP,
            AuthTransportReason.NO_PINNED_FINGERPRINT,
        )
    }
    if (debugOverride) {
        return AuthTransportDecision(AuthTransport.RUST, AuthTransportReason.DEBUG_OVERRIDE)
    }
    if (!relayAdvertisesTlsExporter(relayCapabilities)) {
        return AuthTransportDecision(
            AuthTransport.OKHTTP,
            AuthTransportReason.RELAY_DOES_NOT_ADVERTISE,
        )
    }
    return AuthTransportDecision(AuthTransport.RUST, AuthTransportReason.RELAY_ADVERTISES)
}
