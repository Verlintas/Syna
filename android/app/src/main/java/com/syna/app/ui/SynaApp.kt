package com.syna.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syna.app.LauncherShortcutNavigation
import com.syna.app.LauncherShortcutPublisher
import com.syna.app.SynaDeliveryService
import com.syna.app.SynaNavigation
import com.syna.app.data.Phase
import com.syna.app.data.PinRotationRequest
import com.syna.app.data.UiSnapshot
import com.syna.app.data.contactFor
import com.syna.app.data.groupFor
import com.syna.app.data.SynaRepository
import com.syna.app.recentShortcutConversations
import kotlinx.coroutines.launch

@Composable
fun SynaApp(repository: SynaRepository) {
    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    val pendingShare by ShareTargetInbox.pending.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {}
    LaunchedEffect(snapshot.phase, snapshot.state.onboardingComplete) {
        val intent = Intent(context, SynaDeliveryService::class.java)
        if (snapshot.phase == Phase.READY && snapshot.state.onboardingComplete) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        } else {
            context.stopService(intent)
        }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val hostActivity = remember(context) { context.findHostActivity() }
    val appLockState = remember(hostActivity) {
        (hostActivity as? androidx.lifecycle.ViewModelStoreOwner)?.let {
            ViewModelProvider(it)[AppLockViewModel::class.java]
        } ?: AppLockViewModel()
    }
    val appLocked = appLockState.locked ||
        (
            snapshot.phase == Phase.READY &&
                snapshot.state.settings.appLockEnabled &&
                !AppLockSession.unlocked &&
                !appLockState.disableRequested
            )
    var chatPeer by rememberSaveable { mutableStateOf<String?>(null) }
    var chatServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var chatTargetMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var shortcutNotice by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingPeer by SynaNavigation.openPeer.collectAsStateWithLifecycle()
    val pendingServer by SynaNavigation.openServer.collectAsStateWithLifecycle()
    val pendingShortcutTab by LauncherShortcutNavigation.openTab.collectAsStateWithLifecycle()
    val shortcutConversations = remember(snapshot.state) {
        recentShortcutConversations(snapshot)
    }
    val shortcutKey = remember(shortcutConversations) {
        shortcutConversations.map { it.shortcutId to it.label }
    }

    LaunchedEffect(Unit) { repository.start() }
    LaunchedEffect(snapshot.phase, snapshot.state.settings.appLockEnabled) {
        if (!snapshot.state.settings.appLockEnabled) {
            AppLockSession.unlocked = false
            appLockState.disableRequested = false
            appLockState.locked = false
        }
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        if (snapshot.state.settings.appLockEnabled &&
            !AppLockSession.unlocked &&
            !appLockState.disableRequested
        ) {
            appLockState.locked = true
        }
    }
    LaunchedEffect(snapshot.phase, snapshot.state.serverIdHex, shortcutKey, appLocked) {
        if (snapshot.phase == Phase.READY && appLocked) {
            LauncherShortcutPublisher.removeDynamic(context)
        } else {
            LauncherShortcutPublisher.update(context, snapshot)
        }
    }
    LaunchedEffect(snapshot.phase) {
        if (snapshot.phase != Phase.READY) {
            chatPeer = null
            chatServerId = null
            chatTargetMessageId = null
            repository.setActiveChat(null)
        }
    }
    LaunchedEffect(
        snapshot.phase,
        snapshot.state.serverIdHex,
        pendingPeer,
    ) {
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        // A pending notification target is about to open on the new server.
        // Do not clear it as a stale chat from the previous server.
        if (pendingPeer != null) return@LaunchedEffect
        val openedOn = chatServerId ?: return@LaunchedEffect
        if (openedOn.equals(snapshot.state.serverIdHex, ignoreCase = true)) {
            return@LaunchedEffect
        }
        // Peer IDs are global, so the same contact can exist on two servers.
        // Never carry an open chat, composer, or draft across a server switch.
        repository.setActiveChat(null)
        chatPeer = null
        chatServerId = null
        chatTargetMessageId = null
    }
    LaunchedEffect(pendingShortcutTab, snapshot.phase) {
        val targetTab = pendingShortcutTab ?: return@LaunchedEffect
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        tab = targetTab.tabIndex
        chatPeer = null
        chatTargetMessageId = null
        repository.setActiveChat(null)
        LauncherShortcutNavigation.consume()
    }
    LaunchedEffect(pendingPeer, pendingServer, snapshot.phase, snapshot.state.serverIdHex) {
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        val targetServer = pendingServer
        val activeServer = snapshot.state.serverIdHex
        if (!targetServer.isNullOrBlank() && !targetServer.equals(activeServer, ignoreCase = true)) {
            val saved = snapshot.state.serverStates.entries.firstOrNull {
                it.key.equals(targetServer, ignoreCase = true)
            }
            val targetState = saved?.value
            if (saved == null ||
                targetState == null ||
                targetState.serverUrl.isBlank() ||
                targetState.token.isBlank()
            ) {
                shortcutNotice = SERVER_UNAVAILABLE_NOTICE
                SynaNavigation.consumeServer()
                SynaNavigation.consumePeer()
                return@LaunchedEffect
            }
            val switched = runCatching { repository.switchServer(saved.key) }.isSuccess
            if (!switched) {
                shortcutNotice = SERVER_UNAVAILABLE_NOTICE
                SynaNavigation.consumeServer()
                SynaNavigation.consumePeer()
            }
            // A successful switch publishes a new snapshot; this effect then
            // reruns with the pending peer and opens it on the right server.
            return@LaunchedEffect
        }
        val peer = pendingPeer
        if (peer != null) {
            if (!conversationIsAvailable(snapshot, peer)) {
                shortcutNotice = CONVERSATION_UNAVAILABLE_NOTICE
                SynaNavigation.consumeServer()
                SynaNavigation.consumePeer()
                return@LaunchedEffect
            }
            chatPeer = peer
            chatServerId = snapshot.state.serverIdHex
            chatTargetMessageId = null
            repository.setActiveChat(peer)
            repository.markRead(peer, expectedServerId = snapshot.state.serverIdHex)
            SynaNavigation.consumePeer()
        }
        if (!targetServer.isNullOrBlank()) SynaNavigation.consumeServer()
    }
    DisposableEffect(
        lifecycleOwner,
        snapshot.state.settings.appLockEnabled,
        snapshot.state.settings.appLockTimeoutMs,
    ) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    val timeout = snapshot.state.settings.appLockTimeoutMs
                    if (AppLockPolicy.shouldLockAfterBackground(
                            nowElapsed = SystemClock.elapsedRealtime(),
                            leftAtElapsed = appLockState.leftAtElapsed,
                            unlockedAtElapsed = appLockState.unlockedAtElapsed,
                            timeoutMs = timeout,
                            enabled = snapshot.state.settings.appLockEnabled,
                        )
                    ) {
                        AppLockSession.unlocked = false
                        appLockState.locked = true
                    }
                    appLockState.leftAtElapsed = 0
                    repository.setForeground(true)
                }
                Lifecycle.Event.ON_STOP -> {
                    if (AppLockPolicy.shouldRecordBackground(
                            enabled = snapshot.state.settings.appLockEnabled,
                            changingConfigurations =
                                hostActivity?.isChangingConfigurations == true,
                        )
                    ) {
                        appLockState.leftAtElapsed = SystemClock.elapsedRealtime()
                    }
                    repository.setForeground(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        repository.setForeground(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SynaTheme(settings = snapshot.state.settings) {
        val reducedMotion = isReducedMotion()
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            if (appLocked && snapshot.phase == Phase.READY) {
                AppLockScreen(
                    onUnlocked = {
                        AppLockSession.unlocked = true
                        appLockState.unlockedAtElapsed = SystemClock.elapsedRealtime()
                        appLockState.leftAtElapsed = 0
                        appLockState.locked = false
                    },
                    onDisableLock = {
                        AppLockSession.unlocked = false
                        appLockState.locked = false
                        appLockState.disableRequested = true
                        repository.updateSettings(
                            snapshot.state.settings.copy(appLockEnabled = false),
                        )
                    },
                )
            } else {
            AnimatedContent(
                targetState = snapshot.phase,
                transitionSpec = {
                    if (reducedMotion) {
                        fadeIn(tween(SynaMotion.QUICK_MS)) togetherWith
                            fadeOut(tween(SynaMotion.QUICK_MS))
                    } else {
                        fadeIn(
                            tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard),
                        ) togetherWith fadeOut(tween(SynaMotion.STANDARD_MS))
                    }
                },
                label = "phase-route",
            ) { phase ->
            when (phase) {
                Phase.LOADING -> LoadingScreen()
                Phase.FATAL -> FatalScreen(
                    message = snapshot.error ?: "Syna could not open its local state.",
                    busy = snapshot.busy,
                    onRetry = { scope.launch { runCatching { repository.retryLoad() } } },
                    onReset = { scope.launch { runCatching { repository.resetLocalData() } } },
                )
                Phase.ONBOARDING -> OnboardingScreen(
                    snapshot = snapshot,
                    onCreateIdentity = { name ->
                        scope.launch { runCatching { repository.createIdentity(name) } }
                    },
                    onPreviewServer = { url, fingerprint, acceptUnknownTls ->
                        repository.previewServer(
                            url,
                            expectedTlsFingerprint = fingerprint,
                            acceptUnknownTls = acceptUnknownTls,
                        )
                    },
                    onConnectServer = { url, code, setupMode, fingerprint, inviteId, acceptUnknownTls, expectedServerId ->
                        scope.launch {
                            runCatching {
                                repository.connectServer(
                                    url,
                                    code,
                                    setupMode,
                                    fingerprint,
                                    acceptUnknownTls,
                                    inviteId,
                                    expectedServerId,
                                )
                            }
                        }
                    },
                )
                Phase.READY -> {
                    val activeServerId = snapshot.state.serverIdHex
                    val peer = chatPeer?.takeIf {
                        chatServerId.isNullOrBlank() ||
                            chatServerId.equals(activeServerId, ignoreCase = true)
                    }
                    AnimatedContent(
                        targetState = peer,
                        transitionSpec = {
                            if (reducedMotion) {
                                fadeIn(tween(SynaMotion.QUICK_MS)) togetherWith
                                    fadeOut(tween(SynaMotion.QUICK_MS))
                            } else if (targetState != null) {
                                (
                                    fadeIn(
                                        tween(
                                            SynaMotion.STANDARD_MS,
                                            easing = SynaMotion.Standard,
                                        ),
                                    ) + slideInHorizontally(
                                        tween(
                                            SynaMotion.STANDARD_MS,
                                            easing = SynaMotion.Decelerate,
                                        ),
                                    ) { it / 8 }
                                    ) togetherWith (
                                    fadeOut(tween(SynaMotion.QUICK_MS)) + slideOutHorizontally(
                                        tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard),
                                    ) { -it / 16 }
                                    )
                            } else {
                                (
                                    fadeIn(tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard)) +
                                        slideInHorizontally(
                                            tween(
                                                SynaMotion.STANDARD_MS,
                                                easing = SynaMotion.Decelerate,
                                            ),
                                        ) { -it / 16 }
                                    ) togetherWith (
                                    fadeOut(tween(SynaMotion.QUICK_MS)) + slideOutHorizontally(
                                        tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard),
                                    ) { it / 8 }
                                    )
                            }
                        },
                        label = "chat-route",
                    ) { routePeer ->
                        val peer = routePeer
                        if (peer == null) {
                        HomeScreen(
                            snapshot = snapshot,
                            tab = tab,
                            onTabSelected = { tab = it },
                            onOpenChat = { peerId ->
                                chatPeer = peerId
                                chatServerId = snapshot.state.serverIdHex
                                chatTargetMessageId = null
                                repository.setActiveChat(peerId)
                            },
                            onOpenMessage = { peerId, messageId ->
                                chatPeer = peerId
                                chatServerId = snapshot.state.serverIdHex
                                chatTargetMessageId = messageId
                                repository.setActiveChat(peerId)
                            },
                            onRemoveServer = { serverId -> repository.removeServer(serverId) },
                            onSetArchived = { peer, archived ->
                                repository.setArchived(
                                    peer,
                                    archived,
                                    expectedServerId = snapshot.state.serverIdHex,
                                )
                            },
                            onAddContact = { input -> repository.addContact(input) },
                            onPreviewContact = { input -> repository.previewContact(input) },
                            onCreateGroup = { name, members -> repository.createGroup(name, members) },
                            onJoinGroup = { input, groupIdHint ->
                                repository.redeemGroupInvite(input, groupIdHint)
                            },
                            onDeleteContact = { peerId -> repository.deleteContact(peerId) },
                            onUpdateName = { name -> repository.updateDisplayName(name) },
                            onUpdateAvatar = { uri -> repository.updateAvatar(uri) },
                            onClearAvatar = { repository.clearAvatar() },
                            onUpdateServerName = { name -> repository.updateServerName(name) },
                            onUpdateServerAvatar = { uri -> repository.updateServerAvatar(uri) },
                            onClearServerAvatar = { repository.clearServerAvatar() },
                            onSetBackgroundSync = { enabled -> repository.setBackgroundSync(enabled) },
                            onReconnect = { scope.launch { runCatching { repository.reconnect() } } },
                            onPreviewServerAddress = { url ->
                                repository.previewServerAddress(url)
                            },
                            onChangeServerAddress = { url, expectedUrl, serverId, tlsFingerprint, acceptTlsChange ->
                                repository.changeServerAddress(
                                    url,
                                    expectedUrl,
                                    serverId,
                                    tlsFingerprint,
                                    acceptTlsChange,
                                )
                            },
                            onDismissInviteLinksMayBeStale = {
                                repository.dismissInviteLinksMayBeStale()
                            },
                            onSwitchServer = { serverId -> repository.switchServer(serverId) },
                            onPreviewServer = { url, fingerprint, acceptUnknownTls ->
                                repository.previewServer(
                                    url,
                                    expectedTlsFingerprint = fingerprint,
                                    acceptUnknownTls = acceptUnknownTls,
                                )
                            },
                            onAddServer = { url, code, setupMode, fingerprint, inviteId, acceptUnknownTls, expectedServerId ->
                                repository.connectServer(
                                    url,
                                    code,
                                    setupMode,
                                    fingerprint,
                                    acceptUnknownTls,
                                    inviteId,
                                    expectedServerId,
                                )
                            },
                            onSetServerBackgroundSync = { serverId, enabled ->
                                repository.setServerBackgroundSync(serverId, enabled)
                            },
                            onListMembers = { repository.listMembers() },
                            onCreateInvite = { repository.createInvite() },
                            onListInvites = { repository.listInvites() },
                            onRevokeInvite = { inviteId -> repository.revokeInvite(inviteId) },
                            onListBans = { repository.listBans() },
                            onCreateBan = { synaId, reason -> repository.createBan(synaId, reason) },
                            onUnban = { synaId -> repository.unban(synaId) },
                            onTransferOwnership = { target ->
                                repository.transferServerOwnership(target)
                            },
                            onLeaveServer = repository::leaveServer,
                            onRemoveActiveServer = repository::removeActiveServerFromDevice,
                            onUpdateSettings = repository::updateSettings,
                            onReset = {
                                repository.resetAccount()
                                tab = 0
                                chatPeer = null
                                chatServerId = null
                                chatTargetMessageId = null
                            },
                            onDismissMessage = repository::dismissError,
                        )
                    } else if (snapshot.state.groupFor(peer) != null) {
                        GroupChatScreen(
                            snapshot = snapshot,
                            groupIdHex = peer,
                            onBack = {
                                repository.setActiveChat(null)
                                chatPeer = null
                                chatServerId = null
                                chatTargetMessageId = null
                            },
                            onSend = { text, reply ->
                                scope.launch {
                                    runCatching {
                                        repository.sendGroupMessage(
                                            peer,
                                            text,
                                            reply = reply,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onRetry = { messageId ->
                                scope.launch {
                                    runCatching { repository.retryMessage(messageId) }
                                }
                            },
                            onCancelQueued = { messageId ->
                                scope.launch {
                                    runCatching {
                                        repository.cancelQueuedMessage(
                                            messageId,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onMarkRead = {
                                repository.markRead(peer, expectedServerId = chatServerId)
                            },
                            onMarkUnread = {
                                scope.launch { runCatching { repository.markUnread(peer) } }
                            },
                            onDeleteMessage = { messageId ->
                                scope.launch {
                                    runCatching { repository.deleteMessageForMe(messageId) }
                                }
                            },
                            onEditMessage = { messageId, newText ->
                                scope.launch {
                                    runCatching {
                                        repository.editMessage(messageId, newText)
                                    }
                                }
                            },
                            onAddMember = { memberId ->
                                repository.addMemberToGroup(peer, memberId)
                            },
                            onRemoveMember = { memberId ->
                                repository.removeMemberFromGroup(peer, memberId)
                            },
                            onSetMemberRole = { memberId, role ->
                                repository.setGroupMemberRole(peer, memberId, role)
                            },
                            onTransferOwner = { memberId ->
                                repository.transferGroupOwner(peer, memberId)
                            },
                            onAcceptOwnership = {
                                repository.acceptGroupOwnership(peer)
                            },
                            onLeaveGroup = { repository.leaveGroup(peer) },
                            onClearChat = {
                                scope.launch { runCatching { repository.clearChat(peer) } }
                            },
                            onRepairMls = { repository.repairMlsGroup(peer) },
                            onRepairOwnedGroup = {
                                repository.repairOwnedGroupFromVerifiedTransition(peer)
                            },
                            onRename = { name ->
                                repository.renameGroup(peer, name)
                            },
                            onUpdateAvatar = { uri -> repository.updateGroupAvatar(peer, uri) },
                            onClearAvatar = { repository.clearGroupAvatar(peer) },
                            onSetMuteDuration = { hours ->
                                scope.launch {
                                    runCatching { repository.setMuteDuration(peer, hours) }
                                }
                            },
                            onSetArchived = { archived ->
                                scope.launch {
                                    runCatching {
                                        repository.setArchived(
                                            peer,
                                            archived,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onSetDisappearing = { duration ->
                                scope.launch {
                                    runCatching { repository.setDisappearing(peer, duration) }
                                }
                            },
                            onSetBurnAfterRead = { duration ->
                                scope.launch {
                                    runCatching { repository.setBurnAfterRead(peer, duration) }
                                }
                            },
                            onBurnVisible = { messageIds ->
                                scope.launch {
                                    runCatching { repository.markGroupBurnVisible(peer, messageIds) }
                                }
                            },
                            onSweepExpired = {
                                scope.launch { runCatching { repository.sweepExpired() } }
                            },
                            onDismissMessage = repository::dismissError,
                            onSendAttachment = { uri, reply ->
                                scope.launch {
                                    runCatching {
                                        repository.sendGroupAttachment(
                                            peer,
                                            uri,
                                            reply,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onDownloadAttachment = { messageId ->
                                scope.launch {
                                    runCatching { repository.downloadAttachment(messageId) }
                                }
                            },
                            onSendVoice = { path, duration, reply ->
                                scope.launch {
                                    runCatching {
                                        repository.sendGroupVoice(
                                            peer,
                                            path,
                                            duration,
                                            reply,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onDraftChange = { text ->
                                scope.launch {
                                    runCatching {
                                        repository.setDraft(
                                            peer,
                                            text,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onForward = { messageId, targetId ->
                                scope.launch {
                                    runCatching {
                                        repository.forwardMessage(
                                            messageId,
                                            targetId,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onToggleReaction = { targetRef, emoji ->
                                scope.launch {
                                    runCatching {
                                        repository.toggleReaction(peer, targetRef, emoji)
                                    }
                                }
                            },
                            onTogglePinnedMessage = { messageId ->
                                scope.launch {
                                    runCatching {
                                        repository.togglePinnedMessage(peer, messageId)
                                    }
                                }
                            },
                            onUnpinMessage = { messageId ->
                                scope.launch {
                                    runCatching {
                                        repository.unpinMessage(peer, messageId)
                                    }
                                }
                            },
                        )
                    } else {
                        ChatScreen(
                            snapshot = snapshot,
                            peerIdHex = peer,
                            targetMessageId = chatTargetMessageId,
                            onBack = {
                                repository.setActiveChat(null)
                                chatPeer = null
                                chatServerId = null
                                chatTargetMessageId = null
                            },
                            onSend = { text, reply ->
                                scope.launch {
                                    runCatching {
                                        repository.sendMessage(
                                            peer,
                                            text,
                                            reply,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onRetry = { messageId ->
                                scope.launch {
                                    runCatching { repository.retryMessage(messageId) }
                                }
                            },
                            onCancelQueued = { messageId ->
                                scope.launch {
                                    runCatching {
                                        repository.cancelQueuedMessage(
                                            messageId,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onMarkRead = {
                                repository.markRead(peer, expectedServerId = chatServerId)
                            },
                            onMarkUnread = {
                                scope.launch { runCatching { repository.markUnread(peer) } }
                            },
                            onDeleteMessage = { messageId ->
                                scope.launch {
                                    runCatching { repository.deleteMessageForMe(messageId) }
                                }
                            },
                            onEditMessage = { messageId, newText ->
                                scope.launch {
                                    runCatching {
                                        repository.editMessage(messageId, newText)
                                    }
                                }
                            },
                            onClearChat = {
                                scope.launch { runCatching { repository.clearChat(peer) } }
                            },
                            onDeleteContact = {
                                scope.launch {
                                    runCatching { repository.deleteContact(peer) }
                                        .onSuccess {
                                            repository.setActiveChat(null)
                                            chatPeer = null
                                chatTargetMessageId = null
                                        }
                                }
                            },
                            onSetBlocked = { blocked ->
                                scope.launch {
                                    runCatching { repository.setBlocked(peer, blocked) }
                                }
                            },
                            onSetMuteDuration = { hours ->
                                scope.launch {
                                    runCatching { repository.setMuteDuration(peer, hours) }
                                }
                            },
                            onSetArchived = { archived ->
                                scope.launch {
                                    runCatching {
                                        repository.setArchived(
                                            peer,
                                            archived,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onSetDisappearing = { duration ->
                                scope.launch {
                                    runCatching { repository.setDisappearing(peer, duration) }
                                }
                            },
                            onSetBurnAfterRead = { duration ->
                                scope.launch {
                                    runCatching { repository.setBurnAfterRead(peer, duration) }
                                }
                            },
                            onBurnVisible = { messageIds ->
                                scope.launch {
                                    runCatching { repository.markBurnVisible(peer, messageIds) }
                                }
                            },
                            onSweepExpired = {
                                scope.launch { runCatching { repository.sweepExpired() } }
                            },
                            onReconnect = { scope.launch { runCatching { repository.reconnect() } } },
                            onRefreshContact = {
                                scope.launch { runCatching { repository.refreshContact(peer) } }
                            },
                            onSetVerified = { verified ->
                                scope.launch {
                                    runCatching { repository.setContactVerified(peer, verified) }
                                }
                            },
                            onDismissMessage = repository::dismissError,
                            onSendAttachment = { uri, reply ->
                                scope.launch {
                                    runCatching {
                                        repository.sendAttachment(
                                            peer,
                                            uri,
                                            reply,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onDownloadAttachment = { messageId ->
                                scope.launch {
                                    runCatching { repository.downloadAttachment(messageId) }
                                }
                            },
                            onTyping = { repository.sendTyping(peer) },
                            onSendVoice = { path, duration, reply ->
                                scope.launch {
                                    runCatching {
                                        repository.sendVoice(
                                            peer,
                                            path,
                                            duration,
                                            reply,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onDraftChange = { text ->
                                scope.launch {
                                    runCatching {
                                        repository.setDraft(
                                            peer,
                                            text,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onForward = { messageId, targetId ->
                                scope.launch {
                                    runCatching {
                                        repository.forwardMessage(
                                            messageId,
                                            targetId,
                                            expectedServerId = chatServerId,
                                        )
                                    }
                                }
                            },
                            onToggleReaction = { targetRef, emoji ->
                                scope.launch {
                                    runCatching {
                                        repository.toggleReaction(peer, targetRef, emoji)
                                    }
                                }
                            },
                            onTogglePinnedMessage = { messageId ->
                                scope.launch {
                                    runCatching {
                                        repository.togglePinnedMessage(peer, messageId)
                                    }
                                }
                            },
                            onUnpinMessage = { messageId ->
                                scope.launch {
                                    runCatching {
                                        repository.unpinMessage(peer, messageId)
                                    }
                                }
                            },
                        )
                    }
                    }
                }
            }
            }
            }
        }
        if (!appLocked) {
        pendingShare?.let { shared ->
            ShareTargetSheet(
                snapshot = snapshot,
                shared = shared,
                repository = repository,
                onDismiss = {
                    releaseSharedAttachmentGrant(context, shared)
                    ShareTargetInbox.discard()
                },
            )
        }
        shortcutNotice?.let { message ->
            AlertDialog(
                onDismissRequest = { shortcutNotice = null },
                title = { Text("Conversation unavailable") },
                text = { Text(message) },
                confirmButton = {
                    TextButton(onClick = { shortcutNotice = null }) { Text("OK") }
                },
            )
        }
        snapshot.pinRotation?.let { pending ->
            TlsPinRotationDialog(
                request = pending,
                onCancel = { repository.cancelTlsPinRotation() },
                onConfirm = { userConfirmed ->
                    repository.confirmTlsPinRotation(pending, userConfirmed)
                },
                onRemoveServer = { repository.removeServerAfterIdentityChange() },
            )
        }
        }
    }
}

/** Process-local unlock marker survives activity recreation but not process death. */
internal object AppLockSession {
    var unlocked: Boolean = false
}

/**
 * Lock lifecycle state held in a ViewModel so rotation, folding, and system
 * theme changes keep the same unlock/timeout state. A ViewModel is cleared on
 * process death, which correctly makes the next launch locked again.
 */
internal class AppLockViewModel : androidx.lifecycle.ViewModel() {
    var locked by mutableStateOf(false)
    var leftAtElapsed by mutableLongStateOf(0L)
    var unlockedAtElapsed by mutableLongStateOf(0L)
    var disableRequested by mutableStateOf(false)
}

/**
 * Blocking review for a verified certificate rotation.
 *
 * There is deliberately no dismiss-on-outside or auto-dismiss: the server stays
 * unreachable until the user either trusts the exact observed certificate after
 * typing the confirmation word, or cancels/removes the server. When the signed
 * hello reports another server identity, only removal is offered.
 */
@Composable
private fun TlsPinRotationDialog(
    request: PinRotationRequest,
    onCancel: suspend () -> Unit,
    onConfirm: suspend (Boolean) -> Unit,
    onRemoveServer: suspend () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var typedConfirmation by remember(request.newTlsFingerprint) { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var confirmRemoval by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val canTrust = request.canTrust &&
        !working &&
        typedConfirmation.trim().equals(TRUST_CONFIRMATION_WORD, ignoreCase = true)
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(
                text = "Server certificate changed",
                modifier = Modifier.headingSemantics(),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = request.serverName.ifBlank { request.host },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Server ID ${request.serverId}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = muted,
                )
                Spacer(Modifier.height(12.dp))
                TlsFingerprintRow(
                    label = "Current pin (SHA-256)",
                    fingerprint = request.oldTlsFingerprint,
                    copyLabel = "current TLS certificate fingerprint",
                )
                TlsFingerprintRow(
                    label = "New certificate (SHA-256)",
                    fingerprint = request.newTlsFingerprint,
                    copyLabel = "new TLS certificate fingerprint",
                )
                Spacer(Modifier.height(12.dp))
                if (request.canTrust) {
                    Text(
                        text = "The signed server hello proves this certificate belongs to " +
                            "the same Syna server identity saved on this device. This is " +
                            "consistent with a certificate renewal or rotation. Syna does " +
                            "not update the pin automatically.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.politeLiveRegion(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Verify the new fingerprint with the server operator through " +
                            "another channel if possible. If you did not expect this change, " +
                            "cancel and do not trust it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = typedConfirmation,
                        onValueChange = {
                            typedConfirmation = it.take(16)
                            failure = null
                        },
                        singleLine = true,
                        label = { Text("Type $TRUST_CONFIRMATION_WORD to confirm") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val idChanged = !request.serverId.equals(
                        request.observedServerId,
                        ignoreCase = true,
                    )
                    Text(
                        text = if (idChanged) {
                            "This certificate does not match the Syna server identity " +
                                "saved on this device. The signed hello reports server ID " +
                                "${request.observedServerId}, which is different."
                        } else {
                            "This certificate could not be tied to the Syna server " +
                                "identity saved on this device."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.politeLiveRegion(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Syna will not trust this certificate and will not reconnect. " +
                            "Remove this server and add it again only if you intended to " +
                            "connect to a different server. Your identity and other saved " +
                            "servers are kept.",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                    if (confirmRemoval) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Removing deletes this server's local contacts, groups, " +
                                "messages, and cached attachments from this device. Press " +
                                "Confirm removal to continue.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
                failure?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        },
        confirmButton = {
            if (request.canTrust) {
                TextButton(
                    enabled = canTrust,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        scope.launch {
                            working = true
                            failure = null
                            try {
                                onConfirm(true)
                            } catch (error: Exception) {
                                failure = error.message ?: "The certificate could not be trusted."
                            } finally {
                                working = false
                            }
                        }
                    },
                ) {
                    Text(if (working) "Trusting…" else "Trust new certificate")
                }
            } else {
                TextButton(
                    enabled = !working,
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        if (!confirmRemoval) {
                            confirmRemoval = true
                            return@TextButton
                        }
                        scope.launch {
                            working = true
                            failure = null
                            try {
                                onRemoveServer()
                            } catch (error: Exception) {
                                failure = error.message ?: "The server could not be removed."
                            } finally {
                                working = false
                            }
                        }
                    },
                ) {
                    Text(
                        text = when {
                            working -> "Removing…"
                            confirmRemoval -> "Confirm removal"
                            else -> "Remove server"
                        },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !working,
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    scope.launch {
                        working = true
                        failure = null
                        try {
                            onCancel()
                        } catch (error: Exception) {
                            failure = error.message ?: "The review could not be dismissed."
                        } finally {
                            working = false
                        }
                    }
                },
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun TlsFingerprintRow(
    label: String,
    fingerprint: String,
    copyLabel: String,
) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    copyText(context, copyLabel, fingerprint)
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Copy")
            }
        }
        Text(
            text = fingerprint,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.politeLiveRegion(),
        )
    }
}

private const val TRUST_CONFIRMATION_WORD = "TRUST"

/** True when a deep link points at a live contact or joined group. */
private fun conversationIsAvailable(snapshot: UiSnapshot, peerIdHex: String): Boolean {
    val group = snapshot.state.groupFor(peerIdHex)
    if (group != null) return !group.left
    val contact = snapshot.state.contactFor(peerIdHex)
    return contact != null && !contact.hidden
}

private const val SERVER_UNAVAILABLE_NOTICE =
    "That conversation is on a server that isn't saved on this device anymore. " +
        "Open Chats to choose a conversation."

private const val CONVERSATION_UNAVAILABLE_NOTICE =
    "That conversation is no longer available on this device."

@Composable
private fun LoadingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    listOf(
                        Color(0xFFE45B55).copy(alpha = 0.14f),
                        MaterialTheme.colorScheme.background,
                    ),
                    radius = 1200f,
                ),
            )
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        val pulse by rememberInfiniteTransition(label = "loading-pulse").animateFloat(
            initialValue = 0.96f,
            targetValue = 1.035f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = 1_200,
                    easing = SynaMotion.Standard,
                ),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "loading-mark-scale",
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BrandMark(
                size = 68.dp,
                modifier = Modifier.graphicsLayer {
                    scaleX = pulse
                    scaleY = pulse
                },
            )
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(
                modifier = Modifier
                    .size(22.dp)
                    .a11yLabel("Loading Syna"),
                strokeWidth = 2.dp,
            )
        }
    }
}

@Composable
private fun FatalScreen(
    message: String,
    busy: Boolean,
    onRetry: () -> Unit,
    onReset: () -> Unit,
) {
    var confirmReset by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            BrandMark(size = 64.dp)
            Spacer(Modifier.height(24.dp))
            Text(
                text = "Syna could not open its local state",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "The state was not changed automatically. Resetting destroys the local identity " +
                    "and messages on this device.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(26.dp))
            Button(
                onClick = onRetry,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("Try again")
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { confirmReset = true }, enabled = !busy) {
                Text("Reset local data", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset local data?") },
            text = {
                Text(
                    "This deletes the encrypted state file and its Keystore key. The identity cannot " +
                        "be recovered. The server account is not deleted.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    onReset()
                }) {
                    Text("Reset", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel") }
            },
        )
    }
}
