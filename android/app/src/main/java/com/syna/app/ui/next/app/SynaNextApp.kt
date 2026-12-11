package com.syna.app.ui.next.app

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.syna.app.security.ClipContentKind
import com.syna.app.security.SensitiveClipboard
import com.syna.app.LauncherShortcutNavigation
import com.syna.app.LauncherShortcutPublisher
import com.syna.app.SynaDeliveryService
import com.syna.app.SynaNavigation
import com.syna.app.data.LocalAttachmentStore
import com.syna.app.data.Phase
import com.syna.app.data.PinRotationRequest
import com.syna.app.data.ServerJoinPreview
import com.syna.app.data.SetupLink
import com.syna.app.data.SynaRepository
import com.syna.app.data.UiSnapshot
import com.syna.app.data.base64UrlBytes
import com.syna.app.data.contactFor
import com.syna.app.data.displayNameFor
import com.syna.app.data.forwardTargets
import com.syna.app.data.togglePinnedConversation
import com.syna.app.data.groupFor
import com.syna.app.data.isConversationPinned
import com.syna.app.data.isMutedNow
import com.syna.app.data.nicknameFor
import com.syna.app.data.parseGroupInviteLink
import com.syna.app.data.parseSetupLink
import com.syna.app.data.serverSummaries
import com.syna.app.data.visibleContacts
import com.syna.app.data.withContactNickname
import com.syna.core.safetyNumber
import com.syna.app.recentShortcutConversations
import com.syna.app.ui.AppLockPolicy as HostAppLockPolicy
import com.syna.app.ui.SharedPayload
import com.syna.app.ui.ShareTargetInbox
import com.syna.app.ui.AppLockSession
import com.syna.app.ui.AppLockViewModel
import com.syna.app.ui.StorageClearTarget
import com.syna.app.ui.StorageUsage
import com.syna.app.ui.findHostActivity
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassCheckboxRow
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.media.openLocalAttachment
import com.syna.app.ui.next.screens.about.AboutScreen
import com.syna.app.ui.next.screens.appearance.AppearanceScreen
import com.syna.app.ui.next.screens.applock.AppLockScreen
import com.syna.app.ui.next.screens.home.NextHomeScreen
import com.syna.app.ui.next.screens.home.TokenOrnament
import com.syna.app.ui.next.screens.onboarding.OnboardingScreen
import com.syna.app.ui.next.screens.qr.QrViewerScreen
import com.syna.app.ui.next.screens.settings.SettingsScreen
import com.syna.app.ui.next.screens.settings.WallpaperBackground
import com.syna.app.ui.next.state.chat.AboutActions
import com.syna.app.ui.next.state.chat.MediaItemKind
import com.syna.app.ui.next.state.chat.MediaViewerUiState
import com.syna.app.ui.next.state.chat.QrActions
import com.syna.app.ui.next.state.chat.QrScannerStatus
import com.syna.app.ui.next.state.chat.QrScannerUiState
import com.syna.app.ui.next.state.chat.QrViewerUiState
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsSection
import com.syna.app.ui.next.state.chat.StorageActionUi
import com.syna.app.ui.next.state.chat.StorageUsageUi
import com.syna.app.ui.next.state.home.AppLockAttempt
import com.syna.app.ui.next.state.home.AppLockCallbacks
import com.syna.app.ui.next.state.home.AppLockMode
import com.syna.app.ui.next.state.home.AppLockPolicy as UiAppLockPolicy
import com.syna.app.ui.next.state.home.AppLockUiState
import com.syna.app.ui.next.state.home.AppearanceCallbacks
import com.syna.app.ui.next.state.home.ChatFilter
import com.syna.app.ui.next.state.home.ChatRowAction
import com.syna.app.ui.next.state.home.ChatsCallbacks
import com.syna.app.ui.next.state.home.ContactsCallbacks
import com.syna.app.ui.next.state.home.ContactUi
import com.syna.app.ui.next.state.home.HomeDestination
import com.syna.app.ui.next.state.home.HomeShellCallbacks
import com.syna.app.ui.next.state.home.OnboardingCallbacks
import com.syna.app.ui.next.state.home.OnboardingFailureKind
import com.syna.app.ui.next.state.home.OnboardingFailureUi
import com.syna.app.ui.next.state.home.OnboardingFormState
import com.syna.app.ui.next.state.home.OnboardingStep
import com.syna.app.ui.next.state.home.PairingMode
import com.syna.app.ui.next.state.home.PairingPreviewUi
import com.syna.app.ui.next.state.home.PairingTrust
import com.syna.app.ui.next.state.home.ProfileCallbacks
import com.syna.app.ui.next.state.home.ProfilePhotoAction
import com.syna.app.ui.next.state.home.ProfileSetting
import com.syna.app.ui.next.state.home.SearchCallbacks
import com.syna.app.ui.next.state.home.SearchScope
import com.syna.app.ui.next.state.home.SearchStatus
import com.syna.app.ui.next.state.home.formatFingerprint
import com.syna.app.ui.next.state.home.normalizeFingerprint
import com.syna.app.ui.next.state.home.serverHostLabel
import com.syna.app.ui.next.state.home.shortFingerprint
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion
import com.syna.app.ui.next.theme.SynaTheme
import com.syna.app.ui.rememberSynaQrScanner
import com.syna.app.ui.releaseSharedAttachmentGrant
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TRUST_CONFIRMATION_WORD = "TRUST"

