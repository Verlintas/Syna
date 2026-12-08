package com.syna.app.ui.next.state.home

import java.net.URI
import java.util.Locale

/**
 * The onboarding flow.
 *
 * The steps are linear and deterministic. Review is a real step rather than a
 * dialog: connecting a self-hosted server is the highest-trust action in the
 * product, so the URL, identity and fingerprint are shown together before the
 * irreversible identity is committed.
 */
enum class OnboardingStep(val title: String, val eyebrow: String) {
    WELCOME("Welcome", "Start"),
    IDENTITY("Your identity", "Step 1 of 3"),
    PAIRING("Your server", "Step 2 of 3"),
    REVIEW("Review", "Step 3 of 3"),
}

enum class PairingMode(val label: String) {
    OWNER_SETUP("Owner setup"),
    INVITE("Invite"),
}

enum class PairingTrust(val label: String) {
    PINNED("Fingerprint pinned"),
    UNKNOWN("First-use trust"),
}

data class PairingPreviewUi(
    val serverName: String,
    val serverUrl: String,
    val serverIdShort: String,
    val fingerprint: String,
    val trust: PairingTrust,
    val setupRequired: Boolean,
    val claimed: Boolean,
    val roleLabel: String,
    /** Cached server photo if a previous connection already fetched one. */
    val avatarPath: String = "",
)

enum class OnboardingFailureKind {
    IDENTITY,
    NETWORK,
    TRUST,
    SERVER,
    UNKNOWN,
}

data class OnboardingFailureUi(
    val kind: OnboardingFailureKind,
    val title: String,
    val body: String,
    val retryable: Boolean = true,
    val retryLabel: String = "Try again",
)

data class OnboardingFieldErrors(
    val displayName: String? = null,
    val serverUrl: String? = null,
    val pairingCode: String? = null,
    val fingerprint: String? = null,
) {
    val hasErrors: Boolean
        get() = displayName != null || serverUrl != null || pairingCode != null || fingerprint != null
}

/**
 * The single form object for all steps.
 *
 * Keeping one object means back/forward never loses a typed value, and the
 * preview host can render any step from a compact fixture. No field is stored
 * in a composable-local variable.
 */
data class OnboardingFormState(
    val step: OnboardingStep = OnboardingStep.WELCOME,
    val identityName: String = "",
    val identityCreated: Boolean = false,
    val serverUrl: String = "",
    val pairingCode: String = "",
    val fingerprint: String = "",
    val pairingInviteId: String? = null,
    val mode: PairingMode = PairingMode.OWNER_SETUP,
    val acceptUnknownServer: Boolean = false,
    val preview: PairingPreviewUi? = null,
    val failure: OnboardingFailureUi? = null,
    val connected: Boolean = false,
    val previewing: Boolean = false,
    val connecting: Boolean = false,
    val showErrors: Boolean = false,
) {
    val errors: OnboardingFieldErrors
        get() = OnboardingFieldErrors(
            displayName = validateIdentityName(identityName),
            serverUrl = if (serverUrl.isBlank()) null else validateServerUrl(serverUrl),
            pairingCode = if (pairingCode.isBlank() && mode == PairingMode.OWNER_SETUP) {
                null
            } else {
                validatePairingCode(pairingCode, mode)
            },
            fingerprint = if (fingerprint.isBlank()) null else validateFingerprint(fingerprint),
        )

    val effectiveErrors: OnboardingFieldErrors
        get() = if (showErrors) errors else OnboardingFieldErrors()

    val trimmedName: String get() = identityName.trim()

    val canContinueIdentity: Boolean
        get() = validateIdentityName(identityName) == null

    val canPreview: Boolean
        get() = !previewing &&
            !connecting &&
            validateServerUrl(serverUrl) == null &&
            (mode == PairingMode.OWNER_SETUP || validatePairingCode(pairingCode, mode) == null) &&
            (fingerprint.isBlank() || validateFingerprint(fingerprint) == null)

    val canReview: Boolean
        get() = preview != null && !connecting

    val hasTrustWithoutPin: Boolean
        get() = preview?.trust == PairingTrust.UNKNOWN ||
            (fingerprint.isBlank() && acceptUnknownServer)

    val canConnect: Boolean
        get() = preview != null &&
            !connecting &&
            (fingerprint.isNotBlank() || acceptUnknownServer || preview.trust == PairingTrust.PINNED)

    val resumeStep: OnboardingStep
        get() = when {
            identityCreated.not() -> OnboardingStep.IDENTITY
            preview == null -> OnboardingStep.PAIRING
            else -> OnboardingStep.REVIEW
        }

    val reviewFingerprint: String
        get() = preview?.fingerprint?.takeIf { it.isNotBlank() }
            ?: normalizeFingerprint(fingerprint)

    val displayFingerprint: String
        get() = formatFingerprint(reviewFingerprint)

    val hasSomethingToRetry: Boolean
        get() = failure?.retryable == true

    val canGoBack: Boolean
        get() = !previewing && !connecting && !connected && step != OnboardingStep.WELCOME

    val progressIndex: Int
        get() = when (step) {
            OnboardingStep.WELCOME -> 0
            OnboardingStep.IDENTITY -> 1
            OnboardingStep.PAIRING -> 2
            OnboardingStep.REVIEW -> 3
        }

    val progressLabel: String
        get() = when (step) {
            OnboardingStep.WELCOME -> "Welcome"
            else -> step.eyebrow
        }
}

