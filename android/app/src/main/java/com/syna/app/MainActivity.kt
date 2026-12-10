package com.syna.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.syna.app.data.NavigationIntentTrust
import com.syna.app.data.NotificationIdentityEpoch
import com.syna.app.ui.AppLockSession
import com.syna.app.ui.MAX_SHARED_ATTACHMENT_BYTES
import com.syna.app.ui.ShareAttachmentRules
import com.syna.app.ui.ShareTargetInbox
import com.syna.app.ui.ShareTextRules
import com.syna.app.ui.SharedPayload
import com.syna.app.ui.next.app.SynaNextApp
import com.syna.app.ui.releaseSharedAttachmentGrant

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // FLAG_SECURE already blanks screenshots and the recents preview on most
        // builds; API 33 adds an explicit opt-out for the system recents
        // snapshot so an OEM that snapshots before FLAG_SECURE applies cannot
        // leak a frame to the task switcher.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        // Rooted/dev builds are a warning, never a gate: evaluate posture and
        // log it only in debug builds (never identity or message metadata).
        if (BuildConfig.DEBUG) {
            val posture = com.syna.app.security.DevicePostureReader.read(this)
            android.util.Log.d("SynaPosture", posture.summary())
        }
        enableEdgeToEdge()
        // A pending share survives a configuration change, so leave its grant
        // alone in that case. On a fresh start the inbox is empty and any
        // persisted grant from a killed session is stale.
        if (ShareTargetInbox.pending.value == null) releaseStaleShareGrants()
        // Do not re-offer a share or reopen a deep link from a recreated
        // activity; onNewIntent covers intents delivered while an instance is
        // alive. The process-local navigation flows survive a configuration
        // change, so a skipped replay loses nothing.
        val freshLaunch = savedInstanceState == null
        handleIntent(intent, processShare = freshLaunch, processNavigation = freshLaunch)
        val repository = (application as SynaApplication).repository
        // Retry in case a distributor was installed after process start.
        UnifiedPushRegistration.ensureRegistered(this)
        setContent {
            SynaNextApp(repository)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent, processShare = true, processNavigation = true)
    }

    private fun handleIntent(
        intent: Intent?,
        processShare: Boolean = true,
        processNavigation: Boolean = true,
    ) {
        if (intent == null) return
        if (processShare) handleShareIntent(intent)
        if (!processNavigation) return
        when (intent.action) {
            ShortcutContract.ACTION_OPEN_CHAT -> {
                val trusted = navigationExtrasTrusted(intent)
                val target = if (trusted) {
                    parseShortcutOpenIntent(
                        action = intent.action,
                        serverIdHex = intent.getStringExtra(ShortcutContract.EXTRA_SERVER_ID),
                        peerIdHex = intent.getStringExtra(ShortcutContract.EXTRA_PEER_ID),
                    )
                } else {
                    null
                }
                if (target != null) {
                    LauncherShortcutPublisher.reportUsed(this, target)
                    SynaNavigation.request(target.peerIdHex, target.serverIdHex)
                }
                // Consume the action and ids so a redelivered intent cannot
                // navigate a second time.
                intent.action = null
                intent.removeExtra(ShortcutContract.EXTRA_SERVER_ID)
                intent.removeExtra(ShortcutContract.EXTRA_PEER_ID)
            }
            ShortcutContract.ACTION_OPEN_TAB -> {
                // Static launcher shortcuts cannot carry a dynamic nonce. The
                // tab action never switches servers, opens a chat, or sends a
                // receipt, so it stays available; ids are still ignored.
                val tab = parseShortcutTabIntent(
                    action = intent.action,
                    tabExtra = intent.getStringExtra(ShortcutContract.EXTRA_TAB),
                )
                if (tab != null) LauncherShortcutNavigation.request(tab)
                intent.action = null
                intent.removeExtra(ShortcutContract.EXTRA_TAB)
            }
            // Notification content intents are explicit and carry no action.
            // Any app can address this exported activity, so navigation extras
            // are accepted only with the internal nonce/epoch and while the
            // app-lock overlay is not blocking content.
            null -> {
                val peerId = normalizeShortcutId(
                    intent.getStringExtra(SynaNavigation.EXTRA_PEER_ID),
                )
                val serverId = normalizeShortcutId(
                    intent.getStringExtra(SynaNavigation.EXTRA_SERVER_ID),
                )
                if ((peerId != null || serverId != null) && navigationExtrasTrusted(intent)) {
                    SynaNavigation.request(peerId, serverId)
                }
                intent.removeExtra(SynaNavigation.EXTRA_PEER_ID)
                intent.removeExtra(SynaNavigation.EXTRA_SERVER_ID)
            }
            else -> Unit
        }
    }

    /**
     * True only for Intents created by this app (launcher shortcut nonce or the
     * current process notification epoch) and never while the app-lock overlay
     * is up. Forged extras from another app are dropped even at cold start.
     */
    private fun navigationExtrasTrusted(intent: Intent): Boolean {
        if (!NavigationIntentTrust.isTrusted(this, intent)) {
            removeNavigationTrustExtras(intent)
            return false
        }
        val snapshot = (application as? SynaApplication)?.repository?.snapshot?.value
        val appLocked = snapshot?.state?.settings?.appLockEnabled == true &&
            !AppLockSession.unlocked
        return !appLocked
    }

    private fun removeNavigationTrustExtras(intent: Intent) {
        intent.removeExtra(NavigationIntentTrust.EXTRA_NAVIGATION_NONCE)
        intent.removeExtra(NotificationIdentityEpoch.EXTRA_DELIVERY_EPOCH)
    }

    /**
     * Accepts exactly one ACTION_SEND body: either text/plain text or one
     * image or allowed-file content stream. The payload is handed to a
     * process-local inbox so a cold start can display it after the repository
     * loads; extras are removed so a configuration change cannot offer it
     * twice. EXTRA_SUBJECT is deliberately not read, and every extra is treated
     * as untrusted data so a malformed extra cannot crash the activity.
     */
    private fun handleShareIntent(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        val mimeType = intent.type
        val clipItem = intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)
        val sharedText = ShareTextRules.extract(
            action = intent.action,
            mimeType = mimeType,
            // A malicious sender can put a non-CharSequence extra here; never crash.
            text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull(),
            clipText = clipItem?.text,
        )
        if (sharedText != null) {
            offerShare(SharedPayload.Text(sharedText))
            intent.removeExtra(Intent.EXTRA_TEXT)
            intent.removeExtra(Intent.EXTRA_SUBJECT)
            intent.removeExtra(Intent.EXTRA_TITLE)
            intent.clipData = null
            return
        }
        // text/plain never falls through to the attachment path, even when a
        // sender omitted the body: the text flow keeps its old behaviour.
        val baseMime = ShareAttachmentRules.normalizeMimeType(mimeType)
        if (baseMime == ShareTextRules.MIME_TYPE_TEXT_PLAIN) return
        handleSharedAttachment(intent, mimeType, clipItem?.uri)
    }

    /**
     * Reads one EXTRA_STREAM (or the single ClipData URI some share sheets use
     * instead), then validates scheme, MIME, size and readability. Nothing is
     * logged and no bytes are copied here; the repository reads the provider
     * stream only after the user picks a target.
     */
    private fun handleSharedAttachment(intent: Intent, mimeType: String?, clipUri: Uri?) {
        val stream = readStreamExtra(intent) ?: clipUri ?: return
        val resolvedMime = runCatching { contentResolver.getType(stream) }.getOrNull()
        val attachment = ShareAttachmentRules.extract(
            action = intent.action,
            mimeType = mimeType,
            streamUri = stream.toString(),
            resolvedMimeType = resolvedMime,
        ) ?: return

        val meta = queryOpenableMeta(stream)
        val size = meta.size?.takeIf { it >= 0 }
        val sizeProblem = if (ShareAttachmentRules.isAllowedAttachmentSize(size)) {
            null
        } else {
            "That file is larger than ${MAX_SHARED_ATTACHMENT_BYTES / (1024 * 1024)} MiB."
        }
        // Opening an asset descriptor is cheap and proves the grant/read access;
        // the repository still streams with its own hard byte bound.
        val readProblem = sizeProblem ?: verifyReadable(stream)
        val persistedGrant = readProblem == null && takeReadGrant(intent, stream)
        val payload = attachment.copy(
            displayName = ShareAttachmentRules.sanitizeDisplayName(meta.name),
            sizeBytes = size,
            unavailableReason = sizeProblem ?: readProblem,
            persistedReadGrant = persistedGrant,
        )
        offerShare(SharedPayload.Attachment(payload))
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_SUBJECT)
        intent.removeExtra(Intent.EXTRA_TITLE)
        intent.clipData = null
    }

    private fun readStreamExtra(intent: Intent): Uri? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }.getOrNull()

    private fun offerShare(payload: SharedPayload) {
        // Replacing an undismissed attachment must not leak its grant.
        releaseSharedAttachmentGrant(this, ShareTargetInbox.pending.value)
        ShareTargetInbox.offer(payload)
    }

    /** Best-effort DISPLAY_NAME/SIZE lookup; failure only loses preview metadata. */
    private fun queryOpenableMeta(uri: Uri): OpenableMeta = runCatching {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use OpenableMeta(null, null)
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            OpenableMeta(
                name = if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    cursor.getString(nameIndex)
                } else {
                    null
                },
                size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    cursor.getLong(sizeIndex)
                } else {
                    null
                },
            )
        } ?: OpenableMeta(null, null)
    }.getOrDefault(OpenableMeta(null, null))

    /**
     * Returns a user-facing problem when the provider stream cannot be opened
     * or its declared length is over Syna's limit; null when it looks readable.
     */
    private fun verifyReadable(uri: Uri): String? = runCatching {
        val descriptor = contentResolver.openAssetFileDescriptor(uri, "r")
            ?: return@runCatching unreadableShareMessage()
        descriptor.use { asset ->
            if (asset.declaredLength > MAX_SHARED_ATTACHMENT_BYTES) {
                "That file is larger than ${MAX_SHARED_ATTACHMENT_BYTES / (1024 * 1024)} MiB."
            } else {
                null
            }
        }
    }.getOrElse { unreadableShareMessage() }

    /**
     * Persists the intent's read grant when the sender offered one, so a slow
     * send survives activity recreation. Non-persistable grants already belong
     * to this activity task and need no explicit take; the inbox is process
     * local, so nothing outlives the task.
     */
    private fun takeReadGrant(intent: Intent, uri: Uri): Boolean {
        val readGrant = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        val persistable = intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0
        if (!readGrant || !persistable) return false
        return runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            true
        }.getOrDefault(false)
    }

    /**
     * Syna persists no URI grants of its own outside a pending share. A fresh
     * start with an empty inbox means any held grant belongs to a dead session.
     */
    private fun releaseStaleShareGrants() {
        contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .forEach { permission ->
                runCatching {
                    contentResolver.releasePersistableUriPermission(
                        permission.uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
    }

    private fun unreadableShareMessage(): String =
        "That file could not be opened. Share it again from the other app."

    private data class OpenableMeta(val name: String?, val size: Long?)
}
