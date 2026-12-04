package com.syna.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.data.ForwardTarget
import com.syna.app.data.Phase
import com.syna.app.data.PersistedState
import com.syna.app.data.SynaRepository
import com.syna.app.data.UiSnapshot
import com.syna.app.data.forwardTargets
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Maximum shared-text length in Unicode scalar values. Matches the message limit. */
const val MAX_SHARED_TEXT_SCALARS = 8_000

/** Maximum shared-text length in UTF-8 bytes. Matches the message limit. */
const val MAX_SHARED_TEXT_BYTES = 16_000

/** Maximum shared attachment size. Matches the repository's upload bound. */
const val MAX_SHARED_ATTACHMENT_BYTES = 25L * 1024 * 1024

/** Longest content URI string accepted from another app. */
const val MAX_SHARED_URI_CHARS = 8_192

/** Longest display name kept for the share preview. */
const val MAX_SHARED_DISPLAY_NAME_CHARS = 120

/**
 * Shared text accepted from another app. [truncated] is true when the original
 * text exceeded Syna's message bounds and the tail was dropped on a whole
 * code-point boundary.
 */
data class SharedText(
    val text: String,
    val truncated: Boolean = false,
)

/** How a shared stream is presented and sent. */
enum class SharedAttachmentKind { IMAGE, FILE }

/**
 * A single shared content stream. [uri] is always a `content://` URI; the
 * original scheme, authority and path were validated before this value was
 * built. [unavailableReason] is non-null when intake could not open or bound
 * the stream, so the sheet can explain the failure instead of silently
 * dropping the share.
 */
data class SharedAttachment(
    val uri: String,
    val mimeType: String,
    val kind: SharedAttachmentKind,
    val displayName: String? = null,
    val sizeBytes: Long? = null,
    val unavailableReason: String? = null,
    val persistedReadGrant: Boolean = false,
)

/** One share offered to Syna: either text or a single attachment, never both. */
sealed interface SharedPayload {
    data class Text(val text: SharedText) : SharedPayload
    data class Attachment(val attachment: SharedAttachment) : SharedPayload
}

/**
 * Pure ACTION_SEND attachment parsing and validation.
 *
 * Only a single `content://` stream is accepted. `file://` and every other
 * scheme are rejected because they either bypass the content-provider grant
 * model or point at paths Syna cannot safely read. The declared MIME type must
 * be an image type or one of the allowed generic file types; when the
 * resolver reports a concrete type it must agree with the declared kind.
 */
object ShareAttachmentRules {
    const val MIME_TYPE_IMAGE_WILDCARD = "image/*"

    /**
     * Generic file types accepted from share sheets. The manifest filter is
     * deliberately wider (all application types); this set is the allow-list
     * that decides what Syna is willing to read.
     */
    val ALLOWED_APPLICATION_MIME_TYPES: Set<String> = setOf(
        "application/pdf",
        "application/zip",
        "application/x-zip-compressed",
        "application/json",
        "application/rtf",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.oasis.opendocument.text",
        "application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.oasis.opendocument.presentation",
        "application/epub+zip",
        "application/gzip",
        "application/x-tar",
        "application/x-7z-compressed",
        "application/octet-stream",
    )

    fun extract(
        action: String?,
        mimeType: String?,
        streamUri: String?,
        resolvedMimeType: String? = null,
    ): SharedAttachment? {
        if (action != ShareTextRules.ACTION_SEND) return null
        val uri = streamUri?.trim()?.takeIf { isContentUri(it) } ?: return null
        val declared = normalizeMimeType(mimeType)
        // The declared base type decides admission; the resolver type only has
        // to agree with it when the provider reports a concrete value.
        val declaredKind = classifyMimeType(declared) ?: return null
        val resolved = normalizeMimeType(resolvedMimeType)?.takeUnless { it == "*/*" }
        if (resolved != null && classifyMimeType(resolved) != declaredKind) return null
        return SharedAttachment(
            uri = uri,
            mimeType = resolved ?: declared ?: return null,
            kind = declaredKind,
        )
    }

    /** Lower-cases a MIME base type and rejects malformed values. */
    fun normalizeMimeType(raw: String?): String? {
        val base = raw?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (base.isEmpty() || base.length > 255) return null
        if (!base.contains('/')) return null
        if (base.any { it.isWhitespace() || it.isISOControl() }) return null
        return base
    }

