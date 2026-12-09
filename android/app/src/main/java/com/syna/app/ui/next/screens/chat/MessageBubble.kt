package com.syna.app.ui.next.screens.chat

import android.media.MediaPlayer
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassChip
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassLinearProgress
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.SynaHaptics
import com.syna.app.ui.next.glass.SynaPressState
import com.syna.app.ui.next.glass.rememberSynaHaptics
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaReveal
import com.syna.app.ui.next.media.formatMediaSize
import com.syna.app.ui.next.media.friendlyMimeLabel
import com.syna.app.ui.next.media.rememberAttachmentFile
import com.syna.app.ui.next.media.rememberAttachmentImage
import com.syna.app.ui.next.screens.composer.VoiceWaveformBars
import com.syna.app.ui.next.state.chat.AttachmentTransfer
import com.syna.app.ui.next.state.chat.BurnUi
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.DeliveryState
import com.syna.app.ui.next.state.chat.MessageContent
import com.syna.app.ui.next.state.chat.ReactionUi
import com.syna.app.ui.next.state.chat.ReplySnippet
import com.syna.app.ui.next.state.chat.formatClock
import com.syna.app.ui.next.state.chat.formatDuration
import com.syna.app.ui.next.state.chat.formatShortCountdown
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion
import com.syna.app.ui.next.theme.tintedSurface
import java.io.File
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The message bubble kit.
 *
 * Bubbles are content, not controls: they use the reserved bubble tokens and a
 * hairline, never the glass shader. Controls inside a bubble (play, download,
 * reveal) are the real glass controls. Every type shares the same metadata row,
 * so a delivery tick cannot drift between text and attachments.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ChatMessageItem(
    message: ChatMessageUi,
    modifier: Modifier = Modifier,
    isGroup: Boolean = false,
    animateIn: Boolean = false,
    showSenderHeader: Boolean = false,
    showAvatar: Boolean = true,
    highlighted: Boolean = false,
    onLongPress: () -> Unit = {},
    onToggleReaction: (String) -> Unit = {},
    onRevealBurn: () -> Unit = {},
    onOpenAttachment: () -> Unit = {},
    onOpenMedia: () -> Unit = {},
    onDownload: () -> Unit = {},
    onRetry: () -> Unit = {},
    onCancelQueued: () -> Unit = {},
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val bubbleInteraction = remember(message.id) { MutableInteractionSource() }
    val bubblePressed by bubbleInteraction.collectIsPressedAsState()
    val bubbleScale by animateFloatAsState(
        targetValue = if (bubblePressed) 0.992f else 1f,
        animationSpec = if (reduced) snap() else tween(SynaMotion.PressMs),
        label = "bubble-press-scale",
    )
    val bubblePressTint by animateColorAsState(
        targetValue = if (bubblePressed) {
            val pressInk = if (message.outgoing) {
                colors.bubbleOutgoingInk
            } else {
                colors.bubbleIncomingInk
            }
            pressInk.copy(alpha = 0.035f)
        } else {
            colors.transparent
        },
        animationSpec = if (reduced) snap<Color>() else tween(SynaMotion.StateMs),
        label = "bubble-press-tint",
    )
    val incoming = !message.outgoing
    val showGroupAvatar = isGroup && incoming
    // Only a locked burn message has a tap action on the bubble itself. A plain
    // text or attachment bubble is content: it keeps the long-press menu but is
    // not exposed to accessibility as a button.
    val revealBurnOnTap = message.burn?.revealed == false
    val bubbleShape = RoundedCornerShape(
        topStart = radii.bubble,
        topEnd = radii.bubble,
        bottomStart = if (message.outgoing) radii.bubble else radii.bubbleTail,
        bottomEnd = if (message.outgoing) radii.bubbleTail else radii.bubble,
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .synaReveal(enabled = animateIn),
    ) {
        val avatarLane = sizes.avatarSm + spacing.sm
        val maxBubbleWidth = if (showGroupAvatar) {
            (maxWidth - avatarLane) * 0.86f
        } else {
            maxWidth * 0.84f
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
        ) {
            if (showGroupAvatar && showSenderHeader) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = spacing.xxs, bottom = spacing.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    GlassAvatar(
                        initials = message.senderInitials,
                        size = sizes.avatarSm,
                        contentDescription = message.senderName,
                    )
                    Text(
                        text = message.senderName,
                        style = type.caption,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = if (message.outgoing) {
                    Arrangement.End
                } else {
                    Arrangement.Start
                },
            ) {
                if (showGroupAvatar) {
                    if (showSenderHeader) {
                        Spacer(Modifier.width(avatarLane))
                    } else {
                        Spacer(Modifier.width(avatarLane))
                    }
                }
                Column(
                    modifier = Modifier.widthIn(max = maxBubbleWidth),
                    horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
                ) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                scaleX = bubbleScale
                                scaleY = bubbleScale
                            }
                            .clip(bubbleShape)
                            .background(
                                if (message.outgoing) {
                                    colors.bubbleOutgoing
                                } else {
                                    colors.bubbleIncoming
                                },
                            )
                            .background(bubblePressTint)
                            .border(
                                width = if (highlighted) sizes.strokeFocus else sizes.strokeHairline,
                                color = when {
                                    highlighted -> colors.accent
                                    message.outgoing -> colors.bubbleOutgoingEdge
                                    else -> colors.bubbleIncomingEdge
                                },
                                shape = bubbleShape,
                            )
                            .combinedClickable(
                                interactionSource = bubbleInteraction,
                                indication = null,
                                role = if (revealBurnOnTap) Role.Button else null,
                                onClickLabel = if (revealBurnOnTap) "Reveal message" else null,
                                onClick = {
                                    if (revealBurnOnTap) onRevealBurn()
                                },
                                onLongClick = {
                                    haptics.longPress()
                                    onLongPress()
                                },
                                onLongClickLabel = "Message actions",
                            )
                            .padding(spacing.sm),
                    ) {
                        Column {
                            MessageBody(
                                message = message,
                                outgoing = message.outgoing,
                                onRevealBurn = onRevealBurn,
                                onOpenAttachment = onOpenAttachment,
                                onOpenMedia = onOpenMedia,
                                onDownload = onDownload,
                                onRetry = onRetry,
                                onLongPress = onLongPress,
                            )
                            MessageMeta(
                                message = message,
                                alignEnd = message.outgoing,
                            )
                        }
                    }
                    if (message.reactions.isNotEmpty()) {
                        ReactionRow(
                            reactions = message.reactions,
                            onToggle = onToggleReaction,
                        )
                    }
                    if (message.outgoing && message.isPending) {
                        PendingLine(message = message, onRetry = onRetry, onCancelQueued = onCancelQueued)
                    }
                }
            }
        }
    }
}

