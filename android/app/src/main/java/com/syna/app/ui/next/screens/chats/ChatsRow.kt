package com.syna.app.ui.next.screens.chats

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PushPin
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.media.rememberAvatarImage
import com.syna.app.ui.next.controls.GlassCount
import com.syna.app.ui.next.controls.GlassDivider
import com.syna.app.ui.next.controls.GlassUnreadCount
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.state.home.ChatKind
import com.syna.app.ui.next.state.home.ChatSummary
import com.syna.app.ui.next.state.home.Presence
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * One conversation row.
 *
 * The row is plain content, not glass: glass belongs to the controls that open
 * and manipulate it. The whole row is a 48dp+ target, long press opens the
 * action sheet, and the spoken label contains every state the visual row shows
 * as an icon or a colour.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatRow(
    chat: ChatSummary,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val largeText = LocalDensity.current.fontScale >= 1.45f
    val haptics = rememberSynaHaptics()
    val interaction = remember(chat.id) { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(radii.md)
    // The visual row is one button. State (pin/mute/unread/archived) is spoken
    // as a state description, while the content description carries the
    // conversation itself, so nothing is announced twice.
    val spokenSummary = remember(chat) {
        buildString {
            append(chat.title)
            if (chat.isGroup) {
                append(", group, ").append(pluralize(chat.memberCount, "member"))
            } else if (chat.presence.label.isNotBlank()) {
                append(", ").append(chat.presence.label.lowercase())
            }
            append(". Last message ")
            if (chat.lastSenderName != null && chat.isGroup) {
                append("from ").append(chat.lastSenderName).append(": ")
            }
            append(chat.preview)
            append(". ").append(chat.timeLabel)
        }
    }
    val spokenState = remember(chat) {
        buildList {
            if (chat.pinned) add("Pinned")
            if (chat.muted) add("Muted")
            if (chat.hasUnread) add(pluralize(chat.unreadCount, "unread message"))
            if (chat.archived) add("Archived")
        }.joinToString(", ")
    }
    val markEnter = if (reduced) {
        fadeIn(snap()) + scaleIn(initialScale = 1f, animationSpec = snap())
    } else {
        fadeIn(tween(SynaMotion.StateMs)) +
            scaleIn(initialScale = 0.8f, animationSpec = tween(SynaMotion.StateMs))
    }
    val markExit = if (reduced) {
        fadeOut(snap()) + scaleOut(targetScale = 1f, animationSpec = snap())
    } else {
        fadeOut(tween(SynaMotion.StateMs)) +
            scaleOut(targetScale = 0.8f, animationSpec = tween(SynaMotion.StateMs))
    }
    val pressTint by animateColorAsState(
        targetValue = when {
            pressed -> colors.ink.copy(alpha = 0.035f)
            chat.pinned -> colors.accent.copy(alpha = 0.025f)
            else -> colors.transparent
        },
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "chat-row-press",
    )
    val titleColor by animateColorAsState(
        targetValue = if (chat.muted) colors.inkSecondary else colors.ink,
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "chat-title-color",
    )
    val previewColor by animateColorAsState(
        targetValue = when {
            chat.draft -> colors.accent
            chat.muted -> colors.inkTertiary
            chat.hasUnread -> colors.inkSecondary
            else -> colors.inkTertiary
        },
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "chat-preview-color",
    )
    val timeColor by animateColorAsState(
        targetValue = if (chat.hasUnread) colors.accent else colors.inkTertiary,
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "chat-time-color",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.995f else 1f,
        animationSpec = if (reduced) snap() else tween(SynaMotion.PressMs),
        label = "chat-row-press-scale",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .background(pressTint)
                .onFocusChanged { focused = it.isFocused }
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = "Open conversation",
                    onLongClickLabel = "Conversation actions",
                    onLongClick = {
                        haptics.longPress()
                        onLongClick()
                    },
                    onClick = {
                        haptics.tap()
                        onClick()
                    },
                )
                .synaFocusRing(visible = focused, shape = shape)
                .semantics {
                    contentDescription = spokenSummary
                    if (spokenState.isNotEmpty()) stateDescription = spokenState
                }
                .defaultMinSize(minHeight = sizes.listRowMinHeight)
                .padding(vertical = spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            GlassAvatar(
                initials = chat.initials,
                size = sizes.avatarMd,
                online = chat.kind == ChatKind.DIRECT &&
                    chat.presence == Presence.ONLINE,
                image = rememberAvatarImage(chat.avatarPath),
                contentDescription = null,
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    Text(
                        text = chat.title,
                        style = type.label,
                        color = titleColor,
                        maxLines = if (largeText) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedVisibility(
                        visible = chat.pinned,
                        enter = markEnter,
                        exit = markExit,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    AnimatedVisibility(
                        visible = chat.muted,
                        enter = markEnter,
                        exit = markExit,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.VolumeOff,
                            contentDescription = null,
                            tint = colors.inkTertiary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    AnimatedContent(
                        targetState = Triple(chat.draft, chat.typing, chat.preview),
                        modifier = Modifier.fillMaxWidth(),
                        transitionSpec = {
                            if (reduced) {
                                fadeIn(snap()) togetherWith fadeOut(snap())
                            } else {
                                fadeIn(tween(SynaMotion.StateMs)) togetherWith
                                    fadeOut(tween(SynaMotion.StateMs))
                            }
                        },
                        label = "chat-preview",
                    ) { previewState ->
                        val (draft, typing, preview) = previewState
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        ) {
                            if (draft) {
                                Text(
                                    text = "Draft",
                                    style = type.caption,
                                    color = colors.accent,
                                    maxLines = 1,
                                )
                            }
                            if (typing) {
                                Text(
                                    text = "typing…",
                                    style = type.bodySmall,
                                    color = colors.accent,
                                    maxLines = 1,
                                )
                            } else {
                                Text(
                                    text = preview,
                                    style = type.bodySmall,
                                    color = previewColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = chat.timeLabel,
                    style = type.caption,
                    color = timeColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                GlassUnreadCount(
                    count = if (chat.hasUnread) chat.unreadCount else 0,
                    modifier = Modifier.padding(top = spacing.xs),
                )
                AnimatedVisibility(
                    visible = !chat.hasUnread && chat.muted,
                    enter = if (reduced) fadeIn(snap()) else fadeIn(tween(SynaMotion.StateMs)),
                    exit = if (reduced) fadeOut(snap()) else fadeOut(tween(SynaMotion.StateMs)),
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = spacing.xs)
                            .size(sizes.badgeDot)
                            .clip(RoundedCornerShape(radii.pill))
                            .background(colors.inkTertiary.copy(alpha = 0.45f)),
                    )
                }
            }
        }
        if (showDivider) {
            GlassDivider(
                insetStart = sizes.avatarMd + sizes.avatarRingGap * 2f + spacing.md,
            )
        }
    }
}

/**
 * The archived disclosure. It is a plain row with a 48dp target; the count and
 * chevron never compete with the conversation rows above it.
 */
@Composable
fun ArchivedChatRow(
    count: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressTint by animateColorAsState(
        targetValue = if (pressed && count > 0) {
            colors.ink.copy(alpha = 0.035f)
        } else {
            colors.transparent
        },
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "archived-press-tint",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && count > 0) 0.995f else 1f,
        animationSpec = if (reduced) snap() else tween(SynaMotion.PressMs),
        label = "archived-press-scale",
    )
    val titleColor by animateColorAsState(
        targetValue = if (count > 0) colors.ink else colors.inkTertiary,
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "archived-title-color",
    )
    val leadingTint by animateColorAsState(
        targetValue = if (count > 0) colors.inkSecondary else colors.inkTertiary,
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "archived-leading-color",
    )
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(radii.md)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(shape)
            .background(pressTint)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = count > 0,
                role = Role.Button,
                onClickLabel = if (expanded) "Hide archived conversations" else "Show archived conversations",
                onClick = {
                    haptics.tap()
                    onClick()
                },
            )
            .synaFocusRing(visible = focused && count > 0, shape = shape)
            .semantics {
                if (count > 0) {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
            }
            .defaultMinSize(minHeight = sizes.touchTarget)
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        // Match the avatar slot exactly (disc plus its ring) so the disclosure
        // text lines up with the conversation titles above it.
        Box(
            modifier = Modifier.size(sizes.avatarMd + sizes.avatarRingGap * 2f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Archive,
                contentDescription = null,
                tint = leadingTint,
                modifier = Modifier.size(sizes.iconSm),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Archived",
                style = type.label,
                color = titleColor,
            )
            Text(
                text = if (count == 0) {
                    "Nothing archived"
                } else {
                    pluralize(count, "saved conversation")
                },
                style = type.bodySmall,
                color = colors.inkTertiary,
            )
        }
        if (count > 0) {
            GlassCount(count = count)
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(sizes.iconSm),
            )
        }
    }
}
