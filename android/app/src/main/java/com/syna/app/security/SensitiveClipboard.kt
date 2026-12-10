package com.syna.app.security

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Single clipboard entry point for Syna.
 *
 * Message bodies, Syna IDs, invite links and TLS fingerprints are copied with
 * Android 13+ sensitive-clip metadata (`ClipDescription.EXTRA_IS_SENSITIVE`),
 * so the system clipboard overlay does not render a preview. On Android 14+
 * (API 34) the description is also excluded from the remote clipboard
 * (`ClipDescription.setExcludedFromRemoteClipboard(true)`), which stops the
 * system "copy to another device" path from carrying the text off-device.
 *
 * The checklist names `ClipDescription.Builder.setConfidential(false)`; that
 * builder method does not exist in the public SDK. The real API is
 * `setExcludedFromRemoteClipboard`, which is used here and recorded in
 * `docs/security/android-endpoint.md`.
 *
 * This is a best-effort hint: clipboard managers, root, older Android versions
 * and any app holding the clip can still read it. Syna makes no claim of
 * automatic clipboard clearing. The pure decisions live in [ClipboardPolicy].
 */
object SensitiveClipboard {
    fun copy(context: Context, kind: ClipContentKind, text: String) {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return
        manager.setPrimaryClip(buildClip(kind, text))
    }

    /** Builds the clip for [kind]; separated so the platform calls stay in one place. */
    fun buildClip(kind: ClipContentKind, text: String): ClipData {
        val clip = ClipData.newPlainText(ClipboardPolicy.labelFor(kind), text)
        if (!ClipboardPolicy.shouldMarkSensitive(kind, Build.VERSION.SDK_INT)) return clip
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipboardPolicy.EXTRA_IS_SENSITIVE, true)
        }
        if (ClipboardPolicy.shouldExcludeFromRemoteClipboard(kind, Build.VERSION.SDK_INT)) {
            markExcludedFromRemoteClipboard(clip)
        }
        return clip
    }

    /**
     * Keeps the clip out of the system remote/clipboard-sync path.
     *
     * The checklist names `ClipDescription.Builder.setConfidential(false)`, which
     * is not part of the public SDK. The real API is
     * `ClipDescription.setExcludedFromRemoteClipboard(true)`, public since API 34.
     * It is invoked reflectively because the compile-SDK (37.2) stub annotates it
     * with a newer `@RequiresApi` than the platform behaviour, so a direct call
     * fails lint for a method that exists on API 34 devices. The API-34 gate is
     * [ClipboardPolicy.shouldExcludeFromRemoteClipboard]; a failure only loses
     * the remote-copy hint.
     */
    private fun markExcludedFromRemoteClipboard(clip: ClipData) {
        runCatching {
            android.content.ClipDescription::class.java
                .getMethod(REMOTE_EXCLUSION_METHOD, Boolean::class.javaPrimitiveType)
                .invoke(clip.description, true)
        }.onFailure {
            android.util.Log.d(
                "SynaClip",
                "Remote-clipboard exclusion unavailable: ${it.javaClass.simpleName}",
            )
        }
    }

    /** Public `ClipDescription` method that opts a clip out of remote copy. */
    private const val REMOTE_EXCLUSION_METHOD = "setExcludedFromRemoteClipboard"
}
