package com.syna.app.ui.next.state.chat

import androidx.compose.runtime.Immutable

/**
 * The complete visual contract for one conversation.
 *
 * The screen owns ephemeral overlays (a menu being open, a sheet dragging), but
 * never owns conversation truth. Drafts, reply targets, pending attachments,
 * reactions, transfer states and delivery states all live here so milestone 4
 * can wire a single state holder and the existing repository without rewriting
 * the composables.
 */

@Immutable
data class ChatHeaderUi(
    val title: String,
    val initials: String,
    val subtitle: String,
    val presence: ChatPresence = ChatPresence.OFFLINE,
    val isGroup: Boolean = false,
    val memberCount: Int = 0,
    val verified: Boolean = false,
    val encrypted: Boolean = true,
    val muted: Boolean = false,
    val blocked: Boolean = false,
    val avatarSeed: Int = 0,
    val avatarPath: String? = null,
    val canCall: Boolean = false,
    val canVideo: Boolean = false,
)

@Immutable
data class PinnedBannerUi(
    val messageId: String,
    val senderName: String,
    val preview: String,
    val pinnedCount: Int = 1,
    val pinnedBy: String? = null,
)

@Immutable
data class TypingUi(
    val names: List<String> = emptyList(),
) {
    val isTyping: Boolean get() = names.isNotEmpty()

    val label: String
        get() = when (names.size) {
            0 -> ""
            1 -> "${names[0]} is typing"
            2 -> "${names[0]} and ${names[1]} are typing"
            else -> "${names.size} people are typing"
        }
}

enum class AttachmentOption {
    PHOTO,
    CAMERA,
    FILE,
    AUDIO,
    CONTACT,
}

@Immutable
data class PendingAttachmentUi(
    val id: String,
    val name: String,
    val mime: String,
    val bytes: Long,
    val option: AttachmentOption,
    val progress: Float = 1f,
    val failed: Boolean = false,
) {
    val isUploading: Boolean get() = !failed && progress < 1f
}

@Immutable
data class ReplyTargetUi(
    val messageId: String,
    val senderName: String,
    val preview: String,
    val outgoing: Boolean = false,
)

@Immutable
data class EditTargetUi(
    val messageId: String,
    val originalText: String,
)

@Immutable
data class VoiceRecordingUi(
    val elapsedMs: Long,
    val amplitudes: List<Float> = emptyList(),
    val locked: Boolean = false,
    val cancelArmed: Boolean = false,
)

@Immutable
data class ComposerUiState(
    val draft: String = "",
    val reply: ReplyTargetUi? = null,
    val edit: EditTargetUi? = null,
    val pending: List<PendingAttachmentUi> = emptyList(),
    val recording: VoiceRecordingUi? = null,
    val burnAfterReadMs: Long = 0L,
    val hint: String = "Message",
    val disabledReason: String? = null,
    val maxLength: Int = 4_000,
) {
    val canSend: Boolean
        get() = disabledReason == null &&
            recording == null &&
            (draft.isNotBlank() || pending.any { !it.isUploading && !it.failed })

    val isReplying: Boolean get() = reply != null
    val isEditing: Boolean get() = edit != null
    val hasPending: Boolean get() = pending.isNotEmpty()
    val isRecording: Boolean get() = recording != null
}

@Immutable
data class ChatSearchUiState(
    val open: Boolean = false,
    val query: String = "",
    val activeMessageId: String? = null,
)

enum class ChatEmptyKind {
    NEW_CONVERSATION,
    SEARCH_EMPTY,
    LOAD_FAILED,
    READ_ONLY,
}

@Immutable
data class ChatEmptyUi(
    val kind: ChatEmptyKind,
    val title: String,
    val body: String,
    val actionLabel: String? = null,
)

/**
 * What the conversation permits. A read-only group and a blocked contact are
 * different states even though both disable the composer.
 */
@Immutable
data class ChatCapabilities(
    val canSend: Boolean = true,
    val canAttach: Boolean = true,
    val canRecordVoice: Boolean = true,
    val canReact: Boolean = true,
    val canEdit: Boolean = true,
    val canDelete: Boolean = true,
    val canPin: Boolean = true,
    val canSearch: Boolean = true,
    val canCall: Boolean = true,
    val canVideo: Boolean = true,
    val canMute: Boolean = true,
    val canArchive: Boolean = true,
    val canBlock: Boolean = true,
    val canClear: Boolean = true,
    val canExport: Boolean = false,
    val canSetBurn: Boolean = true,
    val isReadOnly: Boolean = false,
    val isArchived: Boolean = false,
)

