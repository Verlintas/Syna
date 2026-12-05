package com.syna.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBackIos
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.syna.app.SynaApplication
import com.syna.app.data.ChatMessage
import com.syna.app.data.MessageAttachment
import com.syna.app.data.ChatWallpaper
import com.syna.app.data.Contact
import com.syna.app.data.LocalAttachmentStore
import com.syna.app.data.MUTE_UNTIL_ALWAYS
import com.syna.app.data.MessageStatus
import com.syna.app.data.ReactionChip
import com.syna.app.data.ReplyTo
import com.syna.app.data.SynaRepository
import com.syna.app.data.UiSnapshot
import com.syna.app.data.asReplyTo
import com.syna.app.data.canPinMessage
import com.syna.app.data.contactFor
import com.syna.app.data.displayNameFor
import com.syna.app.data.editedMarker
import com.syna.app.data.forwardTargets
import com.syna.app.data.isEditableOnThisDevice
import com.syna.app.data.isExpired
import com.syna.app.data.isForwardable
import com.syna.app.data.isMutedNow
import com.syna.app.data.messagesFor
import com.syna.app.data.pinnedMessageIdsFor
import com.syna.app.data.quotedSenderId
import com.syna.app.data.reactionChipsFor
import com.syna.app.data.reactionTargetRef
import com.syna.app.data.replyPreviewFor
import com.syna.app.data.replySenderNameFor
import com.syna.app.data.resolvePinnedMessages
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import com.syna.core.safetyNumber
import com.syna.app.data.base64UrlBytes

