package com.syna.app.ui.next.screens.group

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassAvatarStack
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassMenu
import com.syna.app.ui.next.controls.GlassMenuItem
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.screens.chat.ChatHeader
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.GroupActions
import com.syna.app.ui.next.state.chat.GroupMemberAction
import com.syna.app.ui.next.state.chat.GroupMemberUi
import com.syna.app.ui.next.state.chat.GroupRole
import com.syna.app.ui.next.state.chat.GroupUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * A group header reuses the conversation header and adds one membership strip.
 * The strip is the only new chrome: who is here, whether the group is read-only,
 * and one tap to the full member and invite controls.
 */
@Composable
fun GroupChatHeader(
    group: GroupUiState,
    chatActions: ChatActions,
    groupActions: GroupActions,
    onOpenInfo: () -> Unit,
    onOpenMembers: () -> Unit,
    onOpenInvites: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        ChatHeader(
            header = group.chat.header,
            typing = group.chat.typing,
            onBack = groupActions.onBack,
            onSearch = onSearch,
            onOpenMenu = onOpenInfo,
            onOpenProfile = onOpenMembers,
            onOpenInfo = onOpenInfo,
            onStartCall = { video -> chatActions.onStartCall(video) },
        )
        GroupInfoStrip(
            group = group,
            onOpenInfo = onOpenInfo,
            onOpenMembers = onOpenMembers,
            onOpenInvites = onOpenInvites,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupInfoStrip(
    group: GroupUiState,
    onOpenInfo: () -> Unit,
    onOpenMembers: () -> Unit,
    onOpenInvites: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas.copy(alpha = 0.90f))
            .padding(horizontal = spacing.md, vertical = spacing.xs),
    ) {
        val compact = maxWidth < 380.dp
        val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.45f
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassAvatarStack(
                    initials = group.members.take(3).map { it.initials },
                    size = sizes.avatarSm,
                    max = 3,
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = spacing.sm),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (group.permissions.isReadOnly) {
                                "Read-only group"
                            } else if (largeText) {
                                "${group.memberCount} members"
                            } else {
                                "${group.memberCount} members · ${group.onlineCount} online"
                            },
                            style = type.caption,
                            color = if (group.permissions.isReadOnly) {
                                colors.warning
                            } else {
                                colors.inkSecondary
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (group.permissions.isReadOnly || group.permissions.isEnded) {
                            GlassBadge(
                                text = if (group.permissions.isEnded) "Group ended" else "Read only",
                                tone = GlassBadgeTone.WARNING,
                                modifier = Modifier.padding(start = spacing.xs),
                            )
                        }
                    }
                    if (!largeText) {
                        Text(
                            text = groupMembersSummary(group),
                            style = type.micro,
                            color = colors.inkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                if (compact) {
                    GlassIconButton(
                        icon = Icons.Rounded.Group,
                        contentDescription = "Group info",
                        onClick = onOpenInfo,
                        size = sizes.controlSmall,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                    if (group.permissions.canInvite) {
                        GlassIconButton(
                            icon = Icons.Rounded.PersonAdd,
                            contentDescription = "Invite members",
                            onClick = onOpenInvites,
                            size = sizes.controlSmall,
                            iconSize = sizes.iconSm,
                            tone = SynaIconTone.GLASS,
                        )
                    }
                } else {
                    GlassButton(
                        text = "Group info",
                        onClick = onOpenInfo,
                        variant = SynaButtonVariant.GHOST,
                        size = SynaButtonSize.SMALL,
                        leadingIcon = Icons.Rounded.Group,
                    )
                    if (group.permissions.canInvite) {
                        GlassButton(
                            text = "Invite",
                            onClick = onOpenInvites,
                            variant = SynaButtonVariant.SECONDARY,
                            size = SynaButtonSize.SMALL,
                            leadingIcon = Icons.Rounded.PersonAdd,
                        )
                    }
                }
            }
        }
    }
}

private fun groupMembersSummary(group: GroupUiState): String {
    val names = group.members.filter { !it.isSelf }.take(3).joinToString(", ") {
        it.name.substringBefore(' ')
    }
    val remaining = (group.memberCount - 4).coerceAtLeast(0)
    return if (remaining > 0) "$names and $remaining others" else names
}

/**
 * A member row inside the group info sheet. The trailing control opens a glass
 * menu of role actions; the row itself opens the member profile.
 */
@Composable
fun GroupMemberRow(
    member: GroupMemberUi,
    canManage: Boolean,
    canTransfer: Boolean,
    isOwner: Boolean,
    onClick: () -> Unit,
    onAction: (GroupMemberAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.sm))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = spacing.xs, vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassAvatar(
            initials = member.initials,
            size = sizes.avatarMd,
            online = member.online,
            selected = isOwner,
            contentDescription = member.name,
            modifier = Modifier
                .clip(CircleShape)
                .padding(end = spacing.sm),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = spacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = member.name,
                    style = type.label,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (member.isSelf) {
                    Text(
                        text = " · you",
                        style = type.caption,
                        color = colors.inkTertiary,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (member.role) {
                    GroupRole.OWNER -> GlassBadge(
                        text = "Owner",
                        tone = GlassBadgeTone.ACCENT,
                        icon = Icons.Rounded.Shield,
                    )

                    GroupRole.ADMIN -> GlassBadge(
                        text = "Admin",
                        tone = GlassBadgeTone.NEUTRAL,
                        icon = Icons.Rounded.Shield,
                    )

                    GroupRole.MEMBER -> Text(
                        text = if (member.online) "Online" else "Member",
                        style = type.micro,
                        color = colors.inkTertiary,
                    )
                }
                if (member.verified) {
                    Text(
                        text = " · verified",
                        style = type.micro,
                        color = colors.success,
                    )
                }
            }
        }
        if (!member.isSelf && (canManage || canTransfer)) {
            GlassMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                items = buildList {
                    add(
                        GlassMenuItem(
                            label = "View profile",
                            onClick = {
                                menuOpen = false
                                onAction(GroupMemberAction.PROFILE)
                            },
                        ),
                    )
                    add(
                        GlassMenuItem(
                            label = "Send message",
                            onClick = {
                                menuOpen = false
                                onAction(GroupMemberAction.MESSAGE)
                            },
                        ),
                    )
                    if (canManage) {
                        add(
                            GlassMenuItem(
                                label = if (member.role == GroupRole.ADMIN) {
                                    "Remove admin"
                                } else {
                                    "Make admin"
                                },
                                onClick = {
                                    menuOpen = false
                                    onAction(
                                        if (member.role == GroupRole.ADMIN) {
                                            GroupMemberAction.REMOVE_ADMIN
                                        } else {
                                            GroupMemberAction.MAKE_ADMIN
                                        },
                                    )
                                },
                            ),
                        )
                        add(
                            GlassMenuItem(
                                label = "Remove from group",
                                destructive = true,
                                onClick = {
                                    menuOpen = false
                                    onAction(GroupMemberAction.REMOVE)
                                },
                            ),
                        )
                    }
                    if (canTransfer) {
                        add(
                            GlassMenuItem(
                                label = "Transfer ownership",
                                destructive = true,
                                onClick = {
                                    menuOpen = false
                                    onAction(GroupMemberAction.TRANSFER_OWNERSHIP)
                                },
                            ),
                        )
                    }
                },
                anchor = {
                    GlassIconButton(
                        icon = Icons.Rounded.Shield,
                        contentDescription = "Actions for ${member.name}",
                        onClick = { menuOpen = true },
                        size = sizes.controlSmall,
                        iconSize = sizes.iconSm,
                        tone = SynaIconTone.GLASS,
                    )
                },
            )
        }
    }
}
