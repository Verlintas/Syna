package com.syna.app.ui.next.screens.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.state.chat.AttachmentOption
import com.syna.app.ui.next.state.chat.AttachmentTransfer
import com.syna.app.ui.next.state.chat.BurnUi
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.ChatEmptyKind
import com.syna.app.ui.next.state.chat.ChatEmptyUi
import com.syna.app.ui.next.state.chat.ChatFixtures
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.ChatUiState
import com.syna.app.ui.next.state.chat.DeliveryState
import com.syna.app.ui.next.state.chat.EditTargetUi
import com.syna.app.ui.next.state.chat.MessageContent
import com.syna.app.ui.next.state.chat.PendingAttachmentUi
import com.syna.app.ui.next.state.chat.ReactionUi
import com.syna.app.ui.next.state.chat.ReplySnippet
import com.syna.app.ui.next.state.chat.ReplyTargetUi
import com.syna.app.ui.next.state.chat.buildChatTimeline
import com.syna.app.ui.next.state.chat.previewForMessage
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Interactive review fixture for the direct chat. The screen still receives an
 * immutable [ChatUiState] and a [ChatActions] bundle; this wrapper only replaces
 * the repository with a local reducer so draft, send, reply, edit, reactions and
 * transfer states can be reviewed without a server.
 */
@Composable
fun DemoChatScreen(initial: ChatUiState = ChatFixtures.directChat()) {
    var state by remember { mutableStateOf(initial) }
    val scope = rememberCoroutineScope()
    val actions = ChatActions(
        onDraftChange = { state = state.withDraft(it) },
        onSend = { text, reply, edit ->
            state = state.demoSend(text, reply, edit)
        },
        onTyping = {},
        onReply = { message ->
            state = state.withReply(
                ReplyTargetUi(
                    messageId = message.id,
                    senderName = if (message.outgoing) "You" else message.senderName,
                    preview = previewForMessage(message),
                    outgoing = message.outgoing,
                ),
            )
        },
        onReplyDismiss = { state = state.withReply(null) },
        onEdit = { message ->
            val text = (message.content as? MessageContent.Text)?.text.orEmpty()
            state = state.copy(
                composer = state.composer.copy(
                    draft = text,
                    reply = null,
                    edit = EditTargetUi(message.id, text),
                ),
            )
        },
        onCancelEdit = {
            state = state.copy(
                composer = state.composer.copy(edit = null, draft = ""),
            )
        },
        onDelete = { message ->
            state = state.copy(
                messages = state.messages.filterNot { it.id == message.id },
                composer = state.composer.copy(edit = null),
            )
        },
        onToggleReaction = { id, emoji -> state = state.demoReaction(id, emoji) },
        onRevealBurn = { id -> state = state.demoRevealBurn(id) },
        onPin = { message ->
            val pinnedMessage = message.copy(pinned = true)
            state = state.copy(
                messages = state.messages.map {
                    if (it.id == message.id) pinnedMessage else it
                },
                pinned = com.syna.app.ui.next.state.chat.PinnedBannerUi(
                    messageId = message.id,
                    senderName = if (message.outgoing) "You" else message.senderName,
                    preview = previewForMessage(message),
                    pinnedCount = 1,
                    pinnedBy = "You",
                ),
            )
        },
        onUnpin = { id ->
            state = state.copy(
                messages = state.messages.map {
                    if (it.id == id) it.copy(pinned = false) else it
                },
                pinned = state.pinned?.takeUnless { it.messageId == id },
            )
        },
        onDownload = { message ->
            state = state.demoTransfer(message.id, AttachmentTransfer.DOWNLOADING, 0.25f)
            scope.launch {
                delay(650)
                state = state.demoTransfer(message.id, AttachmentTransfer.DOWNLOADING, 0.72f)
                delay(650)
                state = state.demoTransfer(message.id, AttachmentTransfer.READY, 1f)
            }
        },
        onRetry = { message ->
            state = state.demoDelivery(message.id, DeliveryState.SENDING)
            scope.launch {
                delay(900)
                state = state.demoDelivery(message.id, DeliveryState.SENT)
            }
        },
        onCancelQueued = { message ->
            state = state.copy(messages = state.messages.filterNot { it.id == message.id })
        },
        onAttach = { option ->
            val pending = PendingAttachmentUi(
                id = "pending-${System.nanoTime()}",
                name = when (option) {
                    AttachmentOption.PHOTO, AttachmentOption.CAMERA -> "new-photo.jpg"
                    AttachmentOption.FILE -> "notes.txt"
                    AttachmentOption.AUDIO -> "voice-note.m4a"
                    AttachmentOption.CONTACT -> "contact.vcf"
                },
                mime = when (option) {
                    AttachmentOption.PHOTO, AttachmentOption.CAMERA -> "image/jpeg"
                    AttachmentOption.FILE -> "text/plain"
                    AttachmentOption.AUDIO -> "audio/mp4"
                    AttachmentOption.CONTACT -> "text/vcard"
                },
                bytes = 1_240_000L,
                option = option,
                progress = 0.2f,
            )
            state = state.copy(
                composer = state.composer.copy(pending = state.composer.pending + pending),
            )
            scope.launch {
                delay(500)
                state = state.copy(
                    composer = state.composer.copy(
                        pending = state.composer.pending.map {
                            if (it.id == pending.id) it.copy(progress = 0.68f) else it
                        },
                    ),
                )
                delay(700)
                state = state.copy(
                    composer = state.composer.copy(
                        pending = state.composer.pending.map {
                            if (it.id == pending.id) it.copy(progress = 1f) else it
                        },
                    ),
                )
            }
        },
        onRemovePending = { id ->
            state = state.copy(
                composer = state.composer.copy(
                    pending = state.composer.pending.filterNot { it.id == id },
                ),
            )
        },
        onVoiceSend = { duration ->
            val now = System.currentTimeMillis()
            state = state.copy(
                messages = state.messages + ChatMessageUi(
                    id = "voice-${now}",
                    senderId = "self",
                    senderName = "You",
                    senderInitials = "YO",
                    outgoing = true,
                    timestampMs = now,
                    content = MessageContent.Voice(
                        durationMs = duration,
                        waveform = List(28) { index -> 0.3f + (index * 17 % 61) / 100f },
                    ),
                    delivery = DeliveryState.SENDING,
                ),
                composer = state.composer.copy(draft = "", reply = null, edit = null),
            )
            scope.launch {
                delay(1000)
                state = state.demoDelivery("voice-$now", DeliveryState.SENT)
            }
        },
        onSearch = { state = state.withSearch(true, "") },
        onSearchQueryChange = { query ->
            state = state.copy(search = state.search.copy(query = query))
        },
        onSearchDismiss = { state = state.withSearch(false) },
        onSearchHit = { state = state.withSearch(false) },
        onSetBurnAfterRead = { policy ->
            state = state.copy(
                burnAfterReadMs = policy,
                composer = state.composer.copy(burnAfterReadMs = policy),
            )
        },
        onToggleMute = {
            state = state.copy(header = state.header.copy(muted = !state.header.muted))
        },
        onToggleArchive = {
            state = state.copy(
                capabilities = state.capabilities.copy(
                    isArchived = !state.capabilities.isArchived,
                ),
            )
        },
        onToggleBlock = {
            val blocked = !state.header.blocked
            state = state.copy(
                header = state.header.copy(blocked = blocked),
                capabilities = state.capabilities.copy(canSend = !blocked),
            )
        },
        onClearChat = {
            state = state.copy(
                messages = emptyList(),
                systemEvents = emptyList(),
                pinned = null,
                empty = ChatEmptyUi(
                    kind = ChatEmptyKind.NEW_CONVERSATION,
                    title = "No messages yet",
                    body = "This conversation is end-to-end encrypted. Send the first message.",
                ),
            )
        },
    )
    ChatScreen(state = state, actions = actions)
}

