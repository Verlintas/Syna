package com.syna.app.ui.next.screens.group

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.syna.app.data.GROUP_REMOVAL_READ_WARNING
import com.syna.app.ui.next.controls.GlassAvatar
import com.syna.app.ui.next.controls.GlassBadge
import com.syna.app.ui.next.controls.GlassBadgeTone
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassDialogTone
import com.syna.app.ui.next.controls.GlassSearchField
import com.syna.app.ui.next.controls.GlassSheet
import com.syna.app.ui.next.controls.GlassSwitchRow
import com.syna.app.ui.next.controls.GlassTabs
import com.syna.app.ui.next.controls.GlassTextField
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant
import com.syna.app.ui.next.state.chat.GroupActions
import com.syna.app.ui.next.state.chat.GroupInviteUi
import com.syna.app.ui.next.state.chat.GroupMemberAction
import com.syna.app.ui.next.state.chat.GroupMemberUi
import com.syna.app.ui.next.state.chat.GroupRole
import com.syna.app.ui.next.state.chat.GroupUiState
import com.syna.app.ui.next.state.chat.formatDateTime
import com.syna.app.ui.next.state.home.pluralize
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSizes
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * The group control surface: membership, invites, group settings and ownership.
 *
 * The sheet owns only which tab is open and which destructive confirmation is
 * pending. Role changes, invite creation and leaving the group are actions, not
 * local mutations, because they are signed membership operations in the data
 * layer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupInfoSheet(
    visible: Boolean,
    group: GroupUiState,
    actions: GroupActions,
    onDismiss: () -> Unit,
    initialTab: Int = 0,
    joinRequests: List<com.syna.app.data.GroupJoinRequest> = emptyList(),
) {
    var tab by remember(group.groupId) {
        mutableIntStateOf(initialTab.coerceIn(0, 2))
    }
    var memberQuery by remember(group.groupId) { mutableStateOf("") }
    var pendingRemove by remember { mutableStateOf<GroupMemberUi?>(null) }
    var pendingTransfer by remember { mutableStateOf<GroupMemberUi?>(null) }
    var leaveOpen by remember { mutableStateOf(false) }
    LaunchedEffect(visible, initialTab) {
        if (visible) {
            tab = initialTab.coerceIn(0, 2)
            memberQuery = ""
            pendingRemove = null
            pendingTransfer = null
            leaveOpen = false
        }
    }
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val filteredMembers = remember(group.members, memberQuery) {
        val needle = memberQuery.trim()
        if (needle.isEmpty()) {
            group.members.sortedWith(
                compareBy<GroupMemberUi> { it.roleOrdinal() }.thenBy { it.name.lowercase() },
            )
        } else {
            group.members.filter {
                it.name.contains(needle, ignoreCase = true) ||
                    it.initials.contains(needle, ignoreCase = true)
            }
        }
    }

    GlassSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Group info",
        description = "${group.name} · ${pluralize(group.memberCount, "member")}",
    ) {
        GroupIdentityBanner(group = group)
        Spacer(Modifier.height(spacing.md))
        GlassTabs(
            tabs = listOf("Members", "Invites", "Settings"),
            selectedIndex = tab,
            onSelect = { tab = it },
        )
        Spacer(Modifier.height(spacing.md))
        when (tab) {
            0 -> {
                GlassSearchField(
                    value = memberQuery,
                    onValueChange = { memberQuery = it },
                    placeholder = "Search members",
                )
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(spacing.xs),
                ) {
                    GlassBadge(
                        text = pluralize(group.memberCount, "member"),
                        tone = GlassBadgeTone.NEUTRAL,
                        icon = Icons.Rounded.Group,
                    )
                    GlassBadge(
                        text = pluralize(
                            group.members.count { it.role == GroupRole.ADMIN },
                            "admin",
                        ),
                        tone = GlassBadgeTone.NEUTRAL,
                        icon = Icons.Rounded.Shield,
                    )
                    if (group.muted) {
                        GlassBadge(
                            text = "Muted",
                            tone = GlassBadgeTone.WARNING,
                            icon = Icons.Rounded.VolumeOff,
                        )
                    }
                }
                // Membership actions stay above the (potentially long) member
                // list so they remain reachable at 320dp/200% without scrolling.
                if (group.permissions.canInvite) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = spacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(spacing.xs),
                    ) {
                        GlassButton(
                            text = "Add member",
                            onClick = actions.onOpenAddMember,
                            variant = SynaButtonVariant.SECONDARY,
                            size = SynaButtonSize.MEDIUM,
                            leadingIcon = Icons.Rounded.PersonAdd,
                            modifier = Modifier.weight(1f),
                        )
                        GlassButton(
                            text = "Invite link",
                            onClick = { tab = 1 },
                            variant = SynaButtonVariant.GHOST,
                            size = SynaButtonSize.MEDIUM,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Column(modifier = Modifier.padding(top = spacing.sm)) {
                    filteredMembers.forEach { member ->
                        GroupMemberRow(
                            member = member,
                            canManage = group.permissions.canRemoveMembers ||
                                group.permissions.canPromoteMembers,
                            canTransfer = group.permissions.canTransferOwnership,
                            isOwner = member.role == GroupRole.OWNER,
                            canPromote = group.canActOn(
                                member,
                                GroupMemberAction.MAKE_ADMIN,
                            ),
                            canRemove = group.canActOn(member, GroupMemberAction.REMOVE),
                            canTransferOwnership = group.canActOn(
                                member,
                                GroupMemberAction.TRANSFER_OWNERSHIP,
                            ),
                            onClick = {
                                if (!member.isSelf) {
                                    actions.onMemberAction(member, GroupMemberAction.PROFILE)
                                }
                            },
                            onAction = { action ->
                                when (action) {
                                    GroupMemberAction.PROFILE,
                                    GroupMemberAction.MESSAGE,
                                    -> actions.onMemberAction(member, action)

                                    GroupMemberAction.MAKE_ADMIN ->
                                        actions.onMakeAdmin(member, true)

                                    GroupMemberAction.REMOVE_ADMIN ->
                                        actions.onMakeAdmin(member, false)

                                    GroupMemberAction.REMOVE ->
                                        if (group.canActOn(member, action)) {
                                            pendingRemove = member
                                        }

                                    GroupMemberAction.TRANSFER_OWNERSHIP ->
                                        if (group.canActOn(member, action)) {
                                            pendingTransfer = member
                                        }
                                }
                            },
                        )
                    }
                    if (filteredMembers.isEmpty()) {
                        Text(
                            text = "No member matches “$memberQuery”.",
                            style = type.bodySmall,
                            color = colors.inkSecondary,
                            modifier = Modifier.padding(vertical = spacing.lg),
                        )
                    }
                }
            }

            1 -> InvitesTab(
                group = group,
                actions = actions,
                joinRequests = joinRequests,
            )

            else -> SettingsTab(
                group = group,
                actions = actions,
                onRequestLeave = { leaveOpen = true },
            )
        }
    }

    GlassDialog(
        visible = visible && pendingRemove != null,
        onDismissRequest = { pendingRemove = null },
        title = "Remove ${pendingRemove?.name.orEmpty()}?",
        body = "They lose access to new messages. Removing a member rotates the " +
            "group keys for everyone who remains. $GROUP_REMOVAL_READ_WARNING",
        icon = Icons.Rounded.PersonRemove,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { pendingRemove = null },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Remove",
                onClick = {
                    pendingRemove?.let { actions.onRemoveMember(it) }
                    pendingRemove = null
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
    GlassDialog(
        visible = visible && pendingTransfer != null,
        onDismissRequest = { pendingTransfer = null },
        title = "Transfer ownership?",
        body = "${pendingTransfer?.name.orEmpty()} becomes the owner. You stay an " +
            "admin, but cannot undo this action yourself.",
        icon = Icons.Rounded.Shield,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = { pendingTransfer = null },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Transfer",
                onClick = {
                    pendingTransfer?.let { actions.onTransferOwnership(it) }
                    pendingTransfer = null
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
    GlassDialog(
        visible = visible && leaveOpen,
        onDismissRequest = { leaveOpen = false },
        title = "Leave ${group.name}?",
        body = "You will stop receiving new messages. If you are the last owner, " +
            "the group becomes read-only for everyone.",
        icon = Icons.AutoMirrored.Rounded.Logout,
        tone = GlassDialogTone.DANGER,
        actions = {
            GlassButton(
                text = "Stay",
                onClick = { leaveOpen = false },
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Leave group",
                onClick = {
                    leaveOpen = false
                    actions.onLeaveGroup()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
            )
        },
    )
}

private fun GroupMemberUi.roleOrdinal(): Int = when (role) {
    GroupRole.OWNER -> 0
    GroupRole.ADMIN -> 1
    GroupRole.MEMBER -> 2
}

@Composable
private fun GroupIdentityBanner(
    group: GroupUiState,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.md))
            .background(colors.surfaceRaised)
            .padding(spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassAvatar(
            initials = group.initials,
            size = sizes.avatarLg,
            online = group.onlineCount > 0,
            contentDescription = group.name,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.md),
        ) {
            Text(
                text = group.name,
                style = type.title,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = group.description,
                style = type.bodySmall,
                color = colors.inkSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InvitesTab(
    group: GroupUiState,
    actions: GroupActions,
    joinRequests: List<com.syna.app.data.GroupJoinRequest>,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    Column(modifier = Modifier.fillMaxWidth()) {
        if (joinRequests.isNotEmpty()) {
            Text(
                text = "Join requests",
                style = type.label,
                color = colors.ink,
            )
            Text(
                text = "Approve or reject requests before the invite link adds anyone.",
                style = type.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
            joinRequests.forEach { request ->
                JoinRequestCard(
                    request = request,
                    actions = actions,
                    modifier = Modifier.padding(top = spacing.xs),
                )
            }
            Spacer(Modifier.height(spacing.md))
        }
        Text(
            text = "Invite links",
            style = type.label,
            color = colors.ink,
        )
        Text(
            text = "Anyone with a live link can ask to join. Expired and revoked links " +
                "are shown here so you always know what is valid.",
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.height(spacing.sm))
        if (group.invites.isEmpty()) {
            Text(
                text = "No invite links yet.",
                style = type.body,
                color = colors.inkSecondary,
                modifier = Modifier.padding(vertical = spacing.lg),
            )
        } else {
            group.invites.forEach { invite ->
                InviteCard(
                    invite = invite,
                    canManage = group.permissions.canManageInvites ||
                        group.permissions.canCreateInvite,
                    onCopy = { actions.onCopyInvite(invite) },
                    onShare = { actions.onShareInvite(invite) },
                    onRevoke = { actions.onRevokeInvite(invite) },
                )
            }
        }
        if (group.permissions.canCreateInvite || group.permissions.canInvite) {
            GlassButton(
                text = "Create new invite",
                onClick = actions.onCreateInvite,
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.PersonAdd,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = spacing.sm),
            )
        } else {
            Text(
                text = "Only owners and admins can create invites in this group.",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JoinRequestCard(
    request: com.syna.app.data.GroupJoinRequest,
    actions: GroupActions,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    val pending = request.status.equals("pending", ignoreCase = true)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(radii.md))
            .background(colors.surfaceRaised)
            .padding(spacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SemanticIconDisc(Icons.Rounded.PersonAdd)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = spacing.sm),
            ) {
                Text(
                    text = request.synaIdHex.take(28) + if (request.synaIdHex.length > 28) "…" else "",
                    style = type.mono,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (pending) "Waiting for review" else "Approved · member add pending",
                    style = type.caption,
                    color = colors.inkSecondary,
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            if (pending) {
                GlassButton(
                    text = "Reject",
                    onClick = { actions.onRejectJoinRequest(request.requestId) },
                    variant = SynaButtonVariant.DANGER,
                    size = SynaButtonSize.SMALL,
                )
                GlassButton(
                    text = "Approve",
                    onClick = { actions.onApproveJoinRequest(request.requestId) },
                    size = SynaButtonSize.SMALL,
                )
            } else {
                GlassButton(
                    text = "Add member",
                    onClick = { actions.onRetryAddJoinRequest(request.synaIdHex) },
                    variant = SynaButtonVariant.SECONDARY,
                    size = SynaButtonSize.SMALL,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InviteCard(
    invite: GroupInviteUi,
    canManage: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onRevoke: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val radii = LocalSynaRadii.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = spacing.sm)
            .clip(RoundedCornerShape(radii.md))
            .background(colors.surfaceRaised)
            .padding(spacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (invite.code.isNotBlank()) {
                Text(
                    text = invite.code,
                    style = type.monoStrong,
                    color = if (invite.revoked) colors.inkTertiary else colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            GlassBadge(
                text = if (invite.revoked) "Revoked" else "Active",
                tone = if (invite.revoked) GlassBadgeTone.NEUTRAL else GlassBadgeTone.SUCCESS,
            )
        }
        Text(
            text = buildString {
                append(
                    invite.usesLeft?.let { pluralize(it, "use left", "uses left") }
                        ?: "Unlimited uses",
                )
                append(" · ")
                append(
                    invite.expiresAtMs?.let { "expires ${formatDateTime(it)}" }
                        ?: "never expires",
                )
            },
            style = type.caption,
            color = colors.inkSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (invite.link.isNotBlank()) {
            Text(
                text = invite.link,
                style = type.mono,
                color = colors.inkTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(spacing.xs),
            verticalArrangement = Arrangement.spacedBy(spacing.xs),
        ) {
            if (!invite.revoked && invite.link.isNotBlank()) {
                GlassButton(
                    text = "Copy",
                    onClick = onCopy,
                    variant = SynaButtonVariant.GHOST,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.ContentCopy,
                )
                GlassButton(
                    text = "Share",
                    onClick = onShare,
                    variant = SynaButtonVariant.SECONDARY,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.Share,
                )
            }
            if (canManage && !invite.revoked) {
                GlassButton(
                    text = "Revoke",
                    onClick = onRevoke,
                    variant = SynaButtonVariant.DANGER,
                    size = SynaButtonSize.SMALL,
                    leadingIcon = Icons.Rounded.Delete,
                )
            }
        }
    }
}

@Composable
private fun SettingsTab(
    group: GroupUiState,
    actions: GroupActions,
    onRequestLeave: () -> Unit,
) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    var nameDraft by remember(group.name) { mutableStateOf(group.name) }
    val canEdit = group.permissions.canEditInfo
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Group identity",
            style = type.label,
            color = colors.ink,
        )
        GlassTextField(
            value = nameDraft,
            onValueChange = { nameDraft = it.take(64) },
            label = "Group name",
            enabled = canEdit,
            maxLength = 64,
            showCounter = true,
            modifier = Modifier.padding(top = spacing.xs),
        )
        if (canEdit) {
            GlassButton(
                text = "Save name",
                onClick = {
                    if (nameDraft != group.name) actions.onUpdateName(nameDraft.trim())
                },
                variant = SynaButtonVariant.SECONDARY,
                size = SynaButtonSize.SMALL,
                enabled = nameDraft.isNotBlank() && nameDraft != group.name,
                modifier = Modifier.padding(top = spacing.xs),
            )
        }
        Spacer(Modifier.height(spacing.md))
        GlassSwitchRow(
            label = "Mute group",
            checked = group.muted,
            onCheckedChange = { actions.onToggleMute() },
            supporting = "Pinned messages and mentions still follow notification settings.",
            leadingIcon = Icons.Rounded.VolumeOff,
        )
        Spacer(Modifier.height(spacing.sm))
        Text(
            text = "Permissions",
            style = type.label,
            color = colors.ink,
        )
        PermissionRow("Send messages", group.permissions.canSend)
        PermissionRow("Invite members", group.permissions.canInvite)
        PermissionRow("Edit group info", group.permissions.canEditInfo)
        PermissionRow("Remove members", group.permissions.canRemoveMembers)
        PermissionRow("Create invites", group.permissions.canCreateInvite)
        Spacer(Modifier.height(spacing.md))
        if (group.permissions.canLeave) {
            GlassButton(
                text = "Leave group",
                onClick = onRequestLeave,
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.AutoMirrored.Rounded.Logout,
                fullWidth = true,
            )
            Text(
                text = "Leaving is signed and shared with every member.",
                style = type.caption,
                color = colors.inkTertiary,
                modifier = Modifier.padding(top = spacing.xs),
            )
        } else {
            Text(
                text = if (group.permissions.isEnded) {
                    "This group ended when its last owner left. History stays readable."
                } else {
                    "You cannot leave this group while you are its only owner."
                },
                style = type.caption,
                color = colors.inkTertiary,
            )
        }
    }
}

@Composable
private fun SemanticIconDisc(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val colors = LocalSynaColors.current
    val sizes = LocalSynaSizes.current
    Box(
        modifier = Modifier
            .size(sizes.listIconDisc)
            .clip(CircleShape)
            .background(colors.accentSoft),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(sizes.iconSm),
        )
    }
}

@Composable
private fun PermissionRow(label: String, allowed: Boolean) {
    val colors = LocalSynaColors.current
    val type = LocalSynaTypography.current
    val spacing = LocalSynaSpacing.current
    val sizes = LocalSynaSizes.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (allowed) Icons.Rounded.Shield else Icons.Rounded.PersonRemove,
            contentDescription = null,
            tint = if (allowed) colors.success else colors.inkTertiary,
            modifier = Modifier.size(sizes.iconXs),
        )
        Text(
            text = label,
            style = type.bodySmall,
            color = colors.inkSecondary,
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.xs),
        )
        Text(
            text = if (allowed) "Allowed" else "Not allowed",
            style = type.micro,
            color = if (allowed) colors.success else colors.inkTertiary,
        )
    }
}
