package com.syna.app.ui.next.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.chat.SettingsActions
import com.syna.app.ui.next.state.chat.SettingsSection
import com.syna.app.ui.next.state.chat.SettingsUiState
import com.syna.app.ui.next.state.chat.WallpaperStyle
import com.syna.app.ui.next.state.chat.formatFileSize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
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
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions = SettingsActions(),
    modifier: Modifier = Modifier,
    initialSection: SettingsSection? = null,
) {
    var appearanceOpen by remember { mutableStateOf(initialSection == SettingsSection.APPEARANCE) }
    var appIconOpen by remember { mutableStateOf(false) }
    var privacyOpen by remember { mutableStateOf(initialSection == SettingsSection.PRIVACY) }
    var notificationsOpen by remember { mutableStateOf(initialSection == SettingsSection.NOTIFICATIONS) }
    var wallpaperOpen by remember { mutableStateOf(initialSection == SettingsSection.WALLPAPER) }
    var devicesOpen by remember { mutableStateOf(initialSection == SettingsSection.DEVICES) }
    var storageOpen by remember { mutableStateOf(initialSection == SettingsSection.STORAGE) }
    var resetOpen by remember { mutableStateOf(false) }
    var signOutOpen by remember { mutableStateOf(false) }

    SynaScaffold(
        modifier = modifier,
        header = {
            SettingsTopBar(
                state = state,
                onBack = actions.onBack,
                onOpenProfile = actions.onOpenProfile,
                onOpenQr = actions.onOpenQr,
            )
        },
    ) { contentModifier ->
        Box(
            modifier = contentModifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = LocalSynaSizes.current.contentMaxWidth)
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
                        onCopy = actions.onCopyId,
                        onOpenQr = actions.onOpenQr,
                        onOpenProfile = actions.onOpenProfile,
                    )
                }
                item(key = "chat-header") {
                    GlassListHeader(label = "Chat")
                }
                item(key = "chat") {
                    SettingsGroup {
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
                    }
                }
                item(key = "data-header") {
                    GlassListHeader(label = "Devices and data")
                }
                item(key = "data") {
                    SettingsGroup {
                        SettingsRow(
                            icon = Icons.Rounded.Devices,
                            title = "Linked devices",
                            subtitle = when (state.otherDeviceCount) {
                                0 -> "This device only"
                                1 -> "This device and 1 other"
                                else -> "This device and ${state.otherDeviceCount} others"
                            },
                            onClick = { devicesOpen = true },
                        )
                        SettingsRow(
                            icon = Icons.Rounded.Storage,
                            title = "Storage",
                            subtitle = "${formatFileSize(state.storage.totalBytes)} · " +
                                "${state.storage.attachmentCount} attachments",
                            onClick = { storageOpen = true },
                        )
                    }
                }
                item(key = "about-header") {
                    GlassListHeader(label = "About")
                }
                item(key = "about") {
                    SettingsGroup {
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
                            .padding(horizontal = LocalSynaSpacing.current.xxl, vertical = 20.dp),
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
                            modifier = Modifier.padding(top = 2.dp),
                        )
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
    onBack: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenQr: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val avatarShape = RoundedCornerShape(sizes.avatarMd)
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.canvas.copy(alpha = 0.94f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.sm, vertical = spacing.sm),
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
                    style = type.heading,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
            GlassIconButton(
                icon = Icons.Rounded.QrCode2,
                contentDescription = "Show identity QR code",
                onClick = onOpenQr,
                size = sizes.touchTarget,
                iconSize = sizes.iconMd,
                tone = SynaIconTone.GLASS,
            )
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = sizes.touchTarget, minHeight = sizes.touchTarget)
                    .clip(avatarShape)
                    .background(avatarTint)
                    .onFocusChanged { avatarFocused = it.isFocused }
                    .clickable(
                        interactionSource = avatarPress.interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Open profile",
                        onClick = onOpenProfile,
                    )
                    .synaFocusRing(visible = avatarFocused, shape = avatarShape)
                    .padding(start = spacing.xs),
                contentAlignment = Alignment.Center,
            ) {
                GlassAvatar(
                    initials = state.initials,
                    size = sizes.avatarMd,
                    online = true,
                    contentDescription = "Open profile",
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(sizes.strokeHairline)
                .background(colors.hairline),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IdentityCard(
    state: SettingsUiState,
    onCopy: () -> Unit,
    onOpenQr: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val press = rememberSynaPressState(enabled = true)
    val reduced = LocalSynaReducedMotion.current
    var focused by remember { mutableStateOf(false) }
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) colors.ink.copy(alpha = 0.035f) else colors.transparent,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "settings-identity-press",
    )
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.lg, vertical = spacing.lg),
    ) {
        val compact = maxWidth < 360.dp ||
            androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f
        val cardShape = RoundedCornerShape(radii.lg)
        val identityShape = RoundedCornerShape(radii.md)
        if (compact) {
            // At 320dp/200% the avatar, identity and two action buttons cannot
            // share one row without squeezing the badges into ellipses. Stack
            // the identity, the badges and the explicit actions instead.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(colors.surface)
                    .padding(spacing.md),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(identityShape)
                        .background(pressTint)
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
                    GlassButton(
                        text = "Show QR",
                        onClick = onOpenQr,
                        variant = SynaButtonVariant.SECONDARY,
                        size = SynaButtonSize.SMALL,
                        leadingIcon = Icons.Rounded.QrCode2,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(colors.surface)
                    .background(pressTint)
                    .onFocusChanged { focused = it.isFocused }
                    .clickable(
                        interactionSource = press.interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Open profile",
                        onClick = onOpenProfile,
                    )
                    .synaFocusRing(visible = focused, shape = cardShape)
                    .padding(spacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassAvatar(
                    initials = state.initials,
                    size = sizes.avatarXl,
                    online = true,
                    contentDescription = state.displayName,
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = spacing.md),
                ) {
                    Text(
                        text = state.displayName,
                        style = type.title,
                        color = colors.ink,
                        maxLines = 2,
                    )
                    Text(
                        text = state.synaId,
                        style = type.mono,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    FlowRow(
                        modifier = Modifier.padding(top = spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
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
                }
                Column {
                    GlassIconButton(
                        icon = Icons.Rounded.ContentCopy,
                        contentDescription = "Copy Syna ID",
                        onClick = onCopy,
                        size = sizes.controlSmall,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                    Spacer(Modifier.height(spacing.xs))
                    GlassIconButton(
                        icon = Icons.Rounded.QrCode2,
                        contentDescription = "Show QR code",
                        onClick = onOpenQr,
                        size = sizes.controlSmall,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalSynaColors.current
    val radii = LocalSynaRadii.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md, vertical = spacing.xxs)
            .clip(RoundedCornerShape(radii.lg))
            .background(colors.surface)
            .padding(horizontal = spacing.xs, vertical = spacing.xxs),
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
