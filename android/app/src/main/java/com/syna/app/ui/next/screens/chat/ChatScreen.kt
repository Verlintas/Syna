package com.syna.app.ui.next.screens.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.ChatEmptyKind
import com.syna.app.ui.next.state.chat.ChatEmptyUi
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.ChatSearchHit
import com.syna.app.ui.next.state.chat.ChatTimelineItem
import com.syna.app.ui.next.state.chat.ChatUiState
import com.syna.app.ui.next.state.chat.buildChatTimeline
import com.syna.app.ui.next.state.chat.searchChatMessages
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The direct conversation screen.
 *
 * The scaffold owns safe-area and IME insets once. Everything above and below
 * the timeline is a sibling of the scrolling list, so a pinned banner or a
 * composer can never be scrolled over by a long message. All overlays are local
 * presentation state and all conversation mutations go through [ChatActions].
 */
@Composable
fun ChatScreen(
    state: ChatUiState,
    actions: ChatActions = ChatActions(),
    modifier: Modifier = Modifier,
    wallpaper: com.syna.app.ui.next.state.chat.WallpaperUi =
        com.syna.app.ui.next.state.chat.WallpaperUi(),
    initialHighlightedMessageId: String? = null,
) {
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val colors = LocalSynaColors.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var searchOpen by remember(state.search.open) { mutableStateOf(state.search.open) }
    var searchQuery by remember(state.search.query) { mutableStateOf(state.search.query) }
    var highlightedId by remember(initialHighlightedMessageId) {
        mutableStateOf(initialHighlightedMessageId)
    }
    var selectedMessage by remember { mutableStateOf<ChatMessageUi?>(null) }
    var detailsOpen by remember { mutableStateOf(false) }
    var pinnedOpen by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ChatMessageUi?>(null) }
    var clearOpen by remember { mutableStateOf(false) }
    var blockOpen by remember { mutableStateOf(false) }
    var infoTarget by remember { mutableStateOf<ChatMessageUi?>(null) }
    val nowMs = remember(state.conversationId) { System.currentTimeMillis() }
    val timeline = remember(
        state.messages,
        state.systemEvents,
        state.unreadAfterMessageId,
        nowMs,
    ) {
        buildChatTimeline(
            messages = state.messages,
            systemEvents = state.systemEvents,
            unreadAfterMessageId = state.unreadAfterMessageId,
            nowMs = nowMs,
        )
    }
    val searchHits = remember(state.messages, searchQuery) {
        searchChatMessages(state.messages, searchQuery)
    }
    val pinnedMessages = remember(state.messages, state.pinned) {
        val pinnedIds = buildSet {
            state.pinned?.let { add(it.messageId) }
            state.messages.filter { it.pinned }.forEach { add(it.id) }
        }
        state.messages.filter { it.id in pinnedIds }
    }
    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    var didInitialScroll by remember(state.conversationId) { mutableStateOf(false) }

    LaunchedEffect(timeline.size) {
        if (timeline.isNotEmpty() && !didInitialScroll) {
            listState.scrollToItem(timeline.lastIndex)
            didInitialScroll = true
        } else if (timeline.isNotEmpty() && !listState.canScrollForward) {
            listState.animateScrollToItem(timeline.lastIndex)
        }
    }
    LaunchedEffect(highlightedId, timeline.size) {
        val id = highlightedId ?: return@LaunchedEffect
        val index = timeline.indexOfFirst {
            it is ChatTimelineItem.Message && it.message.id == id
        }
        if (index >= 0) listState.animateScrollToItem(index)
        delay(2_600)
        highlightedId = null
    }
    // MET-02: reaching the top of the loaded window asks the route for the next
    // older page, keyed by the oldest (time_bucket, message_id).
    LaunchedEffect(state.conversationId, state.hasMoreOlder, timeline.size, listState) {
        if (!state.hasMoreOlder) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index -> if (index <= 1) actions.onLoadOlder() }
    }

    fun openSearch() {
        searchOpen = true
        searchQuery = ""
        actions.onSearch()
    }

    fun closeSearch() {
        searchOpen = false
        actions.onSearchDismiss()
    }

    fun jumpToMessage(message: ChatMessageUi) {
        searchOpen = false
        highlightedId = message.id
        actions.onSearchHit(message.id)
    }

    BackHandler {
        if (searchOpen) closeSearch() else actions.onBack()
    }

    val empty = state.empty ?: if (state.isEmpty) {
        ChatEmptyUi(
            kind = ChatEmptyKind.NEW_CONVERSATION,
            title = "No messages yet",
            body = "Send the first message. This conversation is end-to-end encrypted.",
        )
    } else {
        null
    }
    val disabledReason = when {
        state.header.blocked -> "You blocked this contact. Unblock them to send messages."
        state.capabilities.isReadOnly || !state.capabilities.canSend ->
            "This conversation is read-only for you."

        else -> null
    }

    SynaScaffold(
        modifier = modifier,
        header = {
            if (searchOpen) {
                ChatSearchHeader(
                    query = searchQuery,
                    onQueryChange = {
                        searchQuery = it
                        actions.onSearchQueryChange(it)
                    },
                    onClose = { closeSearch() },
                    resultCount = if (searchQuery.isBlank()) null else searchHits.size,
                )
            } else {
                ChatHeader(
                    header = state.header,
                    typing = state.typing,
                    onBack = actions.onBack,
                    onSearch = { openSearch() },
                    onOpenMenu = {},
                    onOpenProfile = actions.onOpenProfile,
                    onStartCall = { video -> actions.onStartCall(video) },
                    onOpenInfo = { detailsOpen = true },
                )
            }
        },
        bottomBar = {
            if (!searchOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.sheet),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    ChatComposer(
                        composer = state.composer,
                        actions = actions,
                        modifier = Modifier
                            .widthIn(max = sizes.contentMaxWidth)
                            .fillMaxWidth(),
                        canAttach = state.capabilities.canAttach && disabledReason == null,
                        canRecordVoice = state.capabilities.canRecordVoice && disabledReason == null,
                        disabledReason = disabledReason,
                    )
                }
            }
        },
    ) { modifierContent ->
        Box(
            modifier = modifierContent.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (wallpaper.style != com.syna.app.ui.next.state.chat.WallpaperStyle.NONE) {
                com.syna.app.ui.next.screens.settings.WallpaperBackground(
                    wallpaper = wallpaper,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = sizes.contentMaxWidth)
                    .fillMaxWidth(),
            ) {
                if (searchOpen) {
                    ChatSearchResults(
                        hits = searchHits,
                        query = searchQuery,
                        onSelect = { hit: ChatSearchHit ->
                            val message = state.message(hit.messageId)
                            if (message != null) jumpToMessage(message)
                        },
                        onClear = {
                            searchQuery = ""
                            actions.onSearchQueryChange("")
                        },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    if (state.pinned != null) {
                        PinnedBanner(
                            pinned = state.pinned,
                            onOpen = {
                                pinnedOpen = true
                                actions.onOpenPinned()
                            },
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        if (timeline.isEmpty() && empty != null) {
                            ChatEmptyState(
                                empty = empty,
                                onAction = { actions.onDraftChange("Hello") },
                            )
                        } else {
                            ChatTimeline(
                                items = timeline,
                                listState = listState,
                                isGroup = false,
                                typing = state.typing,
                                highlightedMessageId = highlightedId,
                                contentPadding = PaddingValues(
                                    start = spacing.md,
                                    end = spacing.md,
                                    top = spacing.xs,
                                    bottom = spacing.lg,
                                ),
                                onLongPressMessage = { selectedMessage = it },
                                onToggleReaction = { message, emoji ->
                                    actions.onToggleReaction(message.id, emoji)
                                },
                                onRevealBurn = { actions.onRevealBurn(it.id) },
                                onOpenAttachment = { actions.onOpenAttachment(it) },
                                onOpenMedia = { actions.onOpenMedia(it) },
                                onDownload = { actions.onDownload(it) },
                                onRetry = { actions.onRetry(it) },
                                onCancelQueued = { actions.onCancelQueued(it) },
                            )
                        }
                        if (!atBottom && timeline.isNotEmpty()) {
                            JumpToLatestButton(
                                onClick = {
                                    scope.launch {
                                        listState.animateScrollToItem(timeline.lastIndex)
                                    }
                                    actions.onJumpToLatest()
                                },
                                unreadCount = 0,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = spacing.lg, bottom = spacing.lg),
                            )
                        }
                    }
                }
            }
        }
    }

    MessageActionsSheet(
        visible = selectedMessage != null,
        message = selectedMessage,
        actions = actions,
        onDismiss = { selectedMessage = null },
        onRequestDelete = { message ->
            selectedMessage = null
            deleteTarget = message
        },
        onMessageInfo = { message -> infoTarget = message },
    )
    ChatDetailsSheet(
        visible = detailsOpen,
        state = state,
        actions = actions,
        onDismiss = { detailsOpen = false },
        onOpenMedia = { actions.onOpenMediaGallery() },
        onRequestClear = { clearOpen = true },
        onRequestBlock = { blockOpen = true },
    )
    PinnedMessagesSheet(
        visible = pinnedOpen,
        messages = pinnedMessages,
        actions = actions,
        onDismiss = { pinnedOpen = false },
        onJump = { message ->
            pinnedOpen = false
            highlightedId = message.id
        },
    )
    MessageInfoSheet(
        visible = infoTarget != null,
        message = infoTarget,
        onDismiss = { infoTarget = null },
    )
    DeleteMessageDialog(
        visible = deleteTarget != null,
        onDismiss = { deleteTarget = null },
        onConfirm = { deleteTarget?.let(actions.onDelete) },
    )
    ClearChatDialog(
        visible = clearOpen,
        onDismiss = { clearOpen = false },
        onConfirm = actions.onClearChat,
    )
    BlockContactDialog(
        visible = blockOpen,
        blocked = state.header.blocked,
        onDismiss = { blockOpen = false },
        onConfirm = actions.onToggleBlock,
    )
}
