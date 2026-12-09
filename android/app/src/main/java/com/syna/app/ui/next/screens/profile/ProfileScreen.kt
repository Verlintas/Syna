package com.syna.app.ui.next.screens.profile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassToastHost
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.rememberGlassToastState
import com.syna.app.ui.next.layout.SynaScaffold
import com.syna.app.ui.next.layout.SynaWithViewport
import com.syna.app.ui.next.layout.synaTopBarSurface
import com.syna.app.ui.next.screens.home.HomeSectionLabel
import com.syna.app.ui.next.screens.home.InlineNotice
import com.syna.app.ui.next.screens.home.InlineNoticeTone
import com.syna.app.ui.next.screens.home.PreviewThemeFrame
import com.syna.app.ui.next.screens.home.ScreenFootnote
import com.syna.app.ui.next.screens.home.ServerGlyph
import com.syna.app.ui.next.state.home.HomeFixtures
import com.syna.app.ui.next.state.home.ProfileCallbacks
import com.syna.app.ui.next.state.home.ProfilePhotoAction
import com.syna.app.ui.next.state.home.ProfileScreenState
import com.syna.app.ui.next.state.home.ProfileServerUi
import com.syna.app.ui.next.state.home.ProfileSetting
import com.syna.app.ui.next.state.home.serverHealthLabel
import com.syna.app.ui.next.state.home.serverRoleDescription
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaMotion

/**
 * The You destination.
 *
 * Identity first, then the active server, then application settings. The QR,
 * edit-name and photo sheets are screen-local review surfaces; the callbacks
 * receive the resulting values, so milestone 4 only maps them onto repository
 * operations.
 */