    /** Returns the presentation kind for an allowed MIME type, or null. */
    fun classifyMimeType(mimeType: String?): SharedAttachmentKind? {
        val mime = normalizeMimeType(mimeType) ?: return null
        return when {
            mime.startsWith("image/") && mime.length > "image/".length -> SharedAttachmentKind.IMAGE
            mime in ALLOWED_APPLICATION_MIME_TYPES -> SharedAttachmentKind.FILE
            else -> null
        }
    }

    /**
     * Accepts only an absolute, hierarchical `content://` URI with a non-blank
     * authority and no user-info, whitespace or control characters. This is a
     * pure check; MainActivity additionally verifies that the resolver can open
     * the stream.
     */
    fun isContentUri(raw: String?): Boolean {
        val text = raw?.trim() ?: return false
        if (text.length !in "content://a".length..MAX_SHARED_URI_CHARS) return false
        if (text.any { it.isWhitespace() || it.isISOControl() }) return false
        val parsed = runCatching { java.net.URI(text) }.getOrNull() ?: return false
        if (!"content".equals(parsed.scheme, ignoreCase = true)) return false
        if (parsed.isOpaque || parsed.rawAuthority.isNullOrBlank()) return false
        if (parsed.rawUserInfo != null || parsed.rawFragment != null) return false
        return true
    }

    /** Bounds and strips control characters from an untrusted provider name. */
    fun sanitizeDisplayName(raw: String?): String? {
        if (raw == null) return null
        val rebuilt = StringBuilder(raw.length)
        for (ch in raw) {
            val safe = !ch.isISOControl() &&
                ch != '\u200B' &&
                ch != '\u200E' &&
                ch != '\u200F' &&
                ch !in '\u202A'..'\u202E' &&
                ch !in '\u2066'..'\u2069'
            rebuilt.append(if (safe) ch else ' ')
        }
        val cleaned = rebuilt.toString().replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.length <= MAX_SHARED_DISPLAY_NAME_CHARS) return cleaned
        var end = MAX_SHARED_DISPLAY_NAME_CHARS
        if (cleaned[end - 1].isHighSurrogate()) end -= 1
        return cleaned.substring(0, end).trim().ifEmpty { null }
    }

    /** Unknown and negative sizes are accepted; the repository still bounds reads. */
    fun isAllowedAttachmentSize(sizeBytes: Long?): Boolean =
        sizeBytes == null || sizeBytes <= MAX_SHARED_ATTACHMENT_BYTES

    /** "Image · name" or "File · name" for the sheet's preview line. */
    fun previewLabel(attachment: SharedAttachment): String {
        val kind = when (attachment.kind) {
            SharedAttachmentKind.IMAGE -> "Image"
            SharedAttachmentKind.FILE -> "File"
        }
        val name = attachment.displayName?.takeIf { it.isNotBlank() } ?: return kind
        return "$kind · $name"
    }
}

/**
 * Pure ACTION_SEND text/plain parsing and validation.
 *
 * The body is the user-selected [text] (or the single ClipData item when an app
 * omits EXTRA_TEXT). EXTRA_SUBJECT is metadata and is deliberately ignored so a
 * sharing app cannot prepend an unrequested title to the conversation.
 */
object ShareTextRules {
    const val ACTION_SEND = "android.intent.action.SEND"
    const val MIME_TYPE_TEXT_PLAIN = "text/plain"

    fun extract(
        action: String?,
        mimeType: String?,
        text: CharSequence?,
        subject: CharSequence? = null,
        clipText: CharSequence? = null,
    ): SharedText? {
        if (action != ACTION_SEND) return null
        if (!isTextPlain(mimeType)) return null
        // Subject is intentionally not read. See the object documentation.
        val chosen = text?.toString()?.takeIf { it.isNotBlank() }
            ?: clipText?.toString()?.takeIf { it.isNotBlank() }
            ?: return null
        return boundSharedText(chosen)
    }

    private fun isTextPlain(mimeType: String?): Boolean {
        val base = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        return base == MIME_TYPE_TEXT_PLAIN
    }
}

/**
 * Bounds untrusted shared text to the message limits without splitting a
 * surrogate pair. The UTF-16 guard also keeps the result accepted by
 * [SynaRepository.sendMessage] for text made of a mix of astral and BMP
 * characters.
 */
