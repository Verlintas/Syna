package com.syna.app.ui.next.screens.group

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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.screens.chat.ChatComposer
import com.syna.app.ui.next.screens.chat.ChatEmptyState
import com.syna.app.ui.next.screens.chat.ChatLoadFailure
import com.syna.app.ui.next.screens.chat.ChatMessageItem
import com.syna.app.ui.next.screens.chat.ChatSearchHeader
import com.syna.app.ui.next.screens.chat.ChatSearchResults
import com.syna.app.ui.next.screens.chat.ChatTimeline
import com.syna.app.ui.next.screens.chat.DeleteMessageDialog
import com.syna.app.ui.next.screens.chat.JumpToLatestButton
import com.syna.app.ui.next.screens.chat.MessageActionsSheet
import com.syna.app.ui.next.screens.chat.MessageInfoSheet
import com.syna.app.ui.next.screens.chat.PinnedBanner
import com.syna.app.ui.next.screens.chat.PinnedMessagesSheet
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.ChatEmptyKind
import com.syna.app.ui.next.state.chat.ChatEmptyUi
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.ChatSearchHit
import com.syna.app.ui.next.state.chat.ChatTimelineItem
import com.syna.app.ui.next.state.chat.GroupActions
import com.syna.app.ui.next.state.chat.GroupUiState
import com.syna.app.ui.next.state.chat.searchChatMessages
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The group conversation screen.
 *
 * It shares the bubble kit, composer, search panel and message sheets with the
 * direct chat. The group-only additions are the membership strip, system-event
 * rows (built into the shared timeline) and the group info control surface.
 */