@Composable
fun SynaNextApp(repository: SynaRepository) {
    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    val pendingShare by ShareTargetInbox.pending.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val prefs = remember(context) { NextUiPreferences(context) }
    val attachmentStore = remember(context) { LocalAttachmentStore.forContext(context) }
    var reducedMotion by remember { mutableStateOf(prefs.reducedMotion) }
    val systemReduced = com.syna.app.ui.next.theme.rememberSynaSystemReducedMotion()
    val systemDark = isSystemInDarkTheme()
    val appearance = snapshot.state.settings.appearance.toSynaAppearance(systemDark)
    val accent = snapshot.state.settings.accent.toSynaAccent()
    val uiScale = snapshot.state.settings.uiScale.coerceIn(0.80f, 1.30f)
    val density = LocalDensity.current
    val toast = rememberGlassToastState()

    var notificationsAllowed by remember {
        mutableStateOf(hasNotificationPermission(context))
    }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationsAllowed = granted }
    LaunchedEffect(snapshot.phase, snapshot.state.onboardingComplete, snapshot.state.settings) {
        notificationsAllowed = hasNotificationPermission(context)
        val service = Intent(context, SynaDeliveryService::class.java)
        if (snapshot.phase == Phase.READY && snapshot.state.onboardingComplete) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasNotificationPermission(context)
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            runCatching { ContextCompat.startForegroundService(context, service) }
        } else {
            context.stopService(service)
        }
    }

    var destinationName by rememberSaveable { mutableStateOf(HomeDestination.CHATS.name) }
    val destination = HomeDestination.entries.firstOrNull { it.name == destinationName }
        ?: HomeDestination.CHATS
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var appearanceOpen by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var settingsSectionName by rememberSaveable { mutableStateOf<String?>(null) }
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    var serverOpen by rememberSaveable { mutableStateOf(false) }
    var chatPeer by rememberSaveable { mutableStateOf<String?>(null) }
    var chatServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var chatTargetMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var qrViewer by remember { mutableStateOf<QrViewerUiState?>(null) }
    var chatQuery by rememberSaveable { mutableStateOf("") }
    var chatFilterName by rememberSaveable { mutableStateOf(ChatFilter.ALL.name) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var contactsQuery by rememberSaveable { mutableStateOf("") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchScopeName by rememberSaveable { mutableStateOf(SearchScope.ALL.name) }
    var recentSearches by remember { mutableStateOf<List<String>>(emptyList()) }
    var searchHits by remember {
        mutableStateOf<List<com.syna.app.data.MessageSearchHit>>(emptyList())
    }
    // MET-02: global search is not encrypted; it reads only the recent 30-day
    // window through the blind index instead of scanning all history.
    LaunchedEffect(
        searchOpen,
        searchQuery,
        snapshot.state.serverIdHex,
        snapshot.state.messages,
    ) {
        val needle = searchQuery.trim()
        if (!searchOpen || needle.isEmpty()) {
            searchHits = emptyList()
            return@LaunchedEffect
        }
        searchHits = runCatching {
            repository.searchRecent(
                query = needle,
                sinceTimestamp = System.currentTimeMillis() -
                    com.syna.app.data.GLOBAL_SEARCH_WINDOW_MS,
                limit = 50,
            )
        }.getOrDefault(emptyList())
    }
    var contactsAddOpen by rememberSaveable { mutableStateOf(false) }
    var createGroupOpen by remember { mutableStateOf(false) }
    var joinGroupOpen by remember { mutableStateOf(false) }
    var joinGroupText by remember { mutableStateOf("") }
    var joinGroupBusy by remember { mutableStateOf(false) }
    var joinGroupError by remember { mutableStateOf<String?>(null) }
    var joinGroupResult by remember { mutableStateOf<String?>(null) }
    var contactSheetId by remember { mutableStateOf<String?>(null) }
    var blockedOpen by remember { mutableStateOf(false) }
    var createGroupBusy by remember { mutableStateOf(false) }
    var createGroupError by remember { mutableStateOf<String?>(null) }
    var pendingScannedSetup by remember { mutableStateOf<SetupLink?>(null) }
    var contactPreview by remember { mutableStateOf<com.syna.app.data.ContactPreview?>(null) }
    var scannedContactInput by remember { mutableStateOf<String?>(null) }
    var lastScannedSetup by remember { mutableStateOf<SetupLink?>(null) }
    var lastContactPreview by remember {
        mutableStateOf<com.syna.app.data.ContactPreview?>(null)
    }
    var lastPinRotation by remember { mutableStateOf<PinRotationRequest?>(null) }
    var lastContactSheet by remember { mutableStateOf<ContactSheetSnapshot?>(null) }
    var onboardingForm by remember {
        mutableStateOf(
            OnboardingFormState(
                step = if (snapshot.identityReady) OnboardingStep.PAIRING else OnboardingStep.WELCOME,
                identityCreated = snapshot.identityReady,
                identityName = snapshot.identityName,
            ),
        )
    }

    var serverMembers by remember { mutableStateOf<List<com.syna.app.data.ServerMemberSummary>>(emptyList()) }
    var serverInvites by remember { mutableStateOf<List<com.syna.app.data.InviteSummary>>(emptyList()) }
    var createdServerInvite by remember { mutableStateOf<com.syna.app.data.CreatedInvite?>(null) }
    var serverBusy by remember { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var storageUi by remember { mutableStateOf(StorageUsageUi()) }
    var storageClearing by remember { mutableStateOf(false) }
    var shareSending by remember { mutableStateOf(false) }
    var shareStatus by remember { mutableStateOf<String?>(null) }
    var shareError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingShare) {
        if (pendingShare == null) {
            shareSending = false
            shareStatus = null
            shareError = null
        }
    }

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
                !AppLockSession.unlocked
            )

    LaunchedEffect(Unit) { repository.start() }
    LaunchedEffect(snapshot.phase, snapshot.state.settings.appLockEnabled) {
        if (!snapshot.state.settings.appLockEnabled) {
            AppLockSession.unlocked = false
            appLockState.locked = false
        }
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        if (snapshot.state.settings.appLockEnabled &&
            !AppLockSession.unlocked
        ) {
            appLockState.locked = true
        }
    }
    LaunchedEffect(snapshot.identityReady) {
        if (snapshot.identityReady && !onboardingForm.identityCreated) {
            onboardingForm = onboardingForm.copy(
                step = OnboardingStep.PAIRING,
                identityCreated = true,
                identityName = snapshot.identityName,
            )
        }
    }
    LaunchedEffect(snapshot.phase, snapshot.state.serverIdHex, snapshot.state.settings, appLocked) {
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
    LaunchedEffect(snapshot.phase, snapshot.state.serverIdHex, chatServerId) {
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        val openedOn = chatServerId ?: return@LaunchedEffect
        if (openedOn.equals(snapshot.state.serverIdHex, ignoreCase = true)) return@LaunchedEffect
        repository.setActiveChat(null)
        chatPeer = null
        chatServerId = null
        chatTargetMessageId = null
    }
    LaunchedEffect(destination, contactsAddOpen) {
        if (destination == HomeDestination.CONTACTS && contactsAddOpen) {
            delay(500)
            contactsAddOpen = false
        }
    }
    DisposableEffect(
        lifecycleOwner,
        snapshot.state.settings.appLockEnabled,
        snapshot.state.settings.appLockTimeoutMs,
    ) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    if (HostAppLockPolicy.shouldLockAfterBackground(
                            nowElapsed = SystemClock.elapsedRealtime(),
                            leftAtElapsed = appLockState.leftAtElapsed,
                            unlockedAtElapsed = appLockState.unlockedAtElapsed,
                            timeoutMs = snapshot.state.settings.appLockTimeoutMs,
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
                    if (HostAppLockPolicy.shouldRecordBackground(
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

    LaunchedEffect(snapshot.phase, snapshot.state.serverIdHex, serverOpen) {
        if (snapshot.phase == Phase.READY && serverOpen) {
            serverBusy = true
            serverError = null
            val members = runCatching { repository.listMembers() }
            val invites = runCatching { repository.listInvites() }
            members.onSuccess { serverMembers = it }
            invites.onSuccess { serverInvites = it }
            serverError = members.exceptionOrNull()?.message
                ?: invites.exceptionOrNull()?.message
            serverBusy = false
        }
    }
    LaunchedEffect(snapshot.phase, settingsOpen, destination) {
        if (snapshot.phase == Phase.READY) {
            val measured = withContext(Dispatchers.IO) {
                StorageUsage.snapshot(context.filesDir, context.cacheDir)
            }
            storageUi = measured.toStorageUi()
        }
    }

    fun showToast(
        message: String,
        supporting: String? = null,
        tone: com.syna.app.ui.next.controls.GlassToastTone =
            com.syna.app.ui.next.controls.GlassToastTone.NEUTRAL,
    ) {
        toast.show(message = message, supporting = supporting, tone = tone)
    }

    var avatarCameraUri by remember { mutableStateOf<Uri?>(null) }
    var avatarBusy by remember { mutableStateOf(false) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                avatarBusy = true
                try {
                    runCatching { repository.updateAvatar(uri) }
                        .onFailure {
                            showToast(
                                it.message ?: "Could not update the photo",
                                tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                            )
                        }
                } finally {
                    avatarBusy = false
                }
            }
        }
    }
    val avatarCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { ok ->
        val target = avatarCameraUri
        avatarCameraUri = null
        if (ok && target != null) {
            scope.launch {
                avatarBusy = true
                try {
                    runCatching { repository.updateAvatar(target) }
                        .onFailure {
                            showToast(
                                it.message ?: "Could not update the photo",
                                tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                            )
                        }
                } finally {
                    avatarBusy = false
                }
            }
        }
    }
    fun launchAvatarCamera() {
        val target = createCameraTarget(context)
        if (target == null) {
            showToast(
                "The camera could not be opened",
                tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
            )
        } else {
            avatarCameraUri = target.second
            runCatching { avatarCamera.launch(target.second) }
                .onFailure {
                    avatarCameraUri = null
                    showToast(
                "The camera could not be opened",
                tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
            )
                }
        }
    }

    fun openChat(peerId: String) {
        chatPeer = peerId
        chatServerId = snapshot.state.serverIdHex
        chatTargetMessageId = null
        repository.setActiveChat(peerId)
        repository.markRead(peerId, expectedServerId = snapshot.state.serverIdHex)
    }

    fun refreshStorage() {
        scope.launch {
            val measured = withContext(Dispatchers.IO) {
                StorageUsage.snapshot(context.filesDir, context.cacheDir)
            }
            storageUi = measured.toStorageUi()
        }
    }

    fun connectScannedSetup(link: SetupLink) {
        serverBusy = true
        serverError = null
        scope.launch {
            val failure = runCatching {
                repository.connectServer(
                    rawUrl = link.serverUrl,
                    code = link.code,
                    setupMode = link.setupMode,
                    expectedTlsFingerprint = link.tlsFingerprint,
                    acceptUnknownTls = link.tlsFingerprint == null,
                    inviteId = link.inviteId,
                    expectedServerId = null,
                )
            }.exceptionOrNull()
            serverBusy = false
            if (failure == null) {
                pendingScannedSetup = null
                serverOpen = true
                showToast("Server added", link.serverUrl)
            } else {
                serverError = failure.message ?: "Could not add the server"
            }
        }
    }

    fun handleScan(raw: String) {
        val setup = parseSetupLink(raw)
        if (setup != null) {
            if (snapshot.phase == Phase.ONBOARDING) {
                onboardingForm = onboardingForm.copy(
                    step = OnboardingStep.PAIRING,
                    serverUrl = setup.serverUrl,
                    pairingCode = setup.code,
                    mode = if (setup.setupMode) PairingMode.OWNER_SETUP else PairingMode.INVITE,
                    fingerprint = setup.tlsFingerprint.orEmpty(),
                    pairingInviteId = setup.inviteId,
                    preview = null,
                    failure = null,
                )
                showToast("Setup link scanned")
            } else {
                pendingScannedSetup = setup
            }
            return
        }
        val group = parseGroupInviteLink(raw)
        if (group != null) {
            joinGroupText = raw
            joinGroupOpen = true
            joinGroupError = null
            joinGroupResult = null
            return
        }
        val normalized = raw.trim()
        if (normalized.startsWith("syna:", ignoreCase = true)) {
            scannedContactInput = normalized
            scope.launch {
                val preview = runCatching { repository.previewContact(normalized) }.getOrNull()
                if (preview != null) {
                    contactPreview = preview
                } else {
                    showToast(
                        "That Syna ID could not be verified",
                        tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                    )
                }
            }
            return
        }
        showToast(
            "Not a Syna setup, invite or identity code",
            tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
        )
    }

    val scanner = rememberSynaQrScanner { raw -> handleScan(raw) }
    LaunchedEffect(scanner.lastError) {
        scanner.lastError?.let {
            showToast(
                when (it) {
                    com.syna.app.ui.SynaQrScanError.MISSING_CAMERA_PERMISSION ->
                        "Camera permission is needed to scan"
                    com.syna.app.ui.SynaQrScanError.TIMED_OUT -> "The scanner timed out"
                    com.syna.app.ui.SynaQrScanError.LAUNCH_FAILED -> "The camera could not be opened"
                },
            )
        }
    }

    val pendingPeer by SynaNavigation.openPeer.collectAsStateWithLifecycle()
    val pendingServer by SynaNavigation.openServer.collectAsStateWithLifecycle()
    val pendingShortcutTab by LauncherShortcutNavigation.openTab.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShortcutTab, snapshot.phase) {
        val target = pendingShortcutTab ?: return@LaunchedEffect
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        destinationName = when (target) {
            com.syna.app.ShortcutTab.CHATS -> HomeDestination.CHATS.name
            com.syna.app.ShortcutTab.CONTACTS -> HomeDestination.CONTACTS.name
        }
        chatPeer = null
        repository.setActiveChat(null)
        LauncherShortcutNavigation.consume()
    }
    LaunchedEffect(pendingPeer, pendingServer, snapshot.phase, snapshot.state.serverIdHex) {
        if (snapshot.phase != Phase.READY) return@LaunchedEffect
        val targetServer = pendingServer
        val activeServer = snapshot.state.serverIdHex
        if (!targetServer.isNullOrBlank() &&
            !targetServer.equals(activeServer, ignoreCase = true)
        ) {
            val saved = snapshot.state.serverStates.entries.firstOrNull {
                it.key.equals(targetServer, ignoreCase = true)
            }
            if (saved == null) {
                showToast(
                    "That server is no longer saved on this device",
                    tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                )
                SynaNavigation.consumeServer()
                SynaNavigation.consumePeer()
                return@LaunchedEffect
            }
            val switched = runCatching { repository.switchServer(saved.key) }.isSuccess
            if (!switched) {
                showToast(
                    "That server could not be switched",
                    tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                )
                SynaNavigation.consumeServer()
                SynaNavigation.consumePeer()
            }
            return@LaunchedEffect
        }
        val peer = pendingPeer
        if (peer != null) {
            val group = snapshot.state.groupFor(peer)
            val contact = snapshot.state.contactFor(peer)
            val available = if (group != null) {
                !group.left
            } else {
                contact != null && !contact.hidden
            }
            if (!available) {
                showToast(
                    "That conversation is no longer available on this device",
                    tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                )
                SynaNavigation.consumePeer()
                SynaNavigation.consumeServer()
                return@LaunchedEffect
            }
            openChat(peer)
            SynaNavigation.consumePeer()
        }
        if (!targetServer.isNullOrBlank()) SynaNavigation.consumeServer()
    }

    val storageAction = StorageActionUi(clearing = storageClearing)

    BackHandler(
        enabled = !appLocked &&
            snapshot.phase == Phase.READY &&
            (
                settingsOpen ||
                    aboutOpen ||
                    serverOpen ||
                    searchOpen ||
                    appearanceOpen ||
                    qrViewer != null ||
                    destination != HomeDestination.CHATS
                ),
    ) {
        when {
            qrViewer != null -> qrViewer = null
            settingsOpen -> {
                settingsOpen = false
                settingsSectionName = null
            }
            aboutOpen -> aboutOpen = false
            serverOpen -> serverOpen = false
            searchOpen -> searchOpen = false
            appearanceOpen -> appearanceOpen = false
            destination != HomeDestination.CHATS ->
                destinationName = HomeDestination.CHATS.name
        }
    }

    SynaTheme(
        appearance = appearance,
        accent = accent,
        reducedMotion = reducedMotion || systemReduced,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(
                density = density.density * uiScale,
                fontScale = density.fontScale,
            ),
        ) {
            val colors = LocalSynaColors.current
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.canvas),
            ) {
                when {
                    appLocked && snapshot.phase == Phase.READY -> NextAppLock(
                        snapshot = snapshot,
                        onUnlocked = {
                            AppLockSession.unlocked = true
                            appLockState.unlockedAtElapsed = SystemClock.elapsedRealtime()
                            appLockState.leftAtElapsed = 0
                        },
                        onContinue = {
                            appLockState.locked = false
                        },
                    )

                    snapshot.phase == Phase.LOADING -> NextLoadingScreen()

                    snapshot.phase == Phase.FATAL -> NextFatalScreen(
                        message = snapshot.error ?: "Syna could not open its local state.",
                        busy = snapshot.busy,
                        onRetry = { scope.launch { runCatching { repository.retryLoad() } } },
                        onReset = { scope.launch { runCatching { repository.resetLocalData() } } },
                    )

                    snapshot.phase == Phase.ONBOARDING -> OnboardingScreen(
                        state = onboardingForm,
                        callbacks = nextOnboardingCallbacks(
                            form = onboardingForm,
                            repository = repository,
                            scope = scope,
                            onForm = { transform -> onboardingForm = transform(onboardingForm) },
                            onScan = { scanner.launch() },
                            onCopyFingerprint = {
                                val value = onboardingForm.reviewFingerprint
                                copyToClipboard(context, "TLS fingerprint", value)
                                showToast("Fingerprint copied")
                            },
                        ),
                    )

                    else -> {
                        val wallpaper = snapshot.state.settings.toWallpaperUi()
                        val chatPeerNow = chatPeer?.takeIf {
                            chatServerId.isNullOrBlank() ||
                                chatServerId.equals(
                                    snapshot.state.serverIdHex,
                                    ignoreCase = true,
                                )
                        }
                        var lastChatPeer by rememberSaveable { mutableStateOf<String?>(null) }
                        var lastChatServerId by rememberSaveable { mutableStateOf<String?>(null) }
                        var lastChatMessageId by rememberSaveable { mutableStateOf<String?>(null) }
                        LaunchedEffect(chatPeerNow) {
                            if (chatPeerNow != null) {
                                lastChatPeer = chatPeerNow
                                lastChatServerId = chatServerId
                                lastChatMessageId = chatTargetMessageId
                            }
                        }
                        val settingsSection = settingsSectionName?.let { name ->
                            SettingsSection.entries.firstOrNull { it.name == name }
                        }
                        val chats = snapshot.chatsScreenState(
                            filter = ChatFilter.entries.firstOrNull {
                                it.name == chatFilterName
                            } ?: ChatFilter.ALL,
                            query = chatQuery,
                            showArchived = showArchived,
                            selectedChatId = null,
                        )
                        val contacts = snapshot.contactsScreenState(contactsQuery)
                        val profile = snapshot.profileScreenState(
                            storage = storageUi,
                            reducedMotion = reducedMotion,
                        )
                        val search = snapshot.searchScreenState(
                            query = searchQuery,
                            scope = SearchScope.entries.firstOrNull {
                                it.name == searchScopeName
                            } ?: SearchScope.ALL,
                            recentQueries = recentSearches,
                            status = if (searchQuery.isBlank()) {
                                SearchStatus.IDLE
                            } else {
                                SearchStatus.RESULTS
                            },
                            recentMessageHits = searchHits,
                        )
                        val serverByDestination = snapshot.serverUiList()

                        val homeCallbacks = HomeShellCallbacks(
                            onDestinationChange = { destinationName = it.name },
                            onOpenSearch = {
                                searchOpen = true
                                searchQuery = ""
                            },
                            onCloseSearch = { searchOpen = false },
                            onOpenAppearance = { appearanceOpen = true },
                            onCloseAppearance = { appearanceOpen = false },
                            chats = ChatsCallbacks(
                                onQueryChange = { chatQuery = it },
                                onFilterChange = { chatFilterName = it.name },
                                onServerSelect = { id ->
                                    scope.launch {
                                        runCatching { repository.switchServer(id) }
                                            .onFailure {
                                                showToast(
                                                    "Could not switch server",
                                                    tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                                                )
                                            }
                                    }
                                },
                                onOpenChat = { openChat(it) },
                                onOpenArchived = { openChat(it) },
                                onOpenSearch = {
                                    searchOpen = true
                                    searchQuery = chatQuery
                                },
                                onCompose = {
                                    destinationName = HomeDestination.CONTACTS.name
                                },
                                onNewChat = {
                                    destinationName = HomeDestination.CONTACTS.name
                                },
                                onNewGroup = {
                                    createGroupError = null
                                    createGroupOpen = true
                                },
                                onAddContact = {
                                    contactsAddOpen = true
                                    destinationName = HomeDestination.CONTACTS.name
                                },
                                onRetry = { scope.launch { runCatching { repository.reconnect() } } },
                                onMarkAllRead = {
                                    scope.launch {
                                        snapshot.conversationSummaries().forEach {
                                            runCatching {
                                                repository.markRead(
                                                    it.id,
                                                    expectedServerId = snapshot.state.serverIdHex,
                                                )
                                            }
                                        }
                                    }
                                },
                                onToggleArchived = { showArchived = !showArchived },
                                onChatAction = { id, action ->
                                    scope.launch {
                                        val failure = runCatching {
                                            when (action) {
                                                ChatRowAction.PIN, ChatRowAction.UNPIN ->
                                                    repository.updateSettings(
                                                        snapshot.state.settings.togglePinnedConversation(
                                                            snapshot.state.serverIdHex,
                                                            id,
                                                        ),
                                                    )
                                                ChatRowAction.MUTE -> repository.setMuteDuration(
                                                    id,
                                                    com.syna.app.data.MUTE_DURATION_ALWAYS,
                                                )
                                                ChatRowAction.UNMUTE -> repository.setMuteDuration(id, null)
                                                ChatRowAction.MARK_READ -> repository.markRead(
                                                    id,
                                                    expectedServerId = snapshot.state.serverIdHex,
                                                )
                                                ChatRowAction.ARCHIVE -> repository.setArchived(
                                                    id,
                                                    true,
                                                    expectedServerId = snapshot.state.serverIdHex,
                                                )
                                                ChatRowAction.UNARCHIVE -> repository.setArchived(
                                                    id,
                                                    false,
                                                    expectedServerId = snapshot.state.serverIdHex,
                                                )
                                                ChatRowAction.DELETE -> repository.clearChat(id)
                                            }
                                        }.exceptionOrNull()
                                        if (failure != null) {
                                            showToast(
                                                failure.message ?: "Action failed",
                                                tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                                            )
                                        }
                                    }
                                },
                                onOpenSettings = { settingsOpen = true },
                                onOpenServerSettings = { serverOpen = true },
                            ),
                            contacts = ContactsCallbacks(
                                onQueryChange = { contactsQuery = it },
                                onScanAddContact = { scanner.launch() },
                                onAddContact = { input ->
                                    scope.launch {
                                        val preview = runCatching {
                                            repository.previewContact(input)
                                        }.getOrNull()
                                        if (preview != null) {
                                            scannedContactInput = input
                                            contactPreview = preview
                                        } else {
                                            showToast(
                        "That Syna ID could not be verified",
                        tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                    )
                                        }
                                    }
                                },
                                onOpenContact = { contactSheetId = it },
                                onMessageContact = { openChat(it) },
                                onAcceptRequest = {},
                                onDeclineRequest = {},
                                onCopyId = { id ->
                                    val contact = snapshot.state.contactFor(id)
                                    if (contact != null) {
                                        copyToClipboard(context, "Syna ID", contact.synaIdHuman)
                                        showToast("Syna ID copied")
                                    }
                                },
                                onShareInvite = {
                                    scope.launch {
                                        val invite = runCatching { repository.createInvite() }
                                            .getOrNull()
                                        if (invite != null) {
                                            shareText(context, invite.link, "Server invite")
                                        } else {
                                            showToast(
                                                "Only server owners can create invites",
                                                tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                                            )
                                        }
                                    }
                                },
                                onRetry = { scope.launch { runCatching { repository.reconnect() } } },
                                onOpenServer = { serverOpen = true },
                            ),
                            profile = ProfileCallbacks(
                                onCopyId = {
                                    copyToClipboard(context, "Syna ID", snapshot.identityHuman)
                                    showToast("Syna ID copied")
                                },
                                onShareQr = { qrViewer = snapshot.identityQrViewer() },
                                onEditName = { name ->
                                    scope.launch {
                                        runCatching { repository.updateDisplayName(name) }
                                            .onFailure {
                                                showToast(it.message ?: "Could not update the name")
                                            }
                                    }
                                },
                                onEditPhoto = { action ->
                                    when (action) {
                                        ProfilePhotoAction.CHOOSE_FROM_LIBRARY -> avatarPicker.launch(
                                            PickVisualMediaRequest(
                                                ActivityResultContracts.PickVisualMedia.ImageOnly,
                                            ),
                                        )
                                        ProfilePhotoAction.TAKE_PHOTO -> launchAvatarCamera()
                                        ProfilePhotoAction.REMOVE_PHOTO -> scope.launch {
                                            avatarBusy = true
                                            try {
                                                runCatching { repository.clearAvatar() }
                                                    .onFailure {
                                                        showToast(
                                                            it.message
                                                                ?: "Could not remove the photo",
                                                        )
                                                    }
                                            } finally {
                                                avatarBusy = false
                                            }
                                        }
                                    }
                                },
                                onOpenServer = { serverOpen = true },
                                onOpenSetting = { setting ->
                                    when (setting) {
                                        ProfileSetting.SERVER -> serverOpen = true
                                        ProfileSetting.ABOUT -> aboutOpen = true
                                        else -> {
                                            settingsSectionName = when (setting) {
                                                ProfileSetting.NOTIFICATIONS -> SettingsSection.NOTIFICATIONS.name
                                                ProfileSetting.PRIVACY,
                                                ProfileSetting.APP_LOCK -> SettingsSection.PRIVACY.name
                                                ProfileSetting.DEVICES -> SettingsSection.DEVICES.name
                                                ProfileSetting.STORAGE -> SettingsSection.STORAGE.name
                                                else -> null
                                            }
                                            settingsOpen = true
                                        }
                                    }
                                },
                                onOpenAppearance = { appearanceOpen = true },
                                onRetry = { scope.launch { runCatching { repository.reconnect() } } },
                                onSignOut = { settingsOpen = true },
                            ),
                            search = SearchCallbacks(
                                onQueryChange = {
                                    searchQuery = it
                                    if (it.isNotBlank() && it !in recentSearches) {
                                        recentSearches = (listOf(it.trim()) + recentSearches)
                                            .distinct()
                                            .take(8)
                                    }
                                },
                                onScopeChange = { searchScopeName = it.name },
                                onRetry = { scope.launch { runCatching { repository.reconnect() } } },
                                onOpenPerson = {
                                    contactSheetId = it
                                    searchOpen = false
                                },
                                onOpenMessage = { messageId ->
                                    val message = snapshot.state.messages.firstOrNull {
                                        it.id == messageId
                                    }
                                    if (message != null) {
                                        searchOpen = false
                                        openChat(message.peerIdHex)
                                        chatTargetMessageId = messageId
                                    }
                                },
                                onOpenFile = { messageId ->
                                    val message = snapshot.state.messages.firstOrNull {
                                        it.id == messageId
                                    }
                                    val attachment = message?.attachment
                                    if (message == null || attachment == null) {
                                        showToast(
                                            "This message has no file to open",
                                            tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                                        )
                                    } else {
                                        searchOpen = false
                                        openChat(message.peerIdHex)
                                        chatTargetMessageId = messageId
                                        val serverId = snapshot.state.serverIdHex
                                        val label = attachment.fileName
                                            ?.takeIf { it.isNotBlank() }
                                            ?: "The file"
                                        scope.launch {
                                            var file = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    attachmentStore.materialize(
                                                        attachment.blobId,
                                                        serverId,
                                                    )
                                                }.getOrNull()
                                            }
                                            if (file == null) {
                                                val failure = runCatching {
                                                    repository.downloadAttachment(message.id)
                                                }.exceptionOrNull()
                                                if (failure != null) {
                                                    showToast(
                                                        failure.message
                                                            ?: "Could not download $label",
                                                    )
                                                    return@launch
                                                }
                                                file = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        attachmentStore.materialize(
                                                            attachment.blobId,
                                                            serverId,
                                                        )
                                                    }.getOrNull()
                                                }
                                            }
                                            val opened = file?.let {
                                                openLocalAttachment(context, it, attachment.mime)
                                            } == true
                                            if (!opened) {
                                                showToast(
                                                    "$label could not be opened",
                                                    tone = com.syna.app.ui.next.controls.GlassToastTone.ERROR,
                                                )
                                            }
                                        }
                                    }
                                },
                                onRecentClick = { searchQuery = it },
                                onClearRecent = { recentSearches = emptyList() },
                                onClose = { searchOpen = false },
                            ),
                            appearance = AppearanceCallbacks(
                                onAppearanceChange = { next ->
                                    repository.updateSettings(
                                        snapshot.state.settings.copy(
                                            appearance = next.toDataAppearance(),
                                        ),
                                    )
                                },
                                onAccentChange = { next ->
                                    repository.updateSettings(
                                        snapshot.state.settings.copy(
                                            accent = next.toDataAccent(),
                                        ),
                                    )
                                },
                                onInterfaceScaleChange = { scale ->
                                    repository.updateSettings(
                                        snapshot.state.settings.copy(
                                            uiScale = scale.coerceIn(0.8f, 1.3f),
                                            uiScaleConfigured = true,
                                        ),
                                    )
                                },
                                onReducedMotionChange = { next ->
                                    reducedMotion = next
                                    prefs.reducedMotion = next
                                },
                                onReset = {
                                    repository.updateSettings(
                                        snapshot.state.settings.copy(
                                            appearance = com.syna.app.data.Appearance.GRAPHITE,
                                            accent = com.syna.app.data.AccentTheme.RAINBOW,
                                            uiScale = 0.90f,
                                            uiScaleConfigured = true,
                                        ),
                                    )
                                    reducedMotion = false
                                    prefs.reducedMotion = false
                                },
                                onDone = { appearanceOpen = false },
                            ),
                        )

                        when {
                            aboutOpen -> AboutScreen(
                                state = snapshot.aboutUiState(),
                                actions = AboutActions(
                                    onBack = { aboutOpen = false },
                                    onCopyDiagnostics = {
                                        copyToClipboard(
                                            context,
                                            "Syna diagnostics",
                                            snapshot.diagnosticsText(),
                                        )
                                        showToast("Diagnostics copied")
                                    },
                                    onOpenLink = { link ->
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(link.url)),
                                            )
                                        }
                                    },
                                    onOpenLicenses = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(
                                                    Intent.ACTION_VIEW,
                                                    Uri.parse("https://www.gnu.org/licenses/agpl-3.0.html"),
                                                ),
                                            )
                                        }
                                    },
                                    onOpenPrivacy = {},
                                    onOpenSecurity = {},
                                    onCopyVersion = {
                                        copyToClipboard(
                                            context,
                                            "Syna version",
                                            "Syna ${com.syna.app.BuildConfig.VERSION_NAME} " +
                                                "(${com.syna.app.BuildConfig.VERSION_CODE})",
                                        )
                                        showToast("Version copied")
                                    },
                                ),
                            )

                            serverOpen -> NextServerScreen(
                                servers = snapshot.state.serverSummaries(),
                                activeServerId = snapshot.state.serverIdHex,
                                activeName = snapshot.state.serverName,
                                activeUrl = snapshot.state.serverUrl,
                                activeRole = snapshot.state.serverRole,
                                tlsFingerprint = snapshot.state.tlsFingerprintHex,
                                members = serverMembers,
                                activeIdentityId = snapshot.identityHex,
                                serverAvatarPath = snapshot.state.serverAvatarPath,
                                invites = serverInvites,
                                createdInvite = createdServerInvite,
                                onDismissCreatedInvite = { createdServerInvite = null },
                                busy = serverBusy,
                                error = serverError,
                                backgroundSync = snapshot.state.backgroundSync,
                                onBack = { serverOpen = false },
                                onSwitchServer = { id ->
                                    scope.launch {
                                        serverBusy = true
                                        runCatching { repository.switchServer(id) }
                                            .onFailure {
                                                serverError = it.message ?: "Could not switch server"
                                            }
                                        serverBusy = false
                                    }
                                },
                                onRemoveServer = { id ->
                                    scope.launch {
                                        runCatching { repository.removeServer(id) }
                                            .onFailure {
                                                serverError = it.message ?: "Could not remove server"
                                            }
                                    }
                                },
                                onRenameServer = { name ->
                                    scope.launch {
                                        runCatching { repository.updateServerName(name) }
                                            .onFailure {
                                                serverError = it.message ?: "Could not rename server"
                                            }
                                    }
                                },
                                onCreateInvite = {
                                    serverBusy = true
                                    serverError = null
                                    scope.launch {
                                        runCatching { repository.createInvite() }
                                            .onSuccess {
                                                createdServerInvite = it
                                                serverInvites = runCatching {
                                                    repository.listInvites()
                                                }.getOrElse { serverInvites }
                                            }
                                            .onFailure {
                                                serverError = it.message ?: "Could not create invite"
                                            }
                                        serverBusy = false
                                    }
                                },
                                onCopyInvite = { invite ->
                                    copyToClipboard(context, "Server invite", invite.link)
                                    showToast("Invite copied")
                                },
                                onShareInvite = { invite ->
                                    shareText(context, invite.link, "Server invite")
                                },
                                onRevokeInvite = { invite ->
                                    scope.launch {
                                        runCatching {
                                            repository.revokeInvite(invite.inviteId)
                                        }.onSuccess {
                                            serverInvites = runCatching {
                                                repository.listInvites()
                                            }.getOrElse { serverInvites }
                                        }.onFailure {
                                            serverError = it.message ?: "Could not revoke invite"
                                        }
                                    }
                                },
                                onRefresh = {
                                    scope.launch {
                                        serverBusy = true
                                        serverError = null
                                        val members = runCatching { repository.listMembers() }
                                        val invites = runCatching { repository.listInvites() }
                                        members.onSuccess { serverMembers = it }
                                        invites.onSuccess { serverInvites = it }
                                        serverError = members.exceptionOrNull()?.message
                                            ?: invites.exceptionOrNull()?.message
                                        serverBusy = false
                                    }
                                },
                                onSetBackgroundSync = { enabled ->
                                    scope.launch {
                                        runCatching { repository.setBackgroundSync(enabled) }
                                    }
                                },
                                onLeaveServer = {
                                    scope.launch {
                                        val failure = runCatching {
                                            repository.leaveServer()
                                        }.exceptionOrNull()
                                        if (failure == null) {
                                            serverOpen = false
                                        } else {
                                            serverError = failure.message ?: "Could not leave server"
                                        }
                                    }
                                },
                                onRemoveActiveServer = {
                                    scope.launch {
                                        val failure = runCatching {
                                            repository.removeActiveServerFromDevice()
                                        }.exceptionOrNull()
                                        if (failure == null) {
                                            serverOpen = false
                                        } else {
                                            serverError = failure.message
                                                ?: "Could not remove the server"
                                        }
                                    }
                                },
                                onPreviewServer = { url, fingerprint, accept ->
                                    repository.previewServer(
                                        url,
                                        expectedTlsFingerprint = fingerprint,
                                        acceptUnknownTls = accept,
                                    )
                                },
                                onAddServer = { url, code, setupMode, fingerprint, inviteId, accept, expected ->
                                    serverBusy = true
                                    serverError = null
                                    scope.launch {
                                        val failure = runCatching {
                                            repository.connectServer(
                                                url,
                                                code,
                                                setupMode,
                                                fingerprint,
                                                accept,
                                                inviteId,
                                                expected,
                                            )
                                        }.exceptionOrNull()
                                        serverBusy = false
                                        if (failure == null) {
                                            showToast("Server added")
                                        } else {
                                            serverError = failure.message ?: "Could not add server"
                                        }
                                    }
                                },
                                onPreviewAddress = { url ->
                                    withContext(Dispatchers.IO) {
                                        repository.previewServerAddress(url)
                                    }
                                },
                                onApplyAddress = { preview, acceptTls ->
                                    withContext(Dispatchers.IO) {
                                        repository.changeServerAddress(
                                            rawUrl = preview.serverUrl,
                                            expectedServerUrl = preview.serverUrl,
                                            expectedServerIdHex = preview.serverIdHex,
                                            expectedTlsFingerprintHex = preview.tlsFingerprintHex,
                                            acceptTlsChange = acceptTls,
                                        )
                                    }
                                    showToast("Server address updated")
                                },
                                onLoadBans = {
                                    withContext(Dispatchers.IO) { repository.listBans() }
                                },
                                onCreateBan = { id, reason ->
                                    withContext(Dispatchers.IO) {
                                        repository.createBan(id, reason)
                                    }
                                },
                                onUnban = { id ->
                                    withContext(Dispatchers.IO) {
                                        repository.unban(id)
                                    }
                                },
                                onTransferOwnership = { id ->
                                    withContext(Dispatchers.IO) {
                                        repository.transferServerOwnership(id)
                                    }
                                    showToast("Ownership transferred")
                                },
                                onUpdateServerAvatar = { uri ->
                                    withContext(Dispatchers.IO) {
                                        repository.updateServerAvatar(uri)
                                    }
                                },
                                onClearServerAvatar = {
                                    withContext(Dispatchers.IO) {
                                        repository.clearServerAvatar()
                                    }
                                },
                            )

                            settingsOpen -> SettingsScreen(
                                state = snapshot.settingsUiState(
                                    storage = storageUi,
                                    reducedMotion = reducedMotion,
                                    notificationsEnabled = notificationsAllowed,
                                    deviceSecure = context.getSystemService(
                                        KeyguardManager::class.java,
                                    )?.isDeviceSecure == true,
                                    storageAction = storageAction,
                                    security = rememberSecurityDiagnostics(snapshot),
                                ),
                                initialSection = settingsSection,
                                actions = SettingsActions(
                                    onBack = {
                                        settingsOpen = false
                                        settingsSectionName = null
                                    },
                                    onOpenProfile = {
                                        settingsOpen = false
                                        destinationName = HomeDestination.YOU.name
                                    },
                                    onCopyId = {
                                        copyToClipboard(context, "Syna ID", snapshot.identityHuman)
                                        showToast("Syna ID copied")
                                    },
                                    onOpenQr = { qrViewer = snapshot.identityQrViewer() },
                                    onAppearanceChange = { next ->
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(
                                                appearance = next.toDataAppearance(),
                                            ),
                                        )
                                    },
                                    onAccentChange = { next ->
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(
                                                accent = next.toDataAccent(),
                                            ),
                                        )
                                    },
                                    onInterfaceScaleChange = { scale ->
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(
                                                uiScale = scale.coerceIn(0.80f, 1.30f),
                                                uiScaleConfigured = true,
                                            ),
                                        )
                                    },
                                    onMessageScaleChange = {},
                                    onReducedMotionChange = {
                                        reducedMotion = it
                                        prefs.reducedMotion = it
                                    },
                                    onWallpaperChange = { next ->
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(
                                                wallpaper = next.toChatWallpaper(),
                                                wallpaperPath = if (next.style ==
                                                    com.syna.app.ui.next.state.chat.WallpaperStyle.CUSTOM
                                                ) {
                                                    next.path.orEmpty()
                                                } else {
                                                    ""
                                                },
                                            ),
                                        )
                                    },
                                    onReadReceiptsChange = {
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(readReceipts = it),
                                        )
                                    },
                                    onTypingIndicatorsChange = {
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(typingIndicators = it),
                                        )
                                    },
                                    onShareLastSeenChange = {},
                                    onScreenshotProtectionChange = {},
                                    onAppLockChange = { enabled ->
                                        val keyguard = context.getSystemService(
                                            KeyguardManager::class.java,
                                        )
                                        if (enabled && keyguard?.isDeviceSecure != true) {
                                            showToast(
                                                "Set a device screen lock before enabling App lock",
                                            )
                                        } else {
                                            repository.updateSettings(
                                                snapshot.state.settings.copy(
                                                    appLockEnabled = enabled,
                                                ),
                                            )
                                        }
                                    },
                                    onAppLockTimeoutChange = {
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(appLockTimeoutMs = it),
                                        )
                                    },
                                    onBlockUnknownChange = {},
                                    onLinkPreviewsChange = {},
                                    onDisappearingDefaultChange = {},
                                    onOpenBlockedContacts = { blockedOpen = true },
                                    onNotificationsEnabledChange = {},
                                    onOpenSystemNotifications = {
                                        openNotificationSettings(context)
                                    },
                                    onMessageLevelChange = {},
                                    onGroupLevelChange = {},
                                    onPreviewsChange = { previews ->
                                        repository.updateSettings(
                                            snapshot.state.settings.copy(
                                                hideNotificationDetails = !previews,
                                            ),
                                        )
                                    },
                                    onSoundChange = {},
                                    onVibrationChange = {},
                                    onQuietHoursChange = {},
                                    onRemoveDevice = {},
                                    onVerifyDevice = {},
                                    onLinkDevice = {},
                                    onClearCache = {
                                        storageClearing = true
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                StorageUsage.clear(
                                                    context.cacheDir,
                                                    StorageClearTarget.APP_CACHE,
                                                )
                                            }
                                            storageClearing = false
                                            refreshStorage()
                                            showToast("Cache cleared")
                                        }
                                    },
                                    onManageStorage = { openAppSettings(context) },
                                    onReset = {
                                        scope.launch {
                                            val failure = runCatching {
                                                repository.resetAccount()
                                            }.exceptionOrNull()
                                            if (failure == null) {
                                                settingsOpen = false
                                                destinationName = HomeDestination.CHATS.name
                                                chatPeer = null
                                            } else {
                                                showToast(
                                                    failure.message ?: "Could not reset local data",
                                                )
                                            }
                                        }
                                    },
                                    onSignOut = {
                                        scope.launch {
                                            val failure = runCatching {
                                                repository.removeActiveServerFromDevice()
                                            }.exceptionOrNull()
                                            if (failure == null) {
                                                settingsOpen = false
                                            } else {
                                                showToast(
                                                    failure.message ?: "Could not sign out",
                                                )
                                            }
                                        }
                                    },
                                    onOpenAbout = { aboutOpen = true },
                                    onCopyDiagnostics = {
                                        copyToClipboard(
                                            context,
                                            "Syna diagnostics",
                                            snapshot.diagnosticsText(),
                                        )
                                        showToast("Diagnostics copied")
                                    },
                                    onOpenServer = { serverOpen = true },
                                ),
                            )

                            searchOpen -> NextHomeScreen(
                                destination = destination,
                                searchOpen = true,
                                appearanceOpen = false,
                                chats = chats,
                                contacts = contacts,
                                profile = profile,
                                search = search,
                                appearance = appearanceScreenState(
                                    snapshot.state.settings,
                                    reducedMotion,
                                    systemReduced,
                                ),
                                callbacks = homeCallbacks,
                                contactsAddContactOpen = contactsAddOpen,
                                profileAvatarBusy = avatarBusy,
                            )

                            appearanceOpen -> AppearanceScreen(
                                state = appearanceScreenState(
                                    snapshot.state.settings,
                                    reducedMotion,
                                    systemReduced,
                                ),
                                callbacks = homeCallbacks.appearance,
                            )

                            else -> {
                                Box(Modifier.fillMaxSize()) {
                                    NextHomeScreen(
                                        destination = destination,
                                        searchOpen = false,
                                        appearanceOpen = false,
                                        chats = chats,
                                        contacts = contacts,
                                        profile = profile,
                                        search = search,
                                        appearance = appearanceScreenState(
                                            snapshot.state.settings,
                                            reducedMotion,
                                            systemReduced,
                                        ),
                                        callbacks = homeCallbacks,
                                        // While a chat covers the archive the home
                                        // screen still sits behind it. Drop its
                                        // semantics so TalkBack cannot focus the
                                        // hidden bottom bar or list; pointer input
                                        // still reaches the visible chat overlay.
                                        modifier = if (chatPeerNow != null) {
                                            Modifier.clearAndSetSemantics { }
                                        } else {
                                            Modifier
                                        },
                                        contactsAddContactOpen = contactsAddOpen,
                                        profileAvatarBusy = avatarBusy,
                                    )
                                    AnimatedVisibility(
                                        visible = chatPeerNow != null,
                                        modifier = Modifier.fillMaxSize(),
                                        enter = if (reducedMotion || systemReduced) {
                                            fadeIn(tween(1))
                                        } else {
                                            slideInHorizontally(
                                                tween(SynaMotion.ScreenMs),
                                            ) { it } + fadeIn(tween(SynaMotion.StateMs))
                                        },
                                        exit = if (reducedMotion || systemReduced) {
                                            fadeOut(tween(1))
                                        } else {
                                            slideOutHorizontally(
                                                tween(SynaMotion.ScreenMs),
                                            ) { it } + fadeOut(tween(SynaMotion.StateMs))
                                        },
                                    ) {
                                        val peer = chatPeerNow ?: lastChatPeer
                                        if (peer != null) {
                                            NextChatRoute(
                                                snapshot = snapshot,
                                                repository = repository,
                                                peerIdHex = peer,
                                                expectedServerId = chatServerId ?: lastChatServerId,
                                                targetMessageId = chatTargetMessageId ?: lastChatMessageId,
                                                wallpaper = wallpaper,
                                                onBack = {
                                                    chatPeer = null
                                                    chatServerId = null
                                                    chatTargetMessageId = null
                                                },
                                                onOpenContact = { contactSheetId = it },
                                                onOpenConversation = { target -> openChat(target) },
                                                onShowToast = { message, supporting ->
                                                    showToast(message, supporting)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        NextCreateGroupSheet(
                            visible = createGroupOpen,
                                contacts = snapshot.state.visibleContacts().map {
                                    it.toContactUi(snapshot.state)
                                },
                                serverName = snapshot.state.serverName,
                                serverAvatarPath = snapshot.state.serverAvatarPath,
                                busy = createGroupBusy,
                                error = createGroupError,
                                onDismiss = { createGroupOpen = false },
                                onCreate = { name, members ->
                                    createGroupBusy = true
                                    createGroupError = null
                                    scope.launch {
                                        val failure = runCatching {
                                            repository.createGroup(name, members)
                                        }.exceptionOrNull()
                                        createGroupBusy = false
                                        if (failure == null) {
                                            createGroupOpen = false
                                            showToast("Group created")
                                        } else {
                                            createGroupError = failure.message
                                                ?: "Could not create the group"
                                        }
                                    }
                                },
                            )
                        NextJoinGroupSheet(
                            visible = joinGroupOpen,
                                serverName = snapshot.state.serverName,
                                serverAvatarPath = snapshot.state.serverAvatarPath,
                                busy = joinGroupBusy,
                                error = joinGroupError,
                                result = joinGroupResult,
                                onDismiss = { joinGroupOpen = false },
                                onJoin = { input ->
                                    joinGroupBusy = true
                                    joinGroupError = null
                                    joinGroupResult = null
                                    scope.launch {
                                        val result = runCatching {
                                            repository.redeemGroupInvite(input)
                                        }
                                        joinGroupBusy = false
                                        result.onSuccess {
                                            joinGroupResult = "Request ${it.status} for ${it.name}."
                                        }.onFailure {
                                            joinGroupError = it.message
                                                ?: "Could not redeem the invite"
                                        }
                                    }
                                },
                                onScan = { scanner.launch() },
                            )
                        val contactId = contactSheetId
                        val currentContactSheet = contactId?.let { id ->
                            snapshot.state.contactFor(id)?.let { contact ->
                                val ui = contact.toContactUi(snapshot.state)
                                val selfKey = snapshot.identitySigningPublic
                                    .takeIf { it.isNotBlank() }
                                    ?.base64UrlBytes()
                                val peerKey = contact.signingPublic
                                    .takeIf { it.isNotBlank() }
                                    ?.base64UrlBytes()
                                val safety = remember(selfKey, peerKey) {
                                    if (selfKey != null && peerKey != null) {
                                        runCatching { safetyNumber(selfKey, peerKey) }.getOrNull()
                                    } else {
                                        null
                                    }
                                }
                                ContactSheetSnapshot(
                                    contact = ui,
                                    verified = contact.verified,
                                    nickname = snapshot.state.settings.nicknameFor(
                                        snapshot.state.serverIdHex,
                                        contact.synaIdHex,
                                    ).orEmpty(),
                                    blocked = id in snapshot.state.blockedPeerIds,
                                    safetyNumber = safety,
                                )
                            }
                        }
                        SideEffect {
                            if (currentContactSheet != null) {
                                lastContactSheet = currentContactSheet
                            }
                        }
                        LaunchedEffect(contactId, currentContactSheet) {
                            if (contactId != null && currentContactSheet == null) {
                                contactSheetId = null
                            }
                        }
                        val shownContactSheet = currentContactSheet ?: lastContactSheet
                        if (shownContactSheet != null) {
                            val contact = shownContactSheet.contact
                            val id = contact.id
                            NextContactSheet(
                                visible = currentContactSheet != null,
                                contact = contact,
                                verified = shownContactSheet.verified,
                                nickname = shownContactSheet.nickname,
                                blocked = shownContactSheet.blocked,
                                safetyNumber = shownContactSheet.safetyNumber,
                                onDismiss = { contactSheetId = null },
                                onMessage = {
                                    contactSheetId = null
                                    openChat(id)
                                },
                                onCopyId = {
                                    copyToClipboard(context, "Syna ID", contact.synaId)
                                    showToast("Syna ID copied")
                                },
                                onToggleVerified = { verified ->
                                    scope.launch {
                                        runCatching {
                                            repository.setContactVerified(id, verified)
                                        }.onFailure {
                                            showToast(
                                                it.message ?: "Could not change verification",
                                            )
                                        }
                                    }
                                },
                                onSaveNickname = { nickname ->
                                    val updated = snapshot.state.settings.withContactNickname(
                                        snapshot.state.serverIdHex,
                                        id,
                                        nickname,
                                    )
                                    updated.onSuccess { repository.updateSettings(it) }
                                        .onFailure {
                                            showToast(it.message ?: "Nickname is not valid")
                                        }
                                },
                                onDelete = {
                                    scope.launch {
                                        val failure = runCatching {
                                            repository.deleteContact(id)
                                        }.exceptionOrNull()
                                        if (failure == null) {
                                            contactSheetId = null
                                            if (chatPeer == id) chatPeer = null
                                        } else {
                                            showToast(
                                                failure.message ?: "Could not delete contact",
                                            )
                                        }
                                    }
                                },
                                onShowQr = {
                                    contactSheetId = null
                                    qrViewer = QrViewerUiState(
                                        kind = com.syna.app.ui.next.state.chat.QrViewerKind.IDENTITY,
                                        title = contact.displayName,
                                        subtitle = snapshot.state.serverName,
                                        payload = contact.synaId,
                                        displayName = contact.displayName,
                                        initials = com.syna.app.ui.next.state.home.initialsFor(
                                            contact.displayName,
                                        ),
                                        synaId = contact.synaId,
                                        verified = contact.verified,
                                    )
                                },
                            )
                        }
                        NextBlockedContactsSheet(
                            visible = blockedOpen,
                            contacts = snapshot.state.blockedPeerIds.mapNotNull { id ->
                                snapshot.state.contactFor(id)?.toContactUi(snapshot.state)
                            },
                            onDismiss = { blockedOpen = false },
                            onUnblock = { contact ->
                                scope.launch {
                                    runCatching {
                                        repository.setBlocked(contact.id, false)
                                    }.onFailure {
                                        showToast(it.message ?: "Could not unblock the contact")
                                    }
                                }
                            },
                        )
                        qrViewer?.let { viewer ->
                            QrViewerScreen(
                                state = viewer,
                                serverName = snapshot.state.serverName,
                                serverAvatarPath = snapshot.state.serverAvatarPath,
                                actions = QrActions(
                                    onBack = { qrViewer = null },
                                    onCopy = {
                                        copyToClipboard(context, viewer.title, viewer.payload)
                                        showToast("Copied")
                                    },
                                    onShare = {
                                        shareText(context, viewer.payload, viewer.title)
                                    },
                                    onShowScanner = { scanner.launch() },
                                    onScanAgain = { scanner.launch() },
                                    onOpenGallery = {},
                                    onToggleTorch = {},
                                    onOpenSettings = { openAppSettings(context) },
                                    onRequestPermission = { scanner.launch() },
                                    onManualEntry = {
                                        qrViewer = null
                                        showToast("Paste the link in Servers or Join group")
                                    },
                                    onResult = { handleScan(it) },
                                    onOpenViewer = {},
                                ),
                            )
                        }

                        SideEffect {
                            if (pendingScannedSetup != null) {
                                lastScannedSetup = pendingScannedSetup
                            }
                        }
                        val setup = pendingScannedSetup ?: lastScannedSetup
                        if (setup != null) {
                            GlassDialog(
                                visible = pendingScannedSetup != null,
                                onDismissRequest = { pendingScannedSetup = null },
                                title = "Add server from QR",
                                body = setup.serverUrl,
                                actions = {
                                    GlassButton(
                                        text = "Cancel",
                                        onClick = { pendingScannedSetup = null },
                                        variant = SynaButtonVariant.GHOST,
                                        size = SynaButtonSize.MEDIUM,
                                    )
                                    GlassButton(
                                        text = "Add server",
                                        onClick = { connectScannedSetup(setup) },
                                        size = SynaButtonSize.MEDIUM,
                                    )
                                },
                            ) {
                                Text(
                                    text = "Mode: ${if (setup.setupMode) "owner setup" else "invite"}\n" +
                                        "TLS pin: ${
                                            setup.tlsFingerprint?.let(::shortFingerprint)
                                                ?: "first-use trust"
                                        }",
                                    style = LocalSynaTypography.current.bodySmall,
                                    color = LocalSynaColors.current.inkSecondary,
                                )
                            }
                        }
                        SideEffect {
                            if (contactPreview != null) {
                                lastContactPreview = contactPreview
                            }
                        }
                        val preview = contactPreview ?: lastContactPreview
                        if (preview != null) {
                            GlassDialog(
                                visible = contactPreview != null,
                                onDismissRequest = {
                                    contactPreview = null
                                    scannedContactInput = null
                                },
                                title = "Add ${preview.displayName}?",
                                body = preview.synaIdHuman,
                                actions = {
                                    GlassButton(
                                        text = "Cancel",
                                        onClick = {
                                            contactPreview = null
                                            scannedContactInput = null
                                        },
                                        variant = SynaButtonVariant.GHOST,
                                        size = SynaButtonSize.MEDIUM,
                                    )
                                    GlassButton(
                                        text = "Add contact",
                                        onClick = {
                                            val input = scannedContactInput
                                            contactPreview = null
                                            scannedContactInput = null
                                            if (input != null) {
                                                scope.launch {
                                                    runCatching { repository.addContact(input) }
                                                        .onSuccess {
                                                            showToast("Contact added")
                                                        }
                                                        .onFailure {
                                                            showToast(
                                                                it.message
                                                                    ?: "Could not add contact",
                                                            )
                                                        }
                                                }
                                            }
                                        },
                                        size = SynaButtonSize.MEDIUM,
                                    )
                                },
                            ) {
                                Text(
                                    text = if (preview.alreadyContact) {
                                        "Already in your contacts."
                                    } else {
                                        "The signed profile was verified on this server."
                                    },
                                    style = LocalSynaTypography.current.bodySmall,
                                    color = LocalSynaColors.current.inkSecondary,
                                )
                            }
                        }
                    }
                }

                if (!appLocked) {
                    val shared = pendingShare
                    NextShareTargetSheet(
                        shared = shared,
                        targets = snapshot.shareTargets(),
                        serverName = snapshot.state.serverName,
                        serverAvatarPath = snapshot.state.serverAvatarPath,
                        busy = shareSending,
                        status = shareStatus,
                        error = shareError,
                        onDismiss = {
                            if (!shareSending && shared != null) {
                                releaseSharedAttachmentGrant(context, shared)
                                ShareTargetInbox.discard()
                            }
                        },
                        onSelect = { target ->
                            if (!shareSending && shared != null) {
                                shareSending = true
                                shareStatus = null
                                shareError = null
                                scope.launch {
                                    val failure = runCatching {
                                        val expected = snapshot.state.serverIdHex
                                        when (shared) {
                                            is SharedPayload.Text -> {
                                                if (target.isGroup) {
                                                    repository.sendGroupMessage(
                                                        target.conversationId,
                                                        shared.text.text,
                                                        expectedServerId = expected,
                                                    )
                                                } else {
                                                    repository.sendMessage(
                                                        target.conversationId,
                                                        shared.text.text,
                                                        expectedServerId = expected,
                                                    )
                                                }
                                            }
                                            is SharedPayload.Attachment -> {
                                                val uri = Uri.parse(shared.attachment.uri)
                                                if (target.isGroup) {
                                                    repository.sendGroupAttachment(
                                                        target.conversationId,
                                                        uri,
                                                        expectedServerId = expected,
                                                    )
                                                } else {
                                                    repository.sendAttachment(
                                                        target.conversationId,
                                                        uri,
                                                        expectedServerId = expected,
                                                    )
                                                }
                                            }
                                        }
                                    }.exceptionOrNull()
                                    if (failure == null) {
                                        shareStatus = "Sent to ${target.name}"
                                        delay(700)
                                        shareSending = false
                                        releaseSharedAttachmentGrant(context, shared)
                                        if (ShareTargetInbox.pending.value === shared) {
                                            ShareTargetInbox.discard()
                                        }
                                    } else {
                                        shareError = failure.message ?: "Could not share"
                                        shareSending = false
                                    }
                                }
                                }
                            },
                        )
                }

                SideEffect {
                    if (snapshot.pinRotation != null) {
                        lastPinRotation = snapshot.pinRotation
                    }
                }
                val pinRotation = snapshot.pinRotation ?: lastPinRotation
                if (pinRotation != null) {
                    NextTlsPinRotationDialog(
                        request = pinRotation,
                        visible = snapshot.pinRotation != null,
                        onCancel = { repository.cancelTlsPinRotation() },
                        onConfirm = { confirmed ->
                            repository.confirmTlsPinRotation(pinRotation, confirmed)
                        },
                        onRemoveServer = { repository.removeServerAfterIdentityChange() },
                    )
                }

                GlassToastHost(
                    state = toast,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 92.dp),
                )
            }
        }
    }
}

