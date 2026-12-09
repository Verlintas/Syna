package com.syna.app.ui.next.screens.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.glass.synaRim
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.ChatSystemEventUi
import com.syna.app.ui.next.state.chat.ChatTimelineItem
import com.syna.app.ui.next.state.chat.PinnedBannerUi
import com.syna.app.ui.next.state.chat.SystemEventKind
import com.syna.app.ui.next.state.chat.TypingUi
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * The conversation timeline.
 *
 * Day separators, unread marks and group events are all the same list, so the
 * scroll position and the "jump to latest" affordance have one source of truth.
 * A long message is allowed to grow; nothing here uses a fixed bubble height.
 */
@Composable
fun ChatTimeline(
    items: List<ChatTimelineItem>,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    isGroup: Boolean = false,
    typing: TypingUi = TypingUi(),
    highlightedMessageId: String? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = LocalSynaSpacing.current.md),
    onLongPressMessage: (ChatMessageUi) -> Unit = {},
    onToggleReaction: (ChatMessageUi, String) -> Unit = { _, _ -> },
    onRevealBurn: (ChatMessageUi) -> Unit = {},
    onOpenAttachment: (ChatMessageUi) -> Unit = {},
    onOpenMedia: (ChatMessageUi) -> Unit = {},
    onDownload: (ChatMessageUi) -> Unit = {},
    onRetry: (ChatMessageUi) -> Unit = {},
    onCancelQueued: (ChatMessageUi) -> Unit = {},
) {
    val spacing = LocalSynaSpacing.current
    val reducedMotion = LocalSynaReducedMotion.current
    val lastMessageKey = remember(items) {
        items.lastOrNull { it is ChatTimelineItem.Message }?.key
    }
    val senderHeaders = remember(items, isGroup) {
        buildMap {
            var previousSender: String? = null
            items.forEach { item ->
                if (item is ChatTimelineItem.Message) {
                    val message = item.message
                    put(
                        message.id,
                        isGroup && !message.outgoing &&
                            previousSender != message.senderId,
                    )
                    previousSender = message.senderId
                } else if (item is ChatTimelineItem.Day) {
                    previousSender = null
                }
            }
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth().fillMaxHeight(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(spacing.xxs, Alignment.Bottom),
    ) {
        items(items = items, key = { it.key }) { item ->
            when (item) {
                is ChatTimelineItem.Day -> DaySeparator(label = item.label)
                ChatTimelineItem.Unread -> UnreadSeparator()
                is ChatTimelineItem.System -> SystemEventRow(event = item.event)
                is ChatTimelineItem.Message -> ChatMessageItem(
                    message = item.message,
                    // Placement fades/slides over the shared state duration;
                    // reduced motion removes the placement animation entirely so
                    // a reorder snaps to its final position.
                    modifier = Modifier.animateItem(
                        fadeInSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                        placementSpec = if (reducedMotion) null else tween(SynaMotion.StateMs),
                        fadeOutSpec = if (reducedMotion) {
                            snap()
                        } else {
                            tween(SynaMotion.StateMs)
                        },
                    ),
                    isGroup = isGroup,
                    animateIn = item.key == lastMessageKey,
                    showSenderHeader = senderHeaders[item.message.id] == true,
                    highlighted = item.message.id == highlightedMessageId,
                    onLongPress = { onLongPressMessage(item.message) },
                    onToggleReaction = { emoji -> onToggleReaction(item.message, emoji) },
                    onRevealBurn = { onRevealBurn(item.message) },
                    onOpenAttachment = { onOpenAttachment(item.message) },
                    onOpenMedia = { onOpenMedia(item.message) },
                    onDownload = { onDownload(item.message) },
                    onRetry = { onRetry(item.message) },
                    onCancelQueued = { onCancelQueued(item.message) },
                )
            }
        }
        if (typing.isTyping) {
            item(key = "typing-indicator") {
                TypingIndicator(label = typing.label)
            }
        }
        item(key = "timeline-end-space") {
            Spacer(Modifier.height(spacing.sm))
        }
    }
}

@Composable
fun DaySeparator(
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = spacing.sm),
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(radii.pill))
                .background(colors.surfaceRaised)
                .padding(horizontal = spacing.md, vertical = 3.dp),
        ) {
            Text(
                text = label,
                style = type.caption,
                color = colors.inkSecondary,
            )
        }
    }
}

@Composable
fun UnreadSeparator(modifier: Modifier = Modifier) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(colors.accent.copy(alpha = 0.55f)),
        )
        Text(
            text = "Unread",
            style = type.caption,
            color = colors.accent,
            modifier = Modifier.padding(horizontal = spacing.sm),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(colors.accent.copy(alpha = 0.55f)),
        )
    }
}

@Composable
fun SystemEventRow(
    event: ChatSystemEventUi,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    val (icon, text) = systemEventIconAndText(event)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md, vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(colors.surfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.inkTertiary,
                modifier = Modifier.size(sizes.badgeIcon),
            )
        }
        Text(
            text = text,
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(start = spacing.xs),
            maxLines = 3,
        )
    }
}