@Composable
fun GroupChatScreen(
    state: GroupUiState,
    actions: GroupActions = GroupActions(),
    modifier: Modifier = Modifier,
    wallpaper: com.syna.app.ui.next.state.chat.WallpaperUi =
        com.syna.app.ui.next.state.chat.WallpaperUi(),
    joinRequests: List<com.syna.app.data.GroupJoinRequest> = emptyList(),
) {
    val chat = state.chat
    val chatActions: ChatActions = actions.chat
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val colors = LocalSynaColors.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var searchOpen by remember(chat.search.open) { mutableStateOf(chat.search.open) }
    var searchQuery by remember(chat.search.query) { mutableStateOf(chat.search.query) }
    var highlightedId by remember { mutableStateOf<String?>(null) }
    var selectedMessage by remember { mutableStateOf<ChatMessageUi?>(null) }
    var infoOpen by remember { mutableStateOf(false) }
    var infoTab by remember { mutableIntStateOf(0) }
    var pinnedOpen by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<ChatMessageUi?>(null) }
    var infoTarget by remember { mutableStateOf<ChatMessageUi?>(null) }
    val nowMs = remember(state.groupId) { System.currentTimeMillis() }
    val timeline = remember(
        chat.messages,
        state.events,
        chat.unreadAfterMessageId,
        nowMs,
    ) {
        state.timeline(nowMs = nowMs)
    }
    val searchHits = remember(chat.messages, searchQuery) {
        searchChatMessages(chat.messages, searchQuery)
    }
    val pinnedMessages = remember(chat.messages, chat.pinned) {
        val ids = buildSet {
            chat.pinned?.let { add(it.messageId) }
            chat.messages.filter { it.pinned }.forEach { add(it.id) }
        }
        chat.messages.filter { it.id in ids }
    }
    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    var didInitialScroll by remember(state.groupId) { mutableStateOf(false) }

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

    fun openSearch() {
        searchOpen = true
        searchQuery = ""
        chatActions.onSearch()
    }

    fun closeSearch() {
        searchOpen = false
        chatActions.onSearchDismiss()
    }

    fun jumpTo(message: ChatMessageUi) {
        searchOpen = false
        highlightedId = message.id
        chatActions.onSearchHit(message.id)
    }

    fun openInfo(tab: Int) {
        infoTab = tab
        infoOpen = true
        actions.onOpenInfo()
    }

    BackHandler {
        if (searchOpen) closeSearch() else actions.onBack()
    }

    val empty = if (chat.isEmpty) {
        ChatEmptyUi(
            kind = if (state.permissions.isReadOnly || state.permissions.isEnded) {
                ChatEmptyKind.READ_ONLY
            } else {
                ChatEmptyKind.NEW_CONVERSATION
            },
            title = if (state.permissions.isReadOnly) {
                "This group is read-only"
            } else {
                "No messages in ${state.name}"
            },
            body = if (state.permissions.isReadOnly) {
                "You can read the history, but membership changes prevent new messages."
            } else {
                "Say hello, share a photo or start a voice note. Every member holds " +
                    "the group keys."
            },
            actionLabel = if (state.permissions.canSend) "Write a message" else null,
        )
    } else {
        null
    }
    val disabledReason = when {
        state.permissions.isEnded -> "This group ended when its last owner left."
        state.permissions.isReadOnly -> "You no longer have permission to post here."
        !state.permissions.canSend -> "Posting is turned off for this group."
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
                        chatActions.onSearchQueryChange(it)
                    },
                    onClose = { closeSearch() },
                    resultCount = if (searchQuery.isBlank()) null else searchHits.size,
                )
            } else {
                GroupChatHeader(
                    group = state,
                    chatActions = chatActions,
                    groupActions = actions,
                    onOpenInfo = { openInfo(0) },
                    onOpenMembers = { openInfo(0) },
                    onSearch = { openSearch() },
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
                        composer = chat.composer,
                        actions = chatActions,
                        modifier = Modifier
                            .widthIn(max = sizes.contentMaxWidth)
                            .fillMaxWidth(),
                        canAttach = chat.capabilities.canAttach && disabledReason == null,
                        canRecordVoice = chat.capabilities.canRecordVoice && disabledReason == null,
                        disabledReason = disabledReason,
                    )
                }
            }
        },
    ) { contentModifier ->
        Box(
            modifier = contentModifier.fillMaxSize(),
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
                            chat.message(hit.messageId)?.let { jumpTo(it) }
                        },
                        onClear = {
                            searchQuery = ""
                            chatActions.onSearchQueryChange("")
                        },
                        modifier = Modifier.weight(1f),
                    )
                } else if (state.loadError != null && chat.messages.isEmpty()) {
                    ChatLoadFailure(
                        message = state.loadError,
                        onRetry = actions.onRetry,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    if (chat.pinned != null) {
                        PinnedBanner(
                            pinned = chat.pinned,
                            onOpen = {
                                pinnedOpen = true
                                chatActions.onOpenPinned()
                            },
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        if (timeline.isEmpty() && empty != null) {
                            ChatEmptyState(
                                empty = empty,
                                onAction = { chatActions.onDraftChange("Hello") },
                            )
                        } else {
                            ChatTimeline(
                                items = timeline,
                                listState = listState,
                                isGroup = true,
                                typing = chat.typing,
                                highlightedMessageId = highlightedId,
                                contentPadding = PaddingValues(
                                    start = spacing.md,
                                    end = spacing.md,
                                    top = spacing.xs,
                                    bottom = spacing.lg,
                                ),
                                onLongPressMessage = { selectedMessage = it },
                                onToggleReaction = { message, emoji ->
                                    chatActions.onToggleReaction(message.id, emoji)
                                },
                                onRevealBurn = { chatActions.onRevealBurn(it.id) },
                                onOpenAttachment = { chatActions.onOpenAttachment(it) },
                                onOpenMedia = { chatActions.onOpenMedia(it) },
                                onDownload = { chatActions.onDownload(it) },
                                onRetry = { chatActions.onRetry(it) },
                                onCancelQueued = { chatActions.onCancelQueued(it) },
                            )
                        }
                        if (!atBottom && timeline.isNotEmpty()) {
                            JumpToLatestButton(
                                onClick = {
                                    scope.launch {
                                        listState.animateScrollToItem(timeline.lastIndex)
                                    }
                                    chatActions.onJumpToLatest()
                                },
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
        actions = chatActions,
        onDismiss = { selectedMessage = null },
        onRequestDelete = { message ->
            selectedMessage = null
            deleteTarget = message
        },
        onMessageInfo = { infoTarget = it },
    )
    GroupInfoSheet(
        visible = infoOpen,
        group = state,
        actions = actions,
        onDismiss = { infoOpen = false },
        initialTab = infoTab,
        joinRequests = joinRequests,
    )
    PinnedMessagesSheet(
        visible = pinnedOpen,
        messages = pinnedMessages,
        actions = chatActions,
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
        onConfirm = { deleteTarget?.let(chatActions.onDelete) },
    )
}