@Composable
fun ProfileScreen(
    state: ProfileScreenState,
    callbacks: ProfileCallbacks,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    avatarBusy: Boolean = false,
) {
    var editNameOpen by rememberSaveable { mutableStateOf(false) }
    var photoOpen by rememberSaveable { mutableStateOf(false) }
    val layoutDirection = LocalLayoutDirection.current
    val spacing = LocalSynaSpacing.current
    val colors = LocalSynaColors.current

    SynaWithViewport(modifier = modifier) { viewport ->
        val listState = rememberLazyListState()
        val scrolled by remember {
            derivedStateOf {
                listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
            }
        }
        SynaScaffold(
            header = {
                ProfileHeader(
                    state = state,
                    gutter = viewport.gutter,
                    showDivider = scrolled,
                    // Profile and Settings both open the one existing QR viewer.
                    onShowQr = callbacks.onShareQr,
                )
            },
            content = { scaffoldModifier ->
                Box(
                    modifier = scaffoldModifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .widthIn(max = viewport.contentMaxWidth)
                            .fillMaxSize()
                            .imePadding(),
                        contentPadding = PaddingValues(
                            start = viewport.gutter + contentPadding.calculateStartPadding(layoutDirection),
                            end = viewport.gutter + contentPadding.calculateEndPadding(layoutDirection),
                            top = contentPadding.calculateTopPadding() + spacing.sm,
                            bottom = contentPadding.calculateBottomPadding() + spacing.giant + spacing.xxl,
                        ),
                    ) {
                        if (state.error != null) {
                            item(key = "profile-error") {
                                InlineNotice(
                                    title = "Profile data is unavailable",
                                    text = state.error,
                                    tone = InlineNoticeTone.ERROR,
                                    action = {
                                        GlassButton(
                                            text = "Try again",
                                            onClick = callbacks.onRetry,
                                            variant = SynaButtonVariant.SECONDARY,
                                            size = SynaButtonSize.SMALL,
                                            leadingIcon = Icons.Rounded.Refresh,
                                        )
                                    },
                                )
                            }
                        }
                        item(key = "identity") {
                            IdentityHero(
                                identity = state.identity,
                                avatarBusy = avatarBusy,
                                onCopyId = callbacks.onCopyId,
                                onEditName = { editNameOpen = true },
                                onEditPhoto = { photoOpen = true },
                                modifier = Modifier.padding(top = if (state.error != null) spacing.lg else 0.dp),
                            )
                        }

                        item(key = "server-label") {
                            HomeSectionLabel(
                                text = "Your server",
                                modifier = Modifier
                                    .padding(top = spacing.xl)
                                    .semantics { heading() },
                            )
                        }
                        item(key = "server-card") {
                            val active = state.activeServer
                            if (active != null) {
                                ProfileServerCard(
                                    server = active,
                                    onOpenServer = { callbacks.onOpenServer(active.id) },
                                )
                            } else {
                                InlineNotice(
                                    text = "No active server is paired on this device. Pair one to send and receive messages.",
                                    tone = InlineNoticeTone.WARNING,
                                )
                            }
                        }
                        if (state.servers.size > 1) {
                            item(key = "other-servers-label") {
                                HomeSectionLabel(
                                    text = "Other servers",
                                    count = state.servers.size - 1,
                                    modifier = Modifier
                                        .padding(top = spacing.md)
                                        .semantics { heading() },
                                )
                            }
                            val others = state.servers.filterNot { it.id == state.activeServerId }
                            itemsIndexedCompat(others, key = { index, server -> "server-${server.id}" }) { index, server ->
                                OtherServerRow(
                                    server = server,
                                    onClick = { callbacks.onOpenServer(server.id) },
                                    showDivider = index != others.lastIndex,
                                )
                            }
                        }

                        state.settingGroups.forEach { group ->
                            item(key = "group-${group.title}") {
                                Column {
                                    HomeSectionLabel(
                                        text = group.title,
                                        modifier = Modifier
                                            .padding(top = spacing.lg)
                                            .semantics { heading() },
                                    )
                                    ProfileSettingsGroup(
                                        group = group,
                                        onOpenSetting = { setting ->
                                            if (setting == ProfileSetting.APPEARANCE) {
                                                callbacks.onOpenAppearance()
                                            } else {
                                                callbacks.onOpenSetting(setting)
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        item(key = "footer") {
                            ScreenFootnote(
                                text = buildString {
                                    append(state.appVersion.ifBlank { "Syna Next · milestone 2" })
                                    append(" · ")
                                    append(state.identity.securityLabel.ifBlank { "Identity stored on this device" })
                                },
                            )
                        }
                    }
                }
            },
        )
    }

    EditNameSheet(
        visible = editNameOpen,
        identity = state.identity,
        onDismiss = { editNameOpen = false },
        onSave = callbacks.onEditName,
    )
    PhotoSheet(
        visible = photoOpen,
        onDismiss = { photoOpen = false },
        onAction = callbacks.onEditPhoto,
    )
}

@Composable
private fun ProfileHeader(
    state: ProfileScreenState,
    gutter: Dp,
    showDivider: Boolean,
    onShowQr: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val dividerAlpha by animateFloatAsState(
        targetValue = if (showDivider) 1f else 0f,
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "profile-topbar-divider",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .synaTopBarSurface(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = gutter)
                .padding(vertical = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "You",
                    style = type.screenTitle,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = synaIdLabel(state.identity.synaIdHuman),
                    style = type.mono,
                    color = colors.inkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = spacing.xs),
                )
            }
            // The single QR entry for Profile, the same destination and label as
            // the Settings identity card.
            GlassIconButton(
                icon = Icons.Rounded.QrCode2,
                contentDescription = "Show your Syna ID QR code",
                onClick = onShowQr,
                size = sizes.touchTarget,
                iconSize = sizes.iconMd,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(sizes.strokeHairline)
                .background(colors.hairline.copy(alpha = dividerAlpha)),
        )
    }
}

@Composable
private fun OtherServerRow(
    server: ProfileServerUi,
    onClick: () -> Unit,
    showDivider: Boolean,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassListRow(
        title = server.name,
        subtitle = buildString {
            append(serverRoleDescription(server.roleLabel))
            append(" · ")
            append(serverHealthLabel(server.health))
            append(" · ")
            append(server.memberLabel)
        },
        leading = {
            ServerGlyph(
                name = server.name,
                size = 38.dp,
                health = server.health,
                avatarPath = server.avatarPath,
            )
        },
        onClick = onClick,
        showDivider = showDivider,
        dividerInset = spacing.lg + 38.dp + spacing.md,
    )
}

/**
 * Small local helper so this file does not need the lazy list's itemsIndexed
 * import at the call site. Keeping it local makes the key explicit.
 */
private inline fun <T> androidx.compose.foundation.lazy.LazyListScope.itemsIndexedCompat(
    items: List<T>,
    crossinline key: (index: Int, item: T) -> Any,
    crossinline itemContent: @Composable (index: Int, item: T) -> Unit,
) {
    items.forEachIndexed { index, item ->
        item(key = key(index, item)) {
            itemContent(index, item)
        }
    }
}

/** Review host for the You destination. */
@Composable
fun ProfilePreviewHost(
    state: ProfileScreenState = HomeFixtures.profileDefault,
    appearance: SynaAppearance = SynaAppearance.default,
    accent: SynaAccent = SynaAccent.default,
    reducedMotion: Boolean = false,
    fontScale: Float? = null,
) {
    var current by remember(state) { mutableStateOf(state) }
    val toast = rememberGlassToastState()
    val callbacks = ProfileCallbacks(
        onCopyId = { toast.show("Syna ID copied") },
        onShareQr = { toast.show("QR code opened") },
        onEditName = { name ->
            current = current.copy(identity = current.identity.copy(displayName = name))
            toast.show("Display name updated")
        },
        onEditPhoto = { action ->
            when (action) {
                ProfilePhotoAction.CHOOSE_FROM_LIBRARY -> toast.show("Photo picker opens here")
                ProfilePhotoAction.TAKE_PHOTO -> toast.show("Camera opens here")
                ProfilePhotoAction.REMOVE_PHOTO -> {
                    current = current.copy(identity = current.identity.copy(photoAvailable = false))
                    toast.show("Photo removed")
                }
            }
        },
        onOpenServer = { toast.show("Server settings") },
        onOpenSetting = { toast.show("Open ${it.name.lowercase().replace('_', ' ')}") },
        onOpenAppearance = { toast.show("Appearance", supporting = "Open the Appearance screen") },
        onRetry = {
            current = HomeFixtures.profileDefault
            toast.show("Profile reloaded")
        },
        onSignOut = { toast.show("Sign out") },
    )
    PreviewThemeFrame(
        appearance = appearance,
        accent = accent,
        reducedMotion = reducedMotion,
        fontScale = fontScale,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ProfileScreen(state = current, callbacks = callbacks)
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

@Preview(name = "Profile · 360dp", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun ProfilePreview() {
    ProfilePreviewHost()
}

@Preview(name = "Profile · 320dp · 200% type", widthDp = 320, heightDp = 900, showBackground = true)
@Composable
private fun ProfileLargeTypePreview() {
    ProfilePreviewHost(fontScale = 2f)
}

@Preview(name = "Profile · paper", widthDp = 412, heightDp = 900, showBackground = true)
@Composable
private fun ProfilePaperPreview() {
    ProfilePreviewHost(
        appearance = SynaAppearance.PURE_PAPER,
        accent = SynaAccent.EMBER,
    )
}

@Preview(name = "Profile · error", widthDp = 360, heightDp = 760, showBackground = true)
@Composable
private fun ProfileErrorPreview() {
    ProfilePreviewHost(state = HomeFixtures.profileError)
}