@Immutable
data class ChatUiState(
    val conversationId: String,
    val kind: ChatKind,
    val header: ChatHeaderUi,
    val messages: List<ChatMessageUi> = emptyList(),
    val systemEvents: List<ChatSystemEventUi> = emptyList(),
    val pinned: PinnedBannerUi? = null,
    val typing: TypingUi = TypingUi(),
    val composer: ComposerUiState = ComposerUiState(),
    val search: ChatSearchUiState = ChatSearchUiState(),
    val burnAfterReadMs: Long = 0L,
    val unreadAfterMessageId: String? = null,
    val capabilities: ChatCapabilities = ChatCapabilities(),
    val empty: ChatEmptyUi? = null,
    /** True when older rows exist beyond the loaded conversation window. */
    val hasMoreOlder: Boolean = false,
) {
    val isEmpty: Boolean get() = messages.isEmpty() && systemEvents.isEmpty()

    val lastMessage: ChatMessageUi? get() = messages.maxByOrNull { it.timestampMs }

    fun message(id: String): ChatMessageUi? = messages.firstOrNull { it.id == id }

    fun withDraft(draft: String): ChatUiState =
        copy(composer = composer.copy(draft = draft.take(composer.maxLength)))

    fun withReply(target: ReplyTargetUi?): ChatUiState =
        copy(composer = composer.copy(reply = target, edit = null))

    fun withSearch(open: Boolean, query: String = search.query): ChatUiState =
        copy(search = search.copy(open = open, query = query))
}

/**
 * Every user intention the chat surface can produce.
 *
 * Callbacks do not mutate [ChatUiState]; the integration layer does. The mock
 * screen wraps these actions in a local state holder so the previews are still
 * interactive, but wiring a repository only replaces that holder.
 */
@Immutable
data class ChatActions(
    val onBack: () -> Unit = {},
    val onOpenProfile: () -> Unit = {},
    val onOpenInfo: () -> Unit = {},
    val onStartCall: (video: Boolean) -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onToggleArchive: () -> Unit = {},
    val onToggleBlock: () -> Unit = {},
    val onSearch: () -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onSearchDismiss: () -> Unit = {},
    val onSearchHit: (String) -> Unit = {},
    val onDraftChange: (String) -> Unit = {},
    val onSend: (String, ReplyTargetUi?, EditTargetUi?) -> Unit = { _, _, _ -> },
    val onTyping: () -> Unit = {},
    val onReply: (ChatMessageUi) -> Unit = {},
    val onReplyDismiss: () -> Unit = {},
    val onEdit: (ChatMessageUi) -> Unit = {},
    val onCancelEdit: () -> Unit = {},
    val onDelete: (ChatMessageUi) -> Unit = {},
    val onCopy: (ChatMessageUi) -> Unit = {},
    val onForward: (ChatMessageUi) -> Unit = {},
    val onPin: (ChatMessageUi) -> Unit = {},
    val onUnpin: (String) -> Unit = {},
    val onToggleReaction: (messageId: String, emoji: String) -> Unit = { _, _ -> },
    val onRevealBurn: (String) -> Unit = {},
    val onDownload: (ChatMessageUi) -> Unit = {},
    val onOpenAttachment: (ChatMessageUi) -> Unit = {},
    val onOpenMedia: (ChatMessageUi) -> Unit = {},
    val onOpenMediaGallery: () -> Unit = {},
    val onRetry: (ChatMessageUi) -> Unit = {},
    val onCancelQueued: (ChatMessageUi) -> Unit = {},
    val onAttach: (AttachmentOption) -> Unit = {},
    val onRemovePending: (String) -> Unit = {},
    val onVoiceStart: () -> Unit = {},
    val onVoiceLock: () -> Unit = {},
    val onVoiceCancel: () -> Unit = {},
    val onVoiceSend: (durationMs: Long) -> Unit = {},
    val onJumpToLatest: () -> Unit = {},
    val onOpenPinned: () -> Unit = {},
    /** Load one older page of the open conversation, by (bucket, message id). */
    val onLoadOlder: () -> Unit = {},
    val onSetBurnAfterRead: (Long) -> Unit = {},
    val onClearChat: () -> Unit = {},
    val onExportChat: () -> Unit = {},
)