@Composable
private fun NextAppLock(
    snapshot: UiSnapshot,
    onUnlocked: () -> Unit,
    onContinue: () -> Unit,
) {
    val context = LocalContext.current
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }
    var unlocked by remember { mutableStateOf(false) }
    var unlocking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val attempts = remember(context) {
        com.syna.app.security.AppLockAttemptStore(context)
    }
    var throttle by remember { mutableStateOf(attempts.load()) }
    val secure = keyguard?.isDeviceSecure == true
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        unlocking = false
        if (result.resultCode == Activity.RESULT_OK) {
            error = null
            attempts.recordSuccess()
            throttle = com.syna.app.security.AppLockThrottleState()
            unlocked = true
            onUnlocked()
        } else {
            // A cancelled prompt counts as a failed attempt; see
            // AppLockThrottle for why the platform's own throttle is not enough.
            throttle = attempts.recordFailure()
            error = if (throttle.isLockedOut(System.currentTimeMillis())) {
                "Too many attempts. Try again in " +
                    com.syna.app.ui.next.state.home.formatLockout(
                        (throttle.remainingMs(System.currentTimeMillis()) / 1000).toInt(),
                    ) + "."
            } else {
                "Syna stays locked until the device screen lock is confirmed."
            }
        }
    }
    fun prompt() {
        val now = System.currentTimeMillis()
        val fresh = com.syna.app.security.AppLockThrottle.afterCooldown(throttle, now)
        if (fresh != throttle) throttle = fresh
        if (!com.syna.app.security.AppLockThrottle.canAttempt(fresh, now)) {
            error = "Too many attempts. Try again in " +
                com.syna.app.ui.next.state.home.formatLockout(
                    (fresh.remainingMs(now) / 1000).toInt(),
                ) + "."
            return
        }
        if (!secure) {
            error = "This device has no screen lock. Set one in system settings before using App lock."
            return
        }
        val intent = runCatching {
            keyguard?.createConfirmDeviceCredentialIntent(
                "Unlock Syna",
                "Confirm your device screen lock",
            )
        }.getOrNull()
        val activity = context.findHostActivity()
        if (activity == null || intent == null) {
            error = "The device screen lock could not be opened."
            return
        }
        unlocking = true
        runCatching { launcher.launch(intent) }.onFailure {
            unlocking = false
            error = "The device screen lock could not be opened."
        }
    }
    LaunchedEffect(Unit) { prompt() }
    AppLockScreen(
        state = AppLockUiState(
            mode = AppLockMode.PIN,
            displayName = snapshot.identityName,
            pinLength = UiAppLockPolicy.PIN_LENGTH,
            error = error,
            biometricAvailable = secure,
            unlocking = unlocking,
            unlocked = unlocked,
            deviceCredentialOnly = true,
        ),
        callbacks = AppLockCallbacks(
            onDigit = {},
            onBackspace = {},
            onSubmitPin = { prompt() },
            onPasscodeChange = {},
            onTogglePasscodeVisibility = {},
            onUnlockPasscode = { prompt() },
            onBiometric = { prompt() },
            onSwitchMode = {},
            onLockoutFinished = {},
            onContinue = {
                unlocked = false
                onContinue()
            },
            onOpenDeviceSecurity = {
                runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
            },
        ),
    )
}

