package com.syna.app.data

/**
 * MET-01: compares group consistency checkpoints.
 *
 * The relay publishes `latest_event_hash` in `/v1/groups` and serves the signed
 * event separately. A relay that serves two members different histories (or
 * rolls one back) can still be internally inconsistent between those two
 * answers, and that is detectable by a single client.
 *
 * A relay that lies consistently to every client is only detectable by
 * comparing signed checkpoints with a peer. Members exchange a signed
 * `GroupCheckpoint` as an encrypted control message; the receiver verifies the
 * signer against the authenticated envelope/MLS sender's identity document and
 * then compares the peer checkpoint with its own. A peer mismatch is the same
 * fork as a relay mismatch: sending pauses and the warning names the peer.
 *
 * The comparison is case-insensitive because both sides are lowercase hex, but
 * a malformed, empty, or unverifiable value is "cannot check" rather than a
 * mismatch: Syna must not lock a group out because an optional field was
 * missing or a signature did not verify.
 */
object GroupConsistency {
    /**
     * Rollout gate for peer checkpoint exchange.
     *
     * Old clients reject the unknown `checkpoint` message kind cleanly and drop
     * the control body instead of displaying it, so exchange is additive. A
     * build still only emits checkpoints for MLS-enabled groups, where every
     * member must run an MLS-capable build; this flag can stop the exchange
     * without changing the wire format.
     */
    const val CHECKPOINT_EXCHANGE_ENABLED = true

    /** Minimum time between peer checkpoint messages for one group. */
    const val CHECKPOINT_MIN_INTERVAL_MS = 5 * 60 * 1_000L

    /** How a peer checkpoint relates to the local group state. */
    enum class PeerVerdict {
        /** Same group, epoch, revision, and event hash. */
        MATCH,

        /** The two sides are at different revisions; no fork is claimed. */
        BEHIND,

        /** Same group and revision but different history, or a different group. */
        DIVERGED,

        /** The peer body was malformed or its signature did not verify. */
        UNVERIFIABLE,
    }
    /** Whether an advertised checkpoint can be compared at all. */
    fun isCheckable(advertised: String?, served: String?): Boolean =
        !advertised.isNullOrBlank() && !served.isNullOrBlank()

    /**
     * Returns `true` when the served event matches the advertised checkpoint.
     *
     * `null` means "no comparison was possible"; callers must not treat that as
     * a pass, but must not raise a fork warning either.
     */
    fun matches(advertised: String?, served: String?): Boolean? =
        if (!isCheckable(advertised, served)) {
            null
        } else {
            advertised!!.trim().equals(served!!.trim(), ignoreCase = true)
        }

    /**
     * Applies a comparison result to the stored flag.
     *
     * A mismatch sets the flag; only a positive match clears it. "Cannot check"
     * preserves the previous value, so a relay cannot clear a fork warning by
     * omitting the field.
     */
    fun refresh(current: Boolean, comparison: Boolean?): Boolean = when (comparison) {
        null -> current
        true -> false
        false -> true
    }

    /**
     * Compares a verified peer checkpoint with the local group state.
     *
     * A different group ID is a fork: the peer checkpoint was routed into, or
     * claims, another group. An equal epoch and revision with different hashes
     * is a fork. Different revisions are [PeerVerdict.BEHIND]; this function
     * does not claim a fork when one side is simply newer because it cannot
     * prove the shared prefix from the checkpoints alone.
     *
     * Any missing local or peer value is [PeerVerdict.UNVERIFIABLE], never a
     * pass.
     */
    fun peerVerdict(
        localGroupIdHex: String,
        localEpoch: Long,
        localRevision: Long,
        localEventHashHex: String?,
        peerGroupIdHex: String?,
        peerEpoch: Long?,
        peerRevision: Long?,
        peerEventHashHex: String?,
    ): PeerVerdict {
        if (localGroupIdHex.isBlank() ||
            localEventHashHex.isNullOrBlank() ||
            peerGroupIdHex.isNullOrBlank() ||
            peerEpoch == null ||
            peerRevision == null ||
            peerEventHashHex.isNullOrBlank()
        ) {
            return PeerVerdict.UNVERIFIABLE
        }
        if (!localGroupIdHex.trim().equals(peerGroupIdHex.trim(), ignoreCase = true)) {
            return PeerVerdict.DIVERGED
        }
        if (localEpoch == peerEpoch && localRevision == peerRevision) {
            return if (localEventHashHex.trim().equals(peerEventHashHex.trim(), ignoreCase = true)) {
                PeerVerdict.MATCH
            } else {
                PeerVerdict.DIVERGED
            }
        }
        return PeerVerdict.BEHIND
    }

    /**
     * Applies a peer comparison to the stored flag.
     *
     * Only a positive match from the same peer that reported the fork clears
     * it. A different peer's match does not resolve another peer's report, and
     * a relay-only mismatch is never cleared by a peer. A divergence sets the
     * flag, while "behind" and "unverifiable" preserve it, so an unverifiable
     * peer message cannot clear a warning.
     */
    fun refreshPeer(
        current: Boolean,
        currentPeerIdHex: String,
        verdict: PeerVerdict,
        signerIdHex: String,
    ): Boolean = when (verdict) {
        PeerVerdict.MATCH ->
            if (currentPeerIdHex.isNotBlank() &&
                currentPeerIdHex.trim().equals(signerIdHex.trim(), ignoreCase = true)
            ) {
                false
            } else {
                current
            }
        PeerVerdict.DIVERGED -> true
        PeerVerdict.BEHIND, PeerVerdict.UNVERIFIABLE -> current
    }

    /**
     * Explicit warning text for the composer and group banner.
     *
     * When a peer reported the fork, the message names that peer so the user
     * knows which safety number to compare. A relay-only mismatch keeps the
     * original wording.
     */
    fun warning(peerIdHex: String?): String =
        if (peerIdHex.isNullOrBlank()) {
            "This group's history does not match the relay's checkpoint. " +
                "Syna paused sending so nothing is lost; compare safety " +
                "numbers with another member before continuing."
        } else {
            "This group's history does not match a checkpoint signed by " +
                "${shortSynaId(peerIdHex)}. Syna paused sending so nothing is " +
                "lost; compare safety numbers with that member before continuing."
        }
}