private fun boundSharedText(raw: String): SharedText? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val output = StringBuilder(minOf(trimmed.length, MAX_SHARED_TEXT_SCALARS))
    var scalars = 0
    var bytes = 0
    var utf16Units = 0
    var index = 0
    while (index < trimmed.length) {
        val point = trimmed.codePointAt(index)
        val safePoint = if (point in 0xD800..0xDFFF) 0xFFFD else point
        val encodedSize = utf8Length(safePoint)
        val unitSize = Character.charCount(safePoint)
        if (scalars >= MAX_SHARED_TEXT_SCALARS ||
            bytes + encodedSize > MAX_SHARED_TEXT_BYTES ||
            utf16Units + unitSize > MAX_SHARED_TEXT_SCALARS
        ) {
            break
        }
        output.appendCodePoint(safePoint)
        scalars += 1
        bytes += encodedSize
        utf16Units += unitSize
        index += Character.charCount(point)
    }
    val bounded = output.toString().trim()
    if (bounded.isEmpty()) return null
    return SharedText(text = bounded, truncated = index < trimmed.length)
}

private fun utf8Length(codePoint: Int): Int = when {
    codePoint < 0x80 -> 1
    codePoint < 0x800 -> 2
    codePoint < 0x10000 -> 3
    else -> 4
}

/** Process-local inbox for a share received before or while Compose is ready. */
object ShareTargetInbox {
    private val _pending = MutableStateFlow<SharedPayload?>(null)

    val pending: StateFlow<SharedPayload?> = _pending.asStateFlow()

    fun offer(payload: SharedPayload) {
        _pending.value = payload
    }

    fun offer(sharedText: SharedText) {
        offer(SharedPayload.Text(sharedText))
    }

    fun discard() {
        _pending.value = null
    }
}

/**
 * Releases the persisted read grant taken for a shared attachment. The
 * transient grant that came with the intent needs no explicit release; it ends
 * with the activity task. Callers must not pass a payload that is still being
 * sent.
 */
