package com.syna.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBackIos
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.syna.app.SynaApplication
import com.syna.app.data.ChatMessage
import com.syna.app.data.CreatedGroupInvite
import com.syna.app.data.GroupInviteOptions
import com.syna.app.data.GroupInviteSummary
import com.syna.app.data.GroupJoinRequest
import com.syna.app.data.GroupJoinRequestAction
import com.syna.app.data.GroupMemberRecord
import com.syna.app.data.GroupOwnerTransferPolicy
import com.syna.app.data.GroupPermissions
import com.syna.app.data.GroupSystemEvent
import com.syna.app.data.groupJoinRequestActionForStatus
import com.syna.app.data.groupJoinRequestCanDecide
import com.syna.app.data.groupJoinRequestStatusLabel
import com.syna.app.data.GroupTimelineItem
import com.syna.app.data.MessageStatus
import com.syna.app.data.ReactionChip
import com.syna.app.data.ReplyTo
import com.syna.app.data.StoredGroup
import com.syna.app.data.SynaRepository
import com.syna.app.data.UiSnapshot
import com.syna.app.data.asReplyTo
import com.syna.app.data.canPinMessage
import com.syna.app.data.contactFor
import com.syna.app.data.displayNameFor
import com.syna.app.data.editedMarker
import com.syna.app.data.forwardTargets
import com.syna.app.data.groupEventsFor
import com.syna.app.data.groupSystemEventText
import com.syna.app.data.groupTimeline
import com.syna.app.data.isEditableOnThisDevice
import com.syna.app.data.isExpired
import com.syna.app.data.isForwardable
import com.syna.app.data.isMutedNow
import com.syna.app.data.ApiException
import com.syna.app.data.MUTE_UNTIL_ALWAYS
import com.syna.app.data.shortSynaId
import com.syna.app.data.pinnedMessageIdsFor
import com.syna.app.data.quotedSenderId
import com.syna.app.data.reactionChipsFor
import com.syna.app.data.reactionTargetRef
import com.syna.app.data.replyPreviewFor
import com.syna.app.data.replySenderNameFor
import com.syna.app.data.resolvePinnedMessages
import com.syna.app.data.visibleContacts
import com.syna.app.data.groupFor
import com.syna.app.data.messagesFor
import com.syna.core.synaIdHuman
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
fun GroupChatScreen(
    snapshot: UiSnapshot,
    groupIdHex: String,
    onBack: () -> Unit,
    onSend: (String, ReplyTo?) -> Unit,
    onRetry: (String) -> Unit,
    onCancelQueued: (String) -> Unit,
    onMarkRead: () -> Unit,
    onMarkUnread: () -> Unit,
    onDeleteMessage: (String) -> Unit,
    onEditMessage: (String, String) -> Unit,
    onAddMember: suspend (String) -> Unit,
    onRemoveMember: suspend (String) -> Unit,
    onSetMemberRole: suspend (String, String) -> Unit,
    onTransferOwner: suspend (String) -> Unit,
    onAcceptOwnership: suspend () -> Unit,
    onLeaveGroup: suspend (String) -> Unit,
    onClearChat: () -> Unit,
    onRepairMls: suspend () -> Unit,
    onRepairOwnedGroup: suspend () -> Unit,
    onRename: suspend (String) -> Unit,
    onUpdateAvatar: suspend (Uri) -> Unit,
    onClearAvatar: suspend () -> Unit,
    onSetMuteDuration: (Int?) -> Unit,
    onSetArchived: (Boolean) -> Unit,
    onSetDisappearing: (Long) -> Unit,
    onSetBurnAfterRead: (Long) -> Unit,
    onBurnVisible: (Set<String>) -> Unit,
    onSweepExpired: () -> Unit,
    onDismissMessage: () -> Unit,
    onSendAttachment: (Uri, ReplyTo?) -> Unit,
    onDownloadAttachment: (String) -> Unit,
    onSendVoice: (String, Long, ReplyTo?) -> Unit,
    onDraftChange: (String) -> Unit,
    onForward: (String, String) -> Unit,
    onToggleReaction: (String, String) -> Unit,
    onTogglePinnedMessage: (String) -> Unit,
    onUnpinMessage: (String) -> Unit,
    repository: SynaRepository? = null,
) {
    val state = snapshot.state
    val group = state.groupFor(groupIdHex)
    val context = LocalContext.current
    val forwardRepository = repository
        ?: (context.applicationContext as? SynaApplication)?.repository
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    if (group == null) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Group unavailable",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.headingSemantics(),
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onBack) { Text("Back") }
            }
        }
        return
    }
    val messages = remember(state.messages, groupIdHex) { state.messagesFor(groupIdHex) }
    val groupEvents = remember(state.groupEventsByGroup, groupIdHex) {
        state.groupEventsFor(groupIdHex)
    }
    var infoOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var searchOpen by remember(groupIdHex) { mutableStateOf(false) }
    var searchQuery by remember(groupIdHex) { mutableStateOf("") }
    var searchMissNotice by remember(groupIdHex) { mutableStateOf<String?>(null) }
    var highlightedMessageId by remember(groupIdHex) { mutableStateOf<String?>(null) }
    var pendingScrollMessageId by remember(groupIdHex) { mutableStateOf<String?>(null) }
    var pendingJumpFromPins by remember(groupIdHex) { mutableStateOf(false) }
    var pinnedOpen by remember(groupIdHex) { mutableStateOf(false) }
    var pinnedMissMessageId by remember(groupIdHex) { mutableStateOf<String?>(null) }
    val pinnedIdSet = remember(state.pinnedMessageIdsByConversation, groupIdHex) {
        state.pinnedMessageIdsFor(groupIdHex).toSet()
    }
    val pinnedMessages = remember(
        state.messages,
        state.pinnedMessageIdsByConversation,
        groupIdHex,
    ) {
        state.resolvePinnedMessages(groupIdHex)
    }
    var showVoiceRecorder by remember { mutableStateOf(false) }
    var replyTo by remember(groupIdHex) { mutableStateOf<ChatMessage?>(null) }
    var actionMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var infoTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var deleteTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var forwardSource by remember { mutableStateOf<ChatMessage?>(null) }
    val storedDraft = state.draftsByPeer[groupIdHex].orEmpty()
    var composerText by remember(groupIdHex) { mutableStateOf(storedDraft) }
    val listState = rememberLazyListState()
    // Persist drafts after the user pauses, never on every keystroke. The
    // stored value is a key so a late publish cannot leave a stale draft.
    LaunchedEffect(groupIdHex, storedDraft, composerText) {
        if (composerText == storedDraft) return@LaunchedEffect
        delay(300)
        onDraftChange(composerText)
    }
    val selfId = snapshot.identityHex
    val actorRole = GroupPermissions.roleOf(group.members, selfId)
    val isOwner = actorRole == GroupPermissions.OWNER
    val burnMs = state.burnAfterReadByPeer[groupIdHex] ?: 0L
    val attachmentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val reply = replyTo?.asReplyTo(groupIdHex, selfId)
            replyTo = null
            composerText = ""
            onDraftChange("")
            onSendAttachment(uri, reply)
        }
    }
    val closeSearch = {
        focusManager.clearFocus()
        searchOpen = false
        searchQuery = ""
        searchMissNotice = null
    }

    BackHandler {
        when {
            pinnedOpen -> pinnedOpen = false
            searchOpen -> closeSearch()
            infoOpen -> infoOpen = false
            else -> {
                if (composerText != storedDraft) onDraftChange(composerText)
                onBack()
            }
        }
    }
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            info.totalItemsCount == 0 ||
                info.visibleItemsInfo.lastOrNull()?.index == info.totalItemsCount - 1
        }
    }
    LaunchedEffect(groupIdHex) {
        replyTo = null
    }
    LaunchedEffect(groupIdHex, messages.size, atBottom) {
        if (atBottom) onMarkRead()
    }

    val rows = remember(state, messages, groupEvents) {
        buildGroupRows(messages, groupEvents) { event ->
            state.groupSystemEventText(
                event = event,
                selfIdHex = snapshot.identityHex,
                selfName = snapshot.identityName,
            )
        }
    }
    val showScrollToBottom by remember(rows) {
        derivedStateOf {
            shouldShowJumpToLatest(
                totalRows = rows.size,
                lastVisibleIndex =
                    listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
            )
        }
    }
    val searchResults = remember(
        messages,
        searchQuery,
        state.contacts,
        state.groups,
        snapshot.identityName,
    ) {
        groupSearchResults(
            messages = messages,
            query = searchQuery,
            senderNameFor = { senderId ->
                groupSenderDisplayName(
                    senderIdHex = senderId,
                    selfIdHex = snapshot.identityHex,
                    selfName = snapshot.identityName,
                    contactNameFor = { id ->
                        if (state.contactFor(id) != null) {
                            state.displayNameFor(id)
                        } else {
                            null
                        }
                    },
                )
            },
        )
    }
    LaunchedEffect(rows.size, rows.lastOrNull()?.key) {
        if (
            rows.isNotEmpty() &&
            pendingScrollMessageId == null &&
            highlightedMessageId == null
        ) {
            listState.animateScrollToItem(rows.lastIndex)
        }
    }
    // Jump to the selected search hit, ring-highlight it briefly, then remove
    // the ring. If the match vanished between showing results and selecting
    // one, say so instead of silently leaving the list where it was.
    LaunchedEffect(pendingScrollMessageId) {
        val messageId = pendingScrollMessageId ?: return@LaunchedEffect
        val targetIndex = rows.indexOfFirst {
            it is GroupRow.Message && it.message.id == messageId
        }
        if (targetIndex < 0) {
            pendingScrollMessageId = null
            highlightedMessageId = null
            if (pendingJumpFromPins) {
                pinnedMissMessageId = messageId
                searchMissNotice = null
            } else {
                searchMissNotice = "That message is no longer in this group. It may have been " +
                    "deleted or expired."
            }
            pendingJumpFromPins = false
            return@LaunchedEffect
        }
        searchMissNotice = null
        pinnedMissMessageId = null
        highlightedMessageId = null
        listState.animateScrollToItem(targetIndex)
        highlightedMessageId = messageId
        delay(1800)
        if (highlightedMessageId == messageId) {
            highlightedMessageId = null
        }
        pendingScrollMessageId = null
        pendingJumpFromPins = false
    }

    val reducedMotion = isReducedMotion()
    AnimatedContent(
        targetState = infoOpen,
        transitionSpec = {
            if (reducedMotion) {
                fadeIn(tween(SynaMotion.QUICK_MS)) togetherWith
                    fadeOut(tween(SynaMotion.QUICK_MS))
            } else if (targetState) {
                (fadeIn(tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard)) +
                    slideInHorizontally(
                        tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Decelerate),
                    ) { it / 10 }) togetherWith
                    (fadeOut(tween(SynaMotion.QUICK_MS)) +
                        slideOutHorizontally(tween(SynaMotion.STANDARD_MS)) { -it / 14 })
            } else {
                (fadeIn(tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard)) +
                    slideInHorizontally(
                        tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Decelerate),
                    ) { -it / 14 }) togetherWith
                    (fadeOut(tween(SynaMotion.QUICK_MS)) +
                        slideOutHorizontally(tween(SynaMotion.STANDARD_MS)) { it / 10 })
            }
        },
        label = "group-info-route",
    ) { showInfo ->
    if (showInfo) {
        GroupInfoScreen(
            snapshot = snapshot,
            group = group,
            messages = messages,
            isOwner = isOwner,
            actorRole = actorRole,
            onBack = { infoOpen = false },
            onAddMember = onAddMember,
            onRemoveMember = onRemoveMember,
            onSetMemberRole = onSetMemberRole,
            onTransferOwner = onTransferOwner,
            onAcceptOwnership = onAcceptOwnership,
            onLeaveGroup = { onLeaveGroup(groupIdHex) },
            onClearChat = onClearChat,
            onRepairMls = onRepairMls,
            onRepairOwnedGroup = onRepairOwnedGroup,
            onRename = onRename,
            onUpdateAvatar = onUpdateAvatar,
            onClearAvatar = onClearAvatar,
            mutedUntil = state.mutedUntilByPeer[groupIdHex]
                ?: if (groupIdHex in state.mutedPeerIds) MUTE_UNTIL_ALWAYS else 0L,
            onSetMuteDuration = onSetMuteDuration,
            archived = groupIdHex in state.archivedPeerIds,
            onSetArchived = onSetArchived,
            disappearingMs = state.disappearingByPeer[groupIdHex] ?: 0L,
            burnMs = burnMs,
            onSetDisappearing = onSetDisappearing,
            onSetBurnAfterRead = onSetBurnAfterRead,
            onDownloadAttachment = onDownloadAttachment,
            repository = forwardRepository,
        )
    } else {
        LaunchedEffect(listState, rows) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
                .distinctUntilChanged()
                .collect { indices ->
                    onBurnVisible(
                        indices.mapNotNull { index ->
                            val message = (rows.getOrNull(index) as? GroupRow.Message)?.message
                            message?.id?.takeUnless {
                                message.burnAfterReadMs > 0 && message.expiresAt == 0L
                            }
                        }.toSet(),
                    )
                }
        }
        DisposableEffect(Unit) {
            onDispose { onBurnVisible(emptySet()) }
        }
        LaunchedEffect(groupIdHex) {
            while (true) {
                delay(700)
                onSweepExpired()
            }
        }
        Box(modifier = Modifier.fillMaxSize()) {
            WallpaperBackground(
                wallpaper = state.settings.wallpaper,
                customPath = state.settings.wallpaperPath,
                modifier = Modifier.fillMaxSize(),
            ) {
                PatternBackdrop(
                    pattern = state.settings.pattern,
                    tint = if (LocalSynaVisuals.current.dark) Color.White else Color.Black,
                    alphaScale = 0.9f,
                )
            }
            Column(modifier = Modifier.fillMaxSize().imePadding()) {
                GroupHeader(
                    group = group,
                    serverName = snapshot.state.serverName,
                    serverIdHex = snapshot.state.serverIdHex,
                    connected = snapshot.connected,
                    pinCount = pinnedMessages.size,
                    menuOpen = menuOpen,
                    onMenuChange = { menuOpen = it },
                    onBack = { if (searchOpen) closeSearch() else onBack() },
                    searchOpen = searchOpen,
                    onSearch = {
                        if (searchOpen) {
                            closeSearch()
                        } else {
                            searchMissNotice = null
                            searchOpen = true
                        }
                    },
                    onPinned = {
                        closeSearch()
                        pinnedMissMessageId = null
                        pinnedOpen = true
                    },
                    onInfo = {
                        closeSearch()
                        infoOpen = true
                    },
                    onMarkUnread = onMarkUnread,
                )
                pinnedMessages.firstOrNull()?.let { newestPinned ->
                    PinnedMessageBanner(
                        count = pinnedMessages.size,
                        senderName = state.replySenderNameFor(
                            newestPinned.quotedSenderId(groupIdHex, selfId),
                            selfId,
                            snapshot.identityName,
                        ),
                        snippet = replyPreviewFor(newestPinned),
                        onClick = {
                            closeSearch()
                            pinnedMissMessageId = null
                            pinnedOpen = true
                        },
                    )
                }
                val banner = snapshot.error ?: snapshot.notice
                if (banner != null) {
                    InlineNotice(
                        text = banner,
                        action = "Dismiss",
                        onAction = onDismissMessage,
                        tone = if (snapshot.error != null) NoticeTone.ERROR else NoticeTone.NEUTRAL,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                    )
                }
                searchMissNotice?.let { notice ->
                    InlineNotice(
                        text = notice,
                        action = "Dismiss",
                        onAction = { searchMissNotice = null },
                        tone = NoticeTone.WARNING,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                    )
                }
                pinnedMissMessageId?.let { messageId ->
                    InlineNotice(
                        text = "That pinned message is no longer in this group. It may have been " +
                            "deleted or expired.",
                        action = "Unpin",
                        onAction = {
                            pinnedMissMessageId = null
                            onUnpinMessage(messageId)
                        },
                        tone = NoticeTone.WARNING,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                    )
                }
                if (searchOpen) {
                    GroupInChatSearchPanel(
                        query = searchQuery,
                        results = searchResults,
                        onQueryChange = { searchQuery = it },
                        onSelect = { result ->
                            // Close the panel so the matched bubble and its
                            // surrounding context are fully visible.
                            searchOpen = false
                            searchQuery = ""
                            searchMissNotice = null
                            pendingScrollMessageId = result.messageId
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                if (messages.isEmpty() && groupEvents.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        GroupAvatar(group.name, group.groupIdHex, 78.dp, ring = LocalSynaVisuals.current.accent.copy(alpha = 0.75f), avatarPath = group.avatarPath)
                        Spacer(Modifier.height(14.dp))
                        Text(group.name, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (group.isEnded) {
                                "Group ended"
                            } else {
                                "${group.members.size} members · end-to-end encrypted"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalSynaVisuals.current.mutedText,
                            modifier = if (group.isEnded) {
                                Modifier.politeLiveRegion()
                            } else {
                                Modifier
                            },
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (group.isEnded) {
                                "The last member left. History stays on this device, but this " +
                                    "group can no longer send or receive messages."
                            } else {
                                "Send the first message to this group."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = LocalSynaVisuals.current.mutedText,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(rows, key = { _, row -> row.key }) { _, row ->
                            Box(modifier = Modifier.animateItem()) {
                            when (row) {
                                is GroupRow.Stamp -> GroupStamp(row.timestamp)
                                is GroupRow.System -> GroupSystemRow(row.label)
                                is GroupRow.Message -> {
                                    val senderId = row.message.senderIdHex.orEmpty()
                                    GroupBubble(
                                        message = row.message,
                                        serverId = state.serverIdHex,
                                        senderName = state.displayNameFor(senderId),
                                        senderAvatarPath = if (senderId == snapshot.identityHex) {
                                            snapshot.identityAvatarPath
                                        } else {
                                            state.contactFor(senderId)?.avatarPath.orEmpty()
                                        },
                                        replySenderName = row.message.replyToSenderIdHex
                                            ?.takeIf { row.message.replyToPreview != null }
                                            ?.let {
                                                state.replySenderNameFor(
                                                    it,
                                                    snapshot.identityHex,
                                                    snapshot.identityName,
                                                )
                                            },
                                        showStatus = row.showStatus,
                                        highlighted = row.message.id == highlightedMessageId,
                                        reactions = state.reactionChipsFor(
                                            row.message,
                                            snapshot.identityHex,
                                        ),
                                        onToggleReaction = { emoji ->
                                            row.message.reactionTargetRef()?.let { target ->
                                                onToggleReaction(target, emoji)
                                            }
                                        },
                                        onRetry = onRetry,
                                        onCancelQueued = onCancelQueued,
                                        onDownload = onDownloadAttachment,
                                        onRevealBurn = { onBurnVisible(setOf(it.id)) },
                                        onLongPress = { actionMessage = it },
                                    )
                                }
                            }
                            }
                        }
                    }
                }
                if (snapshot.busy) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .a11yLabel(snapshot.busyLabel ?: "In progress")
                            .politeLiveRegion(),
                        color = LocalSynaVisuals.current.accent,
                        trackColor = Color.Transparent,
                    )
                }
                if (group.isReadOnly) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = LocalSynaVisuals.current.raised,
                        border = BorderStroke(1.dp, LocalSynaVisuals.current.outline),
                    ) {
                        Text(
                            groupReadOnlyBanner(group).orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalSynaVisuals.current.mutedText,
                            modifier = Modifier
                                .padding(14.dp)
                                .politeLiveRegion(),
                        )
                    }
                } else if (!group.mlsEnabled) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = LocalSynaVisuals.current.raised,
                        border = BorderStroke(1.dp, LocalSynaVisuals.current.outline),
                    ) {
                        Text(
                            "Setting up encryption — waiting for the group keys. " +
                                "Sending is disabled until this finishes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalSynaVisuals.current.mutedText,
                            modifier = Modifier
                                .padding(14.dp)
                                .politeLiveRegion(),
                        )
                    }
                } else if (!searchOpen) {
                    if (replyTo != null) {
                        ReplyComposerBar(
                            senderName = state.replySenderNameFor(
                                replyTo!!.quotedSenderId(groupIdHex, selfId),
                                selfId,
                                snapshot.identityName,
                            ),
                            preview = replyPreviewFor(replyTo!!),
                            onDismiss = { replyTo = null },
                        )
                    }
                    GroupComposer(
                        text = composerText,
                        onTextChange = { composerText = it },
                        connected = snapshot.connected,
                        onSend = { body ->
                            val message = replyTo
                            replyTo = null
                            composerText = ""
                            onDraftChange("")
                            onSend(
                                body,
                                message?.asReplyTo(groupIdHex, selfId),
                            )
                        },
                        onAttach = { attachmentPicker.launch(arrayOf("*/*")) },
                        onVoice = { showVoiceRecorder = true },
                    )
                }
            }
            AnimatedVisibility(
                visible = showScrollToBottom,
                enter = fadeIn(tween(SynaMotion.QUICK_MS)) + scaleIn(
                    initialScale = 0.86f,
                    animationSpec = tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard),
                ),
                exit = fadeOut(tween(SynaMotion.QUICK_MS)) + scaleOut(
                    targetScale = 0.86f,
                    animationSpec = tween(SynaMotion.QUICK_MS),
                ),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(end = 16.dp, bottom = 96.dp),
            ) {
                ScrollToBottomButton(
                    onClick = {
                        scope.launch { listState.animateScrollToItem(rows.lastIndex) }
                    },
                )
            }
        }
    }
    }
    if (showVoiceRecorder) {
        VoiceRecordSheet(
            onDismiss = { showVoiceRecorder = false },
            onRecorded = { path, duration ->
                showVoiceRecorder = false
                val reply = replyTo?.asReplyTo(groupIdHex, selfId)
                replyTo = null
                composerText = ""
                onDraftChange("")
                onSendVoice(path, duration, reply)
            },
        )
    }
    actionMessage?.let { message ->
        val target = message.reactionTargetRef()
        MessageActionsSheet(
            canCopy = message.text.isNotBlank(),
            canForward = message.isForwardable(),
            canEdit = message.isEditableOnThisDevice(),
            canPin = canPinMessage(message) && !message.isExpired(),
            isPinned = message.id in pinnedIdSet,
            onDismiss = { actionMessage = null },
            onReply = {
                actionMessage = null
                replyTo = message
            },
            onCopy = {
                actionMessage = null
                copyText(context, "Message", message.text, sensitive = true)
            },
            onForward = {
                actionMessage = null
                forwardSource = message
            },
            onEdit = {
                actionMessage = null
                editTarget = message
            },
            onPin = {
                actionMessage = null
                onTogglePinnedMessage(message.id)
            },
            onDelete = {
                actionMessage = null
                deleteTarget = message
            },
            onInfo = {
                actionMessage = null
                infoTarget = message
            },
            reactionsEnabled = target != null &&
                message.status != MessageStatus.CANCELLED &&
                !message.isExpired(),
            onReact = { emoji ->
                actionMessage = null
                if (target != null) onToggleReaction(target, emoji)
            },
        )
    }
    infoTarget?.let { message ->
        MessageInfoSheet(
            message = message,
            senderName = if (message.outgoing) {
                snapshot.identityName
            } else {
                state.displayNameFor(message.senderIdHex.orEmpty())
            },
            onCancelQueued = if (message.outgoing && message.status == MessageStatus.QUEUED) {
                { onCancelQueued(message.id) }
            } else {
                null
            },
            onDismiss = { infoTarget = null },
        )
    }
    if (pinnedOpen) {
        PinnedMessagesSheet(
            pinned = pinnedMessages,
            senderNameFor = { message ->
                state.replySenderNameFor(
                    message.quotedSenderId(groupIdHex, selfId),
                    selfId,
                    snapshot.identityName,
                )
            },
            onDismiss = { pinnedOpen = false },
            onJump = { messageId ->
                pinnedOpen = false
                pinnedMissMessageId = null
                pendingJumpFromPins = true
                pendingScrollMessageId = messageId
            },
            onUnpin = { messageId -> onUnpinMessage(messageId) },
        )
    }
    editTarget?.let { message ->
        EditMessageDialog(
            initialText = message.text,
            onDismiss = { editTarget = null },
            onSave = { newText ->
                editTarget = null
                onEditMessage(message.id, newText)
            },
        )
    }
    forwardSource?.let { message ->
        val targets = remember(state.contacts, state.groups, groupIdHex) {
            state.forwardTargets(excludeConversationId = groupIdHex)
        }
        ForwardPickerSheet(
            targets = targets,
            excludedConversationId = groupIdHex,
            onDismiss = { forwardSource = null },
            onConfirm = { selected ->
                forwardSource = null
                if (selected.isNotEmpty()) {
                    val repository = forwardRepository
                    if (repository != null) {
                        repository.startForwardMessageToTargets(
                            messageId = message.id,
                            targetIds = selected.map { it.conversationId },
                        )
                    } else {
                        // Preview or test composition without an application
                        // repository: keep the old per-target callback path.
                        selected.forEach { target ->
                            onForward(message.id, target.conversationId)
                        }
                    }
                }
            },
        )
    }
    deleteTarget?.let { message ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete for me?") },
            text = { Text("This only removes it from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    onDeleteMessage(message.id)
                }) {
                    Text("Delete", color = LocalSynaVisuals.current.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }
}

private const val MEMBERSHIP_UNVERIFIED_PREFIX = "A group's membership could not be verified"

@Composable
private fun GroupHeader(
    group: StoredGroup,
    serverName: String,
    serverIdHex: String,
    connected: Boolean,
    pinCount: Int,
    menuOpen: Boolean,
    onMenuChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    searchOpen: Boolean,
    onSearch: () -> Unit,
    onPinned: () -> Unit,
    onInfo: () -> Unit,
    onMarkUnread: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Surface(
        color = visuals.surface.copy(alpha = 0.97f),
        border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .heightIn(min = 60.dp)
                .padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderIconButton(
                icon = Icons.AutoMirrored.Outlined.ArrowBackIos,
                contentDescription = "Back",
                onClick = onBack,
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClickLabel = "Open group info", onClick = onInfo)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GroupAvatar(group.name, group.groupIdHex, 36.dp, avatarPath = group.avatarPath)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        group.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when {
                            group.isEnded -> "Group ended · history only"
                            connected -> "${group.members.size} members · " +
                                serverContextLabel(serverName, serverIdHex)
                            else -> "Offline · ${formatShortServerId(serverIdHex)}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (connected || group.isEnded) visuals.mutedText else visuals.danger,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
            HeaderIconButton(
                icon = if (searchOpen) Icons.Outlined.Close else Icons.Outlined.Search,
                contentDescription = if (searchOpen) "Close search" else "Search this group",
                onClick = onSearch,
            )
            if (pinCount > 0) {
                PinnedHeaderButton(count = pinCount, onClick = onPinned)
            }
            Box {
                HeaderIconButton(
                    icon = Icons.Outlined.MoreVert,
                    contentDescription = "Group menu",
                    onClick = { onMenuChange(true) },
                )
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { onMenuChange(false) },
                    containerColor = visuals.surface,
                    tonalElevation = 0.dp,
                    shadowElevation = 16.dp,
                    border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.75f)),
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(min = 190.dp)
                            .clickable {
                                onMenuChange(false)
                                onInfo()
                            }
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Info, null, tint = visuals.mutedText, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(11.dp))
                        Text("Group info", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(
                        modifier = Modifier
                            .widthIn(min = 190.dp)
                            .clickable {
                                onMenuChange(false)
                                onMarkUnread()
                            }
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.MarkChatUnread,
                            null,
                            tint = visuals.mutedText,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(11.dp))
                        Text("Mark unread", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

private sealed interface GroupRow {
    val key: String

    data class Stamp(val timestamp: Long) : GroupRow {
        override val key = "stamp-$timestamp"
    }

    data class Message(val message: ChatMessage, val showStatus: Boolean) : GroupRow {
        override val key = message.id
    }

    data class System(val event: GroupSystemEvent, val label: String) : GroupRow {
        override val key = "event-${event.eventSeq}"
    }
}

private fun buildGroupRows(
    messages: List<ChatMessage>,
    events: List<GroupSystemEvent>,
    systemLabel: (GroupSystemEvent) -> String,
): List<GroupRow> {
    val timeline = groupTimeline(messages, events)
    val rows = mutableListOf<GroupRow>()
    var previous: Long? = null
    timeline.forEachIndexed { index, item ->
        val timestamp = item.timestamp
        if (shouldShowStamp(previous, timestamp)) {
            rows += GroupRow.Stamp(timestamp)
        }
        when (item) {
            is GroupTimelineItem.Message -> {
                // A system event between two outgoing messages also ends the
                // delivery-status run, so each segment ends with its own
                // "Sent"/"Seen" marker.
                val next = timeline.getOrNull(index + 1) as? GroupTimelineItem.Message
                rows += GroupRow.Message(
                    message = item.message,
                    showStatus = item.message.outgoing &&
                        (next == null || !next.message.outgoing),
                )
            }
            is GroupTimelineItem.SystemEvent -> {
                rows += GroupRow.System(
                    event = item.event,
                    label = systemLabel(item.event),
                )
            }
        }
        previous = timestamp
    }
    return rows
}

@Composable
private fun GroupStamp(timestamp: Long) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = LocalSynaVisuals.current.surface.copy(alpha = 0.72f),
            border = BorderStroke(0.5.dp, LocalSynaVisuals.current.outline.copy(alpha = 0.5f)),
        ) {
            Text(
                formatMessageStamp(timestamp),
                style = MaterialTheme.typography.labelSmall,
                color = LocalSynaVisuals.current.mutedText,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun GroupSystemRow(label: String) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 26.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = visuals.raised.copy(alpha = 0.9f),
            border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.55f)),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 5.dp)
                    .a11yLabel("Group activity: $label"),
            )
        }
    }
}