@Composable
private fun NextLoadingScreen() {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TokenOrnament(modifier = Modifier.size(110.dp))
        Text(
            text = "Syna",
            style = type.display,
            color = colors.ink,
            modifier = Modifier.padding(top = 18.dp),
        )
        Text(
            text = "Opening the encrypted state on this device…",
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NextFatalScreen(
    message: String,
    busy: Boolean,
    onRetry: () -> Unit,
    onReset: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    var resetArmed by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TokenOrnament(modifier = Modifier.size(96.dp))
        Text(
            text = "Syna could not open",
            style = type.display,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.md),
        )
        Text(
            text = message,
            style = type.body,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.sm),
        )
        GlassButton(
            text = if (busy) "Trying…" else "Try again",
            onClick = onRetry,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.lg),
            size = SynaButtonSize.LARGE,
            fullWidth = true,
        )
        GlassButton(
            text = if (resetArmed) "Tap again to reset local data" else "Reset local data",
            onClick = {
                if (resetArmed) onReset() else resetArmed = true
            },
            variant = SynaButtonVariant.DANGER,
            size = SynaButtonSize.MEDIUM,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

private data class ContactSheetSnapshot(
    val contact: ContactUi,
    val verified: Boolean,
    val nickname: String,
    val blocked: Boolean,
    val safetyNumber: String?,
)

private fun nextOnboardingCallbacks(
    form: OnboardingFormState,
    repository: SynaRepository,
    scope: kotlinx.coroutines.CoroutineScope,
    onForm: ((OnboardingFormState) -> OnboardingFormState) -> Unit,
    onScan: () -> Unit,
    onCopyFingerprint: () -> Unit,
): OnboardingCallbacks {
    fun update(block: (OnboardingFormState) -> OnboardingFormState) {
        onForm(block)
    }

    fun failure(throwable: Throwable, kind: OnboardingFailureKind): OnboardingFailureUi =
        OnboardingFailureUi(
            kind = kind,
            title = when (kind) {
                OnboardingFailureKind.IDENTITY -> "Could not create the identity"
                OnboardingFailureKind.NETWORK -> "The server could not be reached"
                OnboardingFailureKind.TRUST -> "The server identity did not verify"
                OnboardingFailureKind.SERVER -> "The server refused the connection"
                OnboardingFailureKind.UNKNOWN -> "Something went wrong"
            },
            body = throwable.message?.takeIf { it.isNotBlank() }
                ?: "Check the address and try again.",
            retryable = true,
        )

    fun previewServer() {
        if (!form.canPreview) {
            update { it.copy(showErrors = true) }
            return
        }
        val captured = form
        update { it.copy(previewing = true, preview = null, failure = null) }
        scope.launch {
            runCatching {
                repository.previewServer(
                    captured.serverUrl,
                    expectedTlsFingerprint = captured.fingerprint.takeIf { it.isNotBlank() },
                    acceptUnknownTls = captured.acceptUnknownServer,
                )
            }.onSuccess { preview ->
                val trust = if (captured.fingerprint.isNotBlank()) {
                    PairingTrust.PINNED
                } else {
                    PairingTrust.UNKNOWN
                }
                update {
                    it.copy(
                        previewing = false,
                        preview = PairingPreviewUi(
                            serverName = preview.name.ifBlank {
                                serverHostLabel(preview.serverUrl)
                            },
                            serverUrl = preview.serverUrl,
                            serverIdShort = "${preview.serverIdHex.take(8)}…" +
                                preview.serverIdHex.takeLast(4),
                            fingerprint = preview.tlsFingerprintHex,
                            trust = trust,
                            setupRequired = preview.setupRequired,
                            claimed = preview.claimed,
                            roleLabel = if (captured.mode == PairingMode.OWNER_SETUP) {
                                "Owner"
                            } else {
                                "Member"
                            },
                        ),
                        failure = null,
                    )
                }
            }.onFailure { error ->
                update {
                    it.copy(
                        previewing = false,
                        failure = failure(error, OnboardingFailureKind.NETWORK),
                    )
                }
            }
        }
    }

    fun connect() {
        if (!form.canConnect) {
            update { it.copy(showErrors = true) }
            return
        }
        val captured = form
        update { it.copy(connecting = true, failure = null) }
        scope.launch {
            val result = runCatching {
                if (!captured.identityCreated) {
                    repository.createIdentity(captured.identityName.trim())
                    update {
                        it.copy(
                            identityCreated = true,
                            identityName = captured.identityName.trim(),
                        )
                    }
                }
                repository.connectServer(
                    rawUrl = captured.preview?.serverUrl ?: captured.serverUrl,
                    code = captured.pairingCode,
                    setupMode = captured.mode == PairingMode.OWNER_SETUP,
                    expectedTlsFingerprint = captured.reviewFingerprint.takeIf { it.isNotBlank() },
                    acceptUnknownTls = captured.acceptUnknownServer,
                    inviteId = captured.pairingInviteId,
                    expectedServerId = null,
                )
            }
            result.onSuccess {
                update {
                    it.copy(
                        connecting = false,
                        connected = true,
                        identityCreated = true,
                        failure = null,
                    )
                }
            }.onFailure { error ->
                update {
                    it.copy(
                        connecting = false,
                        failure = failure(error, OnboardingFailureKind.SERVER),
                    )
                }
            }
        }
    }

    return OnboardingCallbacks(
        onBegin = {
            update { it.copy(step = OnboardingStep.IDENTITY, failure = null) }
        },
        onBack = {
            if (!form.previewing && !form.connecting && !form.connected) {
                update {
                    when (it.step) {
                        OnboardingStep.WELCOME -> it
                        OnboardingStep.IDENTITY -> it.copy(step = OnboardingStep.WELCOME)
                        OnboardingStep.PAIRING -> it.copy(step = OnboardingStep.IDENTITY)
                        OnboardingStep.REVIEW -> it.copy(step = OnboardingStep.PAIRING)
                    }
                }
            }
        },
        onNameChange = { name ->
            update { it.copy(identityName = name.take(50), showErrors = false) }
        },
        onContinueIdentity = {
            if (form.canContinueIdentity) {
                update { it.copy(step = OnboardingStep.PAIRING, failure = null) }
            } else {
                update { it.copy(showErrors = true) }
            }
        },
        onServerUrlChange = { value ->
            val scanned = parseSetupLink(value)
            if (scanned != null) {
                update {
                    it.copy(
                        serverUrl = scanned.serverUrl,
                        pairingCode = scanned.code,
                        mode = if (scanned.setupMode) {
                            PairingMode.OWNER_SETUP
                        } else {
                            PairingMode.INVITE
                        },
                        fingerprint = scanned.tlsFingerprint.orEmpty(),
                        pairingInviteId = scanned.inviteId,
                        preview = null,
                        failure = null,
                    )
                }
            } else {
                update {
                    it.copy(
                        serverUrl = value,
                        pairingInviteId = null,
                        preview = null,
                        failure = null,
                        showErrors = false,
                    )
                }
            }
        },
        onPairingCodeChange = { value ->
            val scanned = parseSetupLink(value)
            if (scanned != null) {
                update {
                    it.copy(
                        serverUrl = scanned.serverUrl,
                        pairingCode = scanned.code,
                        mode = if (scanned.setupMode) {
                            PairingMode.OWNER_SETUP
                        } else {
                            PairingMode.INVITE
                        },
                        fingerprint = scanned.tlsFingerprint.orEmpty(),
                        preview = null,
                        failure = null,
                    )
                }
            } else {
                update {
                    it.copy(pairingCode = value.take(128), preview = null, failure = null)
                }
            }
        },
        onFingerprintChange = { value ->
            update { it.copy(fingerprint = value.take(128), preview = null, failure = null) }
        },
        onModeChange = { mode ->
            update { it.copy(mode = mode, preview = null, failure = null) }
        },
        onAcceptUnknownChange = { accept ->
            update { it.copy(acceptUnknownServer = accept) }
        },
        onPreviewServer = { previewServer() },
        onScanSetupLink = onScan,
        onContinueToReview = {
            if (form.canReview) {
                update { it.copy(step = OnboardingStep.REVIEW, failure = null) }
            }
        },
        onConnect = { connect() },
        onRetry = {
            update { it.copy(failure = null) }
            if (form.preview != null) connect() else previewServer()
        },
        onDismissFailure = { update { it.copy(failure = null) } },
        onCopyFingerprint = onCopyFingerprint,
        onFinish = { update { it.copy(connected = false) } },
    )
}

/* ------------------------------------------------------------------------- */
/* Small helpers                                                              */
/* ------------------------------------------------------------------------- */

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

private fun copyToClipboard(context: Context, label: String, value: String) {
    SensitiveClipboard.copy(context, clipKindFor(label), value)
}

/**
 * Read-only Settings → Security diagnostics. Computed once when the settings
 * screen opens (key aliases and posture do not change within a session), and
 * never on the composition hot path.
 */
@Composable
private fun rememberSecurityDiagnostics(
    snapshot: com.syna.app.data.UiSnapshot,
): com.syna.app.security.SecurityDiagnosticsUi {
    val context = LocalContext.current
    return remember(
        snapshot.phase,
        snapshot.identityReady,
        snapshot.state.serverIdHex,
    ) {
        (context.applicationContext as? com.syna.app.SynaApplication)
            ?.repository
            ?.securityDiagnostics()
            ?: com.syna.app.security.SecurityDiagnosticsUi()
    }
}

/**
 * Maps the existing UI labels onto the clipboard policy. Unknown labels are
 * treated as sensitive so a new call site cannot silently copy plaintext.
 */
private fun clipKindFor(label: String): ClipContentKind = when {
    label.equals("Syna ID", ignoreCase = true) -> ClipContentKind.SYNA_ID
    label.contains("invite", ignoreCase = true) -> ClipContentKind.SERVER_INVITE
    label.contains("fingerprint", ignoreCase = true) -> ClipContentKind.TLS_FINGERPRINT
    label.contains("diagnostic", ignoreCase = true) -> ClipContentKind.DIAGNOSTICS
    label.contains("version", ignoreCase = true) -> ClipContentKind.VERSION
    else -> ClipContentKind.MESSAGE
}

private fun shareText(context: Context, text: String, title: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, title)) }
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
        .onFailure { openAppSettings(context) }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun com.syna.app.ui.StorageSnapshot.toStorageUi(): StorageUsageUi = StorageUsageUi(
    messagesBytes = encryptedState.bytes,
    mediaBytes = encryptedAttachments.bytes,
    filesBytes = decryptedMedia.bytes,
    cacheBytes = otherCache.bytes,
    attachmentCount = encryptedAttachments.files,
)

private fun UiSnapshot.shareTargets(): List<com.syna.app.data.ForwardTarget> =
    state.forwardTargets()

private fun UiSnapshot.diagnosticsText(): String = buildString {
    appendLine("Syna ${com.syna.app.BuildConfig.VERSION_NAME} " +
        "(${com.syna.app.BuildConfig.VERSION_CODE})")
    appendLine("Build ${com.syna.app.BuildConfig.BUILD_TYPE}")
    appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine("Device ${Build.MANUFACTURER} ${Build.MODEL}")
    appendLine("Identity ${identityHuman.ifBlank { "none" }}")
    appendLine("Server ${state.serverUrl.ifBlank { "none" }}")
    appendLine("Server ID ${state.serverIdHex.ifBlank { "none" }}")
    appendLine("TLS pin ${state.tlsFingerprintHex.ifBlank { "none" }}")
}

private fun createCameraTarget(context: Context): Pair<File, Uri>? = runCatching {
    val directory = File(context.cacheDir, "syna-open").apply { mkdirs() }
    val file = File(directory, "camera-${UUID.randomUUID()}.jpg")
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    file to uri
}.getOrNull()