data class OnboardingCallbacks(
    val onBegin: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onNameChange: (String) -> Unit = {},
    val onContinueIdentity: () -> Unit = {},
    val onServerUrlChange: (String) -> Unit = {},
    val onPairingCodeChange: (String) -> Unit = {},
    val onFingerprintChange: (String) -> Unit = {},
    val onModeChange: (PairingMode) -> Unit = {},
    val onAcceptUnknownChange: (Boolean) -> Unit = {},
    val onPreviewServer: () -> Unit = {},
    val onScanSetupLink: () -> Unit = {},
    val onContinueToReview: () -> Unit = {},
    val onConnect: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onDismissFailure: () -> Unit = {},
    val onCopyFingerprint: () -> Unit = {},
    val onFinish: () -> Unit = {},
)

/** Validation for the display name. Returns a human message or null. */
fun validateIdentityName(raw: String): String? {
    val name = raw.trim()
    return when {
        name.isEmpty() -> "Choose a display name."
        name.length < 2 -> "Use at least two characters."
        name.length > 50 -> "Keep it under 50 characters."
        name.any { it.isISOControl() } -> "Control characters are not allowed."
        else -> null
    }
}

/**
 * Accepts http(s) only. HTTP is not rejected because self-hosted development
 * servers are legitimate; the pairing screen shows an explicit transport note.
 */
fun validateServerUrl(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty()) return "Enter the server address."
    if (value.any { it.isWhitespace() }) return "Addresses cannot contain spaces."
    val uri = runCatching { URI(value) }.getOrNull()
        ?: return "That does not look like a valid URL."
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "https" && scheme != "http") {
        return "Start with https:// (or http:// for a development server)."
    }
    if (uri.host.isNullOrBlank()) return "Add the server hostname."
    if (uri.userInfo != null) return "Do not put credentials in the address."
    val port = uri.port
    if (port != -1 && (port < 1 || port > 65_535)) return "That port is not valid."
    return null
}

fun normalizedServerUrl(raw: String): String {
    val value = raw.trim()
    return if (value.endsWith("/")) value.trimEnd('/') else value
}

/** True when the URL explicitly uses cleartext HTTP; shown as a trust note. */
fun isCleartextServer(raw: String): Boolean =
    raw.trim().lowercase(Locale.ROOT).startsWith("http://")

fun serverHostLabel(raw: String): String {
    val uri = runCatching { URI(raw.trim()) }.getOrNull()
    return uri?.host ?: normalizedServerUrl(raw).removePrefix("https://").removePrefix("http://")
}

fun validatePairingCode(raw: String, mode: PairingMode): String? {
    val value = raw.trim()
    if (value.isEmpty()) {
        return if (mode == PairingMode.INVITE) "Enter the invite code." else null
    }
    if (value.length < 6) return "Codes are at least six characters."
    if (value.length > 128) return "That code is too long."
    if (value.any { !(it.isLetterOrDigit() || it == '-' || it == '_') }) {
        return "Use letters, digits, dashes and underscores only."
    }
    return null
}

/**
 * A TLS pin is a SHA-256 digest. Colons and spaces are accepted for readability
 * but the stored value is the normalized lowercase hex string.
 */
fun validateFingerprint(raw: String): String? {
    val normalized = normalizeFingerprint(raw)
    if (normalized.isEmpty()) return null
    if (normalized.length != 64) return "A SHA-256 fingerprint has 64 hex characters."
    if (normalized.any { it !in "0123456789abcdefABCDEF" }) return "Fingerprints contain hex characters only."
    return null
}

fun normalizeFingerprint(raw: String): String =
    raw.filterNot { it == ':' || it == ' ' || it == '-' }.lowercase(Locale.ROOT)

/** Groups a digest into readable byte pairs. Short or empty values stay as is. */
fun formatFingerprint(raw: String): String {
    val normalized = normalizeFingerprint(raw)
    if (normalized.length != 64) return raw.trim()
    return normalized.chunked(2).joinToString(":")
}

/** A compact fingerprint for chips and cards: first two and last two bytes. */
fun shortFingerprint(raw: String): String {
    val normalized = normalizeFingerprint(raw)
    if (normalized.length <= 12) return normalized.uppercase(Locale.ROOT)
    return "${normalized.take(4).uppercase(Locale.ROOT)}…${normalized.takeLast(4).uppercase(Locale.ROOT)}"
}

fun pairingTrustLabel(preview: PairingPreviewUi?): String = when {
    preview == null -> "Not checked"
    preview.trust == PairingTrust.PINNED -> "TLS pin verified"
    else -> "First-use trust"
}
