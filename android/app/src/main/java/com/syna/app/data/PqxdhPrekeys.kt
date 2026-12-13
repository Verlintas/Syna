package com.syna.app.data

/**
 * PQXDH (PQ-02/PQ-03) capability, id, and prekey-refresh policy.
 *
 * Pure functions only: the repository asks these what to generate and upload,
 * while the cryptography stays in Rust behind the FFI. Keeping the decisions
 * here makes the refill and rotation rules testable without a device or relay.
 */

/** Capability token that enables v2 prekey bundles and the suite-2 handshake. */
const val PQXDH_CAPABILITY = "pqxdh"

/**
 * Relay-side replenishment threshold for both one-time prekey pools.
 *
 * Mirrors `syna_core::prekey::OPK_REPLENISH_THRESHOLD`. The relay reports
 * `remaining_pq_opks`/`pq_replenish`; this client applies the same threshold to
 * its locally stored unused PQ one-time prekeys, because fetching its own
 * bundle would claim (and waste) one of them.
 */
const val PQ_OPK_REPLENISH_THRESHOLD = 20

/** PQ one-time prekeys generated per refill batch (relay cap is 200). */
const val PQ_OPK_BATCH_SIZE = 20

/** Maximum unused PQ one-time prekeys the relay stores per device. */
const val PQ_OPK_MAX_STORED = 200

/** Bit 31 marks a PQ prekey id as one-time; signed PQSPK ids keep it clear. */
const val PQ_ONE_TIME_PREKEY_ID_FLAG = 0x8000_0000L

/** Signed-prekey rotation interval (7 days), shared by SPK and PQSPK. */
const val SPK_ROTATION_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

/** Refresh the signed prekey this long before it expires. */
const val PREKEY_REFRESH_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

/**
 * True only for the exact `pqxdh` token in a comma-separated relay capability
 * list. A lookalike such as `pqxdh-v2` must not flip the client onto v2.
 */
fun relayAdvertisesPqxdh(capabilities: String?): Boolean =
    capabilities
        ?.split(',')
        ?.asSequence()
        ?.map { it.trim() }
        ?.any { it.equals(PQXDH_CAPABILITY, ignoreCase = true) }
        ?: false

/** Wire id for the [counter]th generated PQ one-time prekey. */
fun pqOpkId(counter: Long): Long = PQ_ONE_TIME_PREKEY_ID_FLAG or (counter and 0x7FFF_FFFFL)

/** Counter part of a PQ one-time prekey id. */
fun pqOpkCounter(id: Long): Long = id and 0x7FFF_FFFFL

/** Whether [id] selects the PQ one-time pool rather than the signed prekey. */
fun isPqOneTimePrekeyId(id: Long): Boolean = id and PQ_ONE_TIME_PREKEY_ID_FLAG != 0L

/** What the next prekey upload should contain. */
enum class PrekeyRefreshKind {
    /** Nothing is due. */
    NONE,

    /** Rotate the signed prekeys (classical and, when supported, PQSPK). */
    FULL,

    /** Keep the signed prekeys and top up only the PQ one-time pool. */
    PQ_REFILL,
}

/** A prekey refresh decision. */
data class PrekeyRefreshPlan(
    val kind: PrekeyRefreshKind,
    /** Whether a new classical SPK (and PQSPK) generation is generated. */
    val rotateSignedPrekey: Boolean,
    /** How many PQ one-time prekeys to generate; zero keeps the v1 path. */
    val pqOneTimePrekeyBatch: Int,
) {
    val needed: Boolean get() = kind != PrekeyRefreshKind.NONE
}

/**
 * Chooses the next prekey action.
 *
 * A full refresh happens when the classical one-time prekey was consumed, the
 * signed prekey is inside the 7-day refresh window, or the SPK reached its
 * 7-day rotation interval. A v2-capable client also refills the PQ pool when
 * its unused PQ one-time prekeys drop below [PQ_OPK_REPLENISH_THRESHOLD].
 */
fun planPrekeyRefresh(
    nowMs: Long,
    createdAtMs: Long,
    expiresAtMs: Long,
    hasOneTimePrekey: Boolean,
    pqSupported: Boolean,
    unusedPqOneTimePrekeys: Int,
): PrekeyRefreshPlan {
    val rotating = createdAtMs > 0 && nowMs >= createdAtMs + SPK_ROTATION_INTERVAL_MS
    val expiring = expiresAtMs > 0 && expiresAtMs - nowMs < PREKEY_REFRESH_WINDOW_MS
    if (!hasOneTimePrekey || rotating || expiring) {
        return PrekeyRefreshPlan(
            kind = PrekeyRefreshKind.FULL,
            rotateSignedPrekey = true,
            pqOneTimePrekeyBatch = if (pqSupported) PQ_OPK_BATCH_SIZE else 0,
        )
    }
    if (pqSupported && unusedPqOneTimePrekeys < PQ_OPK_REPLENISH_THRESHOLD) {
        return PrekeyRefreshPlan(
            kind = PrekeyRefreshKind.PQ_REFILL,
            rotateSignedPrekey = false,
            pqOneTimePrekeyBatch = maxOf(
                1,
                PQ_OPK_BATCH_SIZE - unusedPqOneTimePrekeys.coerceAtLeast(0),
            ),
        )
    }
    return PrekeyRefreshPlan(
        kind = PrekeyRefreshKind.NONE,
        rotateSignedPrekey = false,
        pqOneTimePrekeyBatch = 0,
    )
}

/**
 * Peer capability offer for a session initiation or rekey.
 *
 * `pqxdh` is offered only when the fetched bundle is v2 (the peer's own proof
 * of support) and this build implements PQXDH. `header-confidentiality` is
 * offered when the relay negotiated it. A rekey always names `session-rekey`.
 */
fun peerCapabilitiesForSession(
    bundleIsV2: Boolean,
    headerConfidential: Boolean,
    rekey: Boolean,
): String = buildList {
    if (rekey) add(SESSION_REKEY_CAPABILITY)
    if (headerConfidential) add(HEADER_CONFIDENTIALITY_CAPABILITY)
    if (bundleIsV2) add(PQXDH_CAPABILITY)
}.joinToString(",")
