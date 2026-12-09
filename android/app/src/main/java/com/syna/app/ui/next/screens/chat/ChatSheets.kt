package com.syna.app.ui.next.screens.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Reply
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassChip
import com.syna.app.ui.next.controls.GlassChipVariant
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassDialogTone
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassMenuPanel
import com.syna.app.ui.next.controls.GlassMenuItem
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.glass.synaPress
import com.syna.app.ui.next.state.chat.AttachmentTransfer
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.ChatHeaderUi
import com.syna.app.ui.next.state.chat.ChatMessageUi
import com.syna.app.ui.next.state.chat.ChatUiState
import com.syna.app.ui.next.state.chat.DeliveryState
import com.syna.app.ui.next.state.chat.MessageContent
import com.syna.app.ui.next.state.chat.formatClock
import com.syna.app.ui.next.state.chat.formatDateTime
import com.syna.app.ui.next.state.chat.previewForMessage
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

private val QuickReactions = listOf("❤️", "👍", "😂", "🔥", "😮", "🙏", "✅")

/** One plural rule for every count this sheet family prints. */
private fun countLabel(count: Int, singular: String, plural: String = singular + "s"): String =
    if (count == 1) "$count $singular" else "$count $plural"

/**
 * The long-press action surface. Reaction chips stay at the top where the
 * finger already is; destructive actions are last and rendered in the danger
 * tone. Everything below the chips is the glass menu control, not a stack of
 * default list items pretending to be a menu.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageActionsSheet(
    visible: Boolean,
    message: ChatMessageUi?,
    actions: ChatActions,
    onDismiss: () -> Unit,
    onRequestDelete: (ChatMessageUi) -> Unit = {},
    onMessageInfo: (ChatMessageUi) -> Unit = {},
) {
    var lastMessage by remember { mutableStateOf<ChatMessageUi?>(null) }
    SideEffect { if (message != null) lastMessage = message }
    val shown = message ?: lastMessage ?: return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = if (shown.outgoing) "Your message" else shown.senderName,
        description = "${formatDateTime(shown.timestampMs)} · ${deliveryLabel(shown.delivery)}",
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            QuickReactions.forEach { emoji ->
                val selected = shown.reaction(emoji)?.selfReacted == true
                GlassChip(
                    label = emoji,
                    onClick = {
                        actions.onToggleReaction(shown.id, emoji)
                        onDismiss()
                    },
                    selected = selected,
                    variant = GlassChipVariant.FILTER,
                )
            }
        }
        val items = buildList {
            add(
                GlassMenuItem(
                    label = "Reply",
                    icon = Icons.Rounded.Reply,
                    onClick = {
                        actions.onReply(shown)
                        onDismiss()
                    },
                ),
            )
            if (shown.canEdit) {
                add(
                    GlassMenuItem(
                        label = "Edit message",
                        icon = Icons.Rounded.Edit,
                        onClick = {
                            actions.onEdit(shown)
                            onDismiss()
                        },
                    ),
                )
            }
            val copyText = when (val content = shown.content) {
                is MessageContent.Text -> content.text
                is MessageContent.File -> content.fileName
                is MessageContent.Voice -> content.transcript
                is MessageContent.Image -> content.caption
                is MessageContent.Media -> content.title
            }
            if (!copyText.isNullOrBlank()) {
                add(
                    GlassMenuItem(
                        label = "Copy text",
                        icon = Icons.Rounded.ContentCopy,
                        onClick = {
                            actions.onCopy(shown)
                            onDismiss()
                        },
                    ),
                )
            }
            add(
                GlassMenuItem(
                    label = "Forward",
                    icon = Icons.AutoMirrored.Rounded.ArrowForward,
                    onClick = {
                        actions.onForward(shown)
                        onDismiss()
                    },
                ),
            )
            add(
                GlassMenuItem(
                    label = if (shown.pinned) "Unpin message" else "Pin message",
                    icon = Icons.Rounded.PushPin,
                    onClick = {
                        if (shown.pinned) {
                            actions.onUnpin(shown.id)
                        } else {
                            actions.onPin(shown)
                        }
                        onDismiss()
                    },
                ),
            )
            if (shown.content is MessageContent.File ||
                shown.content is MessageContent.Media ||
                shown.content is MessageContent.Image
            ) {
                add(
                    GlassMenuItem(
                        label = "Open attachment",
                        icon = Icons.Rounded.OpenInNew,
                        onClick = {
                            actions.onOpenAttachment(shown)
                            onDismiss()
                        },
                    ),
                )
            }
            if (shown.canDownload) {
                add(
                    GlassMenuItem(
                        label = "Download",
                        icon = Icons.Rounded.Download,
                        onClick = {
                            actions.onDownload(shown)
                            onDismiss()
                        },
                    ),
                )
            }
            add(
                GlassMenuItem(
                    label = "Message info",
                    icon = Icons.Rounded.Info,
                    onClick = {
                        onDismiss()
                        onMessageInfo(shown)
                    },
                ),
            )
            if (shown.outgoing) {
                add(
                    GlassMenuItem(
                        label = "Delete message",
                        icon = Icons.Rounded.Delete,
                        destructive = true,
                        onClick = {
                            onDismiss()
                            onRequestDelete(shown)
                        },
                    ),
                )
            }
        }
        GlassMenuPanel(
            items = items,
            onDismissRequest = onDismiss,
        )
        Text(
            text = "Reactions and actions apply immediately. Long messages are never truncated.",
            style = type.micro,
            color = colors.inkTertiary,
            modifier = Modifier.padding(start = spacing.xs, top = spacing.sm),
        )
    }
}

/**
 * Conversation details: mute, archive, burn policy, search, media and the
 * destructive escape hatches. It is a sheet, not a settings screen, because the
 * user needs to return to the conversation underneath.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatDetailsSheet(
    visible: Boolean,
    state: ChatUiState,
    actions: ChatActions,
    onDismiss: () -> Unit,
    onOpenMedia: () -> Unit = {},
    onRequestClear: () -> Unit = {},
    onRequestBlock: () -> Unit = {},
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val header = state.header
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Conversation details",
        description = header.title,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(radii.md))
                .background(colors.surfaceRaised)
                .padding(spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            com.syna.app.ui.next.controls.GlassAvatar(
                initials = header.initials,
                size = sizes.avatarLg,
                online = header.presence == com.syna.app.ui.next.state.chat.ChatPresence.ONLINE,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacing.md),
            ) {
                Text(
                    text = header.title,
                    style = type.title,
                    color = colors.ink,
                    maxLines = 2,
                )
                Text(
                    text = if (header.isGroup) {
                        "${countLabel(header.memberCount, "member")} · encrypted group"
                    } else {
                        "Direct conversation · end-to-end encrypted"
                    },
                    style = type.bodySmall,
                    color = colors.inkSecondary,
                )
            }
            if (header.verified) {
                GlassBadge(text = "Verified", tone = GlassBadgeTone.SUCCESS, ambientSheen = true, reveal = true)
            }
        }
        Spacer(Modifier.height(spacing.md))
        GlassSwitchRow(
            label = "Mute conversation",
            checked = header.muted,
            onCheckedChange = { actions.onToggleMute() },
            supporting = "Notifications stay quiet until you unmute.",
            leadingIcon = Icons.Rounded.VolumeOff,
        )
        GlassSwitchRow(
            label = "Archive conversation",
            checked = state.capabilities.isArchived,
            onCheckedChange = { actions.onToggleArchive() },
            supporting = "Archived chats stay out of the main list.",
            leadingIcon = Icons.Rounded.Archive,
        )
        GlassListRow(
            title = "Search messages",
            subtitle = "Text, captions, files and transcripts",
            leading = { RowIcon(Icons.Rounded.Search) },
            onClick = {
                onDismiss()
                actions.onSearch()
            },
        )
        GlassListRow(
            title = "Media and files",
            subtitle = "Photos, videos and documents shared here",
            leading = { RowIcon(Icons.Rounded.PhotoLibrary) },
            onClick = {
                onDismiss()
                onOpenMedia()
            },
        )
        GlassListRow(
            title = "Export conversation",
            subtitle = "Save a plain-text transcript on this device",
            leading = { RowIcon(Icons.Rounded.Download) },
            onClick = {
                onDismiss()
                actions.onExportChat()
            },
        )
        Spacer(Modifier.height(spacing.sm))
        Text(
            text = "Burn after read",
            style = type.label,
            color = colors.ink,
            modifier = Modifier.padding(horizontal = spacing.xs, vertical = spacing.xs),
        )
        Text(
            text = "New messages disappear after the recipient opens them.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(horizontal = spacing.xs),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BurnPolicyOptions.forEach { (label, value) ->
                GlassChip(
                    label = label,
                    onClick = { actions.onSetBurnAfterRead(value) },
                    selected = state.burnAfterReadMs == value,
                    variant = GlassChipVariant.FILTER,
                    role = Role.RadioButton,
                    leadingIcon = if (value > 0L) Icons.Rounded.LocalFireDepartment else null,
                )
            }
        }
        Spacer(Modifier.height(spacing.md))
        GlassListRow(
            title = "Clear conversation",
            subtitle = "Remove messages from this device only",
            leading = { RowIcon(Icons.Rounded.Delete, danger = true) },
            onClick = {
                onDismiss()
                onRequestClear()
            },
        )
        if (state.capabilities.canBlock) {
            GlassListRow(
                title = if (header.blocked) "Unblock contact" else "Block contact",
                subtitle = if (header.blocked) {
                    "Allow this contact to message you again"
                } else {
                    "Stop messages and calls from this contact"
                },
                leading = { RowIcon(Icons.Rounded.Block, danger = !header.blocked) },
                onClick = {
                    onDismiss()
                    onRequestBlock()
                },
            )
        }
    }
}

@Composable
private fun RowIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    danger: Boolean = false,
) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (danger) colors.danger else colors.inkSecondary,
        modifier = Modifier.size(sizes.listIcon),
    )
}

/**
 * Must stay within the protocol's accepted burn-after-reading values
 * (8000/30000/120000 ms); the repository rejects anything else.
 */