private fun systemEventIconAndText(event: ChatSystemEventUi): Pair<ImageVector, String> {
    val actor = event.actorName
    val target = event.targetName.orEmpty()
    return when (event.kind) {
        SystemEventKind.CREATED -> Icons.Rounded.Group to "$actor created the group"
        SystemEventKind.JOINED -> Icons.Rounded.PersonAdd to "$actor joined"
        SystemEventKind.LEFT -> Icons.Rounded.PersonRemove to "$actor left"
        SystemEventKind.ADDED -> Icons.Rounded.PersonAdd to "$actor added $target"
        SystemEventKind.REMOVED -> Icons.Rounded.PersonRemove to "$actor removed $target"
        SystemEventKind.NAME_CHANGED ->
            Icons.Rounded.Edit to "$actor changed the group name"

        SystemEventKind.ROLE_CHANGED -> Icons.Rounded.Shield to
            "$actor made $target ${event.detail ?: "an admin"}"

        SystemEventKind.OWNER_CHANGED -> Icons.Rounded.Security to
            "$actor transferred ownership to $target"

        SystemEventKind.SECURITY -> Icons.Rounded.Security to
            (event.detail ?: "Security settings changed")

        SystemEventKind.PINNED -> Icons.Rounded.PushPin to
            "$actor pinned ${event.detail ?: "a message"}"

        SystemEventKind.INVITE -> Icons.Rounded.Info to
            "$actor ${event.detail ?: "created an invite"}"
    }
}

/** A pinned message is a control surface, so it carries the glass material. */
@Composable
fun PinnedBanner(
    pinned: PinnedBannerUi,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(enabled = true)
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) {
            colors.ink.copy(alpha = 0.035f)
        } else {
            colors.transparent
        },
        animationSpec = if (reduced) snap() else tween(SynaMotion.StateMs),
        label = "pinned-press-tint",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md, vertical = spacing.xs)
            .defaultMinSize(minHeight = sizes.touchTarget)
            .synaGlass(shape = shape, tint = colors.glassFill, elevation = 4.dp)
            .synaRim(shape = shape, glow = { press.glow.value })
            .clip(shape)
            .background(pressTint)
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = "Open pinned message",
                onClick = onOpen,
            )
            .padding(horizontal = spacing.md, vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.PushPin,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(sizes.iconSm),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = spacing.sm),
        ) {
            Text(
                text = "Pinned by ${pinned.pinnedBy ?: pinned.senderName}",
                style = type.caption,
                color = colors.accent,
                maxLines = 1,
            )
            Text(
                text = "${pinned.senderName}: ${pinned.preview}",
                style = type.bodySmall,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (pinned.pinnedCount > 1) {
            Text(
                text = "${pinned.pinnedCount}",
                style = type.caption,
                color = colors.inkSecondary,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.surfaceRaised)
                    .padding(horizontal = spacing.sm, vertical = 3.dp),
            )
        }
    }
}

/**
 * Typing is a small, local animation. It is an approved continuous state
 * indicator (the only place besides recording and the waveform where a loop is
 * allowed); there is no decorative loop elsewhere on the timeline. Under reduced
 * motion the dots freeze at their static mid-frame and the text label still
 * carries the whole meaning.
 */
@Composable
fun TypingIndicator(
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val phase: Float = if (reduced) {
        0.5f
    } else {
        val transition = rememberInfiniteTransition(label = "syna-typing")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1_200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syna-typing-phase",
        )
        animated
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(radii.bubble))
                .background(colors.bubbleIncoming)
                .padding(horizontal = spacing.md, vertical = spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { index ->
                val local = if (reduced) 0.5f else {
                    val wave = (phase + index / 3f) % 1f
                    val triangle = 1f - kotlin.math.abs(wave * 2f - 1f)
                    0.34f + triangle * 0.66f
                }
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(colors.inkSecondary.copy(alpha = local)),
                )
            }
        }
        Text(
            text = label,
            style = type.micro,
            color = colors.inkTertiary,
            modifier = Modifier.padding(start = spacing.xs),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The only floating element over a conversation; it appears when scrolled up. */
@Composable
fun JumpToLatestButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unreadCount: Int = 0,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(
            icon = Icons.Rounded.ArrowDownward,
            contentDescription = "Jump to latest message",
            onClick = onClick,
            size = sizes.controlSmall,
            iconSize = sizes.iconMd,
            tone = SynaIconTone.GLASS,
            showDot = unreadCount > 0,
        )
        if (unreadCount > 0) {
            Text(
                text = if (unreadCount > 99) "99+" else "$unreadCount",
                style = LocalSynaTypography.current.caption,
                color = colors.onAccent,
                modifier = Modifier
                    .padding(start = spacing.xs)
                    .clip(CircleShape)
                    .background(colors.accent)
                    .padding(horizontal = spacing.sm, vertical = 2.dp),
            )
        }
    }
}