/** Reactions are real controls: 48dp targets, glass press and the active accent. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReactionRow(
    reactions: List<ReactionUi>,
    onToggle: (String) -> Unit,
) {
    FlowRow(
        modifier = Modifier.padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        reactions.forEach { reaction ->
            GlassChip(
                label = "${reaction.emoji} ${reaction.count}",
                onClick = { onToggle(reaction.emoji) },
                selected = reaction.selfReacted,
                variant = com.syna.app.ui.next.controls.GlassChipVariant.FILTER,
            )
        }
    }
}

@Composable
private fun MessageMeta(
    message: ChatMessageUi,
    alignEnd: Boolean,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val ink = if (message.outgoing) colors.bubbleOutgoingInk else colors.bubbleIncomingInk
    val quiet = ink.copy(alpha = 0.56f)
    Row(
        modifier = Modifier.padding(top = spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
    ) {
        if (message.pinned) {
            Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = "Pinned",
                tint = quiet,
                modifier = Modifier
                    .padding(end = 2.dp)
                    .size(sizes.badgeIcon),
            )
        }
        Text(
            text = formatClock(message.timestampMs),
            style = type.micro,
            color = quiet,
            maxLines = 1,
        )
        if (message.isEdited) {
            Text(
                text = " · edited",
                style = type.micro,
                color = quiet,
                maxLines = 1,
            )
        }
        if (message.outgoing) {
            Spacer(Modifier.width(3.dp))
            DeliveryMark(message = message)
        }
    }
}

@Composable
private fun DeliveryMark(message: ChatMessageUi) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val tint by animateColorAsState(
        targetValue = when {
            message.delivery == DeliveryState.FAILED -> colors.danger
            message.delivery == DeliveryState.READ -> colors.accent
            else -> colors.bubbleOutgoingInk.copy(alpha = 0.56f)
        },
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "delivery-tint",
    )
    AnimatedContent(
        targetState = message.delivery,
        transitionSpec = {
            if (reduced) {
                fadeIn(tween(1)) togetherWith fadeOut(tween(1))
            } else {
                (
                    fadeIn(tween(SynaMotion.StateMs)) +
                        scaleIn(initialScale = 0.9f, animationSpec = tween(SynaMotion.StateMs))
                    ) togetherWith (
                    fadeOut(tween(SynaMotion.StateMs)) +
                        scaleOut(targetScale = 0.9f, animationSpec = tween(SynaMotion.StateMs))
                    )
            }
        },
        contentAlignment = Alignment.Center,
        label = "delivery-mark",
    ) { delivery ->
        val icon = when (delivery) {
            DeliveryState.QUEUED -> Icons.Rounded.Schedule
            DeliveryState.SENDING -> Icons.Rounded.AccessTime
            DeliveryState.FAILED -> Icons.Rounded.ErrorOutline
            DeliveryState.READ -> Icons.Rounded.DoneAll
            DeliveryState.DELIVERED -> Icons.Rounded.DoneAll
            DeliveryState.SENT -> Icons.Rounded.Done
        }
        val label = when (delivery) {
            DeliveryState.QUEUED -> "Queued"
            DeliveryState.SENDING -> "Sending"
            DeliveryState.FAILED -> "Not sent"
            DeliveryState.READ -> "Read"
            DeliveryState.DELIVERED -> "Delivered"
            DeliveryState.SENT -> "Sent"
        }
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(sizes.iconXs),
        )
    }
}

@Composable
private fun PendingLine(
    message: ChatMessageUi,
    onRetry: () -> Unit,
    onCancelQueued: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val sizes = LocalSynaSizes.current
    val press = rememberSynaPressState(
        enabled = message.delivery == DeliveryState.FAILED ||
            message.delivery == DeliveryState.QUEUED,
        pressHaptic = true,
    )
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) {
            colors.ink.copy(alpha = 0.06f)
        } else {
            colors.transparent
        },
        animationSpec = tween(SynaMotion.StateMs),
        label = "pending-action-press",
    )
    Row(
        modifier = Modifier.padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = when (message.delivery) {
                DeliveryState.FAILED -> Icons.Rounded.ErrorOutline
                DeliveryState.QUEUED -> Icons.Rounded.Schedule
                else -> Icons.Rounded.AccessTime
            },
            contentDescription = null,
            tint = if (message.delivery == DeliveryState.FAILED) colors.danger else colors.inkTertiary,
            modifier = Modifier.size(sizes.badgeIcon),
        )
        Text(
            text = when (message.delivery) {
                DeliveryState.FAILED -> "Not sent"
                DeliveryState.QUEUED -> "Queued"
                else -> "Sending"
            },
            style = type.micro,
            color = if (message.delivery == DeliveryState.FAILED) colors.danger else colors.inkTertiary,
            modifier = Modifier.padding(start = 3.dp),
        )
        if (message.delivery == DeliveryState.FAILED) {
            PendingAction(
                label = "Retry",
                onClickLabel = "Retry sending message",
                color = colors.danger,
                pressBackground = pressTint,
                press = press,
                onClick = onRetry,
            )
        } else if (message.delivery == DeliveryState.QUEUED) {
            PendingAction(
                label = "Cancel",
                onClickLabel = "Cancel queued message",
                color = colors.inkTertiary,
                pressBackground = pressTint,
                press = press,
                onClick = onCancelQueued,
            )
        }
    }
}

/**
 * Retry and cancel used to be 1dp-tall text links. They are real 48dp action
 * targets now, with the shared press haptic and an explicit spoken action.
 */
