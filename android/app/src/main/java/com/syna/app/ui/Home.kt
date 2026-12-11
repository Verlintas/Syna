package com.syna.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.syna.app.BuildConfig
import com.syna.app.data.ChatMessage
import com.syna.app.data.Contact
import com.syna.app.data.ContactPreview
import com.syna.app.data.CreatedInvite
import com.syna.app.data.GroupInviteEntry
import com.syna.app.data.GroupInviteRedemption
import com.syna.app.data.InviteSummary
import com.syna.app.data.MessageSearchHit
import com.syna.app.data.MessageStatus
import com.syna.app.data.PersistedState
import com.syna.app.data.isExpired
import com.syna.app.data.GLOBAL_SEARCH_WINDOW_MS
import com.syna.app.data.searchMessages
import com.syna.app.data.Settings
import com.syna.app.data.UiSnapshot
import com.syna.app.data.contactFor
import com.syna.app.data.displayNameFor
import com.syna.app.data.groupFor
import com.syna.app.data.isConversationPinned
import com.syna.app.data.isGroupConversation
import com.syna.app.data.isMutedNow
import com.syna.app.data.StoredConversationSummary
import com.syna.app.data.lastMessageFor
import com.syna.app.data.draftPreviewFor
import com.syna.app.data.MAX_CONTACT_NICKNAME_SCALARS
import com.syna.app.data.nicknameFor
import com.syna.app.data.togglePinnedConversation
import com.syna.app.data.totalUnread
import com.syna.app.data.unreadCount
import com.syna.app.data.visibleContacts
import com.syna.app.data.withContactNickname
import com.syna.app.data.ServerSummary
import com.syna.app.data.serverSummaries
import com.syna.app.data.SetupLink
import com.syna.app.data.isHex32
import com.syna.app.data.parseGroupInviteEntry
import com.syna.app.data.parseSetupLink
import com.syna.app.ui.glass.AppearanceSheetContent
import com.syna.app.ui.glass.GlassIconButton
import com.syna.app.ui.glass.GlassNav
import com.syna.app.ui.glass.GlassSheet
import com.syna.app.ui.glass.GlassTab
import com.syna.app.ui.glass.LocalGlassAccent
import com.syna.app.ui.glass.LocalGlassColors
import com.syna.app.ui.glass.LocalGlassType
import com.syna.app.ui.glass.glassAccentInk
import com.syna.app.ui.glass.glassDisplaySp
import com.syna.app.ui.glass.glassUnreadInk
import com.syna.app.ui.glass.rememberGlassAccentBrush
import com.syna.app.ui.glass.rememberGlassUnreadBrush
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    snapshot: UiSnapshot,
    tab: Int,
    onTabSelected: (Int) -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenMessage: (String, String) -> Unit,
    onRemoveServer: suspend (String) -> Unit,
    onSetArchived: suspend (String, Boolean) -> Unit,
    onAddContact: suspend (String) -> String,
    onPreviewContact: suspend (String) -> com.syna.app.data.ContactPreview,
    onCreateGroup: suspend (String, List<String>) -> String,
    onJoinGroup: suspend (String, String?) -> GroupInviteRedemption,
    onDeleteContact: suspend (String) -> Unit,
    onUpdateName: suspend (String) -> Unit,
    onUpdateAvatar: suspend (Uri) -> Unit,
    onUpdateServerName: suspend (String) -> Unit,
    onUpdateServerAvatar: suspend (Uri) -> Unit,
    onClearServerAvatar: suspend () -> Unit,
    onSetBackgroundSync: suspend (Boolean) -> Unit,
    onClearAvatar: suspend () -> Unit,
    onReconnect: () -> Unit,
    onPreviewServerAddress: suspend (String) -> com.syna.app.data.ServerAddressPreview,
    onChangeServerAddress: suspend (String, String, String, String, Boolean) -> Unit,
    onDismissInviteLinksMayBeStale: suspend () -> Unit,
    onSwitchServer: suspend (String) -> Unit,
    onPreviewServer: suspend (String, String?, Boolean) -> com.syna.app.data.ServerJoinPreview,
    onAddServer: suspend (String, String, Boolean, String?, String?, Boolean, String?) -> Unit,
    onSetServerBackgroundSync: suspend (String, Boolean) -> Unit,
    onCreateInvite: suspend () -> CreatedInvite,
    onListInvites: suspend () -> List<InviteSummary>,
    onRevokeInvite: suspend (String) -> Unit,
    onListBans: suspend () -> List<com.syna.app.data.BannedUser>,
    onCreateBan: suspend (String, String?) -> Unit,
    onListMembers: suspend () -> List<com.syna.app.data.ServerMemberSummary>,
    onUnban: suspend (String) -> Unit,
    onTransferOwnership: suspend (String) -> Unit,
    onLeaveServer: suspend () -> Unit,
    onRemoveActiveServer: suspend () -> Unit,
    onUpdateSettings: (Settings) -> Unit,
    onReset: suspend () -> Unit,
    onDismissMessage: () -> Unit,
) {
    val state = snapshot.state
    val scope = rememberCoroutineScope()
    var serverMenu by remember { mutableStateOf(false) }
    var showServerSheet by remember { mutableStateOf(false) }
    var showIdentitySheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showWallpaperSheet by remember { mutableStateOf(false) }
    var showSecuritySheet by remember { mutableStateOf(false) }
    var showNotificationsSheet by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }
    var showAppearanceSheet by remember { mutableStateOf(false) }
    var showAddSheet by remember { mutableStateOf(false) }
    var showJoinGroupSheet by remember { mutableStateOf(false) }
    var showCreateGroupSheet by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    var showAddServerSheet by remember { mutableStateOf(false) }
    var showServersSheet by remember { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val reducedMotion = isReducedMotion()
    val openSearch: () -> Unit = {
        searchQuery = ""
        searchOpen = true
    }
    val systemDark = isSystemInDarkTheme()
    val glassAppearance = state.settings.appearance.toGlassAppearance(systemDark)
    val glassAccent = state.settings.accent.toGlassAccent()

    BackHandler(enabled = searchOpen) { searchOpen = false }

    LaunchedEffect(snapshot.error, snapshot.notice) {
        val message = snapshot.error ?: snapshot.notice
        if (message != null) {
            snackbar.showSnackbar(message)
            onDismissMessage()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            SynaBackdrop(
                pattern = state.settings.pattern,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 112.dp),
                ) {
                    HomeHeader(
                        snapshot = snapshot,
                        serverMenu = serverMenu,
                        onServerMenuChange = { serverMenu = it },
                        serverSummaries = state.serverSummaries(),
                        onSwitchServer = { id ->
                            scope.launch { runCatching { onSwitchServer(id) } }
                        },
                        onAddServer = { showAddServerSheet = true },
                        onManageServers = { showServersSheet = true },
                        onOpenServer = { showServerSheet = true },
                        onReconnect = onReconnect,
                        onAdd = { showAddSheet = true },
                        onNewGroup = { showCreateGroupSheet = true },
                    )
                    val reducedMotion = isReducedMotion()
                    AnimatedContent(
                        targetState = when {
                            searchOpen -> "search"
                            tab == 0 -> "chats"
                            tab == 1 -> "contacts"
                            else -> "profile"
                        },
                        transitionSpec = {
                            if (reducedMotion) {
                                fadeIn(tween(SynaMotion.QUICK_MS)) togetherWith
                                    fadeOut(tween(SynaMotion.QUICK_MS))
                            } else {
                                (
                                    fadeIn(
                                        animationSpec = tween(
                                            durationMillis = SynaMotion.STANDARD_MS,
                                            easing = SynaMotion.Standard,
                                        ),
                                    ) + slideInHorizontally(
                                        animationSpec = tween(
                                            durationMillis = SynaMotion.STANDARD_MS,
                                            easing = SynaMotion.Decelerate,
                                        ),
                                        initialOffsetX = { it / 14 },
                                    )
                                    ) togetherWith (
                                    fadeOut(
                                        animationSpec = tween(
                                            durationMillis = SynaMotion.QUICK_MS,
                                            easing = SynaMotion.Standard,
                                        ),
                                    ) + slideOutHorizontally(
                                        animationSpec = tween(
                                            durationMillis = SynaMotion.STANDARD_MS,
                                            easing = SynaMotion.Standard,
                                        ),
                                        targetOffsetX = { -it / 20 },
                                    )
                                    )
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        label = "home-tab",
                    ) { target ->
                        when (target) {
                            "search" -> SearchPage(
                                snapshot = snapshot,
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                                onClose = { searchOpen = false },
                                onOpenChat = onOpenChat,
                                onOpenMessage = onOpenMessage,
                            )
                            "chats" -> ChatsTab(
                                snapshot = snapshot,
                                onOpenChat = onOpenChat,
                                onAddContact = { showAddSheet = true },
                                onCreateGroup = { showCreateGroupSheet = true },
                                onSearch = openSearch,
                                onReconnect = onReconnect,
                                onSetArchived = onSetArchived,
                                onUpdateSettings = onUpdateSettings,
                                onShowNotice = { message ->
                                    scope.launch { snackbar.showSnackbar(message) }
                                },
                            )
                            "contacts" -> ContactsTab(
                                snapshot = snapshot,
                                onOpenChat = onOpenChat,
                                onAddContact = { showAddSheet = true },
                                onSearch = openSearch,
                                onShowIdentity = { showIdentitySheet = true },
                                onDeleteContact = onDeleteContact,
                            )
                            else -> ProfileTab(
                                snapshot = snapshot,
                                onUpdateName = onUpdateName,
                                onUpdateAvatar = onUpdateAvatar,
                                onClearAvatar = onClearAvatar,
                                onUpdateSettings = onUpdateSettings,
                                onSearch = openSearch,
                                onShowIdentity = { showIdentitySheet = true },
                                onShowServer = { showServerSheet = true },
                                onShowAppearance = { showAppearanceSheet = true },
                                onShowSettings = { showSettingsSheet = true },
                                onShowWallpaper = { showWallpaperSheet = true },
                                onShowSecurity = { showSecuritySheet = true },
                                onShowNotifications = { showNotificationsSheet = true },
                                onShowAbout = { showAboutSheet = true },
                                onReset = { showResetDialog = true },
                            )
                        }
                    }
                }
            }
        }
        if (!searchOpen) {
            GlassNav(
                selected = when (tab) {
                    0 -> GlassTab.CHATS
                    1 -> GlassTab.CONTACTS
                    else -> GlassTab.PROFILE
                },
                onSelect = { selected ->
                    searchOpen = false
                    onTabSelected(
                        when (selected) {
                            GlassTab.CHATS -> 0
                            GlassTab.CONTACTS -> 1
                            GlassTab.PROFILE -> 2
                        },
                    )
                },
                showUnread = state.totalUnread() > 0,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 12.dp),
            )
        }
    }

    GlassSheet(
        visible = showAppearanceSheet,
        onDismissRequest = { showAppearanceSheet = false },
    ) {
        AppearanceSheetContent(
            appearance = glassAppearance,
            accent = glassAccent,
            onAppearance = { option ->
                onUpdateSettings(state.settings.copy(appearance = option.toAppearance()))
            },
            onAccent = { option ->
                onUpdateSettings(state.settings.copy(accent = option.toAccentTheme()))
            },
            onClose = { showAppearanceSheet = false },
        )
    }

    if (showIdentitySheet) {
        IdentitySheet(
            name = snapshot.identityName,
            synaIdHuman = snapshot.identityHuman,
            avatarPath = snapshot.identityAvatarPath,
            onDismiss = { showIdentitySheet = false },
        )
    }
    if (showServersSheet) {
        ServersSheet(
            snapshot = snapshot,
            onDismiss = { showServersSheet = false },
            onSwitchServer = onSwitchServer,
            onSetBackgroundSync = onSetServerBackgroundSync,
            onRemoveServer = onRemoveServer,
            onAddServer = {
                showServersSheet = false
                showAddServerSheet = true
            },
        )
    }
    if (showAddServerSheet) {
        AddServerSheet(
            snapshot = snapshot,
            onDismiss = { showAddServerSheet = false },
            onPreview = onPreviewServer,
            onConnect = onAddServer,
        )
    }
    AnimatedVisibility(
        visible = showServerSheet,
        enter = if (reducedMotion) {
            fadeIn(tween(SynaMotion.QUICK_MS))
        } else {
            slideInHorizontally(
                animationSpec = tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Decelerate),
            ) { it } + fadeIn(tween(SynaMotion.STANDARD_MS))
        },
        exit = if (reducedMotion) {
            fadeOut(tween(SynaMotion.QUICK_MS))
        } else {
            slideOutHorizontally(
                animationSpec = tween(SynaMotion.STANDARD_MS, easing = SynaMotion.Standard),
            ) { it } + fadeOut(tween(SynaMotion.QUICK_MS))
        },
    ) {
        ServerDetailsSheet(
            snapshot = snapshot,
            onDismiss = { showServerSheet = false },
            onReconnect = {
                showServerSheet = false
                onReconnect()
            },
            onPreviewServerAddress = onPreviewServerAddress,
            onChangeServerAddress = onChangeServerAddress,
            onDismissInviteLinksMayBeStale = onDismissInviteLinksMayBeStale,
            onUpdateServerName = onUpdateServerName,
            onUpdateServerAvatar = onUpdateServerAvatar,
            onClearServerAvatar = onClearServerAvatar,
            onSetBackgroundSync = onSetBackgroundSync,
            onListMembers = onListMembers,
            onCreateInvite = onCreateInvite,
            onListInvites = onListInvites,
            onRevokeInvite = onRevokeInvite,
            onListBans = onListBans,
            onCreateBan = onCreateBan,
            onUnban = onUnban,
            onTransferOwnership = onTransferOwnership,
            onLeaveServer = onLeaveServer,
            onRemoveActiveServer = onRemoveActiveServer,
        )
    }
    if (showSettingsSheet) {
        SettingsSheet(
            settings = state.settings,
            onSettingsChange = onUpdateSettings,
            onDismiss = { showSettingsSheet = false },
        )
    }
    if (showWallpaperSheet) {
        WallpaperSheet(
            settings = state.settings,
            onSettingsChange = onUpdateSettings,
            onDismiss = { showWallpaperSheet = false },
        )
    }
    if (showSecuritySheet) {
        InfoSheet(
            title = "Security",
            onDismiss = { showSecuritySheet = false },
        ) {
            SecurityContent(snapshot = snapshot)
        }
    }
    if (showNotificationsSheet) {
        NotificationPrivacySheet(
            settings = state.settings,
            onSettingsChange = onUpdateSettings,
            onDismiss = { showNotificationsSheet = false },
        )
    }
    if (showAboutSheet) {
        InfoSheet(
            title = "About Syna",
            onDismiss = { showAboutSheet = false },
        ) {
            AboutContent()
        }
    }
    if (showCreateGroupSheet) {
        CreateGroupSheet(
            snapshot = snapshot,
            onDismiss = { showCreateGroupSheet = false },
            onCreate = { name, members ->
                val groupId = onCreateGroup(name, members)
                showCreateGroupSheet = false
                onOpenChat(groupId)
            },
        )
    }
    if (showAddSheet) {
        AddContactSheet(
            serverName = state.serverName,
            serverIdHex = state.serverIdHex,
            onDismiss = { showAddSheet = false },
            onPreview = onPreviewContact,
            onAdd = { input ->
                val peerId = onAddContact(input)
                showAddSheet = false
                onOpenChat(peerId)
            },
            onJoinGroup = {
                showAddSheet = false
                showJoinGroupSheet = true
            },
        )
    }
    if (showJoinGroupSheet) {
        JoinGroupSheet(
            snapshot = snapshot,
            onDismiss = { showJoinGroupSheet = false },
            onJoin = onJoinGroup,
        )
    }
    if (showResetDialog) {
        ResetDialog(
            serverName = state.serverName.ifBlank { "this server" },
            onDismiss = { showResetDialog = false },
            onReset = onReset,
        )
    }
}