@Composable
private fun GroupBubble(
    message: ChatMessage,
    serverId: String,
    senderName: String,
    senderAvatarPath: String,
    replySenderName: String?,
    showStatus: Boolean,
    highlighted: Boolean,
    reactions: List<ReactionChip>,
    onToggleReaction: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancelQueued: (String) -> Unit,
    onDownload: (String) -> Unit,
    onRevealBurn: (ChatMessage) -> Unit,
    onLongPress: (ChatMessage) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    var confirmCancelQueued by remember(message.id) { mutableStateOf(false) }
    val awaitingBurnReveal =
        !message.outgoing && message.burnAfterReadMs > 0 && message.expiresAt == 0L
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val bubbleMax = maxWidth * 0.78f
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top,
        ) {
            if (!message.outgoing) {
                InitialAvatar(
                    name = senderName,
                    seed = message.senderIdHex ?: senderName,
                    size = 26.dp,
                    avatarPath = senderAvatarPath,
                )
                Spacer(Modifier.width(7.dp))
            }
            Column(
                horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
                modifier = Modifier.widthIn(max = bubbleMax),
            ) {
                if (!message.outgoing) {
                    Text(
                        senderName,
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.mutedText,
                        modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                    )
                }
                Surface(
                    shape = if (message.outgoing) {
                        RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)
                    } else {
                        RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp)
                    },
                    color = if (message.outgoing) visuals.outgoingBubble else visuals.incomingBubble,
                    border = when {
                        highlighted -> BorderStroke(2.dp, visuals.accent)
                        message.outgoing ->
                            BorderStroke(0.5.dp, visuals.accent.copy(alpha = 0.16f))
                        else -> BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.45f))
                    },
                    modifier = Modifier
                        .animateContentSize(
                            animationSpec = tween(
                                durationMillis = SynaMotion.STANDARD_MS,
                                easing = SynaMotion.Standard,
                            ),
                        )
                        .combinedClickable(
                        onLongClickLabel = "Message actions",
                        onLongClick = { if (!awaitingBurnReveal) onLongPress(message) },
                        onClickLabel = if (awaitingBurnReveal) {
                            "Reveal burn-after-reading message"
                        } else {
                            null
                        },
                        onClick = { if (awaitingBurnReveal) onRevealBurn(message) },
                    ),
                ) {
                    Column {
                        if (awaitingBurnReveal) {
                            BurnCover(burnAfterReadMs = message.burnAfterReadMs)
                        } else {
                            if (replySenderName != null && message.replyToPreview != null) {
                                QuotedMessageStrip(
                                    senderName = replySenderName,
                                    preview = message.replyToPreview,
                                )
                            }
                            if (message.attachment != null) {
                                AttachmentContent(
                                    message = message,
                                    serverId = serverId,
                                    onDownload = onDownload,
                                )
                            } else {
                                Text(
                                    text = message.text,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (message.outgoing) visuals.outgoingText else visuals.incomingText,
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                                )
                            }
                        }
                    }
                }
                ReactionsFooter(
                    chips = reactions,
                    onToggle = onToggleReaction,
                )
                val edited = message.editedMarker()
                if (showStatus && message.outgoing) {
                    Spacer(Modifier.height(3.dp))
                    when (message.status) {
                        MessageStatus.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
                            if (edited != null) {
                                EditedMarker()
                                Text(
                                    " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                "Not sent · Tap to retry",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.danger,
                                modifier = Modifier.clickable(
                                    onClickLabel = "Retry sending message",
                                    onClick = { onRetry(message.id) },
                                ),
                            )
                        }
                        MessageStatus.SENDING -> Row(verticalAlignment = Alignment.CenterVertically) {
                            if (edited != null) {
                                EditedMarker()
                                Text(
                                    " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                "Sending…",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                                modifier = Modifier.politeLiveRegion(),
                            )
                        }
                        MessageStatus.QUEUED -> Row(verticalAlignment = Alignment.CenterVertically) {
                            if (edited != null) {
                                EditedMarker()
                                Text(
                                    " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Icon(
                                Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = visuals.accent,
                                modifier = Modifier.size(11.dp),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                "Queued — not sent",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.accent,
                                modifier = Modifier
                                    .clickable(
                                        onClickLabel = "Send queued message now",
                                        onClick = { onRetry(message.id) },
                                    )
                                    .politeLiveRegion(),
                            )
                            Text(
                                " · ",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                            )
                            Text(
                                "Cancel",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.danger,
                                modifier = Modifier.clickable(
                                    onClickLabel = "Cancel queued send",
                                    onClick = { confirmCancelQueued = true },
                                ),
                            )
                        }
                        MessageStatus.CANCELLED -> Row(verticalAlignment = Alignment.CenterVertically) {
                            if (edited != null) {
                                EditedMarker()
                                Text(
                                    " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                "Cancelled — not sent",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                            )
                        }
                        else -> Row(verticalAlignment = Alignment.CenterVertically) {
                            if (edited != null) {
                                EditedMarker()
                                Text(
                                    " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                if (message.status == MessageStatus.SEEN) "Seen" else "Sent",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                            )
                            Spacer(Modifier.width(3.dp))
                            Icon(Icons.Outlined.Check, null, tint = visuals.mutedText, modifier = Modifier.size(11.dp))
                        }
                    }
                } else if (edited != null) {
                    Spacer(Modifier.height(3.dp))
                    EditedMarker()
                }
            }
        }
    }
    if (confirmCancelQueued) {
        AlertDialog(
            onDismissRequest = { confirmCancelQueued = false },
            title = { Text("Cancel queued send?") },
            text = {
                Text(
                    "This removes the message from the outbox. It will not be sent when " +
                        "the connection returns, and the bubble stays in this group as " +
                        "cancelled history.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancelQueued = false
                    onCancelQueued(message.id)
                }) {
                    Text("Cancel send", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancelQueued = false }) { Text("Keep queued") }
            },
        )
    }
}

@Composable
private fun GroupComposer(
    text: String,
    onTextChange: (String) -> Unit,
    connected: Boolean,
    onSend: (String) -> Unit,
    onAttach: () -> Unit,
    onVoice: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val canSend = text.isNotBlank() && connected
    Surface(
        color = visuals.surface.copy(alpha = 0.98f),
        border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(enabled = connected, onClick = onAttach),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.AttachFile,
                    contentDescription = "Attach file",
                    tint = if (connected) visuals.mutedText else visuals.outline,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            BasicTextField(
                value = text,
                onValueChange = { updated ->
                    val bounded = updated.take(8000)
                    if (bounded != text) onTextChange(bounded)
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                maxLines = 5,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Default,
                ),
                cursorBrush = SolidColor(visuals.accent),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 44.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(visuals.raised)
                            .border(1.dp, visuals.outline.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (text.isEmpty()) {
                            Text(
                                if (connected) "Message group" else "Waiting for connection…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = visuals.mutedText.copy(alpha = 0.8f),
                            )
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(enabled = connected, onClick = onVoice),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Mic,
                    contentDescription = "Record voice message",
                    tint = if (connected) visuals.mutedText else visuals.outline,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(if (canSend) visuals.accent else visuals.raised)
                    .clickable(enabled = canSend) {
                        val body = text.trim()
                        if (body.isNotEmpty()) onSend(body)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.Send,
                    contentDescription = "Send",
                    tint = if (canSend) visuals.onAccent else visuals.mutedText,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun GroupInfoScreen(
    snapshot: UiSnapshot,
    group: StoredGroup,
    messages: List<ChatMessage>,
    isOwner: Boolean,
    actorRole: String?,
    onBack: () -> Unit,
    onAddMember: suspend (String) -> Unit,
    onRemoveMember: suspend (String) -> Unit,
    onSetMemberRole: suspend (String, String) -> Unit,
    onTransferOwner: suspend (String) -> Unit,
    onAcceptOwnership: suspend () -> Unit,
    onLeaveGroup: suspend () -> Unit,
    onClearChat: () -> Unit,
    onRepairMls: suspend () -> Unit,
    onRepairOwnedGroup: suspend () -> Unit,
    onRename: suspend (String) -> Unit,
    onUpdateAvatar: suspend (Uri) -> Unit,
    onClearAvatar: suspend () -> Unit,
    mutedUntil: Long,
    onSetMuteDuration: (Int?) -> Unit,
    archived: Boolean,
    onSetArchived: (Boolean) -> Unit,
    disappearingMs: Long,
    burnMs: Long,
    onSetDisappearing: (Long) -> Unit,
    onSetBurnAfterRead: (Long) -> Unit,
    onDownloadAttachment: (String) -> Unit,
    repository: SynaRepository? = null,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val repo = repository ?: (context.applicationContext as? SynaApplication)?.repository
    val scope = rememberCoroutineScope()
    val canManage = GroupPermissions.canManage(actorRole)
    val canManageInvites = GroupPermissions.canManageInvites(actorRole)
    val canChangeRoles = GroupPermissions.canChangeRoles(actorRole)
    var showInvites by remember { mutableStateOf(false) }
    var pendingJoinRequests by remember(group.groupIdHex) { mutableStateOf<Int?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showRemoveAvatar by remember { mutableStateOf(false) }
    var showDisappearing by remember { mutableStateOf(false) }
    var showMuteOptions by remember { mutableStateOf(false) }
    var showTransfer by remember { mutableStateOf(false) }
    var showAcceptOwnership by remember { mutableStateOf(false) }
    var showLeave by remember { mutableStateOf(false) }
    var showVerifiedRepair by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val membershipUnverified = isOwner && !group.isReadOnly && (
        snapshot.error?.startsWith(MEMBERSHIP_UNVERIFIED_PREFIX) == true ||
            snapshot.syncError?.startsWith(MEMBERSHIP_UNVERIFIED_PREFIX) == true
        )
    var removeTarget by remember { mutableStateOf<GroupMemberRecord?>(null) }
    var roleTarget by remember { mutableStateOf<Pair<GroupMemberRecord, String>?>(null) }
    var profileTarget by remember { mutableStateOf<GroupMemberRecord?>(null) }
    var memberQuery by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val now = System.currentTimeMillis()
    val muted = snapshot.state.isMutedNow(group.groupIdHex, now)
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                error = null
                try {
                    onUpdateAvatar(uri)
                } catch (failure: Exception) {
                    error = failure.message ?: "The group photo could not be updated."
                } finally {
                    busy = false
                }
            }
        }
    }
    LaunchedEffect(group.groupIdHex, canManageInvites, group.isReadOnly, repo) {
        if (!canManageInvites || group.isReadOnly || repo == null) {
            pendingJoinRequests = null
            return@LaunchedEffect
        }
        pendingJoinRequests = runCatching {
            repo.listGroupJoinRequestsForReview(group.groupIdHex).size
        }.getOrNull()
    }
    BackHandler(onBack = onBack)

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = visuals.surface.copy(alpha = 0.97f),
            border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.6f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .heightIn(min = 58.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HeaderIconButton(
                    Icons.AutoMirrored.Outlined.ArrowBackIos,
                    contentDescription = "Back",
                    onClick = onBack,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Group info",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.headingSemantics(),
                )
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp),
        ) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    GroupAvatar(group.name, group.groupIdHex, 82.dp, ring = visuals.accent.copy(alpha = 0.75f), avatarPath = group.avatarPath)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        group.name,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.headingSemantics(),
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        if (group.isEnded) {
                            GROUP_ENDED_INFO_SUMMARY
                        } else {
                            "${group.members.size} members · ${when {
                                group.left -> "you left this group"
                                isOwner -> "you own this group"
                                actorRole == GroupPermissions.ADMIN -> "you are an admin"
                                else -> "you are a member"
                            }}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                        modifier = if (group.isEnded) {
                            Modifier.politeLiveRegion()
                        } else {
                            Modifier
                        },
                    )
                    Spacer(Modifier.height(14.dp))
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (canManage && !group.isReadOnly) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(
                                    8.dp,
                                    Alignment.CenterHorizontally,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                InfoPill(if (group.avatarPath.isBlank()) "Add photo" else "Change photo") {
                                    avatarPicker.launch(
                                        PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.ImageOnly,
                                        ),
                                    )
                                }
                                if (group.avatarPath.isNotBlank()) {
                                    InfoPill("Remove photo") { showRemoveAvatar = true }
                                }
                            }
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(
                                8.dp,
                                Alignment.CenterHorizontally,
                            ),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (canManage && !group.isReadOnly) {
                                InfoPill("Add member") { showAdd = true }
                                if (canManageInvites) {
                                    InfoPill("Invite link") { showInvites = true }
                                }
                                InfoPill("Rename") { showRename = true }
                            }
                            InfoPill("Copy group ID") {
                                copyText(context, "Group ID", group.groupIdHex)
                            }
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
            item {
                SectionLabel("Members", trailing = group.members.size.toString())
                Spacer(Modifier.height(7.dp))
                if (group.members.size > 8) {
                    SynaField(
                        value = memberQuery,
                        onValueChange = { memberQuery = it },
                        placeholder = "Search members",
                    )
                    Spacer(Modifier.height(7.dp))
                }
                val visibleMembers = group.members
                    .sortedBy { if (it.role == "owner") 0 else 1 }
                    .filter { member ->
                        memberQuery.isBlank() ||
                            snapshot.state.displayNameFor(member.synaIdHex)
                                .contains(memberQuery, ignoreCase = true) ||
                            member.synaIdHex.contains(memberQuery, ignoreCase = true)
                    }
                SectionCard {
                    if (visibleMembers.isEmpty()) {
                        Text(
                            if (group.isEnded) {
                                "Group ended. No owner or members remain."
                            } else {
                                "No matching members."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                    visibleMembers.forEachIndexed { index, member ->
                        if (index > 0) {
                            HorizontalDivider(
                                color = visuals.outline.copy(alpha = 0.45f),
                                modifier = Modifier.padding(start = 60.dp),
                            )
                        }
                        val name = when (member.synaIdHex) {
                            snapshot.identityHex -> snapshot.identityName.ifBlank { "You" }
                            else -> snapshot.state.displayNameFor(member.synaIdHex)
                        }
                        val avatarPath = if (member.synaIdHex == snapshot.identityHex) {
                            snapshot.identityAvatarPath
                        } else {
                            snapshot.state.contactFor(member.synaIdHex)?.avatarPath.orEmpty()
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { profileTarget = member }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            InitialAvatar(
                                name,
                                member.synaIdHex,
                                38.dp,
                                avatarPath = avatarPath,
                            )
                            Spacer(Modifier.width(11.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(
                                    GroupPermissions.roleLabel(member.role),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            if (!group.isReadOnly &&
                                member.synaIdHex != snapshot.identityHex &&
                                canChangeRoles
                            ) {
                                if (GroupPermissions.canPromote(actorRole, member.role)) {
                                    TextButton(
                                        modifier = Modifier.heightIn(min = 44.dp),
                                        onClick = {
                                            roleTarget = member to GroupPermissions.ADMIN
                                        },
                                    ) { Text("Promote") }
                                } else if (GroupPermissions.canDemote(actorRole, member.role)) {
                                    TextButton(
                                        modifier = Modifier.heightIn(min = 44.dp),
                                        onClick = {
                                            roleTarget = member to GroupPermissions.MEMBER
                                        },
                                    ) { Text("Demote") }
                                }
                            }
                            if (!group.isReadOnly &&
                                member.synaIdHex != snapshot.identityHex &&
                                GroupPermissions.canRemoveMember(actorRole, member.role)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .clickable { removeTarget = member },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = "Remove member",
                                        tint = visuals.danger,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                if (canManageInvites && !group.isReadOnly) {
                    Spacer(Modifier.height(22.dp))
                    SectionLabel("Invites")
                    Spacer(Modifier.height(7.dp))
                    SectionCard {
                        SettingRow(
                            title = "Invite links",
                            subtitle = "Owners and admins can create a link, review requests, " +
                                "and approve members. Approved requests stay here until the " +
                                "member is added.",
                            icon = Icons.Outlined.GroupAdd,
                            onClick = { showInvites = true },
                            trailing = {
                                val count = pendingJoinRequests ?: 0
                                if (count > 0) {
                                    Surface(
                                        shape = CircleShape,
                                        color = visuals.accent.copy(alpha = 0.18f),
                                    ) {
                                        Text(
                                            text = count.toString(),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = visuals.accent,
                                            modifier = Modifier.padding(
                                                horizontal = 9.dp,
                                                vertical = 3.dp,
                                            ),
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(22.dp))
                ConversationMediaSections(
                    messages = messages,
                    serverId = snapshot.state.serverIdHex,
                    onDownloadAttachment = onDownloadAttachment,
                )
                SectionLabel("Notifications")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    SettingRow(
                        title = "Mute notifications",
                        subtitle = "Group messages still arrive; only notifications are silenced.",
                        value = muteSummaryLabel(mutedUntil, muted),
                        icon = if (muted) Icons.Outlined.NotificationsNone else Icons.Outlined.NotificationsOff,
                        onClick = { showMuteOptions = true },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Disappearing messages",
                        value = if (burnMs > 0) {
                            "Burn ${formatBurnAfterRead(burnMs)} after reading"
                        } else {
                            formatDisappearing(disappearingMs)
                        },
                        subtitle = if (burnMs > 0) {
                            "Deletes local copies after each member opens the message; the relay may retain encrypted history."
                        } else {
                            "New messages you send expire on members' devices after this time."
                        },
                        icon = Icons.Outlined.Schedule,
                        onClick = { showDisappearing = true },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = if (archived) "Unarchive group" else "Archive group",
                        subtitle = if (archived) {
                            "Move this group back to the Chats list."
                        } else {
                            "Hide this group from Chats without deleting messages or muting notifications."
                        },
                        icon = Icons.Outlined.Archive,
                        onClick = { onSetArchived(!archived) },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Clear group history",
                        subtitle = "Delete local messages and cached attachments. New messages still arrive.",
                        icon = Icons.Outlined.DeleteOutline,
                        destructive = true,
                        onClick = { confirmClear = true },
                    )
                }
                Spacer(Modifier.height(22.dp))
                SectionLabel("Server")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            snapshot.state.serverName.ifBlank { "Syna server" },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            formatServerIdHuman(snapshot.state.serverIdHex),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            ),
                            color = visuals.mutedText,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "This group exists only on this server. The server sees " +
                                "membership and routing metadata, never message contents. " +
                                "Full details are in Profile → Server.",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                        )
                        Spacer(Modifier.height(8.dp))
                        InfoPill("Copy server ID") {
                            copyText(
                                context,
                                "Server ID",
                                formatServerIdHuman(snapshot.state.serverIdHex),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
                SectionLabel("Membership")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    if (isOwner && !group.isReadOnly && group.members.size > 1) {
                        SettingRow(
                            title = "Transfer ownership",
                            subtitle = "Choose a member to become owner. You become an admin; " +
                                "group membership and encryption keys do not change.",
                            icon = Icons.Outlined.SwapHoriz,
                            onClick = { showTransfer = true },
                        )
                        HorizontalDivider(
                            color = visuals.outline.copy(alpha = 0.45f),
                            modifier = Modifier.padding(start = 48.dp),
                        )
                    }
                    if (!isOwner && !group.isReadOnly) {
                        SettingRow(
                            title = "Accept ownership transfer",
                            subtitle = "Allow the current owner to make you the group owner. " +
                                "Nothing changes until they transfer it.",
                            icon = Icons.Outlined.SwapHoriz,
                            onClick = {
                                error = null
                                showAcceptOwnership = true
                            },
                        )
                        HorizontalDivider(
                            color = visuals.outline.copy(alpha = 0.45f),
                            modifier = Modifier.padding(start = 48.dp),
                        )
                    }
                    SettingRow(
                        title = when {
                            group.isEnded -> "Group ended"
                            group.left -> "Left group"
                            isOwner && group.members.size == 1 -> "Leave and delete group"
                            else -> "Leave group"
                        },
                        subtitle = when {
                            group.isEnded ->
                                "No owner or members remain. This conversation is read-only history."
                            group.left ->
                                "Your local history remains; the server no longer routes this group to you."
                            isOwner && group.members.size > 1 ->
                                "Transfer ownership or remove the other members before leaving."
                            isOwner && group.members.size == 1 ->
                                "You are the last member; leaving deletes the server-side group."
                            else -> "Leave without deleting local message history."
                        },
                        icon = Icons.Outlined.Logout,
                        onClick = if (!group.isReadOnly && (!isOwner || group.members.size == 1)) {
                            { showLeave = true }
                        } else {
                            null
                        },
                        destructive = !group.isReadOnly,
                    )
                }
                Spacer(Modifier.height(22.dp))
                SectionLabel("Encryption")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    if (membershipUnverified) {
                        SettingRow(
                            title = "Repair membership from verified transition",
                            subtitle = "The relay sent membership state that did not verify. " +
                                "Re-check it against the last owner-signed state before re-signing.",
                            icon = Icons.Outlined.Shield,
                            onClick = { showVerifiedRepair = true },
                        )
                        HorizontalDivider(
                            color = visuals.outline.copy(alpha = 0.45f),
                            modifier = Modifier.padding(start = 48.dp),
                        )
                    }
                    if (isOwner && !group.mlsEnabled) {
                        SettingRow(
                            title = "Retry encryption setup",
                            subtitle = "The group exists but MLS keys were not delivered. Retry now.",
                            icon = Icons.Outlined.Lock,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    error = null
                                    try {
                                        onRepairMls()
                                    } catch (failure: Exception) {
                                        error = failure.message ?: "Encryption setup failed."
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                        )
                        HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    }
                    SettingRow(
                        title = if (group.mlsEnabled) "MLS (RFC 9420)" else "Encryption not ready",
                        subtitle = if (group.mlsEnabled) {
                            "One MLS ciphertext per message; epoch ${group.mlsEpoch}."
                        } else {
                            "Each member receives an end-to-end encrypted copy through a 1:1 ratchet."
                        },
                        icon = Icons.Outlined.Lock,
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Membership",
                        subtitle = "Epoch ${group.epoch} · revision ${group.revision}",
                        icon = Icons.Outlined.Info,
                    )
                }
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        error.orEmpty(),
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
                Spacer(Modifier.height(22.dp))
                Text(
                    "No backup. This device is the only copy.",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showInvites && canManageInvites && !group.isReadOnly) {
        GroupInvitesSheet(
            snapshot = snapshot,
            group = group,
            repository = repo,
            onDismiss = { showInvites = false },
            onPendingCountChange = { pendingJoinRequests = it },
        )
    }
    if (showAdd) {
        AddGroupMemberSheet(
            snapshot = snapshot,
            group = group,
            onDismiss = { showAdd = false },
            onAdd = { memberId ->
                scope.launch {
                    busy = true
                    error = null
                    try {
                        onAddMember(memberId)
                        showAdd = false
                    } catch (failure: Exception) {
                        error = failure.message ?: "The member could not be added."
                    } finally {
                        busy = false
                    }
                }
            },
            busy = busy,
        )
    }
    if (showRename) {
        RenameGroupDialog(
            current = group.name,
            onDismiss = { showRename = false },
            onRename = { newName ->
                scope.launch {
                    busy = true
                    error = null
                    try {
                        onRename(newName)
                        showRename = false
                    } catch (failure: Exception) {
                        error = failure.message ?: "The group could not be renamed."
                    } finally {
                        busy = false
                    }
                }
            },
            busy = busy,
        )
    }
    if (showTransfer) {
        TransferOwnershipDialog(
            snapshot = snapshot,
            group = group,
            busy = busy,
            error = error,
            onDismiss = { if (!busy) showTransfer = false },
            onTransfer = { target ->
                scope.launch {
                    busy = true
                    error = null
                    try {
                        onTransferOwner(target)
                        showTransfer = false
                    } catch (failure: Exception) {
                        error = (failure as? ApiException)?.displayMessage
                            ?: failure.message
                            ?: "Ownership could not be transferred."
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }
    if (showAcceptOwnership) {
        AlertDialog(
            onDismissRequest = { if (!busy) showAcceptOwnership = false },
            title = { Text("Accept ownership transfer") },
            text = {
                Column {
                    Text(
                        "This tells the relay that you are willing to become owner of " +
                            "${group.name}. Nothing changes until the current owner " +
                            "chooses you and completes the transfer.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = visuals.mutedText,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Group: ${group.name} · ${formatIdentityGroups(group.groupIdHex)}",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        ),
                        color = visuals.mutedText,
                    )
                    if (error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.danger,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                onAcceptOwnership()
                                showAcceptOwnership = false
                            } catch (failure: Exception) {
                                error = (failure as? ApiException)?.displayMessage
                                    ?: failure.message
                                    ?: "Consent could not be recorded."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(if (busy) "Accepting…" else "Accept")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { showAcceptOwnership = false },
                ) { Text("Cancel") }
            },
        )
    }
    if (showDisappearing) {
        DisappearingMessagesDialog(
            currentMs = disappearingMs,
            currentBurnMs = burnMs,
            group = true,
            onDismiss = { showDisappearing = false },
            onSelect = onSetDisappearing,
            onSelectBurn = onSetBurnAfterRead,
        )
    }
    if (showMuteOptions) {
        MuteNotificationsDialog(
            currentUntil = mutedUntil,
            onDismiss = { showMuteOptions = false },
            onSelect = onSetMuteDuration,
        )
    }
    if (showRemoveAvatar) {
        AlertDialog(
            onDismissRequest = { if (!busy) showRemoveAvatar = false },
            title = { Text("Remove group photo?") },
            text = {
                Text(
                    "Members will see the generated group glyph after their next group sync.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                onClearAvatar()
                                showRemoveAvatar = false
                            } catch (failure: Exception) {
                                error = failure.message ?: "The group photo could not be removed."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("Remove", color = visuals.danger) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showRemoveAvatar = false }) { Text("Cancel") }
            },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear group history?") },
            text = {
                Text(
                    "This deletes the local messages and cached attachments in ${group.name}. " +
                        "It does not leave the group or delete it on the server.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearChat()
                }) { Text("Clear", color = visuals.danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
    if (showLeave) {
        AlertDialog(
            onDismissRequest = { if (!busy) showLeave = false },
            title = {
                Text(
                    if (isOwner && group.members.size == 1) "Delete group?" else "Leave group?",
                )
            },
            text = {
                Text(
                    if (isOwner && group.members.size == 1) {
                        "You are the last member. This deletes the server-side group for everyone. " +
                            "Local history on this device remains."
                    } else {
                        "You will stop receiving new messages for ${group.name}. Local history remains " +
                            "on this device. You cannot rejoin without a new invite."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                onLeaveGroup()
                                showLeave = false
                                onBack()
                            } catch (failure: Exception) {
                                error = failure.message ?: "The group could not be left."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(
                        if (isOwner && group.members.size == 1) "Delete group" else "Leave",
                        color = visuals.danger,
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showLeave = false }) { Text("Cancel") }
            },
        )
    }
    if (showVerifiedRepair) {
        AlertDialog(
            onDismissRequest = { if (!busy) showVerifiedRepair = false },
            title = { Text("Repair group membership?") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "This is only for a membership change that really happened through a " +
                            "leave or an ownership transfer. Syna will:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = visuals.mutedText,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "1. Verify the last saved membership state under its owner signature.\n" +
                            "2. Verify the relay's signed change proves " +
                            "successor = verified predecessor + leave/transfer.\n" +
                            "3. Confirm this identity is the successor owner.\n" +
                            "4. Re-sign those exact verified members with an owner no-op event.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "If any check fails, nothing is written and the local state stays " +
                            "unchanged. A relay-supplied state alone is never trusted. If the " +
                            "verification error came from a different group, this action fails " +
                            "without changing anything.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.danger,
                    )
                    if (error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            error.orEmpty(),
                            color = visuals.danger,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                onRepairOwnedGroup()
                                showVerifiedRepair = false
                            } catch (failure: Exception) {
                                error = failure.message
                                    ?: "The verified membership repair did not complete."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(if (busy) "Repairing…" else "Repair membership")
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showVerifiedRepair = false }) {
                    Text("Cancel")
                }
            },
        )
    }
    roleTarget?.let { (target, newRole) ->
        val promoting = GroupPermissions.normalizeRole(newRole) == GroupPermissions.ADMIN
        AlertDialog(
            onDismissRequest = { if (!busy) roleTarget = null },
            title = {
                Text(if (promoting) "Promote to admin?" else "Demote to member?")
            },
            text = {
                Column {
                    Text(
                        if (promoting) {
                            "${snapshot.state.displayNameFor(target.synaIdHex)} will be able " +
                                "to add and remove members, rename the group, and change its " +
                                "photo. Only you can change roles or transfer ownership."
                        } else {
                            "${snapshot.state.displayNameFor(target.synaIdHex)} will lose " +
                                "admin controls and become an ordinary member."
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This is a signed membership change. If the group changed on another " +
                            "device, reload Group Info and try again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    if (error != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            error.orEmpty(),
                            color = visuals.danger,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                onSetMemberRole(target.synaIdHex, newRole)
                                roleTarget = null
                            } catch (failure: Exception) {
                                error = failure.message
                                    ?: "The member role could not be changed."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(if (busy) "Saving…" else if (promoting) "Promote" else "Demote")
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { roleTarget = null }) { Text("Cancel") }
            },
        )
    }
    profileTarget?.let { member ->
        val profileName = when (member.synaIdHex) {
            snapshot.identityHex -> snapshot.identityName.ifBlank { "You" }
            else -> snapshot.state.displayNameFor(member.synaIdHex)
        }
        val profileAvatar = if (member.synaIdHex == snapshot.identityHex) {
            snapshot.identityAvatarPath
        } else {
            snapshot.state.contactFor(member.synaIdHex)?.avatarPath.orEmpty()
        }
        MemberProfileSheet(
            member = member,
            name = profileName,
            avatarPath = profileAvatar,
            contact = snapshot.state.contactFor(member.synaIdHex),
            groupOwnerIdHex = group.ownerIdHex,
            isSelf = member.synaIdHex.equals(snapshot.identityHex, ignoreCase = true),
            onDismiss = { profileTarget = null },
        )
    }
    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove member?") },
            text = {
                Text(
                    "${snapshot.state.displayNameFor(target.synaIdHex)} will stop receiving new group messages. " +
                        "Existing messages stay on their device.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    removeTarget = null
                    scope.launch {
                        busy = true
                        error = null
                        try {
                            onRemoveMember(target.synaIdHex)
                        } catch (failure: Exception) {
                            error = failure.message ?: "The member could not be removed."
                        } finally {
                            busy = false
                        }
                    }
                }) {
                    Text("Remove", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun TransferOwnershipDialog(
    snapshot: UiSnapshot,
    group: StoredGroup,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onTransfer: (String) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmation by rememberSaveable { mutableStateOf("") }
    val eligible = remember(group.members, snapshot.identityHex) {
        GroupOwnerTransferPolicy.eligibleMembers(group.members, snapshot.identityHex)
    }
    val filtered = remember(eligible, query) {
        val normalized = query.trim()
        if (normalized.isEmpty()) {
            eligible
        } else {
            eligible.filter { member ->
                member.synaIdHex.contains(normalized, ignoreCase = true) ||
                    snapshot.state.displayNameFor(member.synaIdHex)
                        .contains(normalized, ignoreCase = true)
            }
        }
    }
    val selected = eligible.firstOrNull {
        it.synaIdHex.equals(selectedId, ignoreCase = true)
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("Transfer ownership") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
            ) {
                Text(
                    "The new owner controls membership and encryption commits. " +
                        "You become an admin, and only the new owner can transfer ownership back. " +
                        "Group membership and MLS keys do not change.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "${group.name} · group ${formatIdentityGroups(group.groupIdHex)}",
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    ),
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(12.dp))
                if (eligible.isEmpty()) {
                    Text(
                        "There are no other members to receive ownership.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = visuals.mutedText,
                    )
                } else {
                    TextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        label = { Text("Search members") },
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.a11yLabel("Search members for ownership transfer"),
                    )
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(modifier = Modifier.heightIn(max = 224.dp)) {
                        items(filtered, key = { it.synaIdHex }) { member ->
                            val name = snapshot.state.displayNameFor(member.synaIdHex)
                            val avatarPath =
                                snapshot.state.contactFor(member.synaIdHex)?.avatarPath.orEmpty()
                            val isSelected =
                                member.synaIdHex.equals(selectedId, ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !busy) {
                                        selectedId = member.synaIdHex
                                    }
                                    .padding(horizontal = 8.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                InitialAvatar(name, member.synaIdHex, 36.dp, avatarPath = avatarPath)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(name, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        when (member.role) {
                                            "owner" -> "Owner"
                                            "admin" -> "Admin"
                                            else -> "Member"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = visuals.mutedText,
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        Icons.Outlined.Check,
                                        contentDescription = "Selected",
                                        tint = visuals.accent,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = visuals.raised,
                        border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                selected?.let {
                                    "Target: ${snapshot.state.displayNameFor(it.synaIdHex)}"
                                } ?: "Target: select a member above",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            selected?.let {
                                Text(
                                    runCatching { synaIdHuman(it.synaIdHex) }
                                        .getOrDefault(it.synaIdHex),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    ),
                                    color = visuals.mutedText,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Group: ${group.name} · ${formatIdentityGroups(group.groupIdHex)}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                ),
                                color = visuals.mutedText,
                            )
                            Text(
                                "Server: " + snapshot.state.serverName.ifBlank { "Syna server" } +
                                    " · " + formatServerIdHuman(snapshot.state.serverIdHex),
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Consequence: you become an admin and lose group-owner " +
                                    "controls. Membership and MLS keys do not change.",
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.danger,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Type ${GroupOwnerTransferPolicy.CONFIRMATION} to confirm.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                    )
                    Spacer(Modifier.height(6.dp))
                    TextField(
                        value = confirmation,
                        onValueChange = { confirmation = it.take(32) },
                        singleLine = true,
                        label = { Text(GroupOwnerTransferPolicy.CONFIRMATION) },
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.a11yLabel("Type TRANSFER to confirm"),
                    )
                }
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error,
                        color = visuals.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && selected != null &&
                    GroupOwnerTransferPolicy.isConfirmed(confirmation),
                onClick = { selected?.let { onTransfer(it.synaIdHex) } },
            ) {
                Text(
                    if (busy) "Transferring…" else "Transfer",
                    color = visuals.danger,
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * Owner/admin invite management: create, list, revoke links and decide pending
 * join requests. Approval calls the repository's existing KeyPackage/MLS add.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupInvitesSheet(
    snapshot: UiSnapshot,
    group: StoredGroup,
    repository: SynaRepository?,
    onDismiss: () -> Unit,
    onPendingCountChange: (Int) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var invites by remember(group.groupIdHex) { mutableStateOf<List<GroupInviteSummary>>(emptyList()) }
    var requests by remember(group.groupIdHex) { mutableStateOf<List<GroupJoinRequest>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var retryErrors by remember(group.groupIdHex) {
        mutableStateOf<Map<String, String>>(emptyMap())
    }
    var created by remember { mutableStateOf<CreatedGroupInvite?>(null) }
    var ttlDays by rememberSaveable { mutableStateOf(GroupInviteOptions.DEFAULT_TTL_DAYS) }
    var uses by rememberSaveable { mutableStateOf(GroupInviteOptions.DEFAULT_USES) }

    val refresh: suspend () -> Unit = {
        val repo = repository
        if (repo == null) {
            loading = false
            error = "Reconnect to this server to manage invites."
        } else {
            runCatching {
                val freshInvites = repo.listGroupInvites(group.groupIdHex)
                val freshRequests = repo.listGroupJoinRequestsForReview(group.groupIdHex)
                invites = freshInvites
                requests = freshRequests
                retryErrors = retryErrors.filterKeys { id ->
                    freshRequests.any { it.requestId == id }
                }
                onPendingCountChange(freshRequests.size)
                error = null
            }.onFailure { failure ->
                error = failure.message ?: "Invites could not be loaded."
            }
            loading = false
        }
    }
    LaunchedEffect(group.groupIdHex, repository) { refresh() }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics { if (!busy) onDismiss() }
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                "Group invites",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "A link authorizes a join request. An owner or admin still approves it " +
                    "here, and approving adds the member through MLS. If adding fails, the " +
                    "approved request stays here so you can retry.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            if (loading) {
                Spacer(Modifier.height(18.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (error != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.danger,
                    modifier = Modifier.politeLiveRegion(),
                )
            }
            Spacer(Modifier.height(18.dp))
            SectionLabel("Create invite link")
            Spacer(Modifier.height(7.dp))
            SectionCard {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        "Link lifetime",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(7.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GroupInviteOptions.TTL_DAYS.forEach { days ->
                            FilterChip(
                                selected = ttlDays == days,
                                enabled = !busy,
                                onClick = { ttlDays = days },
                                label = { Text("${days}d") },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = visuals.accent.copy(alpha = 0.18f),
                                    selectedLabelColor = visuals.accent,
                                    labelColor = visuals.mutedText,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "People who can request to join",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(7.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GroupInviteOptions.USE_COUNTS.forEach { count ->
                            FilterChip(
                                selected = uses == count,
                                enabled = !busy,
                                onClick = { uses = count },
                                label = { Text(count.toString()) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = visuals.accent.copy(alpha = 0.18f),
                                    selectedLabelColor = visuals.accent,
                                    labelColor = visuals.mutedText,
                                ),
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    SynaPrimaryButton(
                        text = "Create invite link",
                        busy = busy,
                        enabled = !busy && repository != null,
                        onClick = {
                            val repo = repository ?: return@SynaPrimaryButton
                            scope.launch {
                                busy = true
                                error = null
                                try {
                                    val invite = repo.createGroupInvite(
                                        groupIdHex = group.groupIdHex,
                                        expiresInMs = GroupInviteOptions.ttlMs(ttlDays),
                                        maxUses = GroupInviteOptions.normalizeUses(uses),
                                    )
                                    created = invite
                                    refresh()
                                } catch (failure: Exception) {
                                    error = failure.message
                                        ?: "The invite link could not be created."
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    )
                }
            }
            val current = created
            if (current != null) {
                Spacer(Modifier.height(10.dp))
                SectionCard {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            "Link ready",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Code ${current.code} · up to ${current.maxUses} " +
                                if (current.maxUses == 1) "request" else "requests",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            current.link,
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.accent,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                onClick = {
                                    copyText(context, "Group invite link", current.link, sensitive = true)
                                },
                            ) {
                                Text("Copy link")
                            }
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                onClick = {
                                    if (!shareGroupInvite(context, group.name, current.link)) {
                                        error = "No app is available to share the invite."
                                    }
                                },
                            ) {
                                Icon(
                                    Icons.Outlined.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }
                            TextButton(
                                modifier = Modifier.heightIn(min = 48.dp),
                                onClick = { created = null },
                            ) {
                                Text("New link")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))
            SectionLabel("Existing links", trailing = invites.size.toString())
            Spacer(Modifier.height(7.dp))
            SectionCard {
                if (invites.isEmpty()) {
                    Text(
                        "No invite links yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                        modifier = Modifier.padding(14.dp),
                    )
                }
                invites.forEachIndexed { index, invite ->
                    if (index > 0) {
                        HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                groupJoinInviteStatusLabel(invite.status),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "${invite.uses}/${invite.maxUses} requests · " +
                                    invite.inviteId.take(8) + "…",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                            )
                        }
                        if (invite.status == "active") {
                            TextButton(
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                                onClick = {
                                    val repo = repository ?: return@TextButton
                                    scope.launch {
                                        busy = true
                                        error = null
                                        try {
                                            repo.revokeGroupInvite(
                                                group.groupIdHex,
                                                invite.inviteId,
                                            )
                                            refresh()
                                        } catch (failure: Exception) {
                                            error = failure.message
                                                ?: "The invite could not be revoked."
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                            ) {
                                Text("Revoke", color = visuals.danger)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(22.dp))
            SectionLabel("Join requests", trailing = requests.size.toString())
            Spacer(Modifier.height(7.dp))
            SectionCard {
                if (requests.isEmpty()) {
                    Text(
                        "No pending or approved requests waiting for a member add.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                        modifier = Modifier.padding(14.dp),
                    )
                }
                requests.forEachIndexed { index, request ->
                    if (index > 0) {
                        HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f))
                    }
                    val name = if (request.synaIdHex == snapshot.identityHex) {
                        snapshot.identityName.ifBlank { "You" }
                    } else {
                        snapshot.state.displayNameFor(request.synaIdHex)
                    }
                    // The repository already filtered to actionable requests.
                    // Re-derive the action from status so an add failure in
                    // this sheet keeps its Retry add action visible.
                    val action = groupJoinRequestActionForStatus(request.status)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            InitialAvatar(name, request.synaIdHex, 36.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    shortSynaId(request.synaIdHex),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                                Text(
                                    joinRequestStatusDetail(request, action),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            if (action == GroupJoinRequestAction.APPROVE) {
                                TextButton(
                                    enabled = !busy,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    onClick = {
                                        val repo = repository ?: return@TextButton
                                        scope.launch {
                                            busy = true
                                            error = null
                                            try {
                                                repo.rejectGroupJoinRequest(
                                                    group.groupIdHex,
                                                    request.requestId,
                                                )
                                                refresh()
                                            } catch (failure: Exception) {
                                                error = failure.message
                                                    ?: "The request could not be rejected."
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    },
                                ) {
                                    Text("Reject", color = visuals.danger)
                                }
                                TextButton(
                                    enabled = !busy,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    onClick = {
                                        val repo = repository ?: return@TextButton
                                        scope.launch {
                                            busy = true
                                            error = null
                                            try {
                                                repo.approveGroupJoinRequest(
                                                    group.groupIdHex,
                                                    request.requestId,
                                                )
                                                refresh()
                                            } catch (failure: Exception) {
                                                // Approval may have succeeded even
                                                // when the member add failed.
                                                val message = failure.message
                                                    ?: "The request could not be approved."
                                                refresh()
                                                error = message
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    },
                                ) {
                                    Text("Approve")
                                }
                            } else if (action == GroupJoinRequestAction.RETRY_ADD) {
                                val retrying = retryErrors.containsKey(request.requestId)
                                TextButton(
                                    enabled = !busy,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .a11yLabel(
                                            if (retrying) {
                                                "Retry adding $name to the group"
                                            } else {
                                                "Add $name to the group"
                                            },
                                        ),
                                    onClick = {
                                        val repo = repository ?: return@TextButton
                                        scope.launch {
                                            busy = true
                                            error = null
                                            try {
                                                repo.retryAddApprovedGroupJoinRequest(
                                                    group.groupIdHex,
                                                    request.synaIdHex,
                                                )
                                                retryErrors =
                                                    retryErrors - request.requestId
                                                // Hide immediately even if the
                                                // follow-up refresh is offline.
                                                requests = requests.filterNot {
                                                    it.requestId == request.requestId
                                                }
                                                refresh()
                                            } catch (failure: Exception) {
                                                retryErrors = retryErrors + (
                                                    request.requestId to (
                                                        failure.message
                                                            ?: "The member could not be added."
                                                        )
                                                    )
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    },
                                ) {
                                    Text(if (retrying) "Retry add" else "Add member")
                                }
                            }
                        }
                        val retryError = retryErrors[request.requestId]
                        if (retryError != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                retryError,
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.danger,
                                modifier = Modifier
                                    .padding(start = 46.dp)
                                    .politeLiveRegion(),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            TextButton(
                enabled = !busy,
                modifier = Modifier
                    .align(Alignment.End)
                    .heightIn(min = 48.dp),
                onClick = { if (!busy) onDismiss() },
            ) {
                Text("Close")
            }
        }
    }
}

private fun joinRequestStatusDetail(
    request: GroupJoinRequest,
    action: GroupJoinRequestAction?,
): String {
    val label = groupJoinRequestStatusLabel(request.status)
    val requestedAt = request.createdAt
        .takeIf { it > 0 }
        ?.let { formatMessageStamp(it) }
    if (groupJoinRequestCanDecide(request.status)) {
        return if (requestedAt == null) label else "$label · Requested $requestedAt"
    }
    if (action == GroupJoinRequestAction.RETRY_ADD) {
        val approvedAt = request.decidedAt
            ?.takeIf { it > 0 }
            ?.let { formatMessageStamp(it) }
        return if (approvedAt == null) {
            "Approved · Member not added yet"
        } else {
            "Approved $approvedAt · Member not added yet"
        }
    }
    return label
}

private fun groupJoinInviteStatusLabel(status: String): String = when (status.lowercase()) {
    "active" -> "Active"
    "expired" -> "Expired"
    "revoked" -> "Revoked"
    "used" -> "Fully used"
    else -> "Unknown"
}

private fun shareGroupInvite(context: Context, groupName: String, link: String): Boolean = runCatching {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(
            Intent.EXTRA_TEXT,
            "Join ${groupName.ifBlank { "my group" }} on Syna:\n$link",
        )
    }
    context.startActivity(Intent.createChooser(send, "Share group invite"))
    true
}.getOrDefault(false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddGroupMemberSheet(
    snapshot: UiSnapshot,
    group: StoredGroup,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
    busy: Boolean,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val existing = group.members.map { it.synaIdHex }.toSet()
    var query by rememberSaveable { mutableStateOf("") }
    val candidates = snapshot.state.visibleContacts()
        .filter { it.synaIdHex !in existing }
        .let { contacts ->
            if (query.isBlank()) {
                contacts
            } else {
                contacts.filter {
                    it.displayName.contains(query, ignoreCase = true) ||
                        it.synaIdHuman.contains(query, ignoreCase = true)
                }
            }
        }
    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics { if (!busy) onDismiss() }
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 22.dp),
        ) {
            Text(
                "Add member",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Only contacts can be added in this build.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(14.dp))
            if (candidates.isNotEmpty()) {
                SynaField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search contacts",
                )
                Spacer(Modifier.height(6.dp))
            }
            if (candidates.isEmpty()) {
                Text(
                    if (query.isBlank()) {
                        "Every contact is already a member."
                    } else {
                        "No matching contacts."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
            } else {
                LazyColumn(modifier = Modifier.height((candidates.size.coerceAtMost(6) * 56 + 4).dp)) {
                    items(candidates, key = { it.synaIdHex }) { contact ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    enabled = !busy,
                                    onClickLabel = "Add to group",
                                    onClick = { onAdd(contact.synaIdHex) },
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            InitialAvatar(
                                contact.displayName,
                                contact.synaIdHex,
                                38.dp,
                                avatarPath = contact.avatarPath,
                            )
                            Spacer(Modifier.width(11.dp))
                            Text(
                                contact.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                Icons.Outlined.Add,
                                contentDescription = null,
                                tint = visuals.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameGroupDialog(
    current: String,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    busy: Boolean,
) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Rename group") },
        text = {
            TextField(
                value = name,
                onValueChange = { name = it.take(64) },
                singleLine = true,
                label = { Text("Group name") },
                shape = RoundedCornerShape(14.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !busy,
                onClick = { onRename(name.trim()) },
            ) {
                Text("Rename")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}
