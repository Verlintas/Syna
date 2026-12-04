package com.syna.app.ui

import com.syna.app.data.TlsPinSource

/**
 * Honest, local-only description of how the stored TLS certificate pin was
 * trusted. The title is short enough for a status row; [detail] explains the
 * limit of that trust.
 */
internal data class TlsPinTrustLabel(
    val title: String,
    val detail: String,
)

internal const val TLS_PIN_OUT_OF_BAND_NOTE =
    "Only comparing this fingerprint out of band with the server operator is strong verification."

/**
 * Maps pin provenance to user-facing copy.
 *
 * A scanned link, a review at first use, a reviewed certificate change, and an
 * address-change review are different levels of evidence. None of them is the
 * same as an out-of-band fingerprint comparison, so the detail always states
 * that limit. The app never calls a first-use/TOFU pin "verified" or "pinned".
 */
internal fun tlsPinTrustLabel(
    source: TlsPinSource,
    fingerprint: String,
    isHttps: Boolean,
): TlsPinTrustLabel {
    if (!isHttps) {
        return TlsPinTrustLabel(
            title = "Plain HTTP — no certificate pin",
            detail = "Plain HTTP does not authenticate the server. " +
                "Certificate pinning is not active on this connection. " +
                TLS_PIN_OUT_OF_BAND_NOTE,
        )
    }
    if (fingerprint.isBlank()) {
        return TlsPinTrustLabel(
            title = "No certificate pin",
            detail = "This HTTPS server has no stored certificate fingerprint. " +
                "Use a scanned setup or invite link, or verify the fingerprint out of band. " +
                TLS_PIN_OUT_OF_BAND_NOTE,
        )
    }
    return when (source) {
        TlsPinSource.SCANNED -> TlsPinTrustLabel(
            title = "Scanned from invite",
            detail = "The fingerprint came from a scanned setup or invite link. That link is " +
                "only trustworthy if it reached you through a trusted channel. " +
                TLS_PIN_OUT_OF_BAND_NOTE,
        )
        TlsPinSource.FIRST_USE -> TlsPinTrustLabel(
            title = "First use — unverified certificate",
            detail = "This certificate was accepted on first connection without a scanned " +
                "fingerprint or an out-of-band comparison. This pin is not proof that the " +
                "server operator was verified. " + TLS_PIN_OUT_OF_BAND_NOTE,
        )
        TlsPinSource.ROTATION -> TlsPinTrustLabel(
            title = "Changed certificate — reviewed",
            detail = "The changed certificate was reviewed in the app and re-pinned. " +
                "A review in the app is not a substitute for checking the current " +
                "fingerprint through another channel. " + TLS_PIN_OUT_OF_BAND_NOTE,
        )
        TlsPinSource.ADDRESS_CHANGE -> TlsPinTrustLabel(
            title = "Address changed — reviewed",
            detail = "The pin was recorded while changing the server address. " +
                "The address review is not a substitute for checking the fingerprint " +
                "through another channel. " + TLS_PIN_OUT_OF_BAND_NOTE,
        )
        TlsPinSource.NONE -> TlsPinTrustLabel(
            title = "Certificate recorded — source unknown",
            detail = "This pin predates pin-source tracking, so the app cannot say how it " +
                "was trusted. " + TLS_PIN_OUT_OF_BAND_NOTE,
        )
    }
}

/** One-line transport and certificate status for details/security screens. */
internal fun tlsPinTransportSummary(
    source: TlsPinSource,
    fingerprint: String,
    isHttps: Boolean,
): String {
    if (!isHttps) return "Plain HTTP · no transport encryption"
    val label = tlsPinTrustLabel(source, fingerprint, isHttps)
    return "HTTPS · ${label.title}"
}