val BurnPolicyOptions: List<Pair<String, Long>> = listOf(
    "Off" to 0L,
    "8s" to 8_000L,
    "30s" to 30_000L,
    "2m" to 120_000L,
)

@Composable
fun PinnedMessagesSheet(
    visible: Boolean,
    messages: List<ChatMessageUi>,
    actions: ChatActions,
    onDismiss: () -> Unit,
    onJump: (ChatMessageUi) -> Unit,
) {
    var lastMessages by remember { mutableStateOf<List<ChatMessageUi>>(emptyList()) }
    SideEffect { if (visible) lastMessages = messages }
    val shownMessages = if (visible) messages else lastMessages
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Pinned messages",
        description = if (shownMessages.isEmpty()) {
            "No messages are pinned in this conversation."
        } else {
            "${countLabel(shownMessages.size, "message")} pinned in this conversation"
        },
    ) {
        if (shownMessages.isEmpty()) {
            Text(
                text = "Long-press a message and choose Pin message to keep it here.",
                style = type.body,
                color = colors.inkSecondary,
                modifier = Modifier.padding(vertical = spacing.lg),
            )
        } else {
            shownMessages.forEach { message ->
                PinnedMessageCard(
                    message = message,
                    onUnpin = { actions.onUnpin(message.id) },
                    onJump = {
                        onDismiss()
                        onJump(message)
                    },
                )
            }
        }
    }
}

