package com.syna.app.data

/**
 * MET-13 envelope v2 selection and downgrade policy.
 *
 * The Rust core is the authority: a v2 session refuses v1 envelopes and a v1
 * session refuses v2 envelopes. This file only decides whether a *new* session
 * should be v2 and whether a downgrade must be surfaced instead of accepted.
 *
 * There is no per-message switch. Once a session is header-confidential it
 * stays that way until it is explicitly replaced by another v2 session.
 */

/** Capability token for recipient-wrapped envelope headers. */
const val HEADER_CONFIDENTIALITY_CAPABILITY = "header-confidentiality"

/** Clear warning shown when a peer/relay would downgrade a v2 chat to v1. */
const val HEADER_CONFIDENTIALITY_DOWNGRADE_WARNING =
    "This contact or relay no longer supports private message routing. " +
        "New messages stay here until both sides update; existing messages are still readable."

/**
 * True only for the exact `header-confidentiality` token in a comma-separated
 * capability list.
 *
 * Token-exact matching means a lookalike such as `header-confidentiality-v2`
 * never flips the client onto the v2 layout.
 */
fun relayAdvertisesHeaderConfidentiality(capabilities: String?): Boolean =
    capabilities
        ?.split(',')
        ?.asSequence()
        ?.map { it.trim() }
        ?.any { it.equals(HEADER_CONFIDENTIALITY_CAPABILITY, ignoreCase = true) }
        ?: false

/** How a new 1:1 session should be established for one relay. */
data class HeaderConfidentialityDecision(
    /** Establish the session with v2 (wrapped headers). */
    val useV2: Boolean,
    /** Fail closed instead of silently establishing a v1 session. */
    val refuseLegacy: Boolean,
)

/**
 * Chooses the layout for a new session.
 *
 * Before any v2 session the relay's advertisement decides; without it the
 * client keeps the v1 default. Once this device established a v2 session with
 * this relay, a relay that stops offering the capability is refused instead of
 * being silently downgraded. That mirrors [choosePqVerification].
 */
fun chooseHeaderConfidentiality(
    relayOffers: Boolean,
    previouslyUpgraded: Boolean,
): HeaderConfidentialityDecision =
    when {
        previouslyUpgraded && !relayOffers ->
            HeaderConfidentialityDecision(useV2 = false, refuseLegacy = true)
        relayOffers -> HeaderConfidentialityDecision(useV2 = true, refuseLegacy = false)
        else -> HeaderConfidentialityDecision(useV2 = false, refuseLegacy = false)
    }

/**
 * Whether an inbound envelope downgrades an established v2 session.
 *
 * A v1 envelope for a v2 session is rejected with a visible warning; the
 * reverse (v2 for a v1 session) is an ordinary upgrade attempt handled by the
 * session replacement path, never by reinterpreting bytes.
 */
fun envelopeVersionDowngradeDetected(sessionIsV2: Boolean, envelopeIsV2: Boolean): Boolean =
    sessionIsV2 && !envelopeIsV2

/**
 * Whether an inbound v1 SESSION_INIT may replace an existing session.
 *
 * Replacement is allowed for a v1 session (the pre-MET-13 behaviour) and is
 * refused once the session is v2, because that would silently change the wire
 * layout for every later message.
 */
fun initReplacementAllowed(existingSessionIsV2: Boolean, initIsV2: Boolean): Boolean =
    !existingSessionIsV2 || initIsV2
