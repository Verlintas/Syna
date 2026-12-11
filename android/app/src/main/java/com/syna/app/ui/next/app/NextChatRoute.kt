package com.syna.app.ui.next.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.syna.app.security.ClipContentKind
import com.syna.app.security.SensitiveClipboard
import com.syna.app.data.CreatedGroupInvite
import com.syna.app.data.GroupInviteSummary
import com.syna.app.data.GroupJoinRequest
import com.syna.app.data.LocalAttachmentStore
import com.syna.app.data.MUTE_DURATION_ALWAYS
import com.syna.app.data.ReplyTo
import com.syna.app.data.SynaRepository
import com.syna.app.data.UiSnapshot
import com.syna.app.data.contactFor
import com.syna.app.data.displayNameFor
import com.syna.app.data.forwardTargets
import com.syna.app.data.groupFor
import com.syna.app.data.isMutedNow
import com.syna.app.data.messagesFor
import com.syna.app.data.reactionTargetRef
import com.syna.app.data.visibleContacts
import com.syna.app.ui.CHAT_EXPORT_MIME_TYPE
import com.syna.app.ui.CHAT_EXPORT_WARNING
import com.syna.app.ui.ChatExportRequest
import com.syna.app.ui.chatExportFileName
import com.syna.app.ui.writeChatExport
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassDialogTone
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.media.openLocalAttachment
import com.syna.app.ui.next.media.shareLocalAttachment
import com.syna.app.ui.next.screens.chat.ChatScreen
import com.syna.app.ui.next.screens.group.GroupChatScreen
import com.syna.app.ui.next.screens.media.MediaViewerScreen
import com.syna.app.ui.next.screens.settings.WallpaperBackground
import com.syna.app.ui.next.state.chat.AttachmentOption
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.ChatUiState
import com.syna.app.ui.next.state.chat.ComposerUiState
import com.syna.app.ui.next.state.chat.DeliveryState
import com.syna.app.ui.next.state.chat.GroupActions
import com.syna.app.ui.next.state.chat.GroupInviteUi
import com.syna.app.ui.next.state.chat.GroupMemberAction
import com.syna.app.ui.next.state.chat.GroupMemberUi
import com.syna.app.ui.next.state.chat.MediaItemUi
import com.syna.app.ui.next.state.chat.MediaTransferState
import com.syna.app.ui.next.state.chat.MediaTransferUi
import com.syna.app.ui.next.state.chat.MediaViewerActions
import com.syna.app.ui.next.state.chat.MediaViewerUiState
import com.syna.app.ui.next.state.chat.MessageContent
import com.syna.app.ui.next.state.chat.ReplyTargetUi
import com.syna.app.ui.next.state.chat.VoiceRecordingUi
import com.syna.app.ui.next.state.chat.WallpaperUi
import com.syna.app.ui.next.state.chat.previewForMessage
import com.syna.app.ui.next.theme.LocalSynaColors
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One index page per conversation read (matches the database default). */
private const val CHAT_WINDOW_LIMIT = 60

private class NextChatSession(initialDraft: String) {
    var draft by mutableStateOf(initialDraft)
    var draftBeforeEdit by mutableStateOf<String?>(null)
    var lastSendText by mutableStateOf("")
    var lastSendAt by mutableStateOf(0L)
    var reply by mutableStateOf<ReplySnippetTarget?>(null)
    var edit by mutableStateOf<EditTarget?>(null)
    var searchOpen by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var mediaViewer by mutableStateOf<MediaViewerUiState?>(null)
    var forwardSource by mutableStateOf<ChatMessageUi?>(null)
    var forwardBusy by mutableStateOf(false)
    var forwardError by mutableStateOf<String?>(null)
    var addMemberOpen by mutableStateOf(false)
    var profileMember by mutableStateOf<GroupMemberUi?>(null)
    var groupBusy by mutableStateOf(false)
    var groupError by mutableStateOf<String?>(null)
}