@Composable
private fun SynaBottomBar(selected: Int, unread: Int, onSelected: (Int) -> Unit) {
    val visuals = LocalSynaVisuals.current
    Surface(
        color = visuals.surface.copy(alpha = 0.98f),
        border = BorderStroke(0.5.dp, visuals.outline.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(min = 62.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BottomNavItem(
                icon = Icons.Outlined.ChatBubbleOutline,
                label = "Chats",
                selected = selected == 0,
                badgeCount = unread,
                onClick = { onSelected(0) },
                modifier = Modifier.weight(1f),
            )
            BottomNavItem(
                icon = Icons.Outlined.PeopleOutline,
                label = "Contacts",
                selected = selected == 1,
                onClick = { onSelected(1) },
                modifier = Modifier.weight(1f),
            )
            BottomNavItem(
                icon = Icons.Outlined.PersonOutline,
                label = "Profile",
                selected = selected == 2,
                onClick = { onSelected(2) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun BottomNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    badgeCount: Int = 0,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = LocalSynaVisuals.current
    val tint by animateColorAsState(
        targetValue = if (selected) visuals.accent else visuals.mutedText,
        animationSpec = tween(SynaMotion.QUICK_MS, easing = SynaMotion.Standard),
        label = "nav-tint",
    )
    val scale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.92f,
        animationSpec = tween(SynaMotion.QUICK_MS, easing = SynaMotion.Standard),
        label = "nav-scale",
    )
    Column(
        modifier = modifier
            // The bar only enforces a minimum height, so its max constraint is
            // still the full Scaffold. fillMaxSize() here would resolve against
            // that max and make the bar consume the whole screen; size this item
            // from its own content (min 62.dp) instead.
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(22.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    },
            )
            if (badgeCount > 0) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = visuals.accent,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                        .a11yLabel(unreadContentDescription(badgeCount)),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            unreadBadgeLabel(badgeCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.onAccent,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
private fun HomeHeader(
    snapshot: UiSnapshot,
    serverMenu: Boolean,
    onServerMenuChange: (Boolean) -> Unit,
    serverSummaries: List<ServerSummary>,
    onSwitchServer: (String) -> Unit,
    onAddServer: () -> Unit,
    onManageServers: () -> Unit,
    onOpenServer: () -> Unit,
    onReconnect: () -> Unit,
    onAdd: () -> Unit,
    onNewGroup: () -> Unit,
) {
    val context = LocalContext.current
    val state = snapshot.state
    val visuals = LocalSynaVisuals.current
    var actionMenu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .displayCutoutPadding()
            .padding(start = 20.dp, end = 12.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) {
            ServerChip(
                serverName = state.serverName,
                connected = snapshot.connected,
                avatarPath = state.serverAvatarPath,
                onClick = { onServerMenuChange(true) },
            )
            DropdownMenu(
                expanded = serverMenu,
                onDismissRequest = { onServerMenuChange(false) },
                containerColor = visuals.surface,
                tonalElevation = 0.dp,
                shadowElevation = 16.dp,
                border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.75f)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.width(286.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ServerAvatar(size = 40.dp, connected = snapshot.connected, avatarPath = state.serverAvatarPath)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = state.serverName.ifBlank { "Syna server" },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = formatShortServerId(state.serverIdHex),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = visuals.mutedText,
                        )
                        Text(
                            text = when {
                                !snapshot.connected -> "Offline"
                                state.serverRole == "owner" -> "Owner, connected"
                                else -> "Member, connected"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (snapshot.connected) visuals.accent else visuals.mutedText,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
                if (serverSummaries.size > 1) {
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
                    Text(
                        "Switch server",
                        style = MaterialTheme.typography.labelMedium,
                        color = visuals.mutedText,
                        modifier = Modifier.padding(start = 18.dp, top = 8.dp, bottom = 2.dp),
                    )
                    serverSummaries.forEach { server ->
                        ServerMenuItem(
                            icon = if (server.active) Icons.Outlined.Check else Icons.Outlined.Public,
                            text = server.name.ifBlank { server.url },
                            secondary = buildString {
                                append(formatShortServerId(server.id))
                                if (server.active) append(", active")
                                if (server.unread > 0) append(", ${server.unread} unread")
                            },
                            highlight = server.unread > 0,
                            badgeCount = server.unread,
                            onClick = {
                                onServerMenuChange(false)
                                if (!server.active) onSwitchServer(server.id)
                            },
                        )
                    }
                }
                HorizontalDivider(color = visuals.outline.copy(alpha = 0.5f))
                ServerMenuItem(
                    icon = Icons.Outlined.Add,
                    text = "Add server",
                    onClick = {
                        onServerMenuChange(false)
                        onAddServer()
                    },
                )
                ServerMenuItem(
                    icon = Icons.Outlined.Public,
                    text = "Manage servers",
                    onClick = {
                        onServerMenuChange(false)
                        onManageServers()
                    },
                )
                ServerMenuItem(
                    icon = Icons.Outlined.Info,
                    text = "Server details",
                    onClick = {
                        onServerMenuChange(false)
                        onOpenServer()
                    },
                )
                ServerMenuItem(
                    icon = Icons.Outlined.ContentCopy,
                    text = "Copy fingerprint",
                    onClick = {
                        onServerMenuChange(false)
                        copyText(context, "Server fingerprint", state.serverFingerprintHex)
                    },
                )
                if (!snapshot.connected) {
                    ServerMenuItem(
                        icon = Icons.Outlined.Refresh,
                        text = "Reconnect",
                        onClick = {
                            onServerMenuChange(false)
                            onReconnect()
                        },
                    )
                }
                Text(
                    text = "Each server keeps its own contacts, groups, and messages.",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText.copy(alpha = 0.85f),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        Box {
            HeaderIconButton(
                icon = Icons.Outlined.MoreVert,
                contentDescription = "More actions",
                onClick = { actionMenu = true },
            )
            DropdownMenu(
                expanded = actionMenu,
                onDismissRequest = { actionMenu = false },
                containerColor = visuals.surface,
                tonalElevation = 0.dp,
                shadowElevation = 12.dp,
                border = BorderStroke(1.dp, visuals.outline.copy(alpha = 0.75f)),
                shape = RoundedCornerShape(18.dp),
            ) {
                ServerMenuItem(Icons.Outlined.GroupAdd, "New group") {
                    actionMenu = false
                    onNewGroup()
                }
                ServerMenuItem(Icons.Outlined.Add, "Add contact") {
                    actionMenu = false
                    onAdd()
                }
            }
        }
    }
}

@Composable
private fun ServerMenuItem(
    icon: ImageVector,
    text: String,
    secondary: String? = null,
    highlight: Boolean = false,
    badgeCount: Int = 0,
    onClick: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val type = LocalGlassType.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlight) visuals.accent else visuals.mutedText,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!secondary.isNullOrBlank()) {
                Text(
                    text = secondary,
                    style = type.mono,
                    color = if (highlight) visuals.accent else visuals.mutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (badgeCount > 0) {
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = visuals.accent,
                modifier = Modifier
                    .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                    .a11yLabel(unreadContentDescription(badgeCount)),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        unreadBadgeLabel(badgeCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.onAccent,
                    )
                }
            }
        }
    }
}

@Composable
private fun PageTitle(
    title: String,
    count: Int? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = type.screenTitle.copy(
                fontSize = glassDisplaySp(32f),
                lineHeight = glassDisplaySp(36f),
            ),
            color = colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.headingSemantics(),
        )
        if (count != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.surfaceRaised)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                Text(
                    text = count.toString(),
                    style = type.caption,
                    color = colors.inkSecondary,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        actions()
    }
}

@Composable
private fun ChatFilterControl(
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    val labels = listOf("All", "Unread", "Groups")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(50))
            .background(colors.surfaceRaised)
            .border(0.5.dp, colors.hairline, RoundedCornerShape(50))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val isSelected = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(if (isSelected) colors.surface else Color.Transparent)
                    .then(
                        if (isSelected) {
                            Modifier.border(0.5.dp, colors.hairline, CircleShape)
                        } else {
                            Modifier
                        },
                    )
                    .selectable(
                        selected = isSelected,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = type.caption.copy(fontWeight = FontWeight.Medium),
                    color = if (isSelected) colors.ink else colors.inkSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Index-only chat list (MET-02): [previews] comes from
 * [com.syna.app.data.SynaRepository.conversationSummaries], which reads the
 * blind index and decrypts at most the newest row per conversation. Unread
 * counts stay in memory because direction and read state are sealed.
 */
private data class ConversationSummary(
    val peerId: String,
    val lastMessage: ChatMessage?,
    val unread: Int,
    val group: Boolean,
    val archived: Boolean,
    val pinned: Boolean,
    val latestTimeBucket: Long?,
    val latestMessageId: String?,
)

private fun conversationSummaries(
    state: PersistedState,
    previews: Map<String, StoredConversationSummary>,
): List<ConversationSummary> {
    val now = System.currentTimeMillis()
    val peers = LinkedHashSet<String>()
    state.visibleContacts().forEach { peers += it.synaIdHex }
    state.groups.forEach { peers += it.groupIdHex }
    state.messages.forEach { peers += it.peerIdHex }
    val unreadByPeer = HashMap<String, Int>(peers.size)
    for (message in state.messages) {
        if (message.isExpired(now)) continue
        if (!message.outgoing && !message.read) {
            unreadByPeer[message.peerIdHex] = (unreadByPeer[message.peerIdHex] ?: 0) + 1
        }
    }
    val archivedIds = state.archivedPeerIds
    val summaries = peers.map { peer ->
        val preview = previews[peer]
        ConversationSummary(
            peerId = peer,
            lastMessage = preview?.latestMessage,
            unread = unreadByPeer[peer] ?: 0,
            group = state.isGroupConversation(peer),
            archived = peer in archivedIds,
            pinned = state.settings.isConversationPinned(state.serverIdHex, peer),
            latestTimeBucket = preview?.latestTimeBucket,
            latestMessageId = preview?.latestMessage?.id,
        )
    }
    val withMessages = summaries
        .filter { it.lastMessage != null }
        .sortedWith(
            compareByDescending<ConversationSummary> { it.latestTimeBucket ?: Long.MIN_VALUE }
                .thenByDescending { it.latestMessageId.orEmpty() },
        )
    val withoutMessages = summaries
        .filter { it.lastMessage == null }
        .sortedBy { state.displayNameFor(it.peerId).lowercase() }
    return withMessages + withoutMessages
}

@Composable
private fun ChatsTab(
    snapshot: UiSnapshot,
    onOpenChat: (String) -> Unit,
    onAddContact: () -> Unit,
    onCreateGroup: () -> Unit,
    onSearch: () -> Unit,
    onReconnect: () -> Unit,
    onSetArchived: suspend (String, Boolean) -> Unit,
    onUpdateSettings: (Settings) -> Unit,
    onShowNotice: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val state = snapshot.state
    val summaries = remember(state, snapshot.conversationPreviews) {
        conversationSummaries(state, snapshot.conversationPreviews)
    }
    val activeConversations = remember(summaries) { summaries.filterNot { it.archived } }
    val archivedConversations = remember(summaries) { summaries.filter { it.archived } }
    var archivedOpen by remember { mutableStateOf(false) }
    var nicknameTarget by remember { mutableStateOf<String?>(null) }
    var chatFilter by rememberSaveable { mutableStateOf(0) }
    val filteredConversations = remember(activeConversations, chatFilter) {
        when (chatFilter) {
            1 -> activeConversations.filter { it.unread > 0 }
            2 -> activeConversations.filter { it.group }
            else -> activeConversations
        }
    }
    // Stable partition: pinned chats come first, and each group keeps the
    // timestamp/name order produced by [conversationSummaries].
    val orderedConversations = remember(filteredConversations) {
        filteredConversations.filter { it.pinned } +
            filteredConversations.filterNot { it.pinned }
    }
    val glassColors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val composeBrush = rememberGlassAccentBrush(accent, glassColors.isDark)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(Modifier.height(2.dp))
            PageTitle(
                title = "Chats",
                count = if (chatFilter == 0) activeConversations.size else filteredConversations.size,
                actions = {
                    GlassIconButton(
                        icon = Icons.Outlined.Search,
                        contentDescription = "Search conversations",
                        onClick = onSearch,
                        iconSize = 19.dp,
                        onClickLabel = "Search conversations",
                    )
                    Spacer(Modifier.width(2.dp))
                    GlassIconButton(
                        icon = Icons.Outlined.Add,
                        contentDescription = "New message",
                        onClick = onAddContact,
                        iconSize = 19.dp,
                        tint = glassAccentInk(accent, glassColors.isDark),
                        fillBrush = composeBrush,
                        onClickLabel = "New message",
                    )
                },
            )
            Spacer(Modifier.height(8.dp))
            if (snapshot.syncError != null && snapshot.serverReady) {
                InlineNotice(
                    text = snapshot.syncError,
                    action = "Retry",
                    onAction = onReconnect,
                    tone = NoticeTone.WARNING,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(6.dp))
            }
            ChatFilterControl(
                selected = chatFilter,
                onSelect = { chatFilter = it },
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(4.dp))
            if (activeConversations.isEmpty() && archivedConversations.isEmpty()) {
                EmptyChats(onAddContact = onAddContact, modifier = Modifier.weight(1f))
            } else if (filteredConversations.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when (chatFilter) {
                            1 -> "No unread conversations."
                            2 -> "No group conversations."
                            else -> "No conversations."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalSynaVisuals.current.mutedText,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp),
                ) {
                    items(orderedConversations, key = { it.peerId }) { summary ->
                        val peerId = summary.peerId
                        val message = summary.lastMessage
                        val group = summary.group
                        val contact = state.contactFor(peerId)
                        val nickname = if (contact != null && !group) {
                            state.settings.nicknameFor(state.serverIdHex, peerId)
                        } else {
                            null
                        }
                        ConversationRow(
                            name = state.displayNameFor(peerId),
                            peerId = peerId,
                            lastMessage = message,
                            unread = summary.unread,
                            verified = contact?.verified == true,
                            muted = state.isMutedNow(peerId),
                            group = group,
                            ended = group && state.groupFor(peerId)?.isEnded == true,
                            avatarPath = if (group) {
                                state.groupFor(peerId)?.avatarPath.orEmpty()
                            } else {
                                contact?.avatarPath.orEmpty()
                            },
                            draft = state.draftsByPeer[peerId],
                            pinned = summary.pinned,
                            onClick = { onOpenChat(peerId) },
                            onTogglePinned = {
                                onUpdateSettings(
                                    state.settings.togglePinnedConversation(
                                        state.serverIdHex,
                                        peerId,
                                    ),
                                )
                            },
                            onSetNickname = if (contact != null && !group) {
                                { nicknameTarget = peerId }
                            } else {
                                null
                            },
                            onClearNickname = if (nickname != null) {
                                {
                                    state.settings
                                        .withContactNickname(state.serverIdHex, peerId, "")
                                        .getOrNull()
                                        ?.let { updated ->
                                            onUpdateSettings(updated)
                                            onShowNotice("Nickname cleared.")
                                        }
                                }
                            } else {
                                null
                            },
                            onShareContact = if (contact != null && !group) {
                                {
                                    val shared = shareContactIntent(
                                        context,
                                        state.displayNameFor(peerId),
                                        contact.synaIdHuman,
                                    )
                                    if (!shared) onShowNotice("Could not share contact")
                                }
                            } else {
                                null
                            },
                            onArchive = {
                                scope.launch { runCatching { onSetArchived(peerId, true) } }
                            },
                        )
                    }
                    if (archivedConversations.isNotEmpty()) {
                        item(key = "__archived__") {
                            Spacer(Modifier.height(10.dp))
                            ArchivedChatsRow(
                                count = archivedConversations.size,
                                onClick = { archivedOpen = true },
                            )
                        }
                    }
                }
            }
        }
    }
    nicknameTarget
        ?.takeIf { peerId ->
            state.contactFor(peerId) != null && !state.isGroupConversation(peerId)
        }
        ?.let { peerId ->
            val contactName = state.contactFor(peerId)
                ?.displayName
                ?.takeIf { it.isNotBlank() }
                ?: "this contact"
            ContactNicknameDialog(
                contactName = contactName,
                currentNickname = state.settings
                    .nicknameFor(state.serverIdHex, peerId)
                    .orEmpty(),
                onDismiss = { nicknameTarget = null },
                onSave = { nickname ->
                    state.settings
                        .withContactNickname(state.serverIdHex, peerId, nickname)
                        .fold(
                            onSuccess = { updated ->
                                onUpdateSettings(updated)
                                onShowNotice(
                                    if (nickname.trim().isEmpty()) {
                                        "Nickname cleared."
                                    } else {
                                        "Nickname saved."
                                    },
                                )
                                nicknameTarget = null
                                null
                            },
                            onFailure = { failure ->
                                failure.message ?: "Nickname couldn't be saved."
                            },
                        )
                },
            )
        }
    if (archivedOpen) {
        ArchivedChatsSheet(
            snapshot = snapshot,
            conversations = archivedConversations,
            onOpenChat = { peerId ->
                archivedOpen = false
                onOpenChat(peerId)
            },
            onUnarchive = { peerId ->
                scope.launch { runCatching { onSetArchived(peerId, false) } }
            },
            onDismiss = { archivedOpen = false },
        )
    }
}

@Composable
private fun ArchivedChatsRow(count: Int, onClick: () -> Unit) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(0.5.dp, colors.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClickLabel = "Open archived chats", onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Archive,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Archived",
                style = type.title,
                color = colors.ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = count.toString(),
                style = type.caption,
                color = colors.inkTertiary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArchivedChatsSheet(
    snapshot: UiSnapshot,
    conversations: List<ConversationSummary>,
    onOpenChat: (String) -> Unit,
    onUnarchive: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val state = snapshot.state
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        // A single LazyColumn owns the vertical scroll. Nesting a list inside a
        // verticalScroll parent gives the list infinite max-height constraints,
        // which Compose rejects at runtime when Archived is opened.
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
        ) {
            item {
                Text(
                    "Archived chats",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.headingSemantics(),
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    "Archived chats stay encrypted and can still notify. Open one to unarchive it from Chat Info.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(12.dp))
            }
            items(conversations, key = { it.peerId }) { summary ->
                val peerId = summary.peerId
                ConversationRow(
                    name = state.displayNameFor(peerId),
                    peerId = peerId,
                    lastMessage = summary.lastMessage,
                    unread = summary.unread,
                    verified = state.contactFor(peerId)?.verified == true,
                    muted = state.isMutedNow(peerId),
                    group = summary.group,
                    ended = summary.group && state.groupFor(peerId)?.isEnded == true,
                    avatarPath = if (summary.group) {
                        state.groupFor(peerId)?.avatarPath.orEmpty()
                    } else {
                        state.contactFor(peerId)?.avatarPath.orEmpty()
                    },
                    draft = state.draftsByPeer[peerId],
                    onClick = { onOpenChat(peerId) },
                    onUnarchive = { onUnarchive(peerId) },
                )
            }
        }
    }
}

@Composable
private fun ConversationRow(
    name: String,
    peerId: String,
    lastMessage: ChatMessage?,
    unread: Int,
    verified: Boolean,
    muted: Boolean = false,
    group: Boolean = false,
    /** True for the terminal zero-member state after the sole owner left. */
    ended: Boolean = false,
    avatarPath: String? = null,
    draft: String? = null,
    pinned: Boolean = false,
    onClick: () -> Unit,
    onTogglePinned: (() -> Unit)? = null,
    onSetNickname: (() -> Unit)? = null,
    onClearNickname: (() -> Unit)? = null,
    onShareContact: (() -> Unit)? = null,
    onArchive: (() -> Unit)? = null,
    onUnarchive: (() -> Unit)? = null,
) {
    val visuals = LocalSynaVisuals.current
    val glassColors = LocalGlassColors.current
    val glassAccent = LocalGlassAccent.current
    val type = LocalGlassType.current
    val unreadBrush = rememberGlassUnreadBrush(glassAccent, glassColors.isDark)
    val unreadInk = glassUnreadInk(glassAccent, glassColors.isDark)
    val draftPreview = draft?.let { draftPreviewFor(it) }
    var actionsOpen by remember { mutableStateOf(false) }
    val hasActions = onTogglePinned != null || onSetNickname != null ||
        onClearNickname != null || onShareContact != null || onArchive != null
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .clip(RoundedCornerShape(16.dp))
                .combinedClickable(
                    onClickLabel = "Open chat",
                    onLongClickLabel = if (hasActions) "Conversation actions" else null,
                    onLongClick = if (hasActions) {
                        { actionsOpen = true }
                    } else {
                        null
                    },
                    onClick = onClick,
                )
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (group) {
                GroupAvatar(
                    name = name,
                    seed = peerId,
                    size = 48.dp,
                    avatarPath = avatarPath,
                )
            } else {
                InitialAvatar(
                    name = name,
                    seed = peerId,
                    size = 48.dp,
                    avatarPath = avatarPath,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = name,
                        style = type.title,
                        color = glassColors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (verified) {
                        Spacer(Modifier.width(5.dp))
                        BadgeCheck(
                            color = BadgeGold,
                            modifier = Modifier.size(13.dp),
                            label = "Verified",
                        )
                    }
                    if (pinned) {
                        Spacer(Modifier.width(5.dp))
                        Icon(
                            Icons.Outlined.PushPin,
                            contentDescription = "Pinned",
                            tint = glassColors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (ended) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "Ended",
                            style = type.caption,
                            color = glassColors.inkTertiary,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (muted) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Outlined.NotificationsOff,
                            contentDescription = "Muted",
                            tint = glassColors.inkTertiary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (lastMessage != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatChatListTime(lastMessage.timestamp),
                            style = type.caption,
                            color = glassColors.inkTertiary,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (ended) {
                            GROUP_ENDED_LIST_PREVIEW
                        } else {
                            draftPreview?.let { "Draft: $it" } ?: lastMessage?.let {
                                val prefix = if (it.outgoing) "You: " else ""
                                when {
                                    it.status == MessageStatus.FAILED -> "Not sent"
                                    it.status == MessageStatus.CANCELLED && it.outgoing ->
                                        "Cancelled — not sent"
                                    it.status == MessageStatus.QUEUED && it.outgoing ->
                                        "Queued — not sent"
                                    it.kind == "image" -> prefix + "Photo"
                                    it.kind == "voice" -> prefix + "Voice message"
                                    it.attachment != null -> prefix + (it.attachment.fileName ?: "File")
                                    else -> prefix + it.text
                                }
                            } ?: "Start a conversation"
                        },
                        style = type.callout,
                        color = when {
                            ended -> glassColors.inkTertiary
                            draftPreview != null -> glassColors.accent
                            lastMessage?.status == MessageStatus.FAILED -> visuals.danger
                            lastMessage?.status == MessageStatus.QUEUED &&
                                lastMessage.outgoing -> glassColors.accent
                            unread > 0 -> glassColors.inkSecondary
                            else -> glassColors.inkTertiary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (onUnarchive != null) {
                        Spacer(Modifier.width(6.dp))
                        IconButton(
                            onClick = onUnarchive,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Unarchive,
                                contentDescription = "Unarchive chat",
                                tint = glassColors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (unread > 0) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                .clip(CircleShape)
                                .background(unreadBrush)
                                .a11yLabel(unreadContentDescription(unread)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = unreadBadgeLabel(unread),
                                style = type.bubbleMeta.copy(fontWeight = FontWeight.Bold),
                                color = unreadInk,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
        if (hasActions) {
            DropdownMenu(
                expanded = actionsOpen,
                onDismissRequest = { actionsOpen = false },
                containerColor = visuals.surface,
            ) {
                if (onTogglePinned != null) {
                    DropdownMenuItem(
                        text = {
                            Text(if (pinned) "Unpin conversation" else "Pin conversation")
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.PushPin,
                                contentDescription = null,
                                tint = visuals.accent,
                            )
                        },
                        onClick = {
                            actionsOpen = false
                            onTogglePinned()
                        },
                    )
                }
                if (onSetNickname != null) {
                    DropdownMenuItem(
                        text = { Text("Set nickname") },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Edit,
                                contentDescription = null,
                                tint = visuals.accent,
                            )
                        },
                        onClick = {
                            actionsOpen = false
                            onSetNickname()
                        },
                    )
                }
                if (onClearNickname != null) {
                    DropdownMenuItem(
                        text = { Text("Clear nickname") },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = null,
                                tint = visuals.mutedText,
                            )
                        },
                        onClick = {
                            actionsOpen = false
                            onClearNickname()
                        },
                    )
                }
                if (onShareContact != null) {
                    DropdownMenuItem(
                        text = { Text("Share contact") },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Share,
                                contentDescription = null,
                                tint = visuals.accent,
                            )
                        },
                        onClick = {
                            actionsOpen = false
                            onShareContact()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                if (onArchive != null) {
                    DropdownMenuItem(
                        text = { Text("Archive conversation") },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Archive,
                                contentDescription = null,
                                tint = visuals.mutedText,
                            )
                        },
                        onClick = {
                            actionsOpen = false
                            onArchive()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactNicknameDialog(
    contactName: String,
    currentNickname: String,
    onDismiss: () -> Unit,
    onSave: (String) -> String?,
) {
    val visuals = LocalSynaVisuals.current
    var nickname by remember(currentNickname) { mutableStateOf(currentNickname) }
    var error by remember { mutableStateOf<String?>(null) }
    val scalarCount = nickname.codePointCount(0, nickname.length)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (currentNickname.isBlank()) "Set nickname" else "Edit nickname",
                modifier = Modifier.headingSemantics(),
            )
        },
        text = {
            Column {
                Text(
                    text = "Nicknames are local to this device. Only you see the name " +
                        "you set for $contactName. They are never sent to the server or " +
                        "used in safety numbers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = nickname,
                    onValueChange = {
                        nickname = it
                        error = null
                    },
                    singleLine = true,
                    label = { Text("Nickname") },
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    supportingText = {
                        Text(
                            text = "$scalarCount / $MAX_CONTACT_NICKNAME_SCALARS",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (scalarCount > MAX_CONTACT_NICKNAME_SCALARS) {
                                visuals.danger
                            } else {
                                visuals.mutedText
                            },
                            textAlign = TextAlign.End,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.danger,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (currentNickname.isNotBlank()) {
                    TextButton(
                        onClick = { onSave("")?.let { error = it } },
                    ) {
                        Text("Clear", color = visuals.danger)
                    }
                }
                TextButton(
                    onClick = { onSave(nickname)?.let { error = it } },
                ) {
                    Text("Save")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun EmptyChats(onAddContact: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val brush = rememberGlassAccentBrush(accent, colors.isDark)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BrandMark(size = 62.dp)
        Spacer(Modifier.height(24.dp))
        Text(
            text = "No conversations yet",
            style = MaterialTheme.typography.titleLarge,
            color = colors.ink,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = "Add someone by their Syna ID. Share yours from Contacts or Profile.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        GlassIconButton(
            icon = Icons.Outlined.Add,
            contentDescription = "Add contact",
            onClick = onAddContact,
            fillBrush = brush,
            tint = glassAccentInk(accent, colors.isDark),
            onClickLabel = "Add contact",
        )
    }
}

@Composable
private fun ContactsTab(
    snapshot: UiSnapshot,
    onOpenChat: (String) -> Unit,
    onAddContact: () -> Unit,
    onSearch: () -> Unit,
    onShowIdentity: () -> Unit,
    onDeleteContact: suspend (String) -> Unit,
) {
    val state = snapshot.state
    val context = LocalContext.current
    val visuals = LocalSynaVisuals.current
    val scope = rememberCoroutineScope()
    val contacts = state.visibleContacts()
    var deleteTarget by remember { mutableStateOf<Contact?>(null) }
    var deleting by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize()) {
        Spacer(Modifier.height(2.dp))
        PageTitle(
            title = "Contacts",
            count = contacts.size,
            actions = {
                GlassIconButton(
                    icon = Icons.Outlined.Search,
                    contentDescription = "Search messages and contacts",
                    onClick = onSearch,
                    iconSize = 19.dp,
                    onClickLabel = "Search messages and contacts",
                )
                Spacer(Modifier.width(2.dp))
                GlassIconButton(
                    icon = Icons.Outlined.Add,
                    contentDescription = "Add contact",
                    onClick = onAddContact,
                    iconSize = 19.dp,
                    onClickLabel = "Add contact",
                )
            },
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            item {
                OwnIdCard(
                    snapshot = snapshot,
                    onShowIdentity = onShowIdentity,
                    onCopy = { copyText(context, "Syna ID", snapshot.identityHuman) },
                )
                Spacer(Modifier.height(24.dp))
                SectionLabel(text = "All contacts", trailing = contacts.size.toString())
                Spacer(Modifier.height(6.dp))
            }
            if (contacts.isEmpty()) {
                item { EmptyContacts(onAddContact = onAddContact) }
            } else {
                items(contacts, key = { it.synaIdHex }) { contact ->
                    ContactRow(
                        contact = contact,
                        displayName = state.displayNameFor(contact.synaIdHex),
                        blocked = contact.synaIdHex in state.blockedPeerIds,
                        onClick = { onOpenChat(contact.synaIdHex) },
                        onDelete = { deleteTarget = contact },
                    )
                }
            }
        }
    }
    deleteTarget?.let { contact ->
        val deleteName = state.displayNameFor(contact.synaIdHex)
        AlertDialog(
            onDismissRequest = { if (!deleting) deleteTarget = null },
            title = { Text("Delete $deleteName?") },
            text = {
                Text(
                    "$deleteName and this device's 1:1 message history will be removed. " +
                        "Their server identity and group memberships are unchanged. A hidden local " +
                        "profile and encryption session stay so shared groups and later messages keep " +
                        "working. This is not a block: they can message you again or be added again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = {
                        deleting = true
                        scope.launch {
                            try {
                                onDeleteContact(contact.synaIdHex)
                            } finally {
                                deleting = false
                                deleteTarget = null
                            }
                        }
                    },
                ) {
                    Text(
                        if (deleting) "Deleting…" else "Delete",
                        color = visuals.danger,
                        modifier = if (deleting) Modifier.politeLiveRegion() else Modifier,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !deleting,
                    onClick = { deleteTarget = null },
                ) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun OwnIdCard(
    snapshot: UiSnapshot,
    onShowIdentity: () -> Unit,
    onCopy: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Show Syna ID", onClick = onShowIdentity),
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(0.5.dp, colors.hairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.QrCode2,
                    contentDescription = null,
                    tint = colors.ink,
                    modifier = Modifier.size(23.dp),
                )
            }
            Spacer(Modifier.width(13.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Your Syna ID",
                    style = type.caption,
                    color = colors.inkTertiary,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = snapshot.identityHuman,
                    style = type.mono,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            GlassIconButton(
                icon = Icons.Outlined.ContentCopy,
                contentDescription = "Copy Syna ID",
                onClick = onCopy,
                iconSize = 17.dp,
                onClickLabel = "Copy Syna ID",
            )
        }
    }
}

@Composable
private fun ContactRow(
    contact: Contact,
    displayName: String = contact.displayName,
    blocked: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = "Open chat", onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InitialAvatar(
            name = displayName,
            seed = contact.synaIdHex,
            size = 48.dp,
            avatarPath = contact.avatarPath,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = displayName,
                    style = type.title,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (contact.verified) {
                    Spacer(Modifier.width(5.dp))
                    BadgeCheck(
                        color = BadgeGold,
                        modifier = Modifier.size(13.dp),
                        label = "Verified",
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (blocked) {
                    "${contact.synaIdHuman} (blocked)"
                } else {
                    contact.synaIdHuman
                },
                style = type.mono,
                color = if (blocked) LocalSynaVisuals.current.danger else colors.inkTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(4.dp))
        Box {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable { menuOpen = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.MoreVert,
                    contentDescription = "Contact actions",
                    tint = colors.inkTertiary,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = colors.surface,
            ) {
                DropdownMenuItem(
                    text = { Text("Delete contact", color = LocalSynaVisuals.current.danger) },
                    leadingIcon = {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = null,
                            tint = LocalSynaVisuals.current.danger,
                        )
                    },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyContacts(onAddContact: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.PeopleOutline,
            contentDescription = null,
            tint = LocalSynaVisuals.current.mutedText,
            modifier = Modifier.size(34.dp),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Your circle is empty",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = "Add a contact with the Syna ID they shared with you.",
            style = MaterialTheme.typography.bodyMedium,
            color = LocalSynaVisuals.current.mutedText,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        TextButton(onClick = onAddContact) {
            Text("Add contact", color = LocalSynaVisuals.current.accent)
        }
    }
}

@Composable
private fun ProfileTab(
    snapshot: UiSnapshot,
    onUpdateName: suspend (String) -> Unit,
    onUpdateAvatar: suspend (Uri) -> Unit,
    onClearAvatar: suspend () -> Unit,
    onUpdateSettings: (Settings) -> Unit,
    onSearch: () -> Unit,
    onShowIdentity: () -> Unit,
    onShowServer: () -> Unit,
    onShowAppearance: () -> Unit,
    onShowSettings: () -> Unit,
    onShowWallpaper: () -> Unit,
    onShowSecurity: () -> Unit,
    onShowNotifications: () -> Unit,
    onShowAbout: () -> Unit,
    onReset: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val state = snapshot.state
    val scope = rememberCoroutineScope()
    var showEditName by remember { mutableStateOf(false) }
    var showAppLock by remember { mutableStateOf(false) }
    var showRemoveAvatar by remember { mutableStateOf(false) }
    var avatarBusy by remember { mutableStateOf(false) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                avatarBusy = true
                try {
                    runCatching { onUpdateAvatar(uri) }
                } finally {
                    avatarBusy = false
                }
            }
        }
    }
    val notificationsEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()
    } else {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Spacer(Modifier.height(2.dp))
        PageTitle(
            title = "Profile",
            actions = {
                GlassIconButton(
                    icon = Icons.Outlined.Search,
                    contentDescription = "Search messages and contacts",
                    onClick = onSearch,
                    iconSize = 19.dp,
                    onClickLabel = "Search messages and contacts",
                )
                Spacer(Modifier.width(2.dp))
                GlassIconButton(
                    icon = Icons.Outlined.Palette,
                    contentDescription = "Appearance",
                    onClick = onShowAppearance,
                    iconSize = 19.dp,
                    onClickLabel = "Appearance",
                )
            },
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            item {
                ProfileIdentityCard(
                    snapshot = snapshot,
                    onShowIdentity = onShowIdentity,
                    onCopy = { copyText(context, "Syna ID", snapshot.identityHuman) },
                    onEditName = { showEditName = true },
                    onEditAvatar = {
                        avatarPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    onRemoveAvatar = { showRemoveAvatar = true },
                    avatarBusy = avatarBusy,
                )
                Spacer(Modifier.height(16.dp))
                ServerCard(snapshot = snapshot, onClick = onShowServer)
                Spacer(Modifier.height(22.dp))
                SectionLabel("Settings")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    SettingRow(
                        title = "Appearance",
                        value = "${appearanceLabel(state.settings.appearance)}, " +
                            accentLabel(state.settings.accent),
                        icon = Icons.Outlined.Palette,
                        onClick = onShowAppearance,
                        trailing = { Chevron() },
                    )
                    RowDivider()
                    SettingRow(
                        title = "Preferences",
                        subtitle = "Interface scale, privacy and app icon",
                        icon = Icons.Outlined.Tune,
                        onClick = onShowSettings,
                        trailing = { Chevron() },
                    )
                    RowDivider()
                    SettingRow(
                        title = "Chat background",
                        value = if (state.settings.wallpaperPath.isNotBlank()) "Custom photo" else wallpaperLabel(state.settings.wallpaper),
                        icon = Icons.Outlined.Image,
                        onClick = onShowWallpaper,
                        trailing = { Chevron() },
                    )
                    RowDivider()
                    SettingRow(
                        title = "Notifications",
                        value = if (notificationsEnabled) "On" else "Off",
                        subtitle = if (state.settings.hideNotificationDetails) {
                            "Details hidden in privacy settings"
                        } else {
                            "Lock-screen previews and details"
                        },
                        icon = Icons.Outlined.NotificationsNone,
                        onClick = onShowNotifications,
                        trailing = { Chevron() },
                    )
                    RowDivider()
                    SettingRow(
                        title = "App lock",
                        value = if (state.settings.appLockEnabled) "On" else "Off",
                        subtitle = "Require the device screen lock",
                        icon = Icons.Outlined.Lock,
                        onClick = { showAppLock = true },
                        trailing = { Chevron() },
                    )
                    RowDivider()
                    if (BuildConfig.DEBUG) {
                        RowDivider()
                        SettingRow(
                            title = "Rust TLS transport",
                            value = if (state.settings.rustTransportEnabled) "On" else "Off",
                            subtitle = "Experimental exporter binding · needs a relay that advertises tls-exporter",
                            icon = Icons.Outlined.Shield,
                            onClick = {
                                onUpdateSettings(
                                    state.settings.copy(
                                        rustTransportEnabled = !state.settings.rustTransportEnabled,
                                    ),
                                )
                            },
                            trailing = { Chevron() },
                        )
                    }
                    RowDivider()
                    SettingRow(
                        title = "Security",
                        subtitle = "No recovery, no backup",
                        icon = Icons.Outlined.Shield,
                        onClick = onShowSecurity,
                        trailing = { Chevron() },
                    )
                    RowDivider()
                    SettingRow(
                        title = "About Syna",
                        value = "v${BuildConfig.VERSION_NAME}",
                        icon = Icons.Outlined.Info,
                        onClick = onShowAbout,
                        trailing = { Chevron() },
                    )
                }
                Spacer(Modifier.height(24.dp))
                SectionLabel("Account")
                Spacer(Modifier.height(7.dp))
                SectionCard {
                    SettingRow(
                        title = "Reset account",
                        subtitle = "Deletes your identity on this server and all local data",
                        icon = Icons.Outlined.DeleteOutline,
                        onClick = onReset,
                        destructive = true,
                        trailing = { Chevron() },
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "No backup. This device is the only copy.",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (showEditName) {
        EditNameDialog(
            current = snapshot.identityName,
            onDismiss = { showEditName = false },
            onSave = onUpdateName,
        )
    }
    if (showAppLock) {
        AppLockSheet(
            settings = state.settings,
            onSettingsChange = onUpdateSettings,
            onDismiss = { showAppLock = false },
        )
    }
    if (showRemoveAvatar) {
        AlertDialog(
            onDismissRequest = { if (!avatarBusy) showRemoveAvatar = false },
            title = { Text("Remove profile photo?") },
            text = {
                Text(
                    "Contacts will see your initials after the signed profile update reaches them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !avatarBusy,
                    onClick = {
                        scope.launch {
                            avatarBusy = true
                            try {
                                runCatching { onClearAvatar() }
                                showRemoveAvatar = false
                            } finally {
                                avatarBusy = false
                            }
                        }
                    },
                ) {
                    Text("Remove", color = visuals.danger)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !avatarBusy,
                    onClick = { showRemoveAvatar = false },
                ) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        color = LocalSynaVisuals.current.outline.copy(alpha = 0.45f),
        modifier = Modifier.padding(start = 48.dp),
    )
}

@Composable
private fun EditNameDialog(
    current: String,
    onDismiss: () -> Unit,
    onSave: suspend (String) -> Unit,
) {
    var name by remember { mutableStateOf(current) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Edit display name") },
        text = {
            Column {
                Text(
                    "Names are signed profile metadata and visible to your server and contacts. " +
                        "Your Syna ID and keys do not change.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalSynaVisuals.current.mutedText,
                )
                Spacer(Modifier.height(12.dp))
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(50); error = null },
                    singleLine = true,
                    label = { Text("Display name") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error.orEmpty(),
                        color = LocalSynaVisuals.current.danger,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        error = null
                        try {
                            onSave(name.trim())
                            onDismiss()
                        } catch (failure: Exception) {
                            error = failure.message ?: "The name could not be updated."
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                if (busy) {
                    Text("Saving…", modifier = Modifier.politeLiveRegion())
                } else {
                    Text("Save")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@Composable
private fun ProfileIdentityCard(
    snapshot: UiSnapshot,
    onShowIdentity: () -> Unit,
    onCopy: () -> Unit,
    onEditName: () -> Unit,
    onEditAvatar: () -> Unit,
    onRemoveAvatar: () -> Unit,
    avatarBusy: Boolean,
) {
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clickable(onClickLabel = "Show Syna ID", onClick = onShowIdentity),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            InitialAvatar(
                name = snapshot.identityName,
                seed = snapshot.identityHex,
                size = 88.dp,
                avatarPath = snapshot.identityAvatarPath,
                modifier = Modifier
                    .clickable(enabled = !avatarBusy, onClick = onEditAvatar)
                    .a11yLabel("Change profile photo"),
            )
            if (avatarBusy) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.45f),
                    modifier = Modifier.size(88.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(26.dp)
                                .a11yLabel("Updating profile photo")
                                .politeLiveRegion(),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = snapshot.identityName.ifBlank { "You" },
            style = type.name,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.headingSemantics(),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = snapshot.identityHuman,
            style = type.mono,
            color = colors.inkTertiary,
            maxLines = 2,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProfilePill(
                    text = "Copy ID",
                    primary = true,
                    onClick = onCopy,
                )
                ProfilePill(
                    text = "Share QR",
                    primary = false,
                    onClick = onShowIdentity,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProfilePill(
                    text = "Edit name",
                    primary = false,
                    onClick = onEditName,
                )
                ProfilePill(
                    text = "Photo",
                    primary = false,
                    onClick = onEditAvatar,
                )
            }
        }
        if (snapshot.identityAvatarPath.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Remove photo",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onRemoveAvatar)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun ProfilePill(text: String, primary: Boolean, onClick: () -> Unit) {
    val colors = LocalGlassColors.current
    val accent = LocalGlassAccent.current
    val type = LocalGlassType.current
    val brush = rememberGlassAccentBrush(accent, colors.isDark)
    Surface(
        shape = RoundedCornerShape(50),
        color = if (primary) Color.Transparent else colors.surface,
        border = BorderStroke(0.5.dp, if (primary) Color.Transparent else colors.hairline),
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (primary) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(brush),
                )
            }
            Text(
                text = text,
                style = type.button,
                color = if (primary) glassAccentInk(accent, colors.isDark) else colors.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ServerCard(snapshot: UiSnapshot, onClick: () -> Unit) {
    val state = snapshot.state
    val colors = LocalGlassColors.current
    val type = LocalGlassType.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open server details", onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(0.5.dp, colors.hairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ServerAvatar(size = 42.dp, connected = snapshot.connected, avatarPath = state.serverAvatarPath)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.serverName.ifBlank { "Syna server" },
                    style = type.title,
                    color = colors.ink,
                )
                Text(
                    text = when {
                        !snapshot.connected -> "Offline"
                        state.serverRole == "owner" -> "Owner, connected"
                        else -> "Member, connected"
                    },
                    style = type.caption,
                    color = colors.inkSecondary,
                    modifier = Modifier.politeLiveRegion(),
                )
                Text(
                    text = formatShortServerId(state.serverIdHex),
                    style = type.mono,
                    color = colors.inkTertiary,
                )
            }
            Chevron()
        }
    }
}

@Composable
private fun SearchPage(
    snapshot: UiSnapshot,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenMessage: (String, String) -> Unit,
) {
    val state = snapshot.state
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val peers = (
        state.visibleContacts().map { it.synaIdHex } +
            state.groups.map { it.groupIdHex } +
            state.messages.map { it.peerIdHex }
        ).distinct()
    val nameMatches = remember(query, state.contacts, state.groups, state.settings.contactNicknames) {
        if (query.isBlank()) {
            emptyList()
        } else {
            peers.filter { peer -> state.displayNameFor(peer).contains(query, ignoreCase = true) }
        }
    }
    val messageHits = remember(query, state.messages) {
        searchMessages(
            state.messages,
            query,
            sinceTimestamp = System.currentTimeMillis() - GLOBAL_SEARCH_WINDOW_MS,
        )
    }
    val hasResults = nameMatches.isNotEmpty() || messageHits.isNotEmpty()
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeaderIconButton(
                icon = Icons.Outlined.Close,
                contentDescription = "Close search",
                onClick = onClose,
            )
            Spacer(Modifier.width(4.dp))
            SynaField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = "Search messages and contacts",
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus),
            )
        }
        Spacer(Modifier.height(10.dp))
        if (query.isBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    Icons.Outlined.Search,
                    contentDescription = null,
                    tint = LocalSynaVisuals.current.mutedText,
                    modifier = Modifier.size(30.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Search this device",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = "Only decrypted messages already stored on this device are searched.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalSynaVisuals.current.mutedText,
                    textAlign = TextAlign.Center,
                )
            }
        } else if (!hasResults) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "No matches",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = "Try a contact name or a word from a message.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalSynaVisuals.current.mutedText,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                if (nameMatches.isNotEmpty()) {
                    item(key = "people-header") {
                        Text(
                            "CONVERSATIONS",
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalSynaVisuals.current.mutedText,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .headingSemantics(),
                        )
                    }
                    items(nameMatches, key = { it }) { peer ->
                        ConversationRow(
                            name = state.displayNameFor(peer),
                            peerId = peer,
                            lastMessage = state.lastMessageFor(peer),
                            unread = state.unreadCount(peer),
                            verified = state.contactFor(peer)?.verified == true,
                            muted = state.isMutedNow(peer),
                            group = state.isGroupConversation(peer),
                            ended = state.groupFor(peer)?.isEnded == true,
                            avatarPath = if (state.isGroupConversation(peer)) {
                                state.groupFor(peer)?.avatarPath.orEmpty()
                            } else {
                                state.contactFor(peer)?.avatarPath.orEmpty()
                            },
                            draft = state.draftsByPeer[peer],
                            onClick = { onOpenChat(peer) },
                        )
                    }
                }
                if (messageHits.isNotEmpty()) {
                    item(key = "messages-header") {
                        Text(
                            "MESSAGES",
                            style = MaterialTheme.typography.labelSmall,
                            color = LocalSynaVisuals.current.mutedText,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .headingSemantics(),
                        )
                    }
                    items(messageHits, key = { it.messageId }) { hit ->
                        SearchMessageRow(
                            hit = hit,
                            title = state.displayNameFor(hit.peerIdHex),
                            onClick = { onOpenMessage(hit.peerIdHex, hit.messageId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchMessageRow(
    hit: MessageSearchHit,
    title: String,
    onClick: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClickLabel = "Open message", onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (hit.outgoing) "You" else "Them",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                hit.snippet,
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            formatMessageStamp(hit.timestamp),
            style = MaterialTheme.typography.labelSmall,
            color = visuals.mutedText,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateGroupSheet(
    snapshot: UiSnapshot,
    onDismiss: () -> Unit,
    onCreate: suspend (String, List<String>) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by rememberSaveable { mutableStateOf("") }
    var memberQuery by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val contacts = snapshot.state.visibleContacts()
    val filteredContacts = if (memberQuery.isBlank()) {
        contacts
    } else {
        contacts.filter {
            it.displayName.contains(memberQuery, ignoreCase = true) ||
                it.synaIdHuman.contains(memberQuery, ignoreCase = true)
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
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 22.dp),
        ) {
            Text(
                "New group",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "The owner or a group admin manages members in this version. Members can also request to join with an invite link.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(16.dp))
            SynaField(
                value = name,
                onValueChange = { name = it.take(64); localError = null },
                label = "Group name",
                placeholder = "Core Team",
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "MEMBERS",
                style = MaterialTheme.typography.labelSmall,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(6.dp))
            if (contacts.isEmpty()) {
                Text(
                    "Add contacts first, then create a group.",
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                )
            } else {
                SynaField(
                    value = memberQuery,
                    onValueChange = { memberQuery = it },
                    placeholder = "Search contacts",
                )
                Spacer(Modifier.height(6.dp))
                if (selected.isNotEmpty()) {
                    Text(
                        "${selected.size} selected",
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.mutedText,
                        modifier = Modifier.politeLiveRegion(),
                    )
                    Spacer(Modifier.height(4.dp))
                }
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.height((filteredContacts.size.coerceAtMost(4) * 56 + 4).dp),
                ) {
                    items(filteredContacts, key = { it.synaIdHex }) { contact ->
                        val isSelected = contact.synaIdHex in selected
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = isSelected,
                                    role = Role.Checkbox,
                                    onClick = {
                                        selected = if (isSelected) {
                                            selected - contact.synaIdHex
                                        } else {
                                            selected + contact.synaIdHex
                                        }
                                    },
                                )
                                .padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            InitialAvatar(
                                contact.displayName,
                                contact.synaIdHex,
                                36.dp,
                                avatarPath = contact.avatarPath,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                contact.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isSelected) visuals.accent else visuals.raised,
                                        CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSelected) {
                                    Icon(
                                        Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = visuals.onAccent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (localError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    localError.orEmpty(),
                    color = visuals.danger,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.politeLiveRegion(),
                )
            }
            if (busy && snapshot.busyLabel != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    snapshot.busyLabel.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.mutedText,
                    modifier = Modifier.politeLiveRegion(),
                )
            }
            Spacer(Modifier.height(16.dp))
            SynaPrimaryButton(
                text = "Create group",
                busy = busy,
                enabled = name.isNotBlank(),
                onClick = {
                    scope.launch {
                        busy = true
                        localError = null
                        try {
                            onCreate(name.trim(), selected.toList())
                        } catch (failure: Exception) {
                            localError = failure.message ?: "The group could not be created."
                        } finally {
                            busy = false
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServersSheet(
    snapshot: UiSnapshot,
    onDismiss: () -> Unit,
    onSwitchServer: suspend (String) -> Unit,
    onSetBackgroundSync: suspend (String, Boolean) -> Unit,
    onRemoveServer: suspend (String) -> Unit,
    onAddServer: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val servers = snapshot.state.serverSummaries()
    var removeTarget by remember { mutableStateOf<ServerSummary?>(null) }
    var removing by remember { mutableStateOf(false) }
    var removeError by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = visuals.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = visuals.outline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                "Servers",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(5.dp))
            Text(
                "One identity, isolated contacts, groups, and messages on each server.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(16.dp))
            servers.forEach { server ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(13.dp),
                        color = if (server.active) {
                            visuals.accent.copy(alpha = 0.16f)
                        } else {
                            visuals.outline.copy(alpha = 0.16f)
                        },
                    ) {
                        Icon(
                            if (server.active) Icons.Outlined.Check else Icons.Outlined.Public,
                            contentDescription = null,
                            tint = if (server.active) visuals.accent else visuals.mutedText,
                            modifier = Modifier.padding(9.dp).size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(enabled = !server.active) {
                                scope.launch {
                                    runCatching { onSwitchServer(server.id) }
                                    onDismiss()
                                }
                            },
                    ) {
                        Text(
                            buildString {
                                append(server.name.ifBlank { server.url })
                                if (server.active) append(" · active")
                            },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            formatShortServerId(server.id),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = visuals.mutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            listOfNotNull(
                                server.role.takeIf { it.isNotBlank() },
                                server.url.removePrefix("https://").removePrefix("http://"),
                                server.unread.takeIf { it > 0 }?.let {
                                    unreadContentDescription(it)
                                },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (server.unread > 0) visuals.accent else visuals.mutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (server.unread > 0) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = visuals.accent,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                                .a11yLabel(unreadContentDescription(server.unread)),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    unreadBadgeLabel(server.unread),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = visuals.onAccent,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    IconButton(
                        onClick = {
                            if (!server.active) {
                                removeError = null
                                removeTarget = server
                            }
                        },
                        enabled = !server.active,
                    ) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = "Remove server",
                            tint = if (server.active) visuals.mutedText.copy(alpha = 0.4f) else visuals.danger,
                        )
                    }
                    Switch(
                        checked = server.backgroundSync,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                runCatching { onSetBackgroundSync(server.id, enabled) }
                            }
                        },
                        modifier = Modifier.a11yLabel(
                            "Background sync for ${server.name.ifBlank { server.url }}",
                        ),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Background delivery keeps an inactive server synced. Turn it off to save " +
                    "battery and only fetch that server when you switch to it.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(14.dp))
            TextButton(
                onClick = onAddServer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Add server")
            }
        }
    }
    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!removing) removeTarget = null },
            title = { Text("Remove server?") },
            text = {
                Column {
                    Text(
                        "This removes ${target.name.ifBlank { target.url }} and its local " +
                            "contacts, groups, messages, and cached attachments from this device. " +
                            "The server account is not deleted.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = visuals.mutedText,
                    )
                    removeError?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            it,
                            color = visuals.danger,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.politeLiveRegion(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !removing,
                    onClick = {
                        scope.launch {
                            removing = true
                            removeError = null
                            try {
                                onRemoveServer(target.id)
                                removeTarget = null
                            } catch (failure: Exception) {
                                removeError = failure.message ?: "The server could not be removed."
                            } finally {
                                removing = false
                            }
                        }
                    },
                ) { Text("Remove", color = visuals.danger) }
            },
            dismissButton = {
                TextButton(enabled = !removing, onClick = { removeTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddServerSheet(
    snapshot: UiSnapshot,
    onDismiss: () -> Unit,
    onPreview: suspend (String, String?, Boolean) -> com.syna.app.data.ServerJoinPreview,
    onConnect: suspend (String, String, Boolean, String?, String?, Boolean, String?) -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var url by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var setupMode by rememberSaveable { mutableStateOf(false) }
    var fingerprint by rememberSaveable { mutableStateOf<String?>(null) }
    var inviteId by rememberSaveable { mutableStateOf<String?>(null) }
    var acceptUnknownTls by rememberSaveable { mutableStateOf(false) }
    var acceptPlainHttp by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var previewBusy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<com.syna.app.data.ServerJoinPreview?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun acceptPastedSetupLink(raw: String): Boolean {
        val link = parseSetupLink(raw) ?: return false
        url = link.serverUrl
        code = link.code
        setupMode = link.setupMode
        fingerprint = link.tlsFingerprint
        inviteId = link.inviteId
        acceptUnknownTls = false
        error = null
        return true
    }
    val scanner = rememberSynaQrScanner { raw ->
        acceptPastedSetupLink(raw)
    }
    val https = url.trim().lowercase().startsWith("https://")
    val plainHttp = url.trim().lowercase().startsWith("http://")
    val needsFirstUseConfirmation = https && fingerprint == null && url.isNotBlank()
    val canConnect = url.isNotBlank() && code.trim().length >= 6 && !busy &&
        (!needsFirstUseConfirmation || acceptUnknownTls) &&
        (!plainHttp || acceptPlainHttp)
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Add server",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.headingSemantics(),
                )
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = visuals.accent.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, visuals.accent.copy(alpha = 0.32f)),
                    modifier = Modifier.clickable(onClick = scanner::launch),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.QrCode2,
                            contentDescription = null,
                            tint = visuals.accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text("Scan QR", style = MaterialTheme.typography.labelSmall, color = visuals.accent)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Add another Syna server to this identity. Contacts, groups, and messages stay " +
                    "isolated per server.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(true to "Owner setup", false to "Invite").forEach { (mode, label) ->
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (setupMode == mode) visuals.accent.copy(alpha = 0.14f) else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (setupMode == mode) visuals.accent.copy(alpha = 0.4f) else visuals.outline,
                        ),
                        modifier = Modifier.selectable(
                            selected = setupMode == mode,
                            role = Role.RadioButton,
                            onClick = {
                                setupMode = mode
                                inviteId = null
                            },
                        ),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (setupMode == mode) visuals.accent else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            SynaField(
                value = url,
                onValueChange = {
                    if (!acceptPastedSetupLink(it)) {
                        url = it.trim()
                        inviteId = null
                        error = null
                    }
                },
                label = "Server address",
                placeholder = "https://server.example:8443",
                supporting = "This identity is reused on the new server.",
            )
            Spacer(Modifier.height(12.dp))
            SynaField(
                value = code,
                onValueChange = {
                    if (!acceptPastedSetupLink(it)) {
                        code = it.trim().lowercase().take(64)
                        inviteId = null
                        error = null
                    }
                },
                label = if (setupMode) "Setup code" else "Invite code",
                placeholder = if (setupMode) "Owner setup code" else "Single-use invite code",
            )
            if (fingerprint != null) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(
                    text = "TLS fingerprint from the scanned setup link.",
                    tone = NoticeTone.NEUTRAL,
                )
            }
            if (needsFirstUseConfirmation) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(
                    text = "No TLS fingerprint was scanned. The first HTTPS connection will trust " +
                        "whatever certificate this server presents.",
                    tone = NoticeTone.WARNING,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = acceptUnknownTls,
                        onCheckedChange = { acceptUnknownTls = it },
                        modifier = Modifier.a11yLabel("Trust this server certificate on first use"),
                    )
                    Text(
                        "Trust this server certificate on first use",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.danger,
                    )
                }
            }
            if (plainHttp) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(
                    text = "This development server uses plain HTTP. TLS, the signed server hello, " +
                        "and certificate fingerprint checks are not active on this connection. " +
                        "Use it only on a network you trust.",
                    tone = NoticeTone.WARNING,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = acceptPlainHttp,
                        onCheckedChange = { acceptPlainHttp = it },
                        modifier = Modifier.a11yLabel(
                            "Acknowledge plain HTTP has no transport encryption",
                        ),
                    )
                    Text(
                        "I understand this connection has no transport encryption",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.danger,
                    )
                }
            }
            if (error != null) {
                Spacer(Modifier.height(10.dp))
                InlineNotice(text = error.orEmpty(), tone = NoticeTone.ERROR)
            }
            Spacer(Modifier.height(16.dp))
            SynaPrimaryButton(
                text = "Review server",
                onClick = {
                    scope.launch {
                        previewBusy = true
                        error = null
                        try {
                            preview = onPreview(url, fingerprint, acceptUnknownTls)
                        } catch (failure: Exception) {
                            error = failure.message ?: "The server could not be verified."
                        } finally {
                            previewBusy = false
                        }
                    }
                },
                enabled = canConnect,
                busy = busy || previewBusy,
            )
        }
    }
    preview?.let { verified ->
        ServerJoinPreviewDialog(
            preview = verified,
            setupMode = setupMode,
            onDismiss = { preview = null },
            onConfirm = {
                preview = null
                scope.launch {
                    busy = true
                    error = null
                    try {
                        onConnect(
                            url,
                            code,
                            setupMode,
                            verified.tlsFingerprintHex.takeIf { it.isNotBlank() },
                            inviteId,
                            acceptUnknownTls,
                            verified.serverIdHex,
                        )
                        onDismiss()
                    } catch (failure: Exception) {
                        error = failure.message ?: "The server could not be added."
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddContactSheet(
    serverName: String,
    serverIdHex: String,
    onDismiss: () -> Unit,
    onPreview: suspend (String) -> com.syna.app.data.ContactPreview,
    onAdd: suspend (String) -> Unit,
    onJoinGroup: () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var input by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var previewBusy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<com.syna.app.data.ContactPreview?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val scanner = rememberSynaQrScanner { raw ->
        input = raw
        localError = null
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
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                "Add contact",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Paste the Syna ID they shared with you. IDs start with syna:.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Added only on ${serverContextLabel(serverName, serverIdHex)}.",
                style = MaterialTheme.typography.bodySmall,
                color = visuals.accent,
            )
            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "SYNA ID",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = visuals.accent.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, visuals.accent.copy(alpha = 0.32f)),
                    modifier = Modifier.clickable(onClick = scanner::launch),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.QrCode2,
                            contentDescription = null,
                            tint = visuals.accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Scan QR",
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.accent,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SynaField(
                value = input,
                onValueChange = {
                    input = it
                    localError = null
                },
                placeholder = "syna:abcde-fghjk-...",
                semanticsLabel = "Syna ID",
                singleLine = false,
                maxLines = 2,
            )
            if (localError != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = localError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.danger,
                    modifier = Modifier.politeLiveRegion(),
                )
            }
            Spacer(Modifier.height(20.dp))
            SynaPrimaryButton(
                text = "Review contact",
                busy = busy || previewBusy,
                enabled = input.isNotBlank(),
                onClick = {
                    scope.launch {
                        previewBusy = true
                        localError = null
                        try {
                            preview = onPreview(input.trim())
                        } catch (failure: Exception) {
                            localError = failure.message ?: "That Syna ID could not be verified."
                        } finally {
                            previewBusy = false
                        }
                    }
                },
            )
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = onJoinGroup,
                enabled = !busy && !previewBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Join a group instead")
            }
        }
    }
    preview?.let { contact ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = {
                Text(if (contact.alreadyContact) "Refresh this contact?" else "Add this contact?")
            },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    InitialAvatar(
                        name = contact.displayName.ifBlank { "Syna user" },
                        seed = contact.synaIdHex,
                        size = 72.dp,
                        avatarPath = contact.avatarPath.takeIf { it.isNotBlank() },
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        contact.displayName.ifBlank { "Syna user" },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        contact.synaIdHuman,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = visuals.mutedText,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Server: ${serverContextLabel(serverName, serverIdHex)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.accent,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Check the name and Syna ID with the person who shared them. " +
                            "The safety number can be compared after adding.",
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.mutedText,
                        textAlign = TextAlign.Center,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        preview = null
                        scope.launch {
                            busy = true
                            localError = null
                            try {
                                onAdd(contact.synaIdHex)
                            } catch (failure: Exception) {
                                localError = failure.message ?: "That Syna ID could not be added."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text(if (contact.alreadyContact) "Refresh" else "Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { preview = null }) { Text("Cancel") }
            },
        )
    }
}

/**
 * Joins a group through a pasted invite link or a code plus group ID.
 *
 * Redemption only creates a pending request. The sheet says so explicitly and
 * never implies that the group was joined before the owner approves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JoinGroupSheet(
    snapshot: UiSnapshot,
    onDismiss: () -> Unit,
    onJoin: suspend (String, String?) -> GroupInviteRedemption,
) {
    val visuals = LocalSynaVisuals.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var input by rememberSaveable { mutableStateOf("") }
    var groupIdHint by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<GroupInviteRedemption?>(null) }
    val scope = rememberCoroutineScope()
    val entry = parseGroupInviteEntry(input)
    val needsGroupId = entry is GroupInviteEntry.Code
    val canJoin = when (entry) {
        is GroupInviteEntry.Link -> true
        is GroupInviteEntry.Code -> isHex32(groupIdHint.trim().lowercase())
        null -> false
    }
    val scanner = rememberSynaQrScanner { raw ->
        input = raw
        groupIdHint = ""
        localError = null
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
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                "Join a group",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Paste the invite link the owner shared. A 10-character code also " +
                    "works when you include the group ID.",
                style = MaterialTheme.typography.bodyMedium,
                color = visuals.mutedText,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "INVITE LINK OR CODE",
                    style = MaterialTheme.typography.labelSmall,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = visuals.accent.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, visuals.accent.copy(alpha = 0.32f)),
                    modifier = Modifier.clickable(enabled = !busy, onClick = scanner::launch),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.QrCode2,
                            contentDescription = null,
                            tint = visuals.accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "Scan QR",
                            style = MaterialTheme.typography.labelSmall,
                            color = visuals.accent,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            SynaField(
                value = input,
                onValueChange = {
                    input = it
                    localError = null
                },
                placeholder = "syna://group?v=1&...",
                semanticsLabel = "Group invite link or code",
                singleLine = false,
                maxLines = 3,
            )
            if (needsGroupId) {
                Spacer(Modifier.height(10.dp))
                SynaField(
                    value = groupIdHint,
                    onValueChange = {
                        groupIdHint = it
                        localError = null
                    },
                    placeholder = "Group ID (32 characters)",
                    semanticsLabel = "Group ID for this invite code",
                )
            }
            if (localError != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = localError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = visuals.danger,
                    modifier = Modifier.politeLiveRegion(),
                )
            }
            if (result != null) {
                Spacer(Modifier.height(14.dp))
                SectionCard {
                    Text(
                        text = "Request sent",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                    HorizontalDivider(color = visuals.outline.copy(alpha = 0.45f))
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            result?.name?.ifBlank { "This group" }.orEmpty(),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        if (!result?.ownerIdHex.isNullOrBlank()) {
                            val ownerId = result?.ownerIdHex.orEmpty()
                            Text(
                                text = "Owner: " + (
                                    snapshot.state.displayNameFor(ownerId)
                                        .ifBlank { ownerId.take(12) + "…" }
                                    ),
                                style = MaterialTheme.typography.bodySmall,
                                color = visuals.mutedText,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Your request is waiting for the owner to approve it. " +
                                "You are not a member yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = visuals.mutedText,
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            if (result == null) {
                SynaPrimaryButton(
                    text = "Request to join",
                    busy = busy,
                    enabled = canJoin,
                    onClick = {
                        scope.launch {
                            busy = true
                            localError = null
                            try {
                                result = onJoin(
                                    input.trim(),
                                    groupIdHint.trim().takeIf { it.isNotBlank() },
                                )
                            } catch (failure: Exception) {
                                localError = failure.message
                                    ?: "That invite could not be redeemed."
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
            } else {
                SynaPrimaryButton(
                    text = "Done",
                    busy = false,
                    enabled = true,
                    onClick = onDismiss,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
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
                .verticalScroll(rememberScrollState())
                .sheetDismissSemantics(onDismiss)
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(bottom = 26.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.headingSemantics(),
            )
            Spacer(Modifier.height(16.dp))
            content()
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Close", color = LocalSynaVisuals.current.accent)
            }
        }
    }
}

@Composable
private fun SecurityContent(snapshot: UiSnapshot) {
    val context = LocalContext.current
    val state = snapshot.state
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }
    val deviceLock = keyguard?.isDeviceSecure == true
    val verifiedContacts = state.contacts.count { it.verified && !it.hidden }
    val unknownContacts = state.contacts.count { !it.verified && !it.hidden }
    val appLock = when {
        !state.settings.appLockEnabled -> "Off"
        state.settings.appLockTimeoutMs == 0L -> "On · locks immediately"
        else -> "On · after ${state.settings.appLockTimeoutMs / 1000}s"
    }
    val https = state.serverUrl.startsWith("https://")
    val tlsPin = tlsPinTrustLabel(
        source = state.tlsPinSource,
        fingerprint = state.tlsFingerprintHex,
        isHttps = https,
    )
    val tls = tlsPinTransportSummary(
        source = state.tlsPinSource,
        fingerprint = state.tlsFingerprintHex,
        isHttps = https,
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SecurityLine(
            if (deviceLock) "Device screen lock · set" else "Device screen lock · missing",
            if (deviceLock) {
                "Android can require the device credential before Syna opens."
            } else {
                "Set a device screen lock. Syna cannot protect an unlocked device, and App lock " +
                    "cannot be enabled until one exists."
            },
        )
        SecurityLine(
            if (state.settings.appLockEnabled && !deviceLock) {
                "App lock · unavailable without a device screen lock"
            } else {
                "App lock · $appLock"
            },
            "Configure this in Profile → App lock.",
        )
        SecurityLine(
            "Verified contacts · $verifiedContacts",
            if (unknownContacts > 0) {
                "$unknownContacts contact${if (unknownContacts == 1) "" else "s"} still need a safety-number check."
            } else {
                "Every visible contact has a verified safety number."
            },
        )
        SecurityLine(
            "Server identity",
            "${state.serverName.ifBlank { state.serverUrl }} · ${formatShortServerId(state.serverIdHex)} · $tls",
        )
        SecurityLine(
            "Certificate trust · ${tlsPin.title}",
            tlsPin.detail,
        )
        SecurityLine(
            "Notifications",
            if (state.settings.appLockEnabled) {
                "App lock hides notification details and reply actions while Syna is locked. " +
                    "Confirm the system lock-screen preview setting in Profile → Notifications."
            } else {
                "Lock-screen previews are controlled by Android. Set “Hide notification " +
                    "details” in Profile → Notifications."
            },
        )
        SecurityLine("No recovery", "The identity key never leaves this device and cannot be restored.")
        SecurityLine("No backup", "Android backup and device transfer are disabled for Syna state.")
        SecurityLine("No multi-device", "This identity exists on one device only in v1.")
        SecurityLine("Pre-release", "The protocol and app are not audited. Do not use them for sensitive communication.")
        if (state.serverUrl.startsWith("http://")) {
            SecurityLine(
                "Development transport",
                "This server uses plain HTTP. TLS, the signed server hello, and certificate " +
                    "fingerprint checks are not active on this connection.",
            )
        }
    }
}

@Composable
private fun SecurityLine(title: String, body: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(2.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = LocalSynaVisuals.current.mutedText)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun AboutContent() {
    val visuals = LocalSynaVisuals.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandMark(size = 46.dp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    "Syna",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.headingSemantics(),
                )
                Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = visuals.mutedText)
            }
        }
        Spacer(Modifier.height(16.dp))
        AboutLine("Protocol", "Syna Protocol v0.1 · Suite Classic")
        AboutLine("Server", "Self-hosted relay")
        AboutLine("Build", if (BuildConfig.DEBUG) "Debug" else "Release")
        Spacer(Modifier.height(8.dp))
        Text(
            "Pre-release software. The cryptography has not been audited.",
            style = MaterialTheme.typography.bodySmall,
            color = visuals.mutedText,
        )
    }
}

@Composable
private fun AboutLine(label: String, value: String) {
    Row(modifier = Modifier.padding(vertical = 7.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = LocalSynaVisuals.current.mutedText, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ResetDialog(
    serverName: String,
    onDismiss: () -> Unit,
    onReset: suspend () -> Unit,
) {
    val visuals = LocalSynaVisuals.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmation by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }

    fun performReset() {
        busy = true
        scope.launch {
            try {
                onReset()
                onDismiss()
            } catch (failure: Exception) {
                errorText = failure.message?.takeIf { it.isNotBlank() }
                    ?: "The reset could not be completed."
            } finally {
                busy = false
            }
        }
    }

    val credentialLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            performReset()
        } else {
            busy = false
            errorText = "Device confirmation was cancelled."
        }
    }

    fun confirm() {
        if (confirmation != "RESET") {
            errorText = "Type RESET exactly to continue."
            return
        }
        if (keyguard == null || !keyguard.isDeviceSecure) {
            // No device credential is configured; typed RESET is the only
            // confirmation available on this device.
            performReset()
            return
        }
        val intent = keyguard.createConfirmDeviceCredentialIntent(
            "Reset Syna account",
            "Confirm deleting your identity on $serverName",
        )
        if (intent == null) {
            errorText = "A device screen lock is required to reset your account."
            return
        }
        busy = true
        credentialLauncher.launch(intent)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.imePadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        icon = {
            Icon(
                Icons.Outlined.DeleteOutline,
                contentDescription = null,
                tint = visuals.danger,
            )
        },
        title = { Text("Reset account on $serverName?") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
            ) {
                Text(
                    "This deletes your identity record, mailbox, queued ciphertext, prekeys, avatars, " +
                        "and uploads on $serverName — not just local data. Local keys, history, " +
                        "wallpapers, settings, and any other server profiles stored on this device " +
                        "are destroyed. Messages already delivered cannot be recalled. " +
                        "There is no recovery.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = visuals.mutedText,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = confirmation,
                    onValueChange = {
                        confirmation = it.uppercase()
                        errorText = null
                    },
                    label = { Text("Type RESET to confirm") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        keyboardType = KeyboardType.Text,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (keyguard == null || !keyguard.isDeviceSecure) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "No device screen lock is set; typed confirmation is the only check available.",
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.danger,
                    )
                }
                errorText?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = visuals.danger,
                        modifier = Modifier.politeLiveRegion(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { confirm() },
                enabled = !busy && confirmation == "RESET",
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(16.dp)
                            .a11yLabel("Resetting account")
                            .politeLiveRegion(),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text("Reset account", color = visuals.danger)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

/** Maximum number of Unicode code points kept from a contact name when sharing. */
private const val MAX_CONTACT_SHARE_NAME_CODE_POINTS = 120

/**
 * Builds the text payload for sharing a 1:1 contact.
 *
 * Only the nickname-aware display name and the public `syna:` human ID are
 * included, so no server address, IP, token, phone number, or message content
 * can leak. Control characters, line breaks, and bidi formatting characters
 * are replaced with spaces so an untrusted display name cannot inject lines or
 * reposition the ID; the name is capped at
 * [MAX_CONTACT_SHARE_NAME_CODE_POINTS] code points.
 */
internal fun contactShareText(name: String, synaIdHuman: String): String {
    val safeName = sanitizeContactShareName(name)
    val safeId = sanitizeContactShareId(synaIdHuman)
    val intro = if (safeName.isEmpty()) "Add me on Syna." else "Add me on Syna: $safeName"
    return "$intro\nSyna ID: $safeId"
}

private fun sanitizeContactShareName(name: String): String {
    val out = StringBuilder()
    var index = 0
    var kept = 0
    while (index < name.length && kept < MAX_CONTACT_SHARE_NAME_CODE_POINTS) {
        val point = name.codePointAt(index)
        index += Character.charCount(point)
        // Skip unpaired surrogates so the payload is always valid Unicode.
        if (point in 0xD800..0xDFFF) continue
        if (
            Character.isISOControl(point) ||
            isUnsafeShareFormatting(point) ||
            Character.isWhitespace(point)
        ) {
            appendShareSpace(out)
            continue
        }
        out.appendCodePoint(point)
        kept += 1
    }
    return out.toString().trim()
}

private fun sanitizeContactShareId(synaIdHuman: String): String = buildString {
    var index = 0
    while (index < synaIdHuman.length) {
        val point = synaIdHuman.codePointAt(index)
        index += Character.charCount(point)
        if (point in 0xD800..0xDFFF) continue
        if (Character.isISOControl(point) || isUnsafeShareFormatting(point)) continue
        appendCodePoint(point)
    }
}.trim()

private fun appendShareSpace(out: StringBuilder) {
    if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
}

/** Bidi controls plus the Unicode line/paragraph separators. */
private fun isUnsafeShareFormatting(point: Int): Boolean = when (point) {
    0x061C,
    0x200E, 0x200F,
    0x202A, 0x202B, 0x202C, 0x202D, 0x202E,
    0x2066, 0x2067, 0x2068, 0x2069,
    0x2028, 0x2029,
    -> true
    else -> false
}

/** Starts a chooser for [contactShareText]; false when no activity can handle it. */
private fun shareContactIntent(context: Context, name: String, synaIdHuman: String): Boolean =
    runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, contactShareText(name, synaIdHuman))
        }
        context.startActivity(Intent.createChooser(send, "Share contact"))
    }.isSuccess
