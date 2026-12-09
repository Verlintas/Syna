package com.syna.app.ui.next.screens.chats

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassDialogTone
import com.syna.app.ui.next.controls.GlassDivider
import com.syna.app.ui.next.controls.GlassListRow
import com.syna.app.ui.next.controls.GlassSettingsRow
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.state.home.ChatRowAction
import com.syna.app.ui.next.state.home.ChatSummary
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/** One plural rule for counts printed in this sheet family. */
private fun countLabel(count: Int, singular: String, plural: String = singular + "s"): String =
    if (count == 1) "$count $singular" else "$count $plural"

/**
 * The new-conversation sheet.
 *
 * A contact search, a group and a new contact are the three creation paths,
 * followed by recent conversations. It is the same sheet from the header
 * overflow and the compose control, so there is no second "new chat" surface to
 * drift.
 */
@Composable
fun NewConversationSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    recentChats: List<ChatSummary>,
    onNewChat: () -> Unit,
    onNewGroup: () -> Unit,
    onAddContact: () -> Unit,
    onOpenChat: (String) -> Unit,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    val type = LocalSynaTypography.current
    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "New conversation",
        description = "Find a contact to message, gather a group, or add someone new.",
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
            )
        },
    ) {
        GlassSettingsRow(
            icon = Icons.Rounded.AddComment,
            title = "Find contacts",
            subtitle = "Open Contacts and choose someone to message.",
            onClick = {
                onNewChat()
                onDismiss()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.GroupAdd,
            title = "New group",
            subtitle = "Give a conversation a name and invite people.",
            onClick = {
                onNewGroup()
                onDismiss()
            },
        )
        GlassSettingsRow(
            icon = Icons.Rounded.PersonAdd,
            title = "Add a contact",
            subtitle = "Find someone by Syna ID or an invite link.",
            onClick = {
                onAddContact()
                onDismiss()
            },
        )
        val recent = recentChats.filter { !it.archived }.take(3)
        if (recent.isNotEmpty()) {
            GlassDivider(modifier = Modifier.padding(vertical = spacing.sm))
            Text(
                text = "Recent conversations",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xs),
            )
            recent.forEach { chat ->
                GlassListRow(
                    title = chat.title,
                    subtitle = if (chat.kind == com.syna.app.ui.next.state.home.ChatKind.GROUP) {
                        countLabel(chat.memberCount, "member")
                    } else {
                        chat.presence.label.takeIf { it.isNotBlank() }
                    },
                    leading = {
                        GlassAvatar(
                            initials = chat.initials,
                            online = chat.presence.isOnline,
                            size = com.syna.app.ui.next.theme.LocalSynaSizes.current.avatarMd,
                        )
                    },
                    onClick = {
                        onOpenChat(chat.id)
                        onDismiss()
                    },
                )
            }
        }
    }
}

/**
 * The long-press action sheet. Pin and mute remain visible for direct and
 * group conversations; delete is last and danger-coloured.
 */
@Composable
fun ChatActionSheet(
    chat: ChatSummary?,
    onDismiss: () -> Unit,
    onAction: (String, ChatRowAction) -> Unit,
) {
    var lastChat by remember { mutableStateOf<ChatSummary?>(null) }
    var deleteTarget by remember { mutableStateOf<ChatSummary?>(null) }
    SideEffect { if (chat != null) lastChat = chat }
    val selected = chat ?: lastChat ?: return
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    GlassSheet(
        visible = chat != null,
        onDismissRequest = onDismiss,
        title = selected.title,
        description = when {
            selected.archived -> "Archived conversation"
            selected.isGroup -> "Group · ${countLabel(selected.memberCount, "member")}"
            else -> selected.presence.label.ifBlank { "Direct conversation" }
        },
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.SMALL,
            )
        },
    ) {
        GlassSettingsRow(
            icon = Icons.Rounded.PushPin,
            title = if (selected.pinned) "Unpin conversation" else "Pin conversation",
            subtitle = if (selected.pinned) {
                "Return it to the normal chronological order."
            } else {
                "Keep it at the top of this server's list."
            },
            onClick = {
                onAction(selected.id, if (selected.pinned) ChatRowAction.UNPIN else ChatRowAction.PIN)
                onDismiss()
            },
        )
        GlassSettingsRow(
            icon = Icons.AutoMirrored.Rounded.VolumeOff,
            title = if (selected.muted) "Unmute conversation" else "Mute conversation",
            subtitle = if (selected.muted) {
                "Notifications will return for new messages."
            } else {
                "Notifications stay quiet; unread still counts."
            },
            onClick = {
                onAction(selected.id, if (selected.muted) ChatRowAction.UNMUTE else ChatRowAction.MUTE)
                onDismiss()
            },
        )
        if (selected.hasUnread) {
            GlassSettingsRow(
                icon = Icons.Rounded.DoneAll,
                title = "Mark as read",
                subtitle = "Clear ${countLabel(selected.unreadCount, "unread message")} on this device.",
                onClick = {
                    onAction(selected.id, ChatRowAction.MARK_READ)
                    onDismiss()
                },
            )
        }
        GlassSettingsRow(
            icon = if (selected.archived) Icons.Rounded.Unarchive else Icons.Rounded.Archive,
            title = if (selected.archived) "Unarchive" else "Archive",
            subtitle = if (selected.archived) {
                "Move it back to the active list."
            } else {
                "Hide it from Chats without deleting anything."
            },
            onClick = {
                onAction(selected.id, if (selected.archived) ChatRowAction.UNARCHIVE else ChatRowAction.ARCHIVE)
                onDismiss()
            },
        )
        GlassButton(
            text = "Delete conversation",
            onClick = {
                // A local delete is irreversible, so it opens a confirmation
                // instead of firing straight from the action list.
                deleteTarget = selected
                onDismiss()
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            variant = SynaButtonVariant.DANGER,
            size = SynaButtonSize.SMALL,
            leadingIcon = Icons.Rounded.Delete,
            fullWidth = true,
        )
        Text(
            text = "Deleting removes the local copy on this device. It cannot be undone.",
            style = LocalSynaTypography.current.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(start = spacing.lg, end = spacing.lg, top = spacing.xs),
        )
        Text(
            text = "These actions apply on this server only.",
            style = LocalSynaTypography.current.caption,
            color = colors.inkTertiary,
            modifier = Modifier.padding(start = spacing.lg, top = spacing.xs, end = spacing.lg),
        )
        // A zero-height sentinel keeps the sheet's bottom rhythm correct even
        // when the last row is short at 200% font.
        androidx.compose.foundation.layout.Spacer(Modifier.padding(bottom = 2.dp))
    }
    GlassDialog(
        visible = deleteTarget != null,
        onDismissRequest = { deleteTarget = null },
        title = "Delete this conversation?",
        body = "It is removed from this device only. Other members keep their copy " +
            "and can still message you.",
        icon = Icons.Rounded.Delete,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { deleteTarget = null },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Delete",
                onClick = {
                    val target = deleteTarget
                    deleteTarget = null
                    if (target != null) {
                        onAction(target.id, ChatRowAction.DELETE)
                    }
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.Delete,
            )
        },
    )
}
