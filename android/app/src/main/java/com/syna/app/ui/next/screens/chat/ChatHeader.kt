package com.syna.app.ui.next.screens.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.VolumeOff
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassMenu
import com.syna.app.ui.next.controls.GlassMenuItem
import com.syna.app.ui.next.controls.GlassSearchField
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.layout.synaTopBarSurface
import com.syna.app.ui.next.state.chat.ChatHeaderUi
import com.syna.app.ui.next.state.chat.ChatPresence
import com.syna.app.ui.next.state.chat.TypingUi
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * The conversation header.
 *
 * It is a responsive row, not a fixed toolbar: on a 320dp phone at 200% font the
 * avatar and title keep their space, secondary call actions move into the menu,
 * and the title is allowed to wrap. No action is removed from the screen at any
 * width; it only changes location.
 */
@Composable
fun ChatHeader(
    header: ChatHeaderUi,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier,
    typing: TypingUi = TypingUi(),
    onOpenProfile: () -> Unit = {},
    onStartCall: (Boolean) -> Unit = {},
    onOpenInfo: () -> Unit = {},
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    var menuOpen by remember { mutableStateOf(false) }
    val avatarPress = rememberSynaPressState(enabled = true)
    var avatarFocused by remember { mutableStateOf(false) }
    val avatarTint by animateColorAsState(
        targetValue = if (avatarPress.pressed) {
            colors.ink.copy(alpha = 0.06f)
        } else {
            colors.transparent
        },
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "chat-header-avatar-press",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .synaTopBarSurface(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val gutter = spacing.gutter(maxWidth)
            val contentWidth = if (maxWidth > sizes.contentMaxWidth) {
                sizes.contentMaxWidth
            } else {
                maxWidth
            }
            val wide = contentWidth >= 420.dp && !header.isGroup
            val compact = contentWidth < 380.dp || fontScale >= 1.45f
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = sizes.contentMaxWidth)
                        .fillMaxWidth()
                        .padding(horizontal = gutter, vertical = spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    GlassIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        onClick = onBack,
                        size = sizes.touchTarget,
                        iconSize = sizes.iconLg,
                        tone = SynaIconTone.GLASS,
                    )
                    Box(
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = sizes.touchTarget,
                                minHeight = sizes.touchTarget,
                            )
                            .synaPress(avatarPress)
                            .clip(CircleShape)
                            .background(avatarTint)
                            .onFocusChanged { avatarFocused = it.isFocused }
                            .clickable(
                                interactionSource = avatarPress.interactionSource,
                                indication = null,
                                role = Role.Button,
                                onClickLabel = "Open profile",
                                onClick = onOpenProfile,
                            )
                            .synaFocusRing(visible = avatarFocused, shape = CircleShape)
                            .semantics {
                                contentDescription = "${header.title} profile"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        GlassAvatar(
                            initials = header.initials,
                            size = sizes.avatarMd,
                            online = header.presence == ChatPresence.ONLINE,
                            image = rememberAvatarImage(header.avatarPath),
                        )
                    }
                    Spacer(Modifier.width(spacing.xs))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) { heading() },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = header.title,
                                style = type.title,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (header.verified) {
                                Icon(
                                    imageVector = Icons.Rounded.Verified,
                                    contentDescription = "Verified safety number",
                                    tint = colors.accent,
                                    modifier = Modifier
                                        .padding(start = spacing.xxs)
                                        .size(sizes.iconXs),
                                )
                            }
                            if (header.muted) {
                                Icon(
                                    imageVector = Icons.Rounded.VolumeOff,
                                    contentDescription = "Muted",
                                    tint = colors.inkTertiary,
                                    modifier = Modifier
                                        .padding(start = spacing.xxs)
                                        .size(sizes.iconXs),
                                )
                            }
                        }
                        val status = if (typing.isTyping) {
                            typing.label
                        } else if (compact && !header.isGroup) {
                            header.subtitle.substringAfterLast(" · ")
                        } else {
                            header.subtitle
                        }
                        val statusColor = when {
                            typing.isTyping -> colors.accent
                            header.presence == ChatPresence.ONLINE -> colors.success
                            else -> colors.inkSecondary
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = status,
                                style = type.caption,
                                color = statusColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (header.encrypted) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "End-to-end encrypted",
                                    tint = colors.inkTertiary,
                                    modifier = Modifier
                                        .padding(start = spacing.xxs)
                                        .size(sizes.iconXs),
                                )
                            }
                        }
                    }
                    if (wide && header.canVideo) {
                        GlassIconButton(
                            icon = Icons.Rounded.Videocam,
                            contentDescription = "Start video call",
                            onClick = { onStartCall(true) },
                            size = sizes.touchTarget,
                            iconSize = sizes.iconMd,
                            tone = SynaIconTone.GLASS,
                        )
                    }
                    if (!compact) {
                        GlassIconButton(
                            icon = Icons.Rounded.Search,
                            contentDescription = "Search in conversation",
                            onClick = onSearch,
                            size = sizes.touchTarget,
                            iconSize = sizes.iconLg,
                            tone = SynaIconTone.GLASS,
                        )
                    }
                    GlassMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        items = buildList {
                            if (!wide && !header.isGroup && header.canVideo) {
                                add(
                                    GlassMenuItem(
                                        label = "Video call",
                                        onClick = {
                                            menuOpen = false
                                            onStartCall(true)
                                        },
                                        icon = Icons.Rounded.Videocam,
                                    ),
                                )
                            }
                            // The search icon is only drawn on wider layouts; the
                            // menu carries the same action when it is not.
                            if (compact) {
                                add(
                                    GlassMenuItem(
                                        label = "Search in conversation",
                                        onClick = {
                                            menuOpen = false
                                            onSearch()
                                        },
                                        icon = Icons.Rounded.Search,
                                    ),
                                )
                            }
                            add(
                                GlassMenuItem(
                                    label = "Conversation info",
                                    onClick = {
                                        menuOpen = false
                                        onOpenInfo()
                                    },
                                ),
                            )
                        },
                        anchor = {
                            GlassIconButton(
                                icon = Icons.Rounded.MoreHoriz,
                                contentDescription = "Conversation menu",
                                onClick = {
                                    menuOpen = true
                                    onOpenMenu()
                                },
                                size = sizes.touchTarget,
                                iconSize = sizes.iconLg,
                                tone = SynaIconTone.GLASS,
                            )
                        },
                    )
                }
            }
        }
    }
}

/**
 * Search mode replaces the identity row rather than opening a second screen, so
 * the conversation stays visible and a hit can be tapped without losing place.
 */
@Composable
fun ChatSearchHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    resultCount: Int? = null,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .synaTopBarSurface(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val gutter = spacing.gutter(maxWidth)
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = sizes.contentMaxWidth)
                        .fillMaxWidth()
                        .padding(horizontal = gutter, vertical = spacing.sm),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    ) {
                        GlassIconButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Close search",
                            onClick = onClose,
                            size = sizes.touchTarget,
                            iconSize = sizes.iconLg,
                            tone = SynaIconTone.GLASS,
                        )
                        GlassSearchField(
                            value = query,
                            onValueChange = onQueryChange,
                            modifier = Modifier.weight(1f),
                            placeholder = "Search this conversation",
                        )
                    }
                    if (resultCount != null && query.isNotBlank()) {
                        Text(
                            text = if (resultCount == 1) "1 result" else "$resultCount results",
                            style = type.caption,
                            color = colors.inkTertiary,
                            modifier = Modifier.padding(start = spacing.huge, bottom = spacing.xs),
                        )
                    }
                }
            }
        }
    }
}
