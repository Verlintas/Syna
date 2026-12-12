package com.syna.app.data

/**
 * Which client stack carries the `GET /v1/server` + `POST /v1/auth` exchange.
 *
 * [OKHTTP] is the shipped 0.1.x path: JSSE owns TLS and the transcript's
 * `tls_exporter` field carries the pinned certificate fingerprint. [RUST] uses
 * `core::transport` through `ffi::RustTransport`, which owns the TLS 1.3
 * connection and derives a real RFC 9266 exporter from it (SRV-01, ADR 0005
 * stage 2).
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

    /** The persisted client capability flag is off (the default). */
    CLIENT_FLAG_OFF,

    /** The relay does not advertise `tls-exporter`. */
    RELAY_DOES_NOT_ADVERTISE,

    /** The relay advertises `tls-exporter` and the client flag is on. */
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
 * The default is always [AuthTransport.OKHTTP]. The Rust stack is selected
 * only when all of the following hold:
 *
 * 1. the server is HTTPS and a pinned fingerprint is known;
 * 2. either a debug build sets the explicit override, or
 * 3. the persisted client flag is on **and** the relay advertises
 *    `tls-exporter`.
 *
 * A relay that terminates TLS with its own rustls listener now advertises the
 * capability and verifies the exporter; relays that do not (older builds, or a
 * deployment behind a TLS terminator) leave the release build on the
 * fingerprint binding. The debug override exercises the Rust path against such
 * a relay and must never be enabled in a release build.
 */
fun chooseAuthTransport(
    isHttps: Boolean,
    pinnedFingerprint: String?,
    relayCapabilities: String?,
    clientEnabled: Boolean,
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
    if (!clientEnabled) {
        return AuthTransportDecision(AuthTransport.OKHTTP, AuthTransportReason.CLIENT_FLAG_OFF)
    }
    if (!relayAdvertisesTlsExporter(relayCapabilities)) {
        return AuthTransportDecision(
            AuthTransport.OKHTTP,
            AuthTransportReason.RELAY_DOES_NOT_ADVERTISE,
        )
    }
    return AuthTransportDecision(AuthTransport.RUST, AuthTransportReason.RELAY_ADVERTISES)
}