@Composable
private fun PinnedMessageCard(
    message: ChatMessageUi,
    onUnpin: () -> Unit,
    onJump: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.md)
    val press = rememberSynaPressState(enabled = true)
    var focused by remember { mutableStateOf(false) }
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) {
            colors.ink.copy(alpha = 0.07f)
        } else {
            colors.surfaceRaised
        },
        animationSpec = if (reduced) tween(1) else tween(SynaMotion.StateMs),
        label = "pinned-message-press",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = spacing.sm)
            .synaPress(press)
            .clip(shape)
            .background(pressTint)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = press.interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = "Jump to pinned message",
                onClick = onJump,
            )
            .synaFocusRing(visible = focused, shape = shape)
            .semantics {
                contentDescription = buildString {
                    append(if (message.outgoing) "Your pinned message" else "Pinned message from ${message.senderName}")
                    append(" at ${formatClock(message.timestampMs)}. ")
                    append(previewForMessage(message))
                }
            }
            .padding(spacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(LocalSynaSizes.current.iconXs),
            )
            Text(
                text = if (message.outgoing) "You" else message.senderName,
                style = type.caption,
                color = colors.accent,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacing.xs),
            )
            Text(
                text = formatClock(message.timestampMs),
                style = type.micro,
                color = colors.inkTertiary,
            )
            GlassIconButtonSmall(
                icon = Icons.Rounded.PushPin,
                contentDescription = "Unpin message",
                onClick = onUnpin,
            )
        }
        Text(
            text = previewForMessage(message),
            style = type.body,
            color = colors.ink,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = spacing.xs),
        )
    }
}