@Composable
fun NextChatRoute(
    snapshot: UiSnapshot,
    repository: SynaRepository,
    peerIdHex: String,
    expectedServerId: String?,
    targetMessageId: String?,
    wallpaper: WallpaperUi,
    onBack: () -> Unit,
    onOpenContact: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onShowToast: (String, String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = snapshot.state
    val isGroup = state.groupFor(peerIdHex) != null
    val store = remember(context) { LocalAttachmentStore.forContext(context) }
    val prefs = remember(context) { NextUiPreferences(context) }
    val session = remember(peerIdHex) {
        NextChatSession(state.draftsByPeer[peerIdHex].orEmpty())
    }
    val recorder = rememberNextVoiceRecorder()
    var pendingVoiceStart by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var pendingSave by remember { mutableStateOf<Pair<MediaItemUi, File>?>(null) }
    var pendingExport by remember { mutableStateOf<ChatExportRequest?>(null) }
    var confirmExport by remember { mutableStateOf(false) }
    var faved by remember { mutableStateOf(prefs.favoriteMediaIds) }
    var groupInvites by remember(peerIdHex) { mutableStateOf<List<GroupInviteUi>>(emptyList()) }
    var groupRequests by remember(peerIdHex) {
        mutableStateOf<List<GroupJoinRequest>>(emptyList())
    }
    val group = state.groupFor(peerIdHex)

    // MET-02 window: the chat renders pages read through the blind index, not
    // the whole hydrated history. The newest page is refreshed when the sealed
    // message list changes; scrolling to the top asks for one older page keyed
    // by the oldest loaded (time_bucket, message_id).
    var newestWindow by remember(peerIdHex, expectedServerId) {
        mutableStateOf<List<com.syna.app.data.ChatMessage>>(emptyList())
    }
    var olderWindow by remember(peerIdHex, expectedServerId) {
        mutableStateOf<List<com.syna.app.data.ChatMessage>>(emptyList())
    }
    var hasMoreOlder by remember(peerIdHex, expectedServerId) { mutableStateOf(false) }
    var loadingOlder by remember(peerIdHex, expectedServerId) { mutableStateOf(false) }
    LaunchedEffect(peerIdHex, expectedServerId, state.messages) {
        val loaded = runCatching {
            repository.conversationWindow(peerIdHex, limit = CHAT_WINDOW_LIMIT)
        }
        newestWindow = loaded.getOrElse {
            // A store failure must not blank an otherwise readable chat; the
            // normal path never uses the hydrated list.
            state.messages.filter { it.peerIdHex == peerIdHex }
        }
        if (olderWindow.isNotEmpty()) {
            // Keep already-loaded older pages in sync with edits/deletes and
            // drop any row the refreshed newest page now owns.
            val live = state.messages.associateBy { it.id }
            val newestIds = newestWindow.mapTo(HashSet()) { it.id }
            olderWindow = olderWindow.mapNotNull { live[it.id] }
                .filterNot { it.id in newestIds }
        }
        if (olderWindow.isEmpty()) {
            hasMoreOlder = newestWindow.size >= CHAT_WINDOW_LIMIT
        }
    }
    val windowMessages = remember(olderWindow, newestWindow) {
        (olderWindow + newestWindow)
            .distinctBy { it.id }
            .sortedWith(compareBy({ it.timestamp }, { it.id }))
    }
    fun loadOlderWindow() {
        if (loadingOlder || !hasMoreOlder) return
        val oldest = olderWindow.firstOrNull() ?: newestWindow.firstOrNull() ?: return
        loadingOlder = true
        scope.launch {
            val page = runCatching {
                repository.conversationWindow(
                    conversationId = peerIdHex,
                    beforeTimeBucket = com.syna.app.data.stateTimeBucket(oldest.timestamp),
                    beforeMessageId = oldest.id,
                    limit = CHAT_WINDOW_LIMIT,
                )
            }.getOrDefault(emptyList())
            hasMoreOlder = page.size >= CHAT_WINDOW_LIMIT
            olderWindow = (page + olderWindow).distinctBy { it.id }
            loadingOlder = false
        }
    }

    fun refreshJoinRequests() {
        if (group == null) return
        scope.launch {
            groupRequests = runCatching {
                withContext(Dispatchers.IO) {
                    repository.listGroupJoinRequestsForReview(peerIdHex)
                }
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(peerIdHex, group?.updatedAt, group?.revision) {
        if (group != null) {
            val result = runCatching { repository.listGroupInvites(group.groupIdHex) }
            result.onSuccess { summaries ->
                groupInvites = summaries.map { it.toGroupInviteUi(peerIdHex, group.name) }
            }
            result.exceptionOrNull()?.let { failure ->
                onShowToast(
                    failure.message?.takeIf { it.isNotBlank() }
                        ?: "Could not load the group invites",
                    null,
                )
            }
            refreshJoinRequests()
        }
    }
    LaunchedEffect(peerIdHex, state.messages.size, snapshot.connected) {
        repository.markRead(peerIdHex, expectedServerId = expectedServerId)
    }
    LaunchedEffect(session.draft, peerIdHex, session.edit?.messageId) {
        // While editing, the field holds the message text, not a draft. Persisting
        // it would overwrite the draft the user had before starting the edit.
        if (session.edit != null) return@LaunchedEffect
        if (session.draft == state.draftsByPeer[peerIdHex].orEmpty()) return@LaunchedEffect
        delay(300)
        runCatching {
            repository.setDraft(peerIdHex, session.draft, expectedServerId = expectedServerId)
        }
    }
    // Typing is a state, not a keystroke event: start when the composer becomes
    // non-empty, keep the short-lived remote indicator alive while it stays
    // non-empty, and stop the loop on send/clear. No per-character network work.
    LaunchedEffect(peerIdHex, session.draft.isNotBlank(), session.edit?.messageId, isGroup) {
        if (isGroup || session.draft.isBlank() || session.edit != null) return@LaunchedEffect
        while (true) {
            repository.sendTyping(peerIdHex)
            delay(3_000)
        }
    }
    DisposableEffect(peerIdHex) {
        onDispose {
            recorder.cancel()
            // Leaving mid-edit must keep the pre-edit draft, never the message
            // text that happened to be in the field.
            val draft = if (session.edit != null) {
                session.draftBeforeEdit.orEmpty()
            } else {
                session.draft
            }
            if (draft.isNotBlank()) {
                scope.launch {
                    runCatching {
                        repository.setDraft(
                            peerIdHex,
                            draft,
                            expectedServerId = expectedServerId,
                        )
                    }
                }
            }
        }
    }
    fun sendAttachment(uri: Uri, option: AttachmentOption) {
        val reply = session.reply?.toReplyTo()
        session.reply = null
        session.draft = ""
        val label = when (option) {
            AttachmentOption.PHOTO, AttachmentOption.CAMERA -> "photo"
            AttachmentOption.AUDIO -> "audio file"
            AttachmentOption.FILE -> "file"
            AttachmentOption.CONTACT -> "contact card"
        }
        scope.launch {
            val failure = runCatching {
                if (isGroup) {
                    repository.sendGroupAttachment(
                        peerIdHex,
                        uri,
                        reply,
                        expectedServerId = expectedServerId,
                    )
                } else {
                    repository.sendAttachment(
                        peerIdHex,
                        uri,
                        reply,
                        expectedServerId = expectedServerId,
                    )
                }
            }.exceptionOrNull()
            if (failure != null) {
                onShowToast(
                    failure.message?.takeIf { it.isNotBlank() } ?: "Could not send the $label",
                    null,
                )
            }
        }
    }

    fun launchSendVoice(file: File, durationMs: Long) {
        val reply = session.reply?.toReplyTo()
        session.reply = null
        scope.launch {
            val failure = runCatching {
                if (isGroup) {
                    repository.sendGroupVoice(
                        peerIdHex,
                        file.absolutePath,
                        durationMs,
                        reply,
                        expectedServerId = expectedServerId,
                    )
                } else {
                    repository.sendVoice(
                        peerIdHex,
                        file.absolutePath,
                        durationMs,
                        reply,
                        expectedServerId = expectedServerId,
                    )
                }
            }.exceptionOrNull()
            runCatching { file.delete() }
            if (failure != null) {
                onShowToast(
                    failure.message?.takeIf { it.isNotBlank() } ?: "Could not send the voice message",
                    null,
                )
            }
        }
    }

    fun sendVoiceNow() {
        val recorded = recorder.stop()
        if (recorded == null) {
            onShowToast("Hold the microphone a little longer", null)
        } else {
            launchSendVoice(recorded.file, recorded.durationMs)
        }
    }

    LaunchedEffect(recorder.recording != null) {
        while (recorder.recording != null) {
            delay(80)
            recorder.tick()
            if ((recorder.recording?.elapsedMs ?: 0L) >= 300_000L) {
                val recorded = recorder.stop() ?: break
                launchSendVoice(recorded.file, recorded.durationMs)
                break
            }
        }
    }

    val audioPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted && pendingVoiceStart) {
            pendingVoiceStart = false
            if (!recorder.start()) {
                onShowToast("Could not start the microphone", null)
            }
        }
    }
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) sendAttachment(uri, AttachmentOption.PHOTO)
    }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) sendAttachment(uri, AttachmentOption.FILE)
    }
    val audioPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) sendAttachment(uri, AttachmentOption.AUDIO)
    }
    val takePicture = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { ok ->
        val uri = cameraUri
        cameraUri = null
        if (ok && uri != null) sendAttachment(uri, AttachmentOption.CAMERA)
    }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pending = pendingSave
        pendingSave = null
        if (uri != null && pending != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val output = context.contentResolver.openOutputStream(uri)
                            ?: error("No output stream")
                        output.use { out -> pending.second.inputStream().use { it.copyTo(out) } }
                    }.isSuccess
                }
                onShowToast(
                    if (ok) "Saved ${pending.first.title}" else "Could not save the file",
                    null,
                )
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CHAT_EXPORT_MIME_TYPE),
    ) { uri ->
        val request = pendingExport
        pendingExport = null
        if (uri != null && request != null) {
            scope.launch {
                val failure = runCatching {
                    withContext(Dispatchers.IO) {
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: error("The selected document could not be opened.")
                        output.use { stream ->
                            writeChatExport(
                                output = stream,
                                contactName = request.contactName,
                                synaId = request.synaId,
                                messages = request.messages,
                                exportedAtMs = request.exportedAtMs,
                            )
                        }
                    }
                }.exceptionOrNull()
                onShowToast(
                    failure?.message?.takeIf { it.isNotBlank() }
                        ?: "Chat exported as plain text",
                    null,
                )
            }
        }
    }

    fun launchCamera() {
        val directory = File(context.cacheDir, "syna-open").apply { mkdirs() }
        val file = File(directory, "camera-${UUID.randomUUID()}.jpg")
        val uri = runCatching {
            FileProvider.getUriForFile(context, context.packageName + ".files", file)
        }.getOrNull()
        if (uri == null) {
            onShowToast("The camera could not be opened", null)
            return
        }
        cameraUri = uri
        runCatching { takePicture.launch(uri) }.onFailure {
            cameraUri = null
            onShowToast("The camera could not be opened", null)
        }
    }

    fun beginVoice() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            if (!recorder.start()) onShowToast("Could not start the microphone", null)
        } else {
            pendingVoiceStart = true
            audioPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun openAttachment(message: ChatMessageUi) {
        val (blobId, mime, name) = when (val content = message.content) {
            is MessageContent.File -> Triple(content.blobId, content.mime, content.fileName)
            is MessageContent.Image -> Triple(content.blobId, "image/*", "Photo")
            is MessageContent.Voice -> Triple(content.blobId, "audio/mp4", "Voice message")
            else -> Triple(null, "", "")
        }
        if (blobId.isNullOrBlank()) {
            onShowToast("This message has no attachment", null)
            return
        }
        scope.launch {
            var file = withContext(Dispatchers.IO) {
                runCatching { store.materialize(blobId, expectedServerId.orEmpty()) }.getOrNull()
            }
            if (file == null) {
                val failure = runCatching { repository.downloadAttachment(message.id) }
                    .exceptionOrNull()
                if (failure != null) {
                    onShowToast(
                        failure.message?.takeIf { it.isNotBlank() } ?: "Could not download $name",
                        null,
                    )
                    return@launch
                }
                file = withContext(Dispatchers.IO) {
                    runCatching { store.materialize(blobId, expectedServerId.orEmpty()) }.getOrNull()
                }
            }
            val opened = file?.let { openLocalAttachment(context, it, mime) } == true
            if (!opened) onShowToast("$name could not be opened", null)
        }
    }

    fun openMedia(message: ChatMessageUi?) {
        val items = snapshot.mediaItemsFor(peerIdHex)
        if (items.isEmpty()) {
            onShowToast("No media in this conversation yet", null)
            return
        }
        val index = message?.let { target ->
            items.indexOfFirst { it.id == target.id }.coerceAtLeast(0)
        } ?: 0
        session.mediaViewer = MediaViewerUiState(
            title = state.displayNameFor(peerIdHex),
            items = items,
            initialIndex = index,
            loading = message?.content is MessageContent.Image,
        )
        val image = message?.content as? MessageContent.Image
        if (image?.blobId != null) {
            scope.launch {
                val local = withContext(Dispatchers.IO) {
                    runCatching {
                        store.materialize(image.blobId, image.serverId)
                    }.getOrNull()
                }
                if (local == null) {
                    runCatching { repository.downloadAttachment(message.id) }
                }
                session.mediaViewer = session.mediaViewer?.copy(loading = false)
            }
        }
    }

    fun copyMessage(message: ChatMessageUi) {
        val text = when (val content = message.content) {
            is MessageContent.Text -> content.text
            is MessageContent.File -> content.fileName
            is MessageContent.Voice -> content.transcript
            is MessageContent.Image -> content.caption
            is MessageContent.Media -> content.title
        }
        if (!text.isNullOrBlank()) {
            SensitiveClipboard.copy(context, ClipContentKind.MESSAGE, text)
            onShowToast("Copied", null)
        }
    }

    fun toggleReaction(messageId: String, emoji: String) {
        val message = state.messages.firstOrNull { it.id == messageId }
        val target = message?.reactionTargetRef()
        if (target == null) {
            onShowToast("This message cannot hold a reaction", null)
            return
        }
        scope.launch { runCatching { repository.toggleReaction(peerIdHex, target, emoji) } }
    }

    val chatState: ChatUiState = snapshot.chatUiState(
        peerIdHex = peerIdHex,
        draft = session.draft,
        reply = session.reply,
        edit = session.edit,
        recording = recorder.recording,
        searchOpen = session.searchOpen,
        searchQuery = session.searchQuery,
        windowMessages = windowMessages,
        hasMoreOlder = hasMoreOlder,
    )

    val chatActions = ChatActions(
        onBack = {
            recorder.cancel()
            repository.setActiveChat(null)
            onBack()
        },
        onOpenProfile = { onOpenContact(peerIdHex) },
        onOpenInfo = {},
        onStartCall = { onShowToast("Calls are not available in this build", null) },
        onToggleMute = {
            scope.launch {
                val nowMuted = state.isMutedNow(peerIdHex)
                runCatching {
                    repository.setMuteDuration(
                        peerIdHex,
                        if (nowMuted) null else MUTE_DURATION_ALWAYS,
                    )
                }
            }
        },
        onToggleArchive = {
            scope.launch {
                runCatching {
                    repository.setArchived(
                        peerIdHex,
                        peerIdHex !in state.archivedPeerIds,
                        expectedServerId = expectedServerId,
                    )
                }
            }
        },
        onToggleBlock = {
            scope.launch {
                runCatching {
                    repository.setBlocked(peerIdHex, peerIdHex !in state.blockedPeerIds)
                }
            }
        },
        onSearch = {
            session.searchOpen = true
            session.searchQuery = ""
        },
        onSearchQueryChange = { session.searchQuery = it },
        onSearchDismiss = { session.searchOpen = false },
        onSearchHit = { session.searchOpen = false },
        onDraftChange = { value ->
            session.draft = value
        },
        onSend = sendLabel@{ text, reply, edit ->
            if (edit != null) {
                scope.launch {
                    val failure = runCatching {
                        withContext(Dispatchers.IO) {
                            repository.editMessage(edit.messageId, text.trim())
                        }
                    }.exceptionOrNull()
                    if (failure == null) {
                        session.edit = null
                        session.draftBeforeEdit = null
                        session.draft = ""
                    } else {
                        onShowToast(failure.message ?: "Could not edit the message", null)
                    }
                }
            } else if (text.isNotBlank()) {
                val body = text.trim()
                val now = System.currentTimeMillis()
                val duplicate = body == session.lastSendText &&
                    now - session.lastSendAt < 1_200L
                if (duplicate) return@sendLabel
                session.lastSendText = body
                session.lastSendAt = now
                val replyTo = session.reply?.toReplyTo()
                session.draft = ""
                session.reply = null
                scope.launch {
                    val failure = runCatching {
                        withContext(Dispatchers.IO) {
                            if (isGroup) {
                                repository.sendGroupMessage(
                                    peerIdHex,
                                    body,
                                    reply = replyTo,
                                    expectedServerId = expectedServerId,
                                )
                            } else {
                                repository.sendMessage(
                                    peerIdHex,
                                    body,
                                    replyTo,
                                    expectedServerId = expectedServerId,
                                )
                            }
                        }
                    }.exceptionOrNull()
                    if (failure != null) {
                        session.lastSendAt = 0L
                        session.draft = body
                        onShowToast(
                            failure.message?.takeIf { it.isNotBlank() } ?: "Could not send",
                            null,
                        )
                    }
                }
            }
        },
        onReply = { message ->
            session.reply = ReplySnippetTarget(
                messageId = message.id,
                senderId = message.senderId,
                senderName = message.senderName,
                preview = previewForMessage(message),
                outgoing = message.outgoing,
            )
        },
        onReplyDismiss = { session.reply = null },
        onEdit = { message ->
            val text = (message.content as? MessageContent.Text)?.text ?: ""
            // Keep the draft that existed before editing. Starting a second edit
            // must not replace it with the first message's text.
            if (session.edit == null) {
                session.draftBeforeEdit = session.draft
            }
            session.edit = EditTarget(message.id, text)
            session.draft = text
            session.reply = null
        },
        onCancelEdit = {
            session.draft = session.draftBeforeEdit.orEmpty()
            session.draftBeforeEdit = null
            session.edit = null
        },
        onDelete = { message ->
            scope.launch {
                runCatching { repository.deleteMessageForMe(message.id) }
            }
        },
        onCopy = ::copyMessage,
        onForward = { message ->
            session.forwardSource = message
            session.forwardError = null
        },
        onPin = { message ->
            scope.launch {
                runCatching { repository.togglePinnedMessage(peerIdHex, message.id) }
            }
        },
        onUnpin = { messageId ->
            scope.launch {
                runCatching { repository.togglePinnedMessage(peerIdHex, messageId) }
            }
        },
        onToggleReaction = ::toggleReaction,
        onRevealBurn = { messageId ->
            scope.launch {
                runCatching {
                    if (isGroup) {
                        repository.markGroupBurnVisible(peerIdHex, setOf(messageId))
                    } else {
                        repository.markBurnVisible(peerIdHex, setOf(messageId))
                    }
                }
            }
        },
        onDownload = { message ->
            scope.launch {
                val failure = runCatching { repository.downloadAttachment(message.id) }
                    .exceptionOrNull()
                if (failure != null) {
                    onShowToast(
                        failure.message?.takeIf { it.isNotBlank() } ?: "Could not download",
                        null,
                    )
                }
            }
        },
        onOpenAttachment = ::openAttachment,
        onOpenMedia = { openMedia(it) },
        onOpenMediaGallery = { openMedia(null) },
        onRetry = { message ->
            scope.launch { runCatching { repository.retryMessage(message.id) } }
        },
        onCancelQueued = { message ->
            scope.launch {
                runCatching {
                    repository.cancelQueuedMessage(message.id, expectedServerId = expectedServerId)
                }
            }
        },
        onAttach = { option ->
            when (option) {
                AttachmentOption.PHOTO -> photoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
                AttachmentOption.CAMERA -> launchCamera()
                AttachmentOption.FILE -> filePicker.launch(arrayOf("*/*"))
                AttachmentOption.AUDIO -> audioPicker.launch("audio/*")
                AttachmentOption.CONTACT -> onShowToast(
                    "Contact cards are not available in this build",
                    null,
                )
            }
        },
        onRemovePending = { _ ->
            // No pending row is rendered: the repository upload has no safe
            // cancellation path yet, so a visible remove control would lie.
        },
        onVoiceStart = ::beginVoice,
        onVoiceLock = { recorder.setLocked(true) },
        onVoiceCancel = { recorder.cancel() },
        onVoiceSend = { sendVoiceNow() },
        onJumpToLatest = {},
        onOpenPinned = {},
        onSetBurnAfterRead = { ms ->
            scope.launch {
                runCatching { repository.setBurnAfterRead(peerIdHex, ms) }
            }
        },
        onClearChat = {
            scope.launch {
                runCatching { repository.clearChat(peerIdHex) }
            }
        },
        onExportChat = { confirmExport = true },
        onLoadOlder = ::loadOlderWindow,
    )

    // Built before the actions so every member action can consult the same
    // policy as the rendered rows (owner/self targets must not be actionable).
    val groupState = if (isGroup) {
        snapshot.groupUiState(
            groupIdHex = peerIdHex,
            draft = session.draft,
            reply = session.reply,
            edit = session.edit,
            recording = recorder.recording,
            searchOpen = session.searchOpen,
            searchQuery = session.searchQuery,
            invites = groupInvites,
            windowMessages = windowMessages,
            hasMoreOlder = hasMoreOlder,
        )
    } else {
        null
    }

    fun canActOn(member: GroupMemberUi, action: GroupMemberAction): Boolean =
        action == GroupMemberAction.PROFILE ||
            action == GroupMemberAction.MESSAGE ||
            groupState?.canActOn(member, action) == true

    val groupActions = GroupActions(
        chat = chatActions,
        onBack = chatActions.onBack,
        onOpenInfo = {},
        onOpenMembers = {},
        onOpenInvites = {},
        onToggleMute = chatActions.onToggleMute,
        onCreateInvite = {
            session.groupBusy = true
            session.groupError = null
            scope.launch {
                val result = runCatching {
                    repository.createGroupInvite(peerIdHex)
                }
                val created = result.getOrNull()
                if (created != null) {
                    groupInvites = (listOf(created.toInviteUi()) + groupInvites).distinctBy { it.id }
                    onShowToast("Invite created", null)
                } else {
                    onShowToast(
                        result.exceptionOrNull()?.message
                            ?.takeIf { it.isNotBlank() }
                            ?: "Could not create the invite",
                        null,
                    )
                }
                session.groupBusy = false
            }
        },
        onCopyInvite = { invite ->
            val text = invite.link.ifBlank { invite.code }
            SensitiveClipboard.copy(context, ClipContentKind.INVITE_LINK, text)
            onShowToast("Invite copied", null)
        },
        onShareInvite = { invite ->
            val text = invite.link.ifBlank { invite.code }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            runCatching { context.startActivity(Intent.createChooser(intent, "Share invite")) }
        },
        onRevokeInvite = { invite ->
            scope.launch {
                val failure = runCatching {
                    repository.revokeGroupInvite(peerIdHex, invite.id)
                }.exceptionOrNull()
                if (failure == null) {
                    groupInvites = groupInvites.map {
                        if (it.id == invite.id) it.copy(revoked = true) else it
                    }
                } else {
                    onShowToast(failure.message ?: "Could not revoke the invite", null)
                }
            }
        },
        onApproveJoinRequest = { requestId ->
            scope.launch {
                val failure = runCatching {
                    withContext(Dispatchers.IO) {
                        repository.approveGroupJoinRequest(peerIdHex, requestId)
                    }
                }.exceptionOrNull()
                refreshJoinRequests()
                if (failure != null) {
                    onShowToast(
                        failure.message ?: "Could not approve the join request",
                        null,
                    )
                }
            }
        },
        onRejectJoinRequest = { requestId ->
            scope.launch {
                val failure = runCatching {
                    withContext(Dispatchers.IO) {
                        repository.rejectGroupJoinRequest(peerIdHex, requestId)
                    }
                }.exceptionOrNull()
                refreshJoinRequests()
                if (failure != null) {
                    onShowToast(
                        failure.message ?: "Could not reject the join request",
                        null,
                    )
                }
            }
        },
        onRetryAddJoinRequest = { synaIdHex ->
            scope.launch {
                val failure = runCatching {
                    withContext(Dispatchers.IO) {
                        repository.retryAddApprovedGroupJoinRequest(peerIdHex, synaIdHex)
                    }
                }.exceptionOrNull()
                refreshJoinRequests()
                if (failure != null) {
                    onShowToast(
                        failure.message ?: "Could not add the approved member",
                        null,
                    )
                }
            }
        },
        onMemberAction = { member, action ->
            if (canActOn(member, action)) when (action) {
                GroupMemberAction.PROFILE -> {
                    if (state.contactFor(member.id) != null) {
                        onOpenContact(member.id)
                    } else {
                        session.profileMember = member
                    }
                }
                GroupMemberAction.MESSAGE -> onOpenConversation(member.id)
                GroupMemberAction.MAKE_ADMIN -> scope.launch {
                    val failure = runCatching {
                        withContext(Dispatchers.IO) {
                            repository.setGroupMemberRole(peerIdHex, member.id, "admin")
                        }
                    }.exceptionOrNull()
                    if (failure != null) {
                        onShowToast(failure.message ?: "Could not change the role", null)
                    }
                }
                GroupMemberAction.REMOVE_ADMIN -> scope.launch {
                    val failure = runCatching {
                        withContext(Dispatchers.IO) {
                            repository.setGroupMemberRole(peerIdHex, member.id, "member")
                        }
                    }.exceptionOrNull()
                    if (failure != null) {
                        onShowToast(failure.message ?: "Could not change the role", null)
                    }
                }
                GroupMemberAction.REMOVE -> scope.launch {
                    val failure = runCatching {
                        withContext(Dispatchers.IO) {
                            repository.removeMemberFromGroup(peerIdHex, member.id)
                        }
                    }.exceptionOrNull()
                    if (failure != null) {
                        onShowToast(failure.message ?: "Could not remove the member", null)
                    }
                }
                GroupMemberAction.TRANSFER_OWNERSHIP -> scope.launch {
                    val failure = runCatching {
                        withContext(Dispatchers.IO) {
                            repository.transferGroupOwner(peerIdHex, member.id)
                        }
                    }.exceptionOrNull()
                    if (failure != null) {
                        onShowToast(failure.message ?: "Could not transfer ownership", null)
                    }
                }
            }
        },
        onUpdateName = { name ->
            scope.launch {
                val failure = runCatching { repository.renameGroup(peerIdHex, name) }
                    .exceptionOrNull()
                if (failure != null) {
                    onShowToast(failure.message ?: "Could not rename the group", null)
                }
            }
        },
        onUpdateDescription = {},
        onOpenAddMember = { session.addMemberOpen = true },
        onAddMember = { memberId ->
            session.groupBusy = true
            session.groupError = null
            scope.launch {
                val failure = runCatching {
                    repository.addMemberToGroup(peerIdHex, memberId)
                }.exceptionOrNull()
                session.groupBusy = false
                if (failure == null) {
                    session.addMemberOpen = false
                    onShowToast("Member added", null)
                } else {
                    session.groupError = failure.message ?: "Could not add the member"
                }
            }
        },
        onLeaveGroup = {
            scope.launch {
                val failure = runCatching { repository.leaveGroup(peerIdHex) }.exceptionOrNull()
                if (failure == null) {
                    repository.setActiveChat(null)
                    onBack()
                } else {
                    onShowToast(failure.message ?: "Could not leave the group", null)
                }
            }
        },
        onTransferOwnership = { member ->
            if (groupState?.canActOn(member, GroupMemberAction.TRANSFER_OWNERSHIP) == true) {
                scope.launch {
                    val failure = runCatching {
                        repository.transferGroupOwner(peerIdHex, member.id)
                    }.exceptionOrNull()
                    if (failure != null) {
                        onShowToast(failure.message ?: "Could not transfer ownership", null)
                    }
                }
            }
        },
        onRemoveMember = { member ->
            if (groupState?.canActOn(member, GroupMemberAction.REMOVE) == true) {
                scope.launch {
                    val failure = runCatching {
                        repository.removeMemberFromGroup(peerIdHex, member.id)
                    }.exceptionOrNull()
                    if (failure != null) {
                        onShowToast(failure.message ?: "Could not remove the member", null)
                    }
                }
            }
        },
        onMakeAdmin = { member, makeAdmin ->
            val action = if (makeAdmin) {
                GroupMemberAction.MAKE_ADMIN
            } else {
                GroupMemberAction.REMOVE_ADMIN
            }
            if (groupState?.canActOn(member, action) == true) {
                scope.launch {
                    val failure = runCatching {
                        repository.setGroupMemberRole(
                            peerIdHex,
                            member.id,
                            if (makeAdmin) "admin" else "member",
                        )
                    }.exceptionOrNull()
                    if (failure != null) {
                        onShowToast(failure.message ?: "Could not change the role", null)
                    }
                }
            }
        },
        onOpenMedia = { openMedia(null) },
        onRetry = { scope.launch { runCatching { repository.reconnect() } } },
    )

    val media = session.mediaViewer
    if (media != null) {
        MediaViewerScreen(
            state = media.copy(
                transfers = media.transfers + media.items.associate { item ->
                    item.id to MediaTransferUi(
                        state = if (item.availableLocally) {
                            MediaTransferState.READY
                        } else {
                            MediaTransferState.IDLE
                        },
                    )
                },
                favedIds = faved,
            ),
            actions = MediaViewerActions(
                onBack = { session.mediaViewer = null },
                onDownload = { item ->
                    scope.launch {
                        val failure = runCatching { repository.downloadAttachment(item.id) }
                            .exceptionOrNull()
                        if (failure == null) {
                            session.mediaViewer = session.mediaViewer?.let { current ->
                                current.copy(
                                    items = current.items.map {
                                        if (it.id == item.id) it.copy(availableLocally = true) else it
                                    },
                                )
                            }
                            onShowToast("Downloaded", null)
                        } else {
                            onShowToast(failure.message ?: "Could not download", null)
                        }
                    }
                },
                onOpen = { item ->
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            item.blobId?.let {
                                runCatching { store.materialize(it, item.serverId) }.getOrNull()
                            }
                        }
                        if (file == null) {
                            onShowToast("Download this file first", null)
                        } else {
                            openLocalAttachment(context, file, item.mime)
                        }
                    }
                },
                onSave = { item ->
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            item.blobId?.let {
                                runCatching { store.materialize(it, item.serverId) }.getOrNull()
                            }
                        }
                        if (file == null) {
                            onShowToast("Download this file first", null)
                        } else {
                            pendingSave = item to file
                            saveLauncher.launch(item.title)
                        }
                    }
                },
                onShare = { item ->
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            item.blobId?.let {
                                runCatching { store.materialize(it, item.serverId) }.getOrNull()
                            }
                        }
                        if (file == null) {
                            onShowToast("Download this file first", null)
                        } else if (!shareLocalAttachment(context, file, item.mime)) {
                            onShowToast("No app can share this file", null)
                        }
                    }
                },
                onDelete = { item ->
                    scope.launch {
                        val failure = runCatching {
                            repository.deleteMessageForMe(item.id)
                        }.exceptionOrNull()
                        if (failure == null) {
                            session.mediaViewer = session.mediaViewer?.let { current ->
                                val remaining = current.items.filterNot { it.id == item.id }
                                if (remaining.isEmpty()) null
                                else current.copy(
                                    items = remaining,
                                    initialIndex = current.initialIndex.coerceAtMost(remaining.lastIndex),
                                )
                            }
                        } else {
                            onShowToast(failure.message ?: "Could not delete", null)
                        }
                    }
                },
                onToggleFavorite = { item ->
                    faved = prefs.toggleMediaFavorite(item.id)
                },
                onRetry = { item ->
                    scope.launch { runCatching { repository.downloadAttachment(item.id) } }
                },
                onMore = { onShowToast("Use Save or Share", null) },
                onOpenGallery = {},
            ),
        )
        return
    }

    if (isGroup) {
        if (groupState != null) {
            GroupChatScreen(
                state = groupState,
                actions = groupActions,
                wallpaper = wallpaper,
                joinRequests = groupRequests,
            )
        }
    } else {
        ChatScreen(
            state = chatState,
            actions = chatActions,
            wallpaper = wallpaper,
            initialHighlightedMessageId = targetMessageId,
        )
    }

    var lastForwardSource by remember { mutableStateOf<ChatMessageUi?>(null) }
    LaunchedEffect(session.forwardSource) {
        session.forwardSource?.let { lastForwardSource = it }
    }
    val forwardSource = session.forwardSource ?: lastForwardSource
    if (forwardSource != null) {
        NextForwardSheet(
            visible = session.forwardSource != null,
            targets = state.forwardTargets(excludeConversationId = peerIdHex),
            busy = session.forwardBusy,
            error = session.forwardError,
            onDismiss = { session.forwardSource = null },
            onSelect = { target ->
                session.forwardBusy = true
                session.forwardError = null
                scope.launch {
                    val failure = runCatching {
                        repository.forwardMessage(
                            forwardSource.id,
                            target.conversationId,
                            expectedServerId = expectedServerId,
                        )
                    }.exceptionOrNull()
                    session.forwardBusy = false
                    if (failure == null) {
                        session.forwardSource = null
                        onShowToast("Forwarded to ${target.name}", null)
                    } else {
                        session.forwardError = failure.message ?: "Forwarding failed"
                    }
                }
            },
        )
    }

    if (isGroup) {
        NextAddMemberSheet(
            visible = session.addMemberOpen,
            contacts = state.visibleContacts().map { it.toContactUi(state) },
            existingIds = group?.members?.map { it.synaIdHex }?.toSet().orEmpty(),
            busy = session.groupBusy,
            error = session.groupError,
            onDismiss = { session.addMemberOpen = false },
            onAdd = groupActions.onAddMember,
        )
        NextMemberProfileSheet(
            member = session.profileMember,
            onDismiss = { session.profileMember = null },
            onCopyId = {
                session.profileMember?.let { member ->
                    SensitiveClipboard.copy(context, ClipContentKind.SYNA_ID, member.id)
                    onShowToast("Syna ID copied", null)
                }
            },
            onMessage = {
                session.profileMember?.let { member ->
                    session.profileMember = null
                    onOpenConversation(member.id)
                }
            },
        )
    }

    GlassDialog(
        visible = confirmExport,
        onDismissRequest = { confirmExport = false },
        title = "Export this chat as plain text?",
        body = CHAT_EXPORT_WARNING,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { confirmExport = false },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Export",
                onClick = {
                    confirmExport = false
                    val exportedAt = System.currentTimeMillis()
                    val contactName = state.displayNameFor(peerIdHex)
                    val human = state.contactFor(peerIdHex)?.synaIdHuman ?: peerIdHex
                    pendingExport = ChatExportRequest(
                        contactName = contactName,
                        synaId = human,
                        messages = state.messagesFor(peerIdHex),
                        exportedAtMs = exportedAt,
                    )
                    exportLauncher.launch(chatExportFileName(contactName, exportedAt))
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
}

private fun ReplySnippetTarget.toReplyTo(): ReplyTo = ReplyTo(
    senderIdHex = senderId,
    preview = preview.take(200),
)

private fun CreatedGroupInvite.toInviteUi(): GroupInviteUi = GroupInviteUi(
    id = inviteId,
    code = code,
    link = link,
    createdAtMs = createdAt,
    expiresAtMs = expiresAt.takeIf { it > 0L },
    usesLeft = maxUses,
    revoked = false,
)
