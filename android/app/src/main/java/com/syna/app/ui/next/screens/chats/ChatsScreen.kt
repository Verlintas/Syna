package com.syna.app.ui.next.screens.chats

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.PersonSearch
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassCircularProgress
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassSearchField
import com.syna.app.ui.next.controls.GlassSegmentedControl
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.screens.home.HomeSectionLabel
import com.syna.app.ui.next.screens.home.PreviewThemeFrame
import com.syna.app.ui.next.screens.home.ScreenFootnote
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.screens.home.TokenOrnament
import com.syna.app.ui.next.state.home.ChatFilter
import com.syna.app.ui.next.state.home.ChatRowAction
import com.syna.app.ui.next.state.home.ChatsCallbacks
import com.syna.app.ui.next.state.home.ChatsEmptyReason
import com.syna.app.ui.next.state.home.ChatsScreenState
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.state.home.ServerUi
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance

/**
 * Chats destination.
 *
 * State is external and all actions are callbacks, so the screen has no
 * repository dependency. The header, search, filters, row states, archived
 * disclosure and empty/error surfaces are all built from the new kit.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatsScreen(
    state: ChatsScreenState,
    callbacks: ChatsCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var newConversationOpen by rememberSaveable { mutableStateOf(false) }
    var actionChatId by rememberSaveable { mutableStateOf<String?>(null) }
    val actionChat = state.chats.firstOrNull { it.id == actionChatId }
    val layoutDirection = LocalLayoutDirection.current
    val spacing = LocalSynaSpacing.current
    // Placement follows the shared state duration; reduced motion removes the
    // placement animation so a reorder snaps to its final position.
    val reducedMotion = LocalSynaReducedMotion.current

    SynaWithViewport(modifier = modifier) { viewport ->
        SynaScaffold(
            header = {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    ChatsHeader(
                        state = state,
                        callbacks = callbacks,
                        onNewConversation = {
                            callbacks.onCompose()
                            newConversationOpen = true
                        },
                        modifier = Modifier.widthIn(max = viewport.contentMaxWidth),
                        gutter = viewport.gutter,
                    )
                }
            },
            content = { scaffoldModifier ->
                Box(
                    modifier = scaffoldModifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    AnimatedContent(
                        targetState = state.server.id,
                        modifier = Modifier
                            .widthIn(max = viewport.contentMaxWidth)
                            .fillMaxSize(),
                        transitionSpec = {
                            if (reducedMotion) {
                                fadeIn(snap()) togetherWith fadeOut(snap())
                            } else {
                                fadeIn(tween(SynaMotion.StateMs)) togetherWith
                                    fadeOut(tween(SynaMotion.StateMs))
                            }
                        },
                        label = "syna-server-list",
                    ) { serverId ->
                        key(serverId) {
                        LazyColumn(
                            modifier = Modifier
                                .widthIn(max = viewport.contentMaxWidth)
                                .fillMaxSize()
                                .imePadding(),
                            contentPadding = PaddingValues(
                                start = viewport.gutter + contentPadding.calculateStartPadding(layoutDirection),
                                end = viewport.gutter + contentPadding.calculateEndPadding(layoutDirection),
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding() + spacing.giant + spacing.xxl,
                            ),
                        ) {
                            item(key = "search") {
                                ChatsSearchRow(
                                    query = state.query,
                                    onQueryChange = callbacks.onQueryChange,
                                    onSearch = callbacks.onOpenSearch,
                                    onNewConversation = {
                                        callbacks.onCompose()
                                        newConversationOpen = true
                                    },
                                )
                            }
                            item(key = "filters") {
                                GlassSegmentedControl(
                                    options = ChatFilter.entries,
                                    selected = state.filter,
                                    onSelect = callbacks.onFilterChange,
                                    label = { it.label },
                                    modifier = Modifier.padding(top = LocalSynaSpacing.current.sm),
                                )
                            }

                            when {
                                state.loading -> item(key = "loading") {
                                    ChatsLoadingRow()
                                }

                                state.error != null -> item(key = "error") {
                                    ChatsEmptyPanel(
                                        reason = ChatsEmptyReason.ERROR,
                                        query = state.query,
                                        server = state.server,
                                        onNewConversation = {
                                            callbacks.onCompose()
                                            newConversationOpen = true
                                        },
                                        onNewGroup = callbacks.onNewGroup,
                                        onFindContacts = callbacks.onAddContact,
                                        onClearSearch = { callbacks.onQueryChange("") },
                                        onRetry = callbacks.onRetry,
                                        onShowAll = { callbacks.onFilterChange(ChatFilter.ALL) },
                                        modifier = Modifier.padding(top = LocalSynaSpacing.current.xxl),
                                    )
                                }

                                state.chats.isEmpty() -> item(key = "empty") {
                                    ChatsEmptyPanel(
                                        reason = ChatsEmptyReason.NO_CONVERSATIONS,
                                        query = state.query,
                                        server = state.server,
                                        onNewConversation = {
                                            callbacks.onCompose()
                                            newConversationOpen = true
                                        },
                                        onNewGroup = callbacks.onNewGroup,
                                        onFindContacts = callbacks.onAddContact,
                                        onClearSearch = { callbacks.onQueryChange("") },
                                        onRetry = callbacks.onRetry,
                                        onShowAll = { callbacks.onFilterChange(ChatFilter.ALL) },
                                        modifier = Modifier.padding(top = LocalSynaSpacing.current.xxl),
                                    )
                                }

                                state.visibleChats().isEmpty() -> {
                                    item(key = "filtered-empty") {
                                        ChatsEmptyPanel(
                                            reason = state.emptyReason,
                                            query = state.query,
                                            server = state.server,
                                            onNewConversation = {
                                                callbacks.onCompose()
                                                newConversationOpen = true
                                            },
                                            onNewGroup = callbacks.onNewGroup,
                                            onFindContacts = callbacks.onAddContact,
                                            onClearSearch = { callbacks.onQueryChange("") },
                                            onRetry = callbacks.onRetry,
                                            onShowAll = { callbacks.onFilterChange(ChatFilter.ALL) },
                                            modifier = Modifier.padding(top = LocalSynaSpacing.current.xxl),
                                        )
                                    }
                                }

                                else -> {
                                    val pinned = state.pinnedChats
                                    val unpinned = state.unpinnedChats
                                    if (pinned.isNotEmpty()) {
                                        items(pinned, key = { "pinned-${it.id}" }) { chat ->
                                            ChatRow(
                                                chat = chat,
                                                onClick = { callbacks.onOpenChat(chat.id) },
                                                onLongClick = { actionChatId = chat.id },
                                                modifier = Modifier.animateItem(
                                                    fadeInSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                                                    placementSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                                                    fadeOutSpec = if (reducedMotion) snap() else tween(SynaMotion.StateMs),
                                                ),
                                            )
                                        }
                                    }
                                    if (unpinned.isNotEmpty()) {
                                        items(unpinned, key = { "chat-${it.id}" }) { chat ->
                                            ChatRow(
                                                chat = chat,
                                                onClick = { callbacks.onOpenChat(chat.id) },
                                                onLongClick = { actionChatId = chat.id },
                                                modifier = Modifier.animateItem(
                                                    fadeInSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                                                    placementSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                                                    fadeOutSpec = if (reducedMotion) snap() else tween(SynaMotion.StateMs),
                                                ),
                                            )
                                        }
                                    }
                                    item(key = "archived-row") {
                                        ArchivedChatRow(
                                            count = state.archivedChats.size,
                                            expanded = state.showArchived,
                                            onClick = callbacks.onToggleArchived,
                                            modifier = Modifier.padding(top = LocalSynaSpacing.current.sm),
                                        )
                                    }
                                    if (state.showArchived && state.archivedChats.isNotEmpty()) {
                                        val archived = state.visibleArchived()
                                        items(archived, key = { "archived-${it.id}" }) { chat ->
                                            ChatRow(
                                                chat = chat,
                                                onClick = { callbacks.onOpenArchived(chat.id) },
                                                onLongClick = { actionChatId = chat.id },
                                                showDivider = false,
                                                modifier = Modifier.animateItem(
                                                    fadeInSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                                                    placementSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                                                    fadeOutSpec = if (reducedMotion) snap() else tween(SynaMotion.StateMs),
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            },
        )
    }

    NewConversationSheet(
        visible = newConversationOpen,
        onDismiss = { newConversationOpen = false },
        recentChats = state.chats.filter { !it.archived },
        onNewChat = callbacks.onNewChat,
        onNewGroup = callbacks.onNewGroup,
        onAddContact = callbacks.onAddContact,
        onOpenChat = callbacks.onOpenChat,
    )

    ChatActionSheet(
        chat = actionChat,
        onDismiss = { actionChatId = null },
        onAction = callbacks.onChatAction,
    )
}

@Composable
private fun ChatsSearchRow(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onNewConversation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        GlassSearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = if (largeText) "Search" else "Search conversations",
            onSearch = onSearch,
            modifier = Modifier.weight(1f),
        )
        GlassIconButton(
            icon = Icons.Rounded.AddComment,
            contentDescription = "New conversation",
            onClick = onNewConversation,
            size = sizes.controlMedium,
            iconSize = sizes.iconMd,
            tone = SynaIconTone.ACCENT,
        )
    }
}

@Composable
private fun ChatsLoadingRow() {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg, vertical = spacing.xxl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        GlassCircularProgress(
            progress = null,
            size = 28.dp,
            strokeWidth = 2.dp,
            contentDescription = "Loading conversations",
        )
        Column {
            Text(
                text = "Syncing conversations",
                style = type.label,
                color = colors.ink,
            )
            Text(
                text = "New messages appear as soon as the server answers.",
                style = type.bodySmall,
                color = colors.inkSecondary,
            )
        }
    }
}

/**
 * A single empty surface covers every reason. The illustration is the same
 * token ornament; the copy and actions are chosen from the derived reason, so
 * an empty search can never look like an empty server.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatsEmptyPanel(
    reason: ChatsEmptyReason,
    query: String,
    server: ServerUi,
    onNewConversation: () -> Unit,
    onNewGroup: () -> Unit,
    onFindContacts: () -> Unit,
    onClearSearch: () -> Unit,
    onRetry: () -> Unit,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f
    val title = when (reason) {
        ChatsEmptyReason.NO_CONVERSATIONS -> "A quiet server"
        ChatsEmptyReason.NO_SEARCH_MATCHES -> "No conversations match"
        ChatsEmptyReason.NO_UNREAD -> if (largeText) "All caught up" else "You are all caught up"
        ChatsEmptyReason.NO_GROUPS -> "No groups yet"
        ChatsEmptyReason.ERROR -> "Chats could not load"
    }
    val body = when (reason) {
        ChatsEmptyReason.NO_CONVERSATIONS ->
            "This server has no conversations yet. Start a direct message or ask someone for their Syna ID."
        ChatsEmptyReason.NO_SEARCH_MATCHES ->
            "Nothing in this server matches “${query.trim()}”. Try a display name or a word from the last message."
        ChatsEmptyReason.NO_UNREAD -> if (largeText) {
            "No unread conversations."
        } else {
            "Every conversation has been read. New unread messages will collect here."
        }
        ChatsEmptyReason.NO_GROUPS ->
            "Groups keep several people in one encrypted conversation. Create the first one."
        ChatsEmptyReason.ERROR ->
            "This server did not answer, so the conversation list is unavailable. Check the connection and try again."
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // A decorative mark must not push the only recovery action below the
        // fold at 320dp/200%. At that scale the words carry the state and the
        // ornament is dropped entirely; otherwise it is capped so it can never
        // take more than a fraction of a compact viewport.
        if (!largeText) {
            if (server.id.isNotBlank()) {
                ServerGlyph(
                    name = server.name,
                    size = 96.dp,
                    health = server.health,
                    selected = true,
                    avatarPath = server.avatarPath,
                )
            } else {
                TokenOrnament(modifier = Modifier.size(96.dp), compact = true)
            }
        }
        Text(
            text = title,
            style = if (largeText) type.title else type.heading,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = if (largeText) spacing.sm else spacing.lg)
                .semantics { heading() },
        )
        Text(
            text = body,
            style = if (largeText) type.bodySmall else type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = spacing.sm)
                .widthIn(max = 360.dp),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            when (reason) {
                ChatsEmptyReason.NO_CONVERSATIONS, ChatsEmptyReason.ERROR -> {
                    if (reason == ChatsEmptyReason.ERROR) {
                        GlassButton(
                            text = "Try again",
                            onClick = onRetry,
                            leadingIcon = Icons.Rounded.Refresh,
                        )
                    }
                    GlassButton(
                        text = "New conversation",
                        onClick = onNewConversation,
                        variant = if (reason == ChatsEmptyReason.ERROR) {
                            SynaButtonVariant.SECONDARY
                        } else {
                            SynaButtonVariant.PRIMARY
                        },
                        leadingIcon = Icons.Rounded.AddComment,
                        size = SynaButtonSize.SMALL,
                    )
                    GlassButton(
                        text = "Find contacts",
                        onClick = onFindContacts,
                        variant = SynaButtonVariant.GHOST,
                        leadingIcon = Icons.Rounded.PersonSearch,
                        size = SynaButtonSize.SMALL,
                    )
                }

                ChatsEmptyReason.NO_SEARCH_MATCHES -> {
                    GlassButton(
                        text = "Clear search",
                        onClick = onClearSearch,
                        variant = SynaButtonVariant.SECONDARY,
                        leadingIcon = Icons.Rounded.SearchOff,
                        size = SynaButtonSize.SMALL,
                    )
                    GlassButton(
                        text = "New conversation",
                        onClick = onNewConversation,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.SMALL,
                    )
                }

                ChatsEmptyReason.NO_UNREAD -> {
                    GlassButton(
                        text = "Show all conversations",
                        onClick = onShowAll,
                        variant = SynaButtonVariant.SECONDARY,
                        leadingIcon = Icons.Rounded.ChatBubbleOutline,
                        size = SynaButtonSize.SMALL,
                    )
                }

                ChatsEmptyReason.NO_GROUPS -> {
                    GlassButton(
                        text = "New group",
                        onClick = onNewGroup,
                        variant = SynaButtonVariant.PRIMARY,
                        leadingIcon = Icons.Rounded.GroupAdd,
                        size = SynaButtonSize.SMALL,
                    )
                    GlassButton(
                        text = "Show all conversations",
                        onClick = onShowAll,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.SMALL,
                    )
                }
            }
        }
    }
}

/** Review host: holds the mock list locally but exercises the real callback contract. */
@Composable
fun ChatsPreviewHost(
    state: ChatsScreenState = HomeFixtures.chatsDefault,
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean = false,
    fontScale: Float? = null,
) {
    var current by remember(state) { mutableStateOf(state) }
    val toast = rememberGlassToastState()

    fun applyChat(
        chatId: String,
        message: String,
        transform: (com.syna.app.ui.next.state.home.ChatSummary) -> com.syna.app.ui.next.state.home.ChatSummary,
    ) {
        current = current.copy(
            chats = current.chats.map { chat ->
                if (chat.id == chatId) transform(chat) else chat
            },
        )
        toast.show(message)
    }

    val callbacks = ChatsCallbacks(
        onQueryChange = { current = current.copy(query = it) },
        onFilterChange = { current = current.copy(filter = it) },
        onServerSelect = { serverId ->
            val server = current.allServers.firstOrNull { it.id == serverId }
            if (server != null) {
                current = current.copy(
                    server = server,
                    chats = HomeFixtures.chatsFor(server).chats,
                    query = "",
                    filter = ChatFilter.ALL,
                    showArchived = false,
                )
                toast.show("Switched to ${server.name}")
            }
        },
        onOpenChat = { chatId ->
            val title = current.chats.firstOrNull { it.id == chatId }?.title ?: "conversation"
            toast.show("Open $title", supporting = "Chat surfaces arrive in milestone 3.")
        },
        onOpenArchived = { chatId ->
            val title = current.chats.firstOrNull { it.id == chatId }?.title ?: "conversation"
            toast.show("Open archived $title")
        },
        onOpenSearch = { toast.show("Full search", supporting = "Search screen is in this milestone.") },
        onCompose = {},
        onNewChat = { toast.show("New direct message") },
        onNewGroup = { toast.show("New group") },
        onAddContact = { toast.show("Add a contact") },
        onRetry = {
            current = current.copy(
                error = null,
                loading = false,
                chats = HomeFixtures.chatsFor(current.server).chats,
            )
            toast.show("Conversations reloaded")
        },
        onMarkAllRead = {
            current = current.copy(
                chats = current.chats.map { it.copy(unreadCount = 0) },
                server = current.server.copy(unread = 0),
            )
            toast.show("All conversations marked read")
        },
        onToggleArchived = { current = current.copy(showArchived = !current.showArchived) },
        onChatAction = { chatId, action ->
            when (action) {
                ChatRowAction.PIN -> applyChat(chatId, "Pinned") { it.copy(pinned = true) }
                ChatRowAction.UNPIN -> applyChat(chatId, "Unpinned") { it.copy(pinned = false) }
                ChatRowAction.MUTE -> applyChat(chatId, "Muted") { it.copy(muted = true) }
                ChatRowAction.UNMUTE -> applyChat(chatId, "Unmuted") { it.copy(muted = false) }
                ChatRowAction.MARK_READ -> applyChat(chatId, "Marked read") { it.copy(unreadCount = 0) }
                ChatRowAction.ARCHIVE -> applyChat(chatId, "Archived") {
                    it.copy(archived = true, pinned = false)
                }
                ChatRowAction.UNARCHIVE -> applyChat(chatId, "Unarchived") { it.copy(archived = false) }
                ChatRowAction.DELETE -> {
                    current = current.copy(chats = current.chats.filterNot { it.id == chatId })
                    toast.show("Conversation deleted")
                }
            }
        },
        onOpenSettings = { toast.show("Settings") },
        onOpenServerSettings = { toast.show("Server settings") },
    )

    PreviewThemeFrame(
        appearance = appearance,
        accent = accent,
        reducedMotion = reducedMotion,
        fontScale = fontScale,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ChatsScreen(state = current, callbacks = callbacks)
            GlassToastHost(
                state = toast,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding(),
            )
        }
    }
}

@Preview(name = "Chats · 360dp", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun ChatsPreview() {
    ChatsPreviewHost()
}

@Preview(name = "Chats · 320dp · 200% type", widthDp = 320, heightDp = 760, showBackground = true)
@Composable
private fun ChatsCompactLargeTypePreview() {
    ChatsPreviewHost(fontScale = 2f)
}

@Preview(name = "Chats · paper + ember", widthDp = 412, heightDp = 860, showBackground = true)
@Composable
private fun ChatsPaperPreview() {
    ChatsPreviewHost(
        appearance = SynaAppearance.PURE_PAPER,
        accent = SynaAccent.EMBER,
    )
}

@Preview(name = "Chats · empty server", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun ChatsEmptyPreview() {
    ChatsPreviewHost(state = HomeFixtures.emptyChats())
}

@Preview(name = "Chats · load error", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun ChatsErrorPreview() {
    ChatsPreviewHost(state = HomeFixtures.chatsError)
}

@Preview(name = "Chats · archived open", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun ChatsArchivedPreview() {
    ChatsPreviewHost(state = HomeFixtures.chatsArchivedOpen)
}