private fun ChatUiState.demoSend(
    text: String,
    reply: ReplyTargetUi?,
    edit: EditTargetUi?,
): ChatUiState {
    val now = System.currentTimeMillis()
    if (edit != null) {
        return copy(
            messages = messages.map { message ->
                if (message.id != edit.messageId) {
                    message
                } else {
                    message.copy(
                        content = MessageContent.Text(text),
                        editedAtMs = now,
                    )
                }
            },
            composer = composer.copy(draft = "", edit = null),
        )
    }
    if (text.isBlank()) return this
    val replySnippet = reply?.let {
        ReplySnippet(
            messageId = it.messageId,
            senderName = it.senderName,
            preview = it.preview,
            outgoing = it.outgoing,
        )
    }
    val message = ChatMessageUi(
        id = "local-$now",
        senderId = "self",
        senderName = "You",
        senderInitials = "YO",
        outgoing = true,
        timestampMs = now,
        content = MessageContent.Text(text),
        delivery = DeliveryState.SENDING,
        reply = replySnippet,
        burn = composer.burnAfterReadMs.takeIf { it > 0L }?.let {
            BurnUi(afterReadMs = it, remainingMs = it, revealed = true)
        },
    )
    return copy(
        messages = messages + message,
        composer = composer.copy(draft = "", reply = null, edit = null),
    )
}

private fun ChatUiState.demoReaction(id: String, emoji: String): ChatUiState = copy(
    messages = messages.map { message ->
        if (message.id != id) return@map message
        val existing = message.reactions.firstOrNull { it.emoji == emoji }
        val reactions = when {
            existing == null -> message.reactions + ReactionUi(emoji, 1, selfReacted = true)
            existing.selfReacted && existing.count <= 1 ->
                message.reactions.filterNot { it.emoji == emoji }
            existing.selfReacted -> message.reactions.map {
                if (it.emoji == emoji) it.copy(count = it.count - 1, selfReacted = false) else it
            }
            else -> message.reactions.map {
                if (it.emoji == emoji) it.copy(count = it.count + 1, selfReacted = true) else it
            }
        }
        message.copy(reactions = reactions)
    },
)

