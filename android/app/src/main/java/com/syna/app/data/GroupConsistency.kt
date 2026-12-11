package com.syna.app.data

/**
 * MET-01: decides whether the relay's advertised group checkpoint matches the
 * event it actually served.
 *
 * The relay publishes `latest_event_hash` in `/v1/groups` and serves the signed
 * event separately. A relay that serves two members different histories (or
 * rolls one back) can still be internally inconsistent between those two
 * answers, and that is detectable by a single client. A relay that lies
 * consistently to everyone is only detectable by comparing signed checkpoints
 * with a peer, which is the remaining integration step.
 *
 * The comparison is case-insensitive because both sides are lowercase hex, but
 * a malformed or empty value is "cannot check" rather than a mismatch: Syna
 * must not lock a group out because a relay omits an optional field.
 */
object GroupConsistency {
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
}