fun releaseSharedAttachmentGrant(context: Context, payload: SharedPayload?) {
    val attachment = (payload as? SharedPayload.Attachment)?.attachment ?: return
    if (!attachment.persistedReadGrant) return
    runCatching {
        context.contentResolver.releasePersistableUriPermission(
            Uri.parse(attachment.uri),
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }
}

/** Whether a share can be addressed right now. */
enum class ShareReadiness { LOADING, READY, NEEDS_SETUP, UNAVAILABLE }

fun shareReadiness(snapshot: UiSnapshot): ShareReadiness = when {
    snapshot.phase == Phase.FATAL -> ShareReadiness.UNAVAILABLE
    snapshot.phase == Phase.LOADING -> ShareReadiness.LOADING
    snapshot.phase == Phase.READY &&
        snapshot.identityReady &&
        snapshot.serverReady &&
        snapshot.state.onboardingComplete -> ShareReadiness.READY
    else -> ShareReadiness.NEEDS_SETUP
}

/**
 * Visible contacts and joined groups from the current snapshot, sorted like the
 * forward picker. Hidden contacts and left groups are never share targets.
 */
fun shareTargets(state: PersistedState): List<ForwardTarget> = state.forwardTargets()

private sealed class ShareStatus {
    data class Sent(val name: String) : ShareStatus()
    data class Failed(val message: String) : ShareStatus()
}

/**
 * Keeps a repository message when it is useful, but always explains an
 * attachment failure clearly (a missing grant surfaces as a SecurityException
 * with no message).
 */
private fun shareFailureMessage(failure: Throwable, shared: SharedPayload): String {
    val detail = failure.message
        ?.trim()
        ?.take(300)
        ?.takeIf { it.isNotEmpty() }
    if (detail != null) return detail
    return when (shared) {
        is SharedPayload.Text -> "Could not send. Try again."
        is SharedPayload.Attachment -> "That file could not be read. Try sharing it again."
    }
}

/**
 * Bottom sheet that lets the user pick one conversation for shared text or one
 * shared attachment. Nothing is queued or sent automatically; a target
 * selection is the only send path. Closing or cancelling discards the pending
 * share and releases any persisted read grant.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareTargetSheet(
    snapshot: UiSnapshot,
    shared: SharedPayload,
    repository: SynaRepository,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val scope = rememberCoroutineScope()
    val readiness = shareReadiness(snapshot)
    var query by rememberSaveable { mutableStateOf("") }
    var sendingTarget by remember { mutableStateOf<ForwardTarget?>(null) }
    var status by remember { mutableStateOf<ShareStatus?>(null) }
    val unavailableReason = (shared as? SharedPayload.Attachment)
        ?.attachment
        ?.unavailableReason
        ?.takeIf { it.isNotBlank() }
    val busy = sendingTarget != null
    val sent = status is ShareStatus.Sent
    val locked = busy || sent
    val sendBlocked = unavailableReason != null
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { value ->
            value != SheetValue.Hidden ||
                (sendingTarget == null && status !is ShareStatus.Sent)
        },
    )
    val targets = remember(
        readiness,
        snapshot.state.serverIdHex,
        snapshot.state.contacts,
        snapshot.state.groups,
    ) {
        if (readiness == ShareReadiness.READY) shareTargets(snapshot.state) else emptyList()
    }
    val filtered = remember(query, targets) {
        val needle = query.trim()
        if (needle.isEmpty()) {
            targets
        } else {
            targets.filter { it.name.contains(needle, ignoreCase = true) }
        }
    }

    LaunchedEffect(shared) {
        query = ""
        sendingTarget = null
        status = null
    }

    fun send(target: ForwardTarget) {
        if (busy || sent || sendBlocked || readiness != ShareReadiness.READY) return
        sendingTarget = target
        status = null
        scope.launch {
            val expectedServerId = target.serverIdHex.ifBlank {
                snapshot.state.serverIdHex
            }
            val failure = runCatching {
                when (shared) {
                    is SharedPayload.Text -> if (target.isGroup) {
                        repository.sendGroupMessage(
                            target.conversationId,
                            shared.text.text,
                            expectedServerId = expectedServerId,
                        )
                    } else {
                        repository.sendMessage(
                            target.conversationId,
                            shared.text.text,
                            expectedServerId = expectedServerId,
                        )
                    }
                    is SharedPayload.Attachment -> {
                        // The repository reads the provider stream itself; Syna
                        // never copies the shared file into app storage here.
                        val uri = Uri.parse(shared.attachment.uri)
                        if (target.isGroup) {
                            repository.sendGroupAttachment(
                                target.conversationId,
                                uri,
                                expectedServerId = expectedServerId,
                            )
                        } else {
                            repository.sendAttachment(
                                target.conversationId,
                                uri,
                                expectedServerId = expectedServerId,
                            )
                        }
                    }
                }
            }.exceptionOrNull()
            // A newer share may have replaced this one while sending; that
            // share must not be dismissed by the older result.
            if (ShareTargetInbox.pending.value !== shared) return@launch
            sendingTarget = null
            if (failure == null) {
                status = ShareStatus.Sent(target.name)
                delay(1_200)
                if (ShareTargetInbox.pending.value === shared) onDismiss()
            } else {
                status = ShareStatus.Failed(shareFailureMessage(failure, shared))
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!locked) onDismiss() },
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics { if (!locked) onDismiss() }
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 22.dp),
        ) {
            Text(
                "Share to Syna",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            when (readiness) {
                ShareReadiness.READY -> ReadyShareContent(
                    shared = shared,
                    serverName = snapshot.state.serverName.ifBlank { "this server" },
                    targets = targets,
                    filtered = filtered,
                    query = query,
                    onQueryChange = { query = it },
                    sendingTarget = sendingTarget,
                    locked = locked,
                    sendBlocked = sendBlocked,
                    status = status,
                    onSelect = ::send,
                    onDismiss = onDismiss,
                )
                ShareReadiness.LOADING -> WaitingShareContent(
                    text = "Preparing Syna…",
                    body = "Your shared item will appear here once Syna is ready. Nothing is sent automatically.",
                    onDiscard = onDismiss,
                )
                ShareReadiness.NEEDS_SETUP -> WaitingShareContent(
                    text = "Finish setup first",
                    body = "Syna needs your identity and a connected server before it can send shared " +
                        "items. Nothing is sent automatically. Discard this item to continue setup.",
                    onDiscard = onDismiss,
                )
                ShareReadiness.UNAVAILABLE -> WaitingShareContent(
                    text = "Syna can't send right now",
                    body = "Local data could not be opened. This shared item was not sent.",
                    onDiscard = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun ReadyShareContent(
    shared: SharedPayload,
    serverName: String,
    targets: List<ForwardTarget>,
    filtered: List<ForwardTarget>,
    query: String,
    onQueryChange: (String) -> Unit,
    sendingTarget: ForwardTarget?,
    locked: Boolean,
    sendBlocked: Boolean,
    status: ShareStatus?,
    onSelect: (ForwardTarget) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Text(
        "Send on $serverName",
        style = MaterialTheme.typography.bodyMedium,
        color = visuals.mutedText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(12.dp))
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = visuals.raised,
        border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp)) {
            when (shared) {
                is SharedPayload.Text -> {
                    Text(
                        text = shared.text.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.text,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (shared.text.truncated) {
                        Spacer(Modifier.height(5.dp))
                        Text(
                            "Trimmed to fit Syna's message limit.",
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.mutedText,
                        )
                    }
                }
                is SharedPayload.Attachment -> {
                    val attachment = shared.attachment
                    Text(
                        text = ShareAttachmentRules.previewLabel(attachment),
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.text,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    attachment.sizeBytes?.takeIf { it >= 0 }?.let { size ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = formatSharedSize(size),
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.mutedText,
                        )
                    }
                    attachment.unavailableReason?.takeIf { it.isNotBlank() }?.let { reason ->
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.danger,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    if (targets.isNotEmpty()) {
        SynaField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "Search contacts and groups",
            semanticsLabel = "Search contacts and groups to share with",
        )
        Spacer(Modifier.height(6.dp))
    }
    when {
        targets.isEmpty() -> Text(
            "No contacts or groups yet. Add a contact or join a group first.",
            style = MaterialTheme.typography.bodySmall,
            color = visuals.mutedText,
        )
        filtered.isEmpty() -> Text(
            "No matching contacts or groups.",
            style = MaterialTheme.typography.bodySmall,
            color = visuals.mutedText,
        )
        else -> LazyColumn(
            modifier = Modifier.height((filtered.size.coerceAtMost(6) * 56 + 4).dp),
        ) {
            items(filtered, key = { it.conversationId }) { target ->
                ShareTargetRow(
                    target = target,
                    enabled = !locked && !sendBlocked,
                    sending = sendingTarget?.conversationId == target.conversationId,
                    onClick = { onSelect(target) },
                )
            }
        }
    }
    ShareStatusLine(status = status, sendingTargetName = sendingTarget?.name)
    Spacer(Modifier.height(4.dp))
    TextButton(
        onClick = onDismiss,
        enabled = !locked,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text("Cancel", color = visuals.mutedText)
    }
}

private fun formatSharedSize(bytes: Long): String {
    if (bytes < 1_024) return "$bytes B"
    val kilobytes = bytes / 1_024.0
    if (kilobytes < 1_024) return String.format(Locale.getDefault(), "%.0f KB", kilobytes)
    return String.format(Locale.getDefault(), "%.1f MB", kilobytes / 1_024.0)
}

@Composable
private fun ShareTargetRow(
    target: ForwardTarget,
    enabled: Boolean,
    sending: Boolean,
    onClick: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = "Share with ${target.name}",
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (target.isGroup) {
            GroupAvatar(
                name = target.name,
                seed = target.conversationId,
                size = 40.dp,
                avatarPath = target.avatarPath,
            )
        } else {
            InitialAvatar(
                name = target.name,
                seed = target.conversationId,
                size = 40.dp,
                avatarPath = target.avatarPath,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = target.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (target.isGroup) "Group" else "Contact",
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
            )
        }
        if (sending) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Send,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ShareStatusLine(status: ShareStatus?, sendingTargetName: String?) {
    val visuals = LocalSynaVisuals.current
    when (status) {
        is ShareStatus.Failed -> {
            Spacer(Modifier.height(6.dp))
            Text(
                text = status.message,
                style = MaterialTheme.typography.bodySmall,
                color = visuals.danger,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        is ShareStatus.Sent -> {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Sent to ${status.name}",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.accent,
            )
        }
        null -> if (sendingTargetName != null) {
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = "Sending to $sendingTargetName…",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
            }
        }
    }
}

@Composable
private fun WaitingShareContent(
    text: String,
    body: String,
    onDiscard: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Spacer(Modifier.height(10.dp))
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.headingSemantics(),
    )
    Spacer(Modifier.height(6.dp))
    Text(
        body,
        style = MaterialTheme.typography.bodyMedium,
        color = visuals.mutedText,
    )
    Spacer(Modifier.height(16.dp))
    TextButton(
        onClick = onDiscard,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text("Discard shared item", color = visuals.danger)
    }
}