@Composable
private fun PendingAction(
    label: String,
    onClickLabel: String,
    color: Color,
    pressBackground: Color,
    press: SynaPressState,
    onClick: () -> Unit,
) {
    val type = LocalSynaTypography.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = sizes.touchTarget, minHeight = sizes.touchTarget)
            .clip(RoundedCornerShape(radii.xs))
            .background(pressBackground)
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = onClickLabel,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = type.micro,
            color = color,
        )
    }
}

@Composable
private fun MessageBody(
    message: ChatMessageUi,
    outgoing: Boolean,
    onRevealBurn: () -> Unit,
    onOpenAttachment: () -> Unit,
    onOpenMedia: () -> Unit,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
    onLongPress: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val haptics = rememberSynaHaptics()
    val mediaInteraction = remember(message.id) { MutableInteractionSource() }
    val mediaPressed by mediaInteraction.collectIsPressedAsState()
    val mediaScale by animateFloatAsState(
        targetValue = if (mediaPressed) 0.992f else 1f,
        animationSpec = if (reduced) snap() else tween(SynaMotion.PressMs),
        label = "bubble-media-press-scale",
    )
    val ink = if (outgoing) colors.bubbleOutgoingInk else colors.bubbleIncomingInk
    val burn = message.burn
    Column {
        message.reply?.let { reply ->
            ReplyQuote(
                reply = reply,
                outgoing = outgoing,
                modifier = Modifier.padding(bottom = spacing.xs),
            )
        }
        if (burn != null && !burn.revealed) {
            BurnLocked(
                burn = burn,
                onReveal = onRevealBurn,
            )
        } else {
            when (val content = message.content) {
                is MessageContent.Text -> Text(
                    text = content.text,
                    style = type.body,
                    color = ink,
                )

                is MessageContent.Voice -> VoiceMessageBody(
                    content = content,
                    outgoing = outgoing,
                    onDownload = onDownload,
                )

                is MessageContent.Image -> {
                    val bitmap = rememberAttachmentImage(content.blobId, content.serverId)
                    val photoLabel = content.caption?.trim()?.takeIf { it.isNotEmpty() } ?: "Photo"
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = photoLabel,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 300.dp)
                                .aspectRatio(content.aspectRatio.coerceIn(0.72f, 1.9f))
                                .graphicsLayer {
                                    scaleX = mediaScale
                                    scaleY = mediaScale
                                }
                                .clip(RoundedCornerShape(radii.sm))
                                .synaMediaClickable(
                                    interaction = mediaInteraction,
                                    haptics = haptics,
                                    onClickLabel = "Open photo",
                                    onClick = onOpenMedia,
                                    onLongClick = onLongPress,
                                ),
                        )
                    } else {
                        PhotoArtwork(
                            seed = content.seed,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .aspectRatio(content.aspectRatio.coerceIn(0.72f, 1.9f))
                                .graphicsLayer {
                                    scaleX = mediaScale
                                    scaleY = mediaScale
                                }
                                .clip(RoundedCornerShape(radii.sm))
                                .synaMediaClickable(
                                    interaction = mediaInteraction,
                                    haptics = haptics,
                                    onClickLabel = if (content.blobId != null) {
                                        "Download photo"
                                    } else {
                                        "Open photo"
                                    },
                                    contentDescription = photoLabel,
                                    onClick = onOpenMedia,
                                    onLongClick = onLongPress,
                                ),
                            overlay = {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = Icons.Rounded.Image,
                                        contentDescription = null,
                                        tint = colors.ink.copy(alpha = 0.72f),
                                        modifier = Modifier.size(sizes.iconLg),
                                    )
                                    if (content.blobId != null) {
                                        Text(
                                            text = "Tap to download",
                                            style = type.micro,
                                            color = colors.ink.copy(alpha = 0.72f),
                                            modifier = Modifier.padding(top = spacing.xxs),
                                        )
                                    }
                                }
                            },
                        )
                    }
                    if (!content.caption.isNullOrBlank()) {
                        Text(
                            text = content.caption,
                            style = type.body,
                            color = ink,
                            modifier = Modifier.padding(top = spacing.xs),
                        )
                    }
                }

                is MessageContent.Media -> {
                    Box {
                        PhotoArtwork(
                            seed = content.seed,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .aspectRatio(16f / 9f)
                                .graphicsLayer {
                                    scaleX = mediaScale
                                    scaleY = mediaScale
                                }
                                .clip(RoundedCornerShape(radii.sm))
                                .synaMediaClickable(
                                    interaction = mediaInteraction,
                                    haptics = haptics,
                                    onClickLabel = "Open video",
                                    contentDescription = "Video, ${formatDuration(content.durationMs)}",
                                    onClick = onOpenMedia,
                                    onLongClick = onLongPress,
                                ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(sizes.fab)
                                    .clip(CircleShape)
                                    .background(colors.scrim.copy(alpha = 0.62f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = colors.onScrim,
                                    modifier = Modifier.size(sizes.iconLg),
                                )
                            }
                        }
                        GlassBadge(
                            text = formatDuration(content.durationMs),
                            tone = GlassBadgeTone.NEUTRAL,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(spacing.xs),
                        )
                    }
                    if (!content.caption.isNullOrBlank()) {
                        Text(
                            text = content.caption,
                            style = type.body,
                            color = ink,
                            modifier = Modifier.padding(top = spacing.xs),
                        )
                    }
                }

                is MessageContent.File -> FileMessageBody(
                    content = content,
                    message = message,
                    outgoing = outgoing,
                    onOpen = onOpenAttachment,
                    onDownload = onDownload,
                    onRetry = onRetry,
                )
            }
        }
        if (burn != null && burn.revealed) {
            BurnBadge(burn = burn, outgoing = outgoing)
        }
    }
}