@Composable
fun ChatScreen(
    snapshot: UiSnapshot,
    peerIdHex: String,
    targetMessageId: String? = null,
    onBack: () -> Unit,
    onSend: (String, ReplyTo?) -> Unit,
    onRetry: (String) -> Unit,
    onCancelQueued: (String) -> Unit,
    onMarkRead: () -> Unit,
    onMarkUnread: () -> Unit,
    onDeleteMessage: (String) -> Unit,
    onEditMessage: (String, String) -> Unit,
    onClearChat: () -> Unit,
    onDeleteContact: () -> Unit,
    onSetBlocked: (Boolean) -> Unit,
    onSetMuteDuration: (Int?) -> Unit,
    onSetArchived: (Boolean) -> Unit,
    onSetDisappearing: (Long) -> Unit,
    onSetBurnAfterRead: (Long) -> Unit,
    onBurnVisible: (Set<String>) -> Unit,
    onSweepExpired: () -> Unit,
    onReconnect: () -> Unit,
    onRefreshContact: () -> Unit,
    onSetVerified: (Boolean) -> Unit,
    onDismissMessage: () -> Unit,
    onSendAttachment: (Uri, ReplyTo?) -> Unit,
    onDownloadAttachment: (String) -> Unit,
    onTyping: () -> Unit,
    onSendVoice: (String, Long, ReplyTo?) -> Unit,
    onDraftChange: (String) -> Unit,
    onForward: (String, String) -> Unit,
    onToggleReaction: (String, String) -> Unit,
    onTogglePinnedMessage: (String) -> Unit,
    onUnpinMessage: (String) -> Unit,
    repository: SynaRepository? = null,
) {
    val state = snapshot.state
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val forwardRepository = repository
        ?: (context.applicationContext as? SynaApplication)?.repository
    val focusManager = LocalFocusManager.current
    val contact = state.contactFor(peerIdHex)
    val name = state.displayNameFor(peerIdHex)
    val human = contact?.synaIdHuman ?: peerIdHex
    val blocked = peerIdHex in state.blockedPeerIds
    val mutedUntil = state.mutedUntilByPeer[peerIdHex]
        ?: if (peerIdHex in state.mutedPeerIds) MUTE_UNTIL_ALWAYS else 0L
    val archived = peerIdHex in state.archivedPeerIds
    val disappearingMs = state.disappearingByPeer[peerIdHex] ?: 0L
    val burnMs = state.burnAfterReadByPeer[peerIdHex] ?: 0L
    val messages = remember(state.messages, peerIdHex) { state.messagesFor(peerIdHex) }
    var menuOpen by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    var showInfoQr by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmExport by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<ChatExportRequest?>(null) }
    var exportUri by remember { mutableStateOf<Uri?>(null) }
    var exportBusy by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf<String?>(null) }
    var exportStatusError by remember { mutableStateOf(false) }
    var showVoiceRecorder by remember { mutableStateOf(false) }
    var replyTo by remember(peerIdHex) { mutableStateOf<ChatMessage?>(null) }
    var actionMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var infoTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var deleteTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var forwardSource by remember { mutableStateOf<ChatMessage?>(null) }
    var searchOpen by remember(peerIdHex) { mutableStateOf(false) }
    var searchQuery by remember(peerIdHex) { mutableStateOf("") }
    var searchMissNotice by remember(peerIdHex) { mutableStateOf<String?>(null) }
    var highlightedMessageId by remember(peerIdHex) { mutableStateOf<String?>(null) }
    var pendingScrollMessageId by remember(peerIdHex) { mutableStateOf<String?>(null) }
    var pendingJumpFromPins by remember(peerIdHex) { mutableStateOf(false) }
    var pinnedOpen by remember(peerIdHex) { mutableStateOf(false) }
    var pinnedMissMessageId by remember(peerIdHex) { mutableStateOf<String?>(null) }
    val pinnedIdSet = remember(state.pinnedMessageIdsByConversation, peerIdHex) {
        state.pinnedMessageIdsFor(peerIdHex).toSet()
    }
    val pinnedMessages = remember(
        state.messages,
        state.pinnedMessageIdsByConversation,
        peerIdHex,
    ) {
        state.resolvePinnedMessages(peerIdHex)
    }
    val storedDraft = state.draftsByPeer[peerIdHex].orEmpty()
    var composerText by remember(peerIdHex) { mutableStateOf(storedDraft) }
    val listState = rememberLazyListState()
    // Persist drafts after the user pauses, never on every keystroke. The
    // stored value is a key so a late publish cannot leave a stale draft.
    LaunchedEffect(peerIdHex, storedDraft, composerText) {
        if (composerText == storedDraft) return@LaunchedEffect
        delay(300)
        onDraftChange(composerText)
    }
    val attachmentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val reply = replyTo?.asReplyTo(peerIdHex, snapshot.identityHex)
            replyTo = null
            composerText = ""
            onDraftChange("")
            onSendAttachment(uri, reply)
        }
    }
    // ChatScreen renders 1:1 conversations only; GroupChatScreen has no export.
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CHAT_EXPORT_MIME_TYPE),
    ) { uri ->
        if (uri == null) {
            // The user backed out of the document picker.
            pendingExport = null
        } else {
            exportUri = uri
        }
    }
    LaunchedEffect(exportUri) {
        val uri = exportUri ?: return@LaunchedEffect
        val request = pendingExport
        exportUri = null
        pendingExport = null
        if (request == null) return@LaunchedEffect
        exportBusy = true
        exportStatusError = false
        exportStatus = "Exporting chat as plain text…"
        val result = withContext(Dispatchers.IO) {
            runCatching {
                // Write straight to the user-chosen document. No temporary
                // plaintext file is created in the app cache.
                val stream = context.contentResolver.openOutputStream(uri, "wt")
                    ?: error("The selected document could not be opened.")
                stream.use { output ->
                    writeChatExport(
                        output = output,
                        contactName = request.contactName,
                        synaId = request.synaId,
                        messages = request.messages,
                        exportedAtMs = request.exportedAtMs,
                    )
                }
            }
        }
        exportBusy = false
        if (result.isSuccess) {
            exportStatus = "Chat exported as plain text to the selected document."
        } else {
            exportStatusError = true
            exportStatus = "Could not export this chat. Check the selected document and try again."
        }
    }

    BackHandler {
        when {
            pinnedOpen -> pinnedOpen = false
            searchOpen -> {
                focusManager.clearFocus()
                searchOpen = false
                searchQuery = ""
                searchMissNotice = null
            }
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
    LaunchedEffect(peerIdHex) {
        replyTo = null
    }
    LaunchedEffect(peerIdHex, messages.size, atBottom) {
        if (atBottom) onMarkRead()
    }

    val rows = remember(messages) { buildChatRows(messages) }
    val showScrollToBottom by remember(rows) {
        derivedStateOf {
            shouldShowJumpToLatest(
                totalRows = rows.size,
                lastVisibleIndex =
                    listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
            )
        }
    }
    val searchHits = remember(messages, searchQuery) { inChatSearchHits(messages, searchQuery) }
    var didInitialScroll by remember(peerIdHex) { mutableStateOf(false) }
    LaunchedEffect(rows.size, rows.lastOrNull()?.key, targetMessageId) {
        if (rows.isEmpty()) return@LaunchedEffect
        if (!didInitialScroll) {
            val targetIndex = targetMessageId?.let { id ->
                rows.indexOfFirst { it is ChatRow.Message && it.message.id == id }
            } ?: -1
            when {
                targetIndex >= 0 -> {
                    listState.scrollToItem(targetIndex)
                    didInitialScroll = true
                }
                else -> {
                    // A stale search anchor must not leave the chat stuck at
                    // the top with burn timers disabled.
                    listState.scrollToItem(rows.lastIndex)
                    didInitialScroll = true
                }
            }
        } else if (listState.firstVisibleItemIndex >= rows.lastIndex - 4) {
            listState.animateScrollToItem(rows.lastIndex)
        }
    }
    LaunchedEffect(pendingScrollMessageId) {
        val messageId = pendingScrollMessageId ?: return@LaunchedEffect
        val targetIndex = rows.indexOfFirst {
            it is ChatRow.Message && it.message.id == messageId
        }
        if (targetIndex < 0) {
            pendingScrollMessageId = null
            highlightedMessageId = null
            if (pendingJumpFromPins) {
                pinnedMissMessageId = messageId
                searchMissNotice = null
            } else {
                searchMissNotice = "That message is no longer in this chat. It may have been " +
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
        label = "chat-info-route",
    ) { showInfo ->
    if (showInfo) {
        ChatInfoScreen(
            snapshot = snapshot,
            name = name,
            peerId = peerIdHex,
            human = human,
            messages = messages,
            contact = contact,
            identitySigningPublic = snapshot.identitySigningPublic,
            onBack = { infoOpen = false },
            onCopy = { copyText(context, "Syna ID", human) },
            onClear = onClearChat,
            onShowQr = { showInfoQr = true },
            onRefresh = onRefreshContact,
            onDeleteContact = onDeleteContact,
            blocked = blocked,
            onSetBlocked = onSetBlocked,
            mutedUntil = mutedUntil,
            onSetMuteDuration = onSetMuteDuration,
            archived = archived,
            onSetArchived = onSetArchived,
            disappearingMs = disappearingMs,
            onSetDisappearing = onSetDisappearing,
            burnMs = burnMs,
            onSetBurnAfterRead = onSetBurnAfterRead,
            onSetVerified = onSetVerified,
            onDownloadAttachment = onDownloadAttachment,
        )
    } else {
        LaunchedEffect(listState, rows, didInitialScroll) {
            if (!didInitialScroll) return@LaunchedEffect
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
                .distinctUntilChanged()
                .collect { indices ->
                    onBurnVisible(
                        indices.mapNotNull { index ->
                            val message = (rows.getOrNull(index) as? ChatRow.Message)?.message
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
        LaunchedEffect(peerIdHex) {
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
                    tint = when {
                        state.settings.wallpaper == ChatWallpaper.MIDNIGHT -> Color.White
                        LocalSynaVisuals.current.dark -> Color.White
                        else -> Color.Black
                    },
                    alphaScale = 0.9f,
                )
            }
            Column(modifier = Modifier.fillMaxSize().imePadding()) {
                ChatHeader(
                    name = name,
                    peerId = peerIdHex,
                    avatarPath = contact?.avatarPath,
                    serverName = state.serverName,
                    serverIdHex = state.serverIdHex,
                    connected = snapshot.connected,
                    verified = contact?.verified == true,
                    typing = peerIdHex in snapshot.typingPeers,
                    pinCount = pinnedMessages.size,
                    menuOpen = menuOpen,
                    onMenuChange = { menuOpen = it },
                    onBack = onBack,
                    searchOpen = searchOpen,
                    onSearch = {
                        if (searchOpen) {
                            focusManager.clearFocus()
                            searchOpen = false
                            searchQuery = ""
                            searchMissNotice = null
                        } else {
                            searchMissNotice = null
                            searchOpen = true
                        }
                    },
                    onPinned = {
                        focusManager.clearFocus()
                        searchOpen = false
                        searchQuery = ""
                        searchMissNotice = null
                        pinnedMissMessageId = null
                        pinnedOpen = true
                    },
                    onInfo = {
                        focusManager.clearFocus()
                        searchOpen = false
                        searchQuery = ""
                        searchMissNotice = null
                        infoOpen = true
                    },
                    onClear = { confirmClear = true },
                    onExport = { confirmExport = true },
                    onMarkUnread = onMarkUnread,
                )
                pinnedMessages.firstOrNull()?.let { newestPinned ->
                    PinnedMessageBanner(
                        count = pinnedMessages.size,
                        senderName = state.replySenderNameFor(
                            newestPinned.quotedSenderId(peerIdHex, snapshot.identityHex),
                            snapshot.identityHex,
                            snapshot.identityName,
                        ),
                        snippet = replyPreviewFor(newestPinned),
                        onClick = {
                            focusManager.clearFocus()
                            searchOpen = false
                            searchQuery = ""
                            searchMissNotice = null
                            pinnedMissMessageId = null
                            pinnedOpen = true
                        },
                    )
                }
                val message = snapshot.error ?: snapshot.notice
                if (message != null) {
                    InlineNotice(
                        text = message,
                        action = "Dismiss",
                        onAction = onDismissMessage,
                        tone = if (snapshot.error != null) NoticeTone.ERROR else NoticeTone.NEUTRAL,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                    )
                }
                if (contact?.keyChangedAt?.let { it > 0 } == true && contact.verified != true) {
                    InlineNotice(
                        text = "This contact's identity key changed. Compare the safety number " +
                            "in Chat Info before trusting new messages.",
                        tone = NoticeTone.WARNING,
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
                        text = "That pinned message is no longer in this chat. It may have been " +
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
                exportStatus?.let { status ->
                    InlineNotice(
                        text = status,
                        action = if (exportBusy) null else "Dismiss",
                        onAction = { exportStatus = null },
                        tone = if (exportStatusError) NoticeTone.ERROR else NoticeTone.NEUTRAL,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                    )
                }
                if (searchOpen) {
                    InChatSearchPanel(
                        query = searchQuery,
                        hits = searchHits,
                        onQueryChange = { searchQuery = it },
                        onSelect = { hit ->
                            // Close the panel after a result is chosen so the matched
                            // bubble and its context are fully visible.
                            searchOpen = false
                            searchQuery = ""
                            searchMissNotice = null
                            pendingScrollMessageId = hit.messageId
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                if (messages.isEmpty()) {
                    EmptyChat(
                        name = name,
                        avatarPath = contact?.avatarPath,
                        modifier = Modifier.weight(1f),
                    )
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
                                is ChatRow.Stamp -> TimeStampRow(row.timestamp)
                                is ChatRow.Message -> MessageBubble(
                                    message = row.message,
                                    serverId = state.serverIdHex,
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
                if (blocked) {
                    InlineNotice(
                        text = "You blocked this contact. New direct messages are discarded on " +
                            "this device; shared group messages still arrive.",
                        action = "Unblock",
                        onAction = { onSetBlocked(false) },
                        tone = NoticeTone.WARNING,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
                if (!snapshot.connected && snapshot.serverReady) {
                    InlineNotice(
                        text = "Offline. New text messages will queue until the server reconnects.",
                        action = "Reconnect",
                        onAction = onReconnect,
                        tone = NoticeTone.WARNING,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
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
                if (!searchOpen) {
                if (replyTo != null) {
                    ReplyComposerBar(
                        senderName = state.replySenderNameFor(
                            replyTo!!.quotedSenderId(peerIdHex, snapshot.identityHex),
                            snapshot.identityHex,
                            snapshot.identityName,
                        ),
                        preview = replyPreviewFor(replyTo!!),
                        onDismiss = { replyTo = null },
                    )
                }
                Composer(
                    text = composerText,
                    onTextChange = { composerText = it },
                    connected = snapshot.connected,
                    enabled = !blocked,
                    onSend = { body ->
                        val message = replyTo
                        replyTo = null
                        composerText = ""
                        onDraftChange("")
                        onSend(
                            body,
                            message?.asReplyTo(peerIdHex, snapshot.identityHex),
                        )
                    },
                    onAttach = { attachmentPicker.launch(arrayOf("*/*")) },
                    onTyping = onTyping,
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

    if (confirmExport) {
        AlertDialog(
            onDismissRequest = { confirmExport = false },
            title = { Text("Export this chat?") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "This creates an unencrypted plain text copy of this chat on this " +
                            "device. It includes the message text, timestamps, names, and " +
                            "attachment file names. Syna does not upload it automatically. " +
                            "Anyone who can open the file can read the conversation, so keep " +
                            "it somewhere safe and do not share it with people you do not trust.",
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmExport = false
                        val exportedAt = System.currentTimeMillis()
                        pendingExport = ChatExportRequest(
                            contactName = name,
                            synaId = human,
                            messages = messages,
                            exportedAtMs = exportedAt,
                        )
                        exportLauncher.launch(chatExportFileName(name, exportedAt))
                    },
                ) {
                    Text("Export")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmExport = false }) { Text("Cancel") }
            },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear this chat?") },
            text = {
                Text(
                    "This removes the messages in this chat from this device. The conversation " +
                        "itself stays available to the other person.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearChat()
                }) {
                    Text("Clear", color = LocalSynaVisuals.current.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
    if (showInfoQr) {
        QrSheet(name = name, human = human, onDismiss = { showInfoQr = false })
    }
    if (showVoiceRecorder) {
        VoiceRecordSheet(
            onDismiss = { showVoiceRecorder = false },
            onRecorded = { path, duration ->
                showVoiceRecorder = false
                val reply = replyTo?.asReplyTo(peerIdHex, snapshot.identityHex)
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
            senderName = if (message.outgoing) snapshot.identityName else name,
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
                    message.quotedSenderId(peerIdHex, snapshot.identityHex),
                    snapshot.identityHex,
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
        val targets = remember(state.contacts, state.groups, peerIdHex) {
            state.forwardTargets(excludeConversationId = peerIdHex)
        }
        ForwardPickerSheet(
            targets = targets,
            excludedConversationId = peerIdHex,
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
            text = {
                Text("This only removes it from this device.")
            },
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

@Composable
private fun ChatHeader(
    name: String,
    peerId: String,
    avatarPath: String?,
    serverName: String,
    serverIdHex: String,
    connected: Boolean,
    verified: Boolean,
    typing: Boolean,
    pinCount: Int,
    menuOpen: Boolean,
    onMenuChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    searchOpen: Boolean,
    onSearch: () -> Unit,
    onPinned: () -> Unit,
    onInfo: () -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
    onMarkUnread: () -> Unit,
) {
    val context = LocalContext.current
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
                    .clickable(onClickLabel = "Open chat info", onClick = onInfo)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InitialAvatar(
                    name = name,
                    seed = peerId,
                    size = 36.dp,
                    avatarPath = avatarPath,
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (verified) {
                            Spacer(Modifier.width(5.dp))
                            BadgeCheck(
                                color = BadgeGold,
                                modifier = Modifier.size(14.dp),
                                label = "Verified",
                            )
                        }
                    }
                    if (typing && connected) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.politeLiveRegion(),
                        ) {
                            Text(
                                "typing",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                            )
                            Spacer(Modifier.width(3.dp))
                            TypingDots()
                        }
                    } else {
                        Text(
                            text = if (!connected) {
                                "Offline · ${formatShortServerId(serverIdHex)}"
                            } else {
                                serverContextLabel(serverName, serverIdHex)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (connected) visuals.mutedText else visuals.danger,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
            }
            Box {
                HeaderIconButton(
                    icon = if (searchOpen) Icons.Outlined.Close else Icons.Outlined.Search,
                    contentDescription = if (searchOpen) "Close search" else "Search in chat",
                    onClick = onSearch,
                )
            }
            if (pinCount > 0) {
                PinnedHeaderButton(count = pinCount, onClick = onPinned)
            }
            Box {
                HeaderIconButton(
                    icon = Icons.Outlined.MoreVert,
                    contentDescription = "Chat menu",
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
                    ChatMenuItem(Icons.Outlined.Info, "Chat info") {
                        onMenuChange(false)
                        onInfo()
                    }
                    ChatMenuItem(Icons.Outlined.ContentCopy, "Copy Syna ID") {
                        onMenuChange(false)
                        copyText(context, "Syna ID", peerId)
                    }
                    ChatMenuItem(Icons.Outlined.MarkChatUnread, "Mark unread") {
                        onMenuChange(false)
                        onMarkUnread()
                    }
                    ChatMenuItem(
                        icon = Icons.Outlined.FileDownload,
                        text = "Export chat",
                        description = "Export chat as plain text",
                    ) {
                        onMenuChange(false)
                        onExport()
                    }
                    ChatMenuItem(Icons.Outlined.DeleteOutline, "Clear chat", destructive = true) {
                        onMenuChange(false)
                        onClear()
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatMenuItem(
    icon: ImageVector,
    text: String,
    destructive: Boolean = false,
    description: String = text,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .widthIn(min = 190.dp)
            .defaultMinSize(minHeight = 48.dp)
            .clickable(role = Role.Button, onClickLabel = text, onClick = onClick)
            .a11yLabel(description)
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (destructive) LocalSynaVisuals.current.danger else LocalSynaVisuals.current.mutedText,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(11.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (destructive) LocalSynaVisuals.current.danger else MaterialTheme.colorScheme.onSurface,
        )
    }
}

private sealed interface ChatRow {
    val key: String

    data class Stamp(val timestamp: Long) : ChatRow {
        override val key: String = "stamp-$timestamp"
    }

    data class Message(val message: ChatMessage, val showStatus: Boolean) : ChatRow {
        override val key: String = message.id
    }
}

private fun buildChatRows(messages: List<ChatMessage>): List<ChatRow> {
    val rows = mutableListOf<ChatRow>()
    var previousTimestamp: Long? = null
    messages.forEachIndexed { index, message ->
        if (shouldShowStamp(previousTimestamp, message.timestamp)) {
            rows += ChatRow.Stamp(message.timestamp)
        }
        val next = messages.getOrNull(index + 1)
        val lastOfRun = message.outgoing && (next == null || !next.outgoing)
        rows += ChatRow.Message(message = message, showStatus = lastOfRun)
        previousTimestamp = message.timestamp
    }
    return rows
}

@Composable
private fun TimeStampRow(timestamp: Long) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = LocalSynaVisuals.current.surface.copy(alpha = 0.72f),
            border = BorderStroke(0.5.dp, LocalSynaVisuals.current.outline.copy(alpha = 0.5f)),
        ) {
            Text(
                text = formatMessageStamp(timestamp),
                style = MaterialTheme.typography.labelSmall,
                color = LocalSynaVisuals.current.mutedText,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    serverId: String,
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
        val bubbleShape = if (message.outgoing) {
            RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)
        } else {
            RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start,
        ) {
            Column(
                horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
                modifier = Modifier.widthIn(max = bubbleMax),
            ) {
                Surface(
                    shape = bubbleShape,
                    color = if (message.outgoing) visuals.outgoingBubble else visuals.incomingBubble,
                    border = when {
                        // A brief accent ring makes the search result easy to spot
                        // after the chat list scrolls to it.
                        highlighted -> BorderStroke(2.dp, visuals.accent)
                        message.outgoing -> BorderStroke(0.5.dp, visuals.accent.copy(alpha = 0.16f))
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
                                    text = " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                text = "Not sent · Tap to retry",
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
                                    text = " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                text = "Sending…",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                                modifier = Modifier
                                    .padding(end = 2.dp)
                                    .politeLiveRegion(),
                            )
                        }
                        MessageStatus.QUEUED -> Row(verticalAlignment = Alignment.CenterVertically) {
                            if (edited != null) {
                                EditedMarker()
                                Text(
                                    text = " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = visuals.accent,
                                modifier = Modifier.size(11.dp),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "Queued — not sent",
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
                                text = " · ",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                            )
                            Text(
                                text = "Cancel",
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
                                    text = " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                text = "Cancelled — not sent",
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.mutedText,
                            )
                        }
                        else -> Row(verticalAlignment = Alignment.CenterVertically) {
                            if (edited != null) {
                                EditedMarker()
                                Text(
                                    text = " · ",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.mutedText,
                                )
                            }
                            Text(
                                text = if (message.status == MessageStatus.SEEN) "Seen" else "Sent",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (message.status == MessageStatus.SEEN) visuals.accent else visuals.mutedText,
                            )
                            Spacer(Modifier.width(3.dp))
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                tint = if (message.status == MessageStatus.SEEN) visuals.accent else visuals.mutedText,
                                modifier = Modifier.size(11.dp),
                            )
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
                        "the connection returns, and the bubble stays in this chat as " +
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
internal fun rememberMaterializedAttachment(
    blobId: String,
    localPath: String?,
    serverId: String,
): MaterializedAttachment {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { LocalAttachmentStore.forContext(context) }
    val state by produceState(
        initialValue = MaterializedAttachment(file = null, loading = true),
        key1 = blobId,
        key2 = localPath,
        key3 = serverId,
    ) {
        value = MaterializedAttachment(file = null, loading = true)
        val file = withContext(Dispatchers.IO) {
            runCatching { store.materialize(blobId, serverId) }.getOrNull()
        }
        value = MaterializedAttachment(file = file, loading = false)
    }
    return state
}

internal data class MaterializedAttachment(
    val file: File?,
    val loading: Boolean,
)

@Composable
internal fun AttachmentContent(
    message: ChatMessage,
    serverId: String,
    onDownload: (String) -> Unit,
) {
    val attachment = message.attachment ?: return
    val context = LocalContext.current
    val kind = message.kind
    if (kind == "voice") {
        VoiceContent(message = message, serverId = serverId, onDownload = onDownload)
        return
    }
    val materialized = rememberMaterializedAttachment(
        blobId = attachment.blobId,
        localPath = attachment.localPath,
        serverId = serverId,
    )
    val local = materialized.file
    if (kind == "image") {
        if (local != null) {
            val bitmap by produceState<ImageBitmap?>(initialValue = null, local.absolutePath) {
                value = withContext(Dispatchers.IO) {
                    decodeSampledBitmap(local.absolutePath, 1280, 1280)?.asImageBitmap()
                }
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = attachment.fileName ?: "Photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .widthIn(max = 280.dp)
                        .height(190.dp)
                        .clickable {
                            openAttachment(context, local.absolutePath, attachment.mime)
                        },
                )
            } else {
                AttachmentDownloadCard(
                    title = "Photo could not be decoded",
                    subtitle = "Tap to retry",
                    attachment = attachment,
                    onClick = { onDownload(message.id) },
                )
            }
        } else {
            val opening = materialized.loading && attachment.downloadState == "ready"
            AttachmentDownloadCard(
                title = "Photo",
                subtitle = when {
                    opening -> "Opening…"
                    attachment.downloadState == "downloading" ->
                        downloadProgressLabel(attachment.progress)
                    attachment.downloadState == "failed" -> "Download failed · Tap to retry"
                    else -> "Tap to download"
                },
                attachment = attachment,
                onClick = {
                    if (!opening && attachment.downloadState != "downloading") {
                        onDownload(message.id)
                    }
                },
                autoDownload = attachment.downloadState == "pending",
                onAutoDownload = { onDownload(message.id) },
                messageId = message.id,
            )
        }
    } else {
        val isVoice = kind == "voice"
        val opening = materialized.loading && attachment.downloadState == "ready"
        AttachmentDownloadCard(
            title = if (isVoice) {
                "Voice message"
            } else {
                attachment.fileName ?: "File"
            },
            subtitle = when {
                isVoice && attachment.durationMs != null ->
                    "${attachment.durationMs / 1000}s"
                local != null -> "Tap to open · ${formatBytes(attachment.plaintextSize)}"
                opening -> "Opening…"
                attachment.downloadState == "downloading" ->
                    downloadProgressLabel(attachment.progress)
                attachment.downloadState == "failed" -> "Download failed · Tap to retry"
                else -> "${formatBytes(attachment.plaintextSize)} · Tap to download"
            },
            attachment = attachment,
            onClick = {
                if (local != null) {
                    openAttachment(context, local.absolutePath, attachment.mime)
                } else if (!opening && attachment.downloadState != "downloading") {
                    onDownload(message.id)
                }
            },
            icon = if (isVoice) null else Icons.Outlined.InsertDriveFile,
        )
    }
}

@Composable
internal fun AttachmentDownloadCard(
    title: String,
    subtitle: String,
    attachment: MessageAttachment,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = Icons.Outlined.InsertDriveFile,
    autoDownload: Boolean = false,
    onAutoDownload: () -> Unit = {},
    messageId: String? = null,
) {
    val visuals = LocalSynaVisuals.current
    if (autoDownload) {
        LaunchedEffect(messageId) { onAutoDownload() }
    }
    Row(
        modifier = Modifier
            .widthIn(min = 190.dp, max = 280.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(visuals.accent.copy(alpha = 0.16f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon ?: Icons.Outlined.FileDownload,
                contentDescription = null,
                tint = visuals.accent,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
                modifier = Modifier.politeLiveRegion(),
            )
        }
    }
}

internal fun openAttachment(context: android.content.Context, path: String, mime: String) {
    runCatching {
        val file = File(path)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime.ifBlank { "application/octet-stream" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MiB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.0f KiB".format(bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
private fun EmptyChat(
    name: String,
    avatarPath: String?,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        InitialAvatar(
            name = name,
            seed = name,
            size = 72.dp,
            ring = visuals.accent.copy(alpha = 0.7f),
            avatarPath = avatarPath,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = visuals.surface.copy(alpha = 0.82f),
            border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.55f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = visuals.accent,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "End-to-end encrypted",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Send the first message. Only the two of you can read this conversation.",
            style = MaterialTheme.typography.bodyMedium,
            color = visuals.mutedText,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Composer(
    text: String,
    onTextChange: (String) -> Unit,
    connected: Boolean,
    enabled: Boolean = true,
    onSend: (String) -> Unit,
    onAttach: () -> Unit,
    onTyping: () -> Unit,
    onVoice: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val active = connected && enabled
    val canCompose = enabled
    val canSend = text.isNotBlank() && enabled
    val sendScale by animateFloatAsState(if (canSend) 1f else 0.92f, label = "send-scale")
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
                    .clickable(enabled = active, onClick = onAttach),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.AttachFile,
                    contentDescription = "Attach file",
                    tint = if (active) visuals.mutedText else visuals.outline,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            BasicTextField(
                value = text,
                onValueChange = { updated ->
                    val bounded = updated.take(8000)
                    if (bounded != text) {
                        onTextChange(bounded)
                        if (active && bounded.isNotEmpty()) onTyping()
                    }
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
                            .border(
                                width = 1.dp,
                                color = visuals.outline.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(22.dp),
                            )
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (text.isEmpty()) {
                            Text(
                                text = when {
                                    !enabled -> "Contact blocked"
                                    !connected -> "Message will queue"
                                    else -> "Message"
                                },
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
                    .clickable(enabled = active, onClick = onVoice),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.Mic,
                    contentDescription = "Record voice message",
                    tint = if (active) visuals.mutedText else visuals.outline,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .scale(sendScale)
                    .clip(CircleShape)
                    .background(if (canSend) visuals.accent else visuals.raised)
                    .clickable(enabled = canSend) {
                        val body = text.trim()
                        if (body.isNotEmpty()) onSend(body)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Send,
                    contentDescription = "Send",
                    tint = if (canSend) visuals.onAccent else visuals.mutedText,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatInfoScreen(
    snapshot: UiSnapshot,
    name: String,
    peerId: String,
    human: String,
    messages: List<ChatMessage>,
    contact: Contact?,
    identitySigningPublic: String,
    onBack: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onShowQr: () -> Unit,
    onRefresh: () -> Unit,
    onDeleteContact: () -> Unit,
    blocked: Boolean,
    onSetBlocked: (Boolean) -> Unit,
    mutedUntil: Long,
    onSetMuteDuration: (Int?) -> Unit,
    archived: Boolean,
    onSetArchived: (Boolean) -> Unit,
    disappearingMs: Long,
    onSetDisappearing: (Long) -> Unit,
    burnMs: Long,
    onSetBurnAfterRead: (Long) -> Unit,
    onSetVerified: (Boolean) -> Unit,
    onDownloadAttachment: (String) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val state = snapshot.state
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDeleteContact by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var showDisappearing by remember { mutableStateOf(false) }
    var showMuteOptions by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val muted = state.isMutedNow(peerId, now)
    val safety = remember(identitySigningPublic, contact?.signingPublic) {
        val self = identitySigningPublic.takeIf { it.isNotBlank() }?.base64UrlBytes()
        val peer = contact?.signingPublic?.takeIf { it.isNotBlank() }?.base64UrlBytes()
        if (self != null && peer != null) {
            runCatching { safetyNumber(self, peer) }.getOrNull()
        } else {
            null
        }
    }
    val groupedSafety = remember(safety) {
        safety?.split(' ')?.chunked(4)?.joinToString("\n") { it.joinToString(" ") }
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
                    icon = Icons.AutoMirrored.Outlined.ArrowBackIos,
                    contentDescription = "Back",
                    onClick = onBack,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Chat info",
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
                    InitialAvatar(
                        name = name,
                        seed = peerId,
                        size = 82.dp,
                        ring = if (contact?.verified == true) BadgeGold else visuals.accent.copy(alpha = 0.75f),
                        avatarPath = contact?.avatarPath,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        name,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.headingSemantics(),
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = human,
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        InfoPill("Copy ID", onClick = onCopy)
                        InfoPill("Share QR", onClick = onShowQr)
                    }
                    Spacer(Modifier.height(26.dp))
                }
            }
            item {
                ConversationMediaSections(
                    messages = messages,
                    serverId = state.serverIdHex,
                    onDownloadAttachment = onDownloadAttachment,
                )
                SectionLabel("Encryption")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    SettingRow(
                        title = "End-to-end encrypted",
                        subtitle = "Syna Protocol v0.1 · Suite Classic",
                        icon = Icons.Outlined.Lock,
                    )
                }
                Spacer(Modifier.height(22.dp))
                SectionLabel("Verify")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = if (contact?.verified == true) BadgeGold else visuals.mutedText,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Safety number", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(
                                    if (contact?.verified == true) "Safety number verified" else "Compare these digits in person",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = visuals.mutedText,
                                )
                            }
                            if (contact?.verified == true) {
                                BadgeCheck(color = BadgeGold, modifier = Modifier.size(20.dp))
                            }
                        }
                        if (contact?.keyChangedAt?.let { it > 0 } == true && contact.verified != true) {
                            Spacer(Modifier.height(10.dp))
                            InlineNotice(
                                text = "This contact's identity key changed since you added them. " +
                                    "Compare the safety number in person before trusting this chat.",
                                tone = NoticeTone.WARNING,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        if (groupedSafety != null) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = visuals.raised,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = groupedSafety,
                                    style = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 1.sp),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                InfoPill("Copy") { copyText(context, "Safety number", safety.orEmpty()) }
                                InfoPill(if (contact?.verified == true) "Unmark" else "Mark safety number") {
                                    onSetVerified(contact?.verified != true)
                                }
                                InfoPill("Refresh profile") { onRefresh() }
                            }
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Refresh this contact to load their signing key before verifying.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = visuals.mutedText,
                                    modifier = Modifier.weight(1f),
                                )
                                InfoPill("Refresh profile") { onRefresh() }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
                SectionLabel("On this device")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    SettingRow(
                        title = if (blocked) "Unblock contact" else "Block contact",
                        subtitle = if (blocked) {
                            "Direct messages will be delivered and shown normally again."
                        } else {
                            "New direct messages are discarded on this device; shared groups still work."
                        },
                        icon = Icons.Outlined.Block,
                        destructive = !blocked,
                        onClick = {
                            if (blocked) onSetBlocked(false) else confirmBlock = true
                        },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Mute notifications",
                        subtitle = "Messages stay encrypted and arrive normally; only notifications are silenced.",
                        value = muteSummaryLabel(mutedUntil, muted),
                        icon = if (muted) Icons.Outlined.NotificationsNone else Icons.Outlined.NotificationsOff,
                        onClick = { showMuteOptions = true },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = if (archived) "Unarchive chat" else "Archive chat",
                        subtitle = if (archived) {
                            "Move this chat back to the Chats list."
                        } else {
                            "Hide this chat from Chats without deleting messages or muting notifications."
                        },
                        icon = Icons.Outlined.Archive,
                        onClick = { onSetArchived(!archived) },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Disappearing messages",
                        value = when {
                            burnMs > 0 -> "Burn ${formatBurnAfterRead(burnMs)} after reading"
                            else -> formatDisappearing(disappearingMs)
                        },
                        subtitle = "Off by default. Timed or burn-after-reading messages delete on both devices.",
                        icon = Icons.Outlined.Schedule,
                        onClick = { showDisappearing = true },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Messages",
                        value = messages.size.toString(),
                        icon = Icons.Outlined.ChatBubbleOutline,
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Clear chat",
                        icon = Icons.Outlined.DeleteOutline,
                        destructive = true,
                        onClick = { confirmClear = true },
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f), modifier = Modifier.padding(start = 48.dp))
                    SettingRow(
                        title = "Delete contact",
                        subtitle = "Remove this contact, chat history, and session from this device.",
                        icon = Icons.Outlined.DeleteOutline,
                        destructive = true,
                        onClick = { confirmDeleteContact = true },
                    )
                }
                Spacer(Modifier.height(22.dp))
                SectionLabel("Server")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ServerAvatar(
                            size = 42.dp,
                            connected = snapshot.connected,
                            avatarPath = state.serverAvatarPath,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.serverName.ifBlank { "Syna server" },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = formatServerIdHuman(state.serverIdHex),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = visuals.mutedText,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "This server sees names, avatars, and connection metadata. " +
                                    "It never sees message contents. Full details are in " +
                                    "Profile → Server.",
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                            )
                        }
                    }
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f))
                    SettingRow(
                        title = "Copy server ID",
                        subtitle = "Share this ID only with people who should verify this server.",
                        icon = Icons.Outlined.ContentCopy,
                        onClick = {
                            copyText(
                                context,
                                "Server ID",
                                formatServerIdHuman(state.serverIdHex),
                            )
                        },
                    )
                }
                Spacer(Modifier.height(22.dp))
                Text(
                    text = "No backup. This device is the only copy.",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(20.dp))
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear this chat?") },
            text = {
                Text("This removes the messages in this chat from this device. The other person keeps their copy.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClear()
                }) {
                    Text("Clear", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
    if (showDisappearing) {
        DisappearingMessagesDialog(
            currentMs = disappearingMs,
            currentBurnMs = burnMs,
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
    if (confirmBlock) {
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text("Block ${name}?") },
            text = {
                Text(
                    "New direct messages from this contact will be decrypted and discarded on this " +
                        "device. They are not notified. Shared group messages still arrive, and this " +
                        "is a local-only block.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmBlock = false
                    onSetBlocked(true)
                }) {
                    Text("Block", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBlock = false }) { Text("Cancel") }
            },
        )
    }
    if (confirmDeleteContact) {
        AlertDialog(
            onDismissRequest = { confirmDeleteContact = false },
            title = { Text(if (name.isBlank()) "Delete contact?" else "Delete $name?") },
            text = {
                Text(
                    "This removes the contact and this device's 1:1 chat history from Contacts. " +
                        "A hidden local profile and encryption session stay so shared groups and " +
                        "later messages keep working. Their server identity and group memberships " +
                        "are unchanged. This is not a block: they can message you again or be added again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteContact = false
                    onDeleteContact()
                }) {
                    Text("Delete", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteContact = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
fun InfoPill(text: String, onClick: () -> Unit) {
    val visuals = LocalSynaVisuals.current
    Surface(
        shape = RoundedCornerShape(50),
        color = visuals.accent.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, visuals.accent.copy(alpha = 0.35f)),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = visuals.accent,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QrSheet(name: String, human: String, onDismiss: () -> Unit) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                name,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(human, style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
            Spacer(Modifier.height(18.dp))
            QrCode(payload = human, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp))
            Spacer(Modifier.height(16.dp))
            Text(
                "Scan or copy this ID to verify the contact in person.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
                textAlign = TextAlign.Center,
            )
        }
    }
}