@Composable
private fun GlassIconButtonSmall(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    com.syna.app.ui.next.controls.GlassIconButton(
        icon = icon,
        contentDescription = contentDescription,
        onClick = onClick,
        size = LocalSynaSizes.current.controlSmall,
        iconSize = LocalSynaSizes.current.iconSm,
        tone = com.syna.app.ui.next.controls.SynaIconTone.GLASS,
    )
}

@Composable
fun MessageInfoSheet(
    visible: Boolean,
    message: ChatMessageUi?,
    onDismiss: () -> Unit,
) {
    var lastMessage by remember { mutableStateOf<ChatMessageUi?>(null) }
    SideEffect { if (message != null) lastMessage = message }
    val shown = message ?: lastMessage ?: return
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Message info",
        description = if (shown.outgoing) "Sent by you" else "Sent by ${shown.senderName}",
    ) {
        InfoRow("Kind", shown.content.kind.name.lowercase())
        InfoRow("Sent", formatDateTime(shown.timestampMs))
        InfoRow("Delivery", deliveryLabel(shown.delivery))
        if (shown.editedAtMs != null) {
            InfoRow("Edited", formatDateTime(shown.editedAtMs))
        }
        InfoRow("Encryption", "End-to-end · MLS session")
        if (shown.reactions.isNotEmpty()) {
            InfoRow(
                "Reactions",
                shown.reactions.joinToString("  ") { "${it.emoji} ${it.count}" },
            )
        }
        if (shown.reply != null) {
            InfoRow("Reply to", shown.reply.senderName)
        }
        if (shown.burn != null) {
            InfoRow("Burn after read", "Enabled")
        }
        Text(
            text = "Message IDs are shown in support diagnostics only. They are not " +
                "shared with the relay.",
            style = type.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(top = spacing.md),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = type.bodySmall,
            color = colors.ink,
            modifier = Modifier
                .weight(1.2f)
                .padding(start = spacing.sm),
        )
    }
}

@Composable
fun DeleteMessageDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GlassDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Delete this message?",
        body = "It disappears for you immediately. Other members may keep a copy " +
            "on devices where the message was already delivered.",
        icon = Icons.Rounded.Delete,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Delete",
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.Delete,
            )
        },
    )
}

@Composable
fun ClearChatDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GlassDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Clear this conversation?",
        body = "Messages, media and drafts are removed from this device only. " +
            "This cannot be undone.",
        icon = Icons.Rounded.Delete,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Clear",
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
}

@Composable
fun BlockContactDialog(
    visible: Boolean,
    blocked: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GlassDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = if (blocked) "Unblock this contact?" else "Block this contact?",
        body = if (blocked) {
            "They can message and call you again. Existing messages stay in place."
        } else {
            "You will stop receiving messages and calls from this contact. You can " +
                "unblock them from conversation details at any time."
        },
        icon = Icons.Rounded.Block,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = if (blocked) "Unblock" else "Block",
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                variant = if (blocked) SynaButtonVariant.SECONDARY else SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
}

private fun deliveryLabel(state: DeliveryState): String = when (state) {
    DeliveryState.QUEUED -> "Queued"
    DeliveryState.SENDING -> "Sending"
    DeliveryState.SENT -> "Sent"
    DeliveryState.DELIVERED -> "Delivered"
    DeliveryState.READ -> "Read"
    DeliveryState.FAILED -> "Failed"
}