@Composable
private fun ReplyQuote(
    reply: ReplySnippet,
    outgoing: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val ink = if (outgoing) colors.bubbleOutgoingInk else colors.bubbleIncomingInk
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.xs))
            .background(ink.copy(alpha = 0.08f))
            .padding(horizontal = spacing.sm, vertical = spacing.xs),
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .heightIn(min = 18.dp)
                .clip(CircleShape)
                .background(colors.accent),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.xs),
        ) {
            Text(
                text = reply.senderName,
                style = type.caption,
                color = colors.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = reply.preview,
                style = type.bodySmall,
                color = ink.copy(alpha = 0.82f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BurnLocked(
    burn: BurnUi,
    onReveal: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.sm))
            .background(colors.warning.copy(alpha = 0.10f))
            .padding(spacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.LocalFireDepartment,
                contentDescription = null,
                tint = colors.warning,
                modifier = Modifier.size(LocalSynaSizes.current.iconMd),
            )
            Text(
                text = "Burn after read",
                style = type.label,
                color = colors.warning,
                modifier = Modifier.padding(start = spacing.xs),
            )
        }
        Text(
            text = burn.remainingMs?.let { "Disappears ${formatShortCountdown(it)} after you reveal it." }
                ?: "This message disappears after it is read.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = spacing.xxs),
        )
        GlassButton(
            text = "Reveal once",
            onClick = onReveal,
            variant = SynaButtonVariant.TONAL,
            size = SynaButtonSize.SMALL,
            leadingIcon = Icons.Rounded.LocalFireDepartment,
            modifier = Modifier.padding(top = spacing.sm),
        )
    }
}