private fun ChatUiState.demoRevealBurn(id: String): ChatUiState = copy(
    messages = messages.map { message ->
        if (message.id != id || message.burn == null) {
            message
        } else {
            message.copy(
                burn = message.burn.copy(revealed = true, remainingMs = message.burn.afterReadMs),
            )
        }
    },
)

private fun ChatUiState.demoTransfer(
    id: String,
    state: AttachmentTransfer,
    progress: Float,
): ChatUiState = copy(
    messages = messages.map { message ->
        if (message.id == id) {
            message.copy(transfer = state, transferProgress = progress)
        } else {
            message
        }
    },
)

private fun ChatUiState.demoDelivery(id: String, delivery: DeliveryState): ChatUiState = copy(
    messages = messages.map { message ->
        if (message.id == id) message.copy(delivery = delivery) else message
    },
)

@Preview(name = "Chat · deep grey · 412", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun ChatPreviewDark() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        DemoChatScreen()
    }
}

@Preview(name = "Chat · paper · 320 · 200%", widthDp = 320, heightDp = 880, fontScale = 2f, showBackground = true)
@Composable
private fun ChatPreviewPaperLargeText() {
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.AURORA) {
        DemoChatScreen()
    }
}

@Preview(name = "Chat · nebula · reduced motion", widthDp = 360, heightDp = 860, showBackground = true)
@Composable
private fun ChatPreviewReducedMotion() {
    SynaTheme(
        appearance = SynaAppearance.NEBULA_EMBER,
        accent = SynaAccent.EMBER,
        reducedMotion = true,
    ) {
        DemoChatScreen()
    }
}

@Preview(name = "Chat · empty", widthDp = 360, heightDp = 780, showBackground = true)
@Composable
private fun ChatEmptyPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.MONO) {
        ChatScreen(state = ChatFixtures.emptyDirectChat())
    }
}

@Preview(name = "Chat · search results", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun ChatSearchPreview() {
    val state = ChatFixtures.directChat().withSearch(open = true, query = "rota")
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        ChatScreen(state = state)
    }
}

@Preview(name = "Chat · composer states · 360 · 200%", widthDp = 360, heightDp = 780, fontScale = 2f, showBackground = true)
@Composable
private fun ComposerStatesPreview() {
    val state = ChatFixtures.longBurnChat()
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.EMBER) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(com.syna.app.ui.next.theme.LocalSynaColors.current.canvas),
        ) {
            Box(modifier = Modifier.weight(1f))
            ChatComposer(
                composer = state.composer,
                actions = ChatActions(),
            )
        }
    }
}

@Preview(name = "Composer · recording · 360 · 200%", widthDp = 360, heightDp = 780, fontScale = 2f, showBackground = true)
@Composable
private fun ComposerRecordingPreview() {
    val composer = com.syna.app.ui.next.state.chat.ComposerUiState(
        hint = "Message Mara",
        draft = "Following up on the checklist",
        reply = com.syna.app.ui.next.state.chat.ReplyTargetUi(
            messageId = "direct-07",
            senderName = "Mara Voss",
            preview = "rotation-runbook-final.pdf · Signed copy for the archive.",
        ),
        pending = listOf(
            PendingAttachmentUi(
                id = "pending-preview",
                name = "new-photo.jpg",
                mime = "image/jpeg",
                bytes = 1_240_000L,
                option = AttachmentOption.PHOTO,
                progress = 0.68f,
            ),
        ),
        recording = com.syna.app.ui.next.state.chat.VoiceRecordingUi(
            elapsedMs = 18_400L,
            amplitudes = List(32) { index -> 0.25f + (index * 13 % 57) / 100f },
            locked = false,
        ),
    )
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(com.syna.app.ui.next.theme.LocalSynaColors.current.canvas),
        ) {
            Box(modifier = Modifier.weight(1f))
            ChatComposer(composer = composer, actions = ChatActions())
        }
    }
}

@Preview(name = "Chat · bubbles · 320 · 200%", widthDp = 320, heightDp = 1_200, fontScale = 2f, showBackground = true)
@Composable
private fun BubbleShowcasePreview() {
    val state = ChatFixtures.directChat()
    val items = remember(state.messages) {
        buildChatTimeline(
            messages = state.messages.filter { it.id in setOf("direct-05", "direct-06", "direct-07", "direct-08", "direct-09", "direct-10", "direct-11", "direct-12", "direct-13") },
            nowMs = System.currentTimeMillis(),
        )
    }
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        ChatTimeline(
            items = items,
            listState = rememberLazyListState(),
            contentPadding = PaddingValues(LocalSynaSpacing.current.md),
        )
    }
}

@Preview(name = "Group chat · 412", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun GroupChatPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        com.syna.app.ui.next.screens.group.GroupChatScreen(state = ChatFixtures.groupChat())
    }
}

@Preview(name = "Group chat · paper · 320 · 200%", widthDp = 320, heightDp = 900, fontScale = 2f, showBackground = true)
@Composable
private fun GroupChatPaperLargePreview() {
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.AURORA) {
        com.syna.app.ui.next.screens.group.GroupChatScreen(state = ChatFixtures.groupChat())
    }
}
