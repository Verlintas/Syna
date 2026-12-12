package com.syna.app.data

/**
 * PQ-07 bounded 1:1 session lifetime and explicit rekey policy.
 *
 * The Rust core is the authority: `prepareEncrypt*` refuses new traffic with
 * `FfiException.RekeyRequired` once a bound is reached, and the rekey accept
 * paths validate the authenticated marker. This file mirrors the pure policy so
 * the client can reason about the next action in JVM tests without loading the
 * native library. Keep it byte-for-byte equivalent to
 * `core::session::SessionLifetimePolicy::DEFAULT`.
 *
 * A rekey is a fresh X3DH/PQXDH SESSION_INIT, not a KEM ratchet. It bounds the
 * exposure window of a compromised session; it is **not** PQ forward secrecy.
 */

/** Capability token for the authenticated 1:1 rekey marker (PQ-07). */
const val SESSION_REKEY_CAPABILITY = "session-rekey"

/** Envelope suite 1: classic X25519 X3DH. */
const val SESSION_SUITE_CLASSIC = 1

/** Envelope suite 2: hybrid X25519 + ML-KEM-768 PQXDH. */
const val SESSION_SUITE_HYBRID = 2

/** Maximum age of a 1:1 session before it must be rekeyed (30 days). */
const val MAX_SESSION_AGE_MS = 30L * 24 * 60 * 60 * 1_000

/** Maximum ratchet steps (sent + received) in one 1:1 session. */
const val MAX_SESSION_MESSAGES = 10_000L

/** Maximum plaintext bytes (sent + received) in one 1:1 session (8 GiB). */
const val MAX_SESSION_BYTES = 8L * 1024 * 1024 * 1024

/** Non-alarming notice shown after a successful rekey. */
const val SESSION_REKEY_NOTICE = "Secure session refreshed."

/**
 * Clear warning shown when the session is over its lifetime bound and the peer
 * cannot rekey. Existing messages stay readable; new sends are refused.
 */
const val SESSION_READ_ONLY_WARNING =
    "This chat's encryption session has expired and the contact's app cannot " +
        "refresh it yet. New messages stay here until they update. " +
        "Existing messages are still readable."

/** Per-session lifetime counters, mirroring the Rust session state. */
data class SessionLifetime(
    val establishedAtMs: Long,
    val messages: Long,
    val bytes: Long,
)

/**
 * Returns whether the session is over a lifetime bound at [nowMs].
 *
 * A legacy state (`establishedAtMs == 0`) is not tracked yet and reports
 * `false`; the first new operation stamps it. An untracked state must not be
 * treated as infinitely old, or an upgrade would brick every live session.
 */
fun sessionRekeyRequired(lifetime: SessionLifetime, nowMs: Long): Boolean {
    if (lifetime.establishedAtMs == 0L) return false
    val ageMs = if (nowMs <= lifetime.establishedAtMs) {
        0L
    } else {
        nowMs - lifetime.establishedAtMs
    }
    return ageMs >= MAX_SESSION_AGE_MS ||
        lifetime.messages >= MAX_SESSION_MESSAGES ||
        lifetime.bytes >= MAX_SESSION_BYTES
}

/** The client decision for one inbound SESSION_INIT. */
enum class RekeyAcceptDecision {
    /** Accept the rekey and replace the existing session. */
    ACCEPT,

    /** The same rekey was already accepted; ignore the duplicate. */
    IGNORE_DUPLICATE,

    /** The init is an ordinary init, not a rekey. */
    NOT_A_REKEY,

    /** The peer did not negotiate `session-rekey`. */
    REJECT_NOT_NEGOTIATED,

    /** A suite-2 session would be downgraded to classic. */
    REJECT_DOWNGRADE,
}

/**
 * Applies the core rekey accept rules in the same order.
 *
 * The marker must be present, the capability negotiated, and a suite-2 session
 * may never be replaced by a suite-1 init. A replayed init whose session ID is
 * already the active session is an idempotent duplicate, not an error.
 */
fun rekeyAcceptDecision(
    isRekey: Boolean,
    peerSupportsRekey: Boolean,
    existingSuite: Int,
    initSuite: Int,
    existingSessionIdHex: String?,
    incomingSessionIdHex: String?,
): RekeyAcceptDecision {
    if (!isRekey) return RekeyAcceptDecision.NOT_A_REKEY
    if (!peerSupportsRekey) return RekeyAcceptDecision.REJECT_NOT_NEGOTIATED
    if (existingSuite == 2 && initSuite != 2) return RekeyAcceptDecision.REJECT_DOWNGRADE
    if (existingSessionIdHex != null &&
        incomingSessionIdHex != null &&
        existingSessionIdHex.equals(incomingSessionIdHex, ignoreCase = true)
    ) {
        return RekeyAcceptDecision.IGNORE_DUPLICATE
    }
    return RekeyAcceptDecision.ACCEPT
}

/**
 * The action an outbound encrypt attempt should take.
 *
 * `ENCRYPT` is the normal path. `REKEY` means the core returned
 * `RekeyRequired` and a fresh SESSION_INIT must be sent before the queued
 * message. `READ_ONLY` means the peer cannot rekey, so the session stays
 * decrypt-only and the client must warn instead of retrying forever.
 */
enum class RekeySendAction {
    ENCRYPT,
    REKEY,
    READ_ONLY,
}

/** Chooses the outbound action for a session that may be over its bound. */
fun rekeySendAction(rekeyRequired: Boolean, peerSupportsRekey: Boolean): RekeySendAction =
    when {
        !rekeyRequired -> RekeySendAction.ENCRYPT
        peerSupportsRekey -> RekeySendAction.REKEY
        else -> RekeySendAction.READ_ONLY
    }

/**
 * Returns whether a peer's capability list contains the rekey token.
 *
 * Tokens are compared exactly (case-insensitively), so a lookalike such as
 * `session-rekey-v2` never enables the marker.
 */
fun peerSupportsSessionRekey(capabilities: String?): Boolean =
    capabilities
        ?.split(',')
        ?.asSequence()
        ?.map { it.trim() }
        ?.any { it.equals(SESSION_REKEY_CAPABILITY, ignoreCase = true) }
        ?: false

/**
 * Raised when a rekey cannot proceed because the peer does not support it.
 *
 * The existing session stays decrypt-only; the caller surfaces
 * [SESSION_READ_ONLY_WARNING] instead of silently continuing or retrying.
 */
class RekeyUnavailableException(
    message: String = SESSION_READ_ONLY_WARNING,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)