@Composable
private fun BurnBadge(
    burn: BurnUi,
    outgoing: Boolean,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val reduced = LocalSynaReducedMotion.current
    val ink = if (outgoing) colors.bubbleOutgoingInk else colors.bubbleIncomingInk
    val expiresAt = burn.expiresAtMs
    var nowMs by remember(expiresAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(expiresAt) {
        if (expiresAt == null) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            if (nowMs >= expiresAt) break
            delay(1_000)
        }
    }
    val remaining = when {
        burn.remainingMs != null -> burn.remainingMs
        expiresAt != null -> (expiresAt - nowMs).coerceAtLeast(0L)
        else -> burn.afterReadMs
    }
    val fraction = if (burn.afterReadMs > 0L) {
        (remaining.toFloat() / burn.afterReadMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val urgent = remaining in 1L..3_000L
    // The ring breathes only while a message is about to disappear. Reduced
    // motion keeps the urgent warning colour but snaps the scale to rest.
    val pulse by animateFloatAsState(
        targetValue = if (urgent && !reduced) 1.04f else 1f,
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "burn-ring-pulse",
    )
    val ringColor = if (urgent) colors.warning else colors.accent
    Row(
        modifier = Modifier.padding(top = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(
            modifier = Modifier
                .size(LocalSynaSizes.current.badgeIcon)
                .graphicsLayer {
                    scaleX = pulse
                    scaleY = pulse
                },
        ) {
            val stroke = 1.4.dp.toPx()
            drawCircle(
                color = ringColor.copy(alpha = 0.22f),
                radius = size.minDimension / 2f - stroke / 2f,
                style = Stroke(width = stroke),
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = 360f * fraction,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Text(
            text = when {
                remaining <= 0L -> "Hiding…"
                burn.remainingMs != null || expiresAt != null ->
                    "Hides in ${formatShortCountdown(remaining)}"
                else -> "Burn after read"
            },
            style = type.micro,
            color = if (colors.isDark) colors.warning else ink.copy(alpha = 0.72f),
            modifier = Modifier.padding(start = 3.dp),
        )
    }
}

@Composable
private fun VoiceMessageBody(
    content: MessageContent.Voice,
    outgoing: Boolean,
    onDownload: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val ink = if (outgoing) colors.bubbleOutgoingInk else colors.bubbleIncomingInk
    val file: File? = rememberAttachmentFile(content.blobId, content.serverId)
    var playing by remember(content.durationMs, file?.absolutePath) { mutableStateOf(false) }
    var positionMs by remember(content.durationMs, file?.absolutePath) { mutableLongStateOf(0L) }
    var player by remember(file?.absolutePath) { mutableStateOf<MediaPlayer?>(null) }

    fun releasePlayer() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        playing = false
        positionMs = 0L
    }

    DisposableEffect(file?.absolutePath) {
        onDispose { releasePlayer() }
    }

    LaunchedEffect(playing, player) {
        val active = player ?: return@LaunchedEffect
        while (playing) {
            positionMs = runCatching { active.currentPosition.toLong() }
                .getOrDefault(positionMs)
                .coerceAtMost(content.durationMs)
            if (runCatching { active.isPlaying }.getOrDefault(false).not()) {
                if (positionMs >= content.durationMs) {
                    playing = false
                    positionMs = 0L
                    runCatching { active.seekTo(0) }
                }
            }
            delay(100)
        }
    }

    fun toggle() {
        val path = file ?: run {
            onDownload()
            return
        }
        if (playing) {
            runCatching { player?.pause() }
            playing = false
            return
        }
        if (player == null) {
            player = runCatching {
                MediaPlayer().apply {
                    setDataSource(path.absolutePath)
                    prepare()
                    setOnCompletionListener {
                        playing = false
                        positionMs = 0L
                    }
                }
            }.getOrNull()
        }
        val active = player ?: run {
            onDownload()
            return
        }
        if (positionMs >= content.durationMs) {
            runCatching { active.seekTo(0) }
            positionMs = 0L
        }
        runCatching { active.start() }
        playing = true
    }

    val playState = when {
        file == null -> 0
        playing -> 2
        else -> 1
    }
    Column(modifier = Modifier.widthIn(min = 196.dp, max = 288.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedContent(
                targetState = playState,
                modifier = Modifier.size(sizes.controlSmall),
                transitionSpec = {
                    (
                        fadeIn(tween(SynaMotion.StateMs)) +
                            scaleIn(initialScale = 0.9f, animationSpec = tween(SynaMotion.StateMs))
                        ) togetherWith (
                        fadeOut(tween(SynaMotion.StateMs)) +
                            scaleOut(targetScale = 0.9f, animationSpec = tween(SynaMotion.StateMs))
                        )
                },
                contentAlignment = Alignment.Center,
                label = "voice-play-state",
            ) { state ->
                GlassIconButton(
                    icon = when (state) {
                        0 -> Icons.Rounded.Mic
                        2 -> Icons.Rounded.Pause
                        else -> Icons.Rounded.PlayArrow
                    },
                    contentDescription = when (state) {
                        0 -> "Download voice message"
                        2 -> "Pause voice message"
                        else -> "Play voice message"
                    },
                    onClick = { toggle() },
                    size = sizes.controlSmall,
                    iconSize = sizes.iconMd,
                    tone = SynaIconTone.GLASS,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                VoiceWaveformBars(
                    amplitudes = content.waveform,
                    progress = if (content.durationMs == 0L) 0f else {
                        (positionMs.toFloat() / content.durationMs.toFloat()).coerceIn(0f, 1f)
                    },
                    animate = playing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp),
                    activeColor = colors.accent,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (file == null) "Voice · tap to download" else formatDuration(positionMs),
                        style = type.micro,
                        color = ink.copy(alpha = 0.64f),
                    )
                    Text(
                        text = formatDuration(content.durationMs),
                        style = type.micro,
                        color = ink.copy(alpha = 0.64f),
                    )
                }
            }
        }
        if (!content.transcript.isNullOrBlank()) {
            Text(
                text = content.transcript,
                style = type.bodySmall,
                color = ink.copy(alpha = 0.84f),
                modifier = Modifier
                    .padding(top = spacing.xs)
                    .clip(RoundedCornerShape(radii.xs))
                    .background(ink.copy(alpha = 0.06f))
                    .padding(horizontal = spacing.xs, vertical = spacing.xxs),
            )
        }
    }
}

@Composable
private fun FileMessageBody(
    content: MessageContent.File,
    message: ChatMessageUi,
    outgoing: Boolean,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val context = LocalContext.current
    val ink = if (outgoing) colors.bubbleOutgoingInk else colors.bubbleIncomingInk
    Column(modifier = Modifier.widthIn(min = 200.dp, max = 300.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(sizes.avatarMd)
                    .clip(RoundedCornerShape(radii.xs))
                    .background(ink.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
                    contentDescription = null,
                    tint = ink,
                    modifier = Modifier.size(sizes.iconMd),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacing.sm),
            ) {
                Text(
                    text = content.fileName,
                    style = type.label,
                    color = ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${formatMediaSize(context, content.bytes)} · ${mimeLabel(content.mime)}",
                    style = type.micro,
                    color = ink.copy(alpha = 0.62f),
                    maxLines = 1,
                )
            }
        }
        if (!content.caption.isNullOrBlank()) {
            Text(
                text = content.caption,
                style = type.bodySmall,
                color = ink.copy(alpha = 0.84f),
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        when (message.transfer) {
            AttachmentTransfer.DOWNLOADING -> {
                GlassLinearProgress(
                    progress = message.transferProgress,
                    modifier = Modifier.padding(top = spacing.sm),
                    height = 4.dp,
                    contentDescription = "Downloading ${content.fileName}",
                )
                Text(
                    text = "Downloading · ${(message.transferProgress * 100).toInt()}%",
                    style = type.micro,
                    color = ink.copy(alpha = 0.62f),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            AttachmentTransfer.FAILED -> {
                Text(
                    text = "Download failed",
                    style = type.micro,
                    color = colors.danger,
                    modifier = Modifier.padding(top = spacing.xs),
                )
                GlassButton(
                    text = "Try again",
                    onClick = onRetry,
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.Refresh,
                    modifier = Modifier.padding(top = spacing.xs),
                )
            }

            AttachmentTransfer.READY -> GlassButton(
                text = "Open",
                onClick = onOpen,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.SMALL,
                leadingIcon = Icons.Rounded.OpenInNew,
                modifier = Modifier.padding(top = spacing.sm),
            )

            AttachmentTransfer.NONE -> GlassButton(
                text = "Download",
                onClick = onDownload,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.SMALL,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
    }
}

internal fun mimeLabel(mime: String): String = friendlyMimeLabel(mime)

/**
 * Media inside a bubble is one action node: tap opens it, long press still
 * reaches the bubble action menu. The press grows in immediately and settles
 * over [SynaMotion.PressMs], and only the completed action buzzes.
 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.synaMediaClickable(
    interaction: MutableInteractionSource,
    haptics: SynaHaptics,
    onClickLabel: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    contentDescription: String? = null,
): Modifier = combinedClickable(
    interactionSource = interaction,
    indication = null,
    role = Role.Button,
    onClickLabel = onClickLabel,
    onLongClickLabel = "Message actions",
    onClick = {
        haptics.tap()
        onClick()
    },
    onLongClick = {
        haptics.longPress()
        onLongClick()
    },
).semantics {
    if (contentDescription != null) this.contentDescription = contentDescription
}

/**
 * A photo stand-in painted from the active theme. This is content art, not a
 * glass panel: it uses the accent stops and a deterministic seed so every
 * preview and every screenshot shows the same composition. Real photos replace
 * this node one-for-one in milestone 4.
 */
@Composable
fun PhotoArtwork(
    seed: Int,
    modifier: Modifier = Modifier,
    overlay: (@Composable () -> Unit)? = null,
) {
    val colors = LocalSynaColors.current
    val radii = LocalSynaRadii.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radii.sm))
            .background(colors.surfaceRaised),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stops = colors.accentStops.ifEmpty { listOf(colors.accent, colors.onlineEnd) }
            val base = Brush.linearGradient(
                colors = listOf(
                    colors.tintedSurface(0.22f),
                    colors.surfaceSunken,
                    colors.surfaceRaised,
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height),
            )
            drawRect(brush = base)
            val phase = (seed % 7) / 7f * (2f * PI.toFloat())
            repeat(5) { index ->
                val fraction = (index + 1) / 6f
                val center = Offset(
                    x = size.width * (0.16f + fraction * 0.70f + 0.05f * cos(phase + index)),
                    y = size.height * (0.20f + fraction * 0.58f + 0.06f * sin(phase + index)),
                )
                drawCircle(
                    color = stops[index % stops.size].copy(alpha = 0.12f + 0.05f * index),
                    radius = size.minDimension * (0.22f + 0.06f * index),
                    center = center,
                )
            }
            drawGlowLine(
                color = colors.specularSoft,
                y = size.height * 0.24f,
                width = size.width,
            )
            drawGlowLine(
                color = stops.first().copy(alpha = 0.34f),
                y = size.height * 0.78f,
                width = size.width,
            )
        }
        overlay?.invoke()
    }
}

private fun DrawScope.drawGlowLine(color: Color, y: Float, width: Float) {
    drawRect(
        color = color,
        topLeft = Offset(width * 0.08f, y),
        size = androidx.compose.ui.geometry.Size(width * 0.84f, 1.4f),
    )
}
