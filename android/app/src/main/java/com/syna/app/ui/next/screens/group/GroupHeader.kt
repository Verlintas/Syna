package com.syna.app.ui.next.screens.group

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassIconButton
import com.syna.app.ui.next.controls.GlassMenu
import com.syna.app.ui.next.controls.GlassMenuItem
import com.syna.app.ui.next.controls.SynaIconTone
import com.syna.app.ui.next.glass.rememberSynaPressState
import com.syna.app.ui.next.glass.synaFocusRing
import com.syna.app.ui.next.screens.chat.ChatHeader
import com.syna.app.ui.next.state.chat.ChatActions
import com.syna.app.ui.next.state.chat.GroupActions
import com.syna.app.ui.next.state.chat.GroupMemberAction
import com.syna.app.ui.next.state.chat.GroupMemberUi
import com.syna.app.ui.next.state.chat.GroupRole
import com.syna.app.ui.next.state.chat.GroupUiState
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaReducedMotion
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography
import com.syna.app.ui.next.theme.SynaMotion

/**
 * A group header reuses the conversation header. Group membership and invite
 * controls live in the conversation sheet, so the header stays as light as a
 * direct chat. The avatar opens the member list; the overflow button only opens
 * its menu, where search and conversation info stay reachable. No second
 * membership bar is drawn, since it would repeat the header count and any
 * presence figure would be invented: this protocol has no presence data.
 */
@Composable
fun GroupChatHeader(
    group: GroupUiState,
    chatActions: ChatActions,
    groupActions: GroupActions,
    onOpenInfo: () -> Unit,
    onOpenMembers: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ChatHeader(
        header = group.chat.header,
        typing = group.chat.typing,
        onBack = groupActions.onBack,
        onSearch = onSearch,
        // ChatHeader invokes this as soon as the overflow button is pressed.
        // Opening Group Info here would skip the menu, so leave that press to
        // the menu itself; its "Conversation info" item calls onOpenInfo.
        onOpenMenu = {},
        onOpenProfile = onOpenMembers,
        onOpenInfo = onOpenInfo,
        onStartCall = { video -> chatActions.onStartCall(video) },
        modifier = modifier.fillMaxWidth(),
    )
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
    canPromote: Boolean = canManage,
    canRemove: Boolean = canManage,
    canTransferOwnership: Boolean = canTransfer,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    val reduced = LocalSynaReducedMotion.current
    val shape = RoundedCornerShape(radii.sm)
    var menuOpen by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val press = rememberSynaPressState(enabled = !member.isSelf)
    // A self row is a label, not an action. The owner can never be demoted,
    // removed or replaced from their own row; the menu only appears when at
    // least one real action is available.
    val canChangeRole = canPromote && !isOwner && !member.isSelf
    val canRemoveMember = canRemove && !isOwner && !member.isSelf
    val canTransferMember = canTransferOwnership && !isOwner && !member.isSelf
    val showActions = canChangeRole || canRemoveMember || canTransferMember
    val pressTint by animateColorAsState(
        targetValue = if (press.pressed) {
            colors.ink.copy(alpha = 0.035f)
        } else {
            colors.transparent
        },
        animationSpec = tween(SynaMotion.StateMs),
        label = "group-member-press",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (press.pressed) 0.995f else 1f,
        animationSpec = if (reduced) snap() else tween(SynaMotion.PressMs),
        label = "group-member-press-scale",
    )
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
                interactionSource = press.interactionSource,
                indication = null,
                enabled = !member.isSelf,
                role = Role.Button,
                onClickLabel = "Open ${member.name}",
                onClick = onClick,
            )
            .synaFocusRing(visible = focused && !member.isSelf, shape = shape)
            .semantics { if (member.isSelf) disabled() }
            .padding(horizontal = spacing.xs, vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassAvatar(
            initials = member.initials,
            size = sizes.avatarMd,
            online = member.online,
            selected = isOwner,
            contentDescription = member.name,
            // The avatar owns its ring bounds; clipping here cut the selected
            // ring off at every edge.
            modifier = Modifier.padding(end = spacing.sm),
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
                        ambientSheen = true,
                        reveal = true,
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
        if (showActions) {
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
                    if (canChangeRole) {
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
                    }
                    if (canRemoveMember) {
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
                    if (canTransferMember) {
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
                        icon = Icons.Rounded.MoreHoriz,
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
