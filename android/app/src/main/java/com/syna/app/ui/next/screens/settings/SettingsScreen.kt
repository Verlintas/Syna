package com.syna.app.ui.next.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassListHeader
import com.syna.app.ui.next.controls.GlassSettingsRow
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.SynaPanel
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.layout.synaTopBarSurface
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsSection
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.state.chat.formatFileSize
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * The settings hub.
 *
 * It is a set of neutral sections, not a wall of glass cards. Every actual
 * decision opens a new sheet built from the same control kit; the hub only
 * summarises the current state. Live values (accent, wallpaper, storage, device
 * count) are read from [SettingsUiState], never from a hidden local copy.
 *
 * There is exactly one identity/QR entry on this screen: the card. The top bar
 * keeps only navigation and the profile avatar, so the same identity is not
 * offered twice with two different treatments.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions = SettingsActions(),
    modifier: Modifier = Modifier,
    initialSection: SettingsSection? = null,
) {
    var appearanceOpen by remember(initialSection) {
        mutableStateOf(initialSection == SettingsSection.APPEARANCE)
    }
    var appIconOpen by remember { mutableStateOf(false) }
    var privacyOpen by remember(initialSection) {
        mutableStateOf(initialSection == SettingsSection.PRIVACY)
    }
    var securityOpen by remember(initialSection) {
        mutableStateOf(initialSection == SettingsSection.SECURITY)
    }
    var notificationsOpen by remember(initialSection) {
        mutableStateOf(initialSection == SettingsSection.NOTIFICATIONS)
    }
    var wallpaperOpen by remember(initialSection) {
        mutableStateOf(initialSection == SettingsSection.WALLPAPER)
    }
    var devicesOpen by remember(initialSection) {
        mutableStateOf(initialSection == SettingsSection.DEVICES)
    }
    var storageOpen by remember(initialSection) {
        mutableStateOf(initialSection == SettingsSection.STORAGE)
    }
    var resetOpen by remember { mutableStateOf(false) }
    var signOutOpen by remember { mutableStateOf(false) }

    SynaWithViewport(modifier = modifier) { viewport ->
        val gutter = viewport.gutter
        val listState = rememberLazyListState()
        val scrolled by remember {
            derivedStateOf {
                listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
            }
        }
        SynaScaffold(
            header = {
                SettingsTopBar(
                    state = state,
                    gutter = gutter,
                    showDivider = scrolled,
                    onBack = actions.onBack,
                    onOpenProfile = actions.onOpenProfile,
                )
            },
        ) { contentModifier ->
            Box(
                modifier = contentModifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .widthIn(max = viewport.contentMaxWidth)
                        .fillMaxWidth(),
                    // The hub scrolls independently of the system bar; keep enough
                    // room that the last destructive action and the build footer are
                    // fully visible at the end of the scroll, not clipped by it.
                    contentPadding = PaddingValues(
                        bottom = LocalSynaSpacing.current.giant +
                            LocalSynaSpacing.current.xxl,
                    ),
                ) {
                    item(key = "identity") {
                        IdentityCard(
                            state = state,
                            gutter = gutter,
                            onCopy = actions.onCopyId,
                            onOpenQr = actions.onOpenQr,
                            onOpenProfile = actions.onOpenProfile,
                        )
                    }
                    item(key = "chat-header") {
                        SettingsSectionLabel(label = "Chat", gutter = gutter)
                    }
                    item(key = "chat") {
                        SettingsGroup(gutter = gutter) {
                            SettingsRow(
                                icon = Icons.Rounded.DarkMode,
                                title = "Appearance",
                                subtitle = "${state.appearance.label} · ${state.accent.label}",
                                onClick = { appearanceOpen = true },
                            )
                            SettingsRow(
                                icon = Icons.Rounded.Apps,
                                title = "App icon",
                                subtitle = "Choose the launcher icon",
                                onClick = { appIconOpen = true },
                            )
                            SettingsRow(
                                icon = Icons.Rounded.Wallpaper,
                                title = "Chat background",
                                subtitle = state.wallpaper.style.label +
                                    if (state.wallpaper.isNone) "" else {
                                        " · ${(state.wallpaper.intensity * 100).toInt()}%"
                                    },
                                onClick = { wallpaperOpen = true },
                            )
                            SettingsRow(
                                icon = Icons.Rounded.Notifications,
                                title = "Notifications",
                                subtitle = if (state.notifications.enabled) {
                                    state.notifications.pushStatus
                                } else {
                                    "Notifications are blocked in Android settings"
                                },
                                onClick = { notificationsOpen = true },
                            )
                            SettingsRow(
                                icon = Icons.Rounded.Lock,
                                title = "Privacy and security",
                                subtitle = buildString {
                                    append(if (state.privacy.appLockEnabled) "App lock on" else "App lock off")
                                    append(" · read receipts ")
                                    append(if (state.privacy.readReceipts) "on" else "off")
                                },
                                onClick = { privacyOpen = true },
                            )
                            SettingsRow(
                                icon = Icons.Rounded.Security,
                                title = "Security status",
                                subtitle = state.security.summary(),
                                onClick = { securityOpen = true },
                            )
                        }
                    }
                    item(key = "data-header") {
                        SettingsSectionLabel(label = "Devices and data", gutter = gutter)
                    }
                    item(key = "data") {
                        SettingsGroup(gutter = gutter) {
                            SettingsRow(
                                icon = Icons.Rounded.Devices,
                                title = "Linked devices",
                                subtitle = otherDevicesLabel(state.otherDeviceCount),
                                onClick = { devicesOpen = true },
                            )
                            SettingsRow(
                                icon = Icons.Rounded.Storage,
                                title = "Storage",
                                subtitle = "${formatFileSize(state.storage.totalBytes)} · " +
                                    pluralize(state.storage.attachmentCount, "attachment"),
                                onClick = { storageOpen = true },
                            )
                        }
                    }
                    item(key = "about-header") {
                        SettingsSectionLabel(label = "About", gutter = gutter)
                    }
                    item(key = "about") {
                        SettingsGroup(gutter = gutter) {
                            SettingsRow(
                                icon = Icons.Rounded.Info,
                                title = "About Syna",
                                subtitle = "Version ${state.versionName} (${state.versionCode})",
                                onClick = actions.onOpenAbout,
                            )
                            SettingsRow(
                                icon = Icons.Rounded.RestartAlt,
                                title = "Reset local data",
                                subtitle = "Remove this device's messages and keys",
                                onClick = { resetOpen = true },
                                danger = true,
                            )
                            SettingsRow(
                                icon = Icons.AutoMirrored.Rounded.Logout,
                                title = "Sign out",
                                subtitle = "Unlink this account without deleting history",
                                onClick = { signOutOpen = true },
                                danger = true,
                            )
                        }
                    }
                    item(key = "footer") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = gutter, vertical = LocalSynaSpacing.current.lg),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "Syna ${state.versionName} · ${state.buildType}",
                                style = LocalSynaTypography.current.mono,
                                color = LocalSynaColors.current.inkTertiary,
                            )
                            Text(
                                text = state.serverName,
                                style = LocalSynaTypography.current.caption,
                                color = LocalSynaColors.current.inkTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    AppIconSettingsSheet(
        visible = appIconOpen,
        onDismiss = { appIconOpen = false },
    )
    AppearanceSettingsSheet(
        visible = appearanceOpen,
        state = state,
        actions = actions,
        onDismiss = { appearanceOpen = false },
    )
    SecuritySettingsSheet(
        visible = securityOpen,
        state = state,
        onDismiss = { securityOpen = false },
    )
    PrivacySettingsSheet(
        visible = privacyOpen,
        state = state,
        actions = actions,
        onDismiss = { privacyOpen = false },
    )
    NotificationSettingsSheet(
        visible = notificationsOpen,
        state = state,
        actions = actions,
        onDismiss = { notificationsOpen = false },
    )
    WallpaperSettingsSheet(
        visible = wallpaperOpen,
        state = state,
        actions = actions,
        onDismiss = { wallpaperOpen = false },
    )
    DevicesSettingsSheet(
        visible = devicesOpen,
        state = state,
        actions = actions,
        onDismiss = { devicesOpen = false },
    )
    StorageSettingsSheet(
        visible = storageOpen,
        state = state,
        actions = actions,
        onDismiss = { storageOpen = false },
    )
    ResetAppDialog(
        visible = resetOpen,
        onDismiss = { resetOpen = false },
        onConfirm = actions.onReset,
    )
    SignOutDialog(
        visible = signOutOpen,
        onDismiss = { signOutOpen = false },
        onConfirm = actions.onSignOut,
    )
}

@Composable
private fun SettingsTopBar(
    state: SettingsUiState,
    gutter: Dp,
    showDivider: Boolean,
    onBack: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val avatarShape = CircleShape
    val avatarPress = rememberSynaPressState(enabled = true)
    val reduced = LocalSynaReducedMotion.current
    var avatarFocused by remember { mutableStateOf(false) }
    val avatarTint by animateColorAsState(
        targetValue = if (avatarPress.pressed) {
            colors.ink.copy(alpha = 0.06f)
        } else {
            colors.transparent
        },
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "settings-avatar-press",
    )
    val dividerAlpha by animateFloatAsState(
        targetValue = if (showDivider) 1f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "settings-topbar-divider",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .synaTopBarSurface(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = gutter, vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                onClick = onBack,
                size = sizes.touchTarget,
                iconSize = sizes.iconLg,
                tone = SynaIconTone.GLASS,
            )
            val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = spacing.xs),
            ) {
                Text(
                    text = "Settings",
                    style = type.screenTitle,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                // At 200% font the identity/server pair cannot fit beside the
                // title; the same information is already in the card below.
                if (!largeText) {
                    Text(
                        text = "${state.displayName} · ${state.serverName}",
                        style = type.caption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(sizes.touchTarget)
                    .background(avatarTint, avatarShape)
                    .onFocusChanged { avatarFocused = it.isFocused }
                    .clickable(
                        interactionSource = avatarPress.interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Open profile",
                        onClick = onOpenProfile,
                    )
                    .synaFocusRing(visible = avatarFocused, shape = avatarShape),
                contentAlignment = Alignment.Center,
            ) {
                // GlassAvatar owns the ring bounds; the caller no longer clips
                // the avatar, so the ring cannot be shaved at the top bar edge.
                GlassAvatar(
                    initials = state.initials,
                    size = sizes.avatarMd,
                    online = true,
                    contentDescription = null,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(sizes.strokeHairline)
                .background(colors.hairline.copy(alpha = dividerAlpha)),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IdentityCard(
    state: SettingsUiState,
    gutter: Dp,
    onCopy: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val press = rememberSynaPressState(enabled = true)
    val reduced = LocalSynaReducedMotion.current
    var focused by remember { mutableStateOf(false) }
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) colors.ink.copy(alpha = 0.035f) else colors.transparent,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "settings-identity-press",
    )
    val identityShape = RoundedCornerShape(sizes.avatarMd)
    SynaPanel(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = gutter, vertical = spacing.lg),
    ) {
        Column(modifier = Modifier.padding(spacing.md)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(pressTint, identityShape)
                    .onFocusChanged { focused = it.isFocused }
                    .clickable(
                        interactionSource = press.interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Open profile",
                        onClick = onOpenProfile,
                    )
                    .synaFocusRing(visible = focused, shape = identityShape),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassAvatar(
                    initials = state.initials,
                    size = sizes.avatarLg,
                    online = true,
                    contentDescription = state.displayName,
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = spacing.md),
                ) {
                    Text(
                        text = state.displayName,
                        style = type.title,
                        color = colors.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = state.synaId,
                        style = type.mono,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                GlassBadge(
                    text = state.serverName,
                    tone = GlassBadgeTone.NEUTRAL,
                    leading = {
                        ServerGlyph(
                            name = state.serverName,
                            size = 18.dp,
                            avatarPath = state.avatarPath,
                        )
                    },
                )
                if (state.privacy.screenshotProtection) {
                    GlassBadge(
                        text = "Screens protected",
                        tone = GlassBadgeTone.SUCCESS,
                        icon = Icons.Rounded.Lock,
                    )
                }
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                GlassButton(
                    text = "Copy ID",
                    onClick = onCopy,
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.ContentCopy,
                )
                // The single QR entry for Settings. The same label and the same
                // destination as Profile's QR action.
                GlassButton(
                    text = "Show QR",
                    onClick = onOpenQr,
                    variant = SynaButtonVariant.SECONDARY,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.QrCode2,
                )
            }
        }
    }
}

/** Section label that follows the viewport gutter instead of a fixed inset. */
@Composable
private fun SettingsSectionLabel(
    label: String,
    gutter: Dp,
) {
    val spacing = LocalSynaSpacing.current
    // GlassListHeader adds spacing.lg of its own; the panel adds spacing.xs
    // before the row's own gutter, so this lands the label on the row title.
    val inset = gutter + spacing.xs
    GlassListHeader(
        label = label,
        modifier = Modifier
            .padding(horizontal = inset)
            .semantics { heading() },
    )
}

@Composable
private fun SettingsGroup(
    gutter: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    SynaPanel(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = gutter, vertical = LocalSynaSpacing.current.xxs),
        contentPadding = PaddingValues(
            horizontal = LocalSynaSpacing.current.xs,
            vertical = LocalSynaSpacing.current.xxs,
        ),
    ) {
        content()
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    GlassSettingsRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        trailing = {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = if (danger) colors.danger else colors.inkTertiary,
                modifier = Modifier.size(sizes.iconSm),
            )
        },
    )
}

/** One shared device-count sentence for the hub row and the devices sheet. */
internal fun otherDevicesLabel(count: Int): String = when (count) {
    0 -> "This device only"
    else -> "This device and ${pluralize(count, "other device")}"
}
