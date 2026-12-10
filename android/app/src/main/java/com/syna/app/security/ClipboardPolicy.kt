package com.syna.app.security

/**
 * Pure clipboard policy (CLI-05).
 *
 * Every copy site names its content kind. Message bodies, Syna IDs, invite
 * links and TLS fingerprints are sensitive; a display label (sender name,
 * "Message") is not. The label is what the system clipboard UI shows, so it
 * never carries message text.
 */
enum class ClipContentKind(val label: String, val sensitive: Boolean) {
    MESSAGE("Message", true),
    SYNA_ID("Syna ID", true),
    INVITE_LINK("Group invite", true),
    SERVER_INVITE("Server invite", true),
    TLS_FINGERPRINT("TLS fingerprint", true),
    DIAGNOSTICS("Diagnostics", false),
    VERSION("Version", false),
    ;

    val isSensitive: Boolean get() = sensitive
}

object ClipboardPolicy {
    /**
     * Sensitive-clip metadata is available from Android 13 (API 33). On older
     * releases the clip is still copied, just without the hint.
     */
    const val SENSITIVE_CLIP_MIN_API = 33

    /** The exact extra key Android defines as `ClipDescription.EXTRA_IS_SENSITIVE`. */
    const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    /**
     * Remote-clipboard exclusion (`ClipDescription.setExcludedFromRemoteClipboard`)
     * is available from Android 14 (API 34). The checklist's
     * `setConfidential` is not a public SDK method; this is the real API.
     */
    const val REMOTE_EXCLUSION_MIN_API = 34

    fun labelFor(kind: ClipContentKind): String = kind.label

    fun isSensitive(kind: ClipContentKind): Boolean = kind.sensitive

    /**
     * Whether a clip of [kind] should be marked sensitive on [apiLevel].
     * Message content stays copied when unsupported; the app does not claim
     * protection it cannot provide.
     */
    fun shouldMarkSensitive(kind: ClipContentKind, apiLevel: Int): Boolean =
        kind.sensitive && apiLevel >= SENSITIVE_CLIP_MIN_API

    /**
     * Whether a clip of [kind] should be excluded from the system remote /
     * cross-device clipboard on [apiLevel]. Only sensitive clips are excluded,
     * and only where the platform API exists.
     */
    fun shouldExcludeFromRemoteClipboard(kind: ClipContentKind, apiLevel: Int): Boolean =
        kind.sensitive && apiLevel >= REMOTE_EXCLUSION_MIN_API
}
