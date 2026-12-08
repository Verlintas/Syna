package com.syna.app.ui.next.state.chat

import androidx.compose.runtime.Immutable
import java.time.ZoneId
import java.util.Locale

/**
 * Group presentation state. A group is a conversation plus membership and
 * governance. Keeping the chat contract as a field means the bubble kit, the
 * media viewer and the composer are shared rather than forked.
 */

enum class GroupRole {
    OWNER,
    ADMIN,
    MEMBER,
}

@Immutable
data class GroupMemberUi(
    val id: String,
    val name: String,
    val initials: String,
    val role: GroupRole,
    val online: Boolean = false,
    val verified: Boolean = false,
    val isSelf: Boolean = false,
    val joinedAtMs: Long = 0L,
)

/** One action offered for a member in the group info sheet. */
enum class GroupMemberAction {
    PROFILE,
    MESSAGE,
    MAKE_ADMIN,
    REMOVE_ADMIN,
    TRANSFER_OWNERSHIP,
    REMOVE,
}

@Immutable
data class GroupInviteUi(
    val id: String,
    val code: String,
    val link: String,
    val createdAtMs: Long,
    val expiresAtMs: Long? = null,
    val usesLeft: Int? = null,
    val revoked: Boolean = false,
)

@Immutable
data class GroupPermissionsUi(
    val canSend: Boolean = true,
    val canInvite: Boolean = false,
    val canCreateInvite: Boolean = false,
    val canEditInfo: Boolean = false,
    val canRemoveMembers: Boolean = false,
    val canPromoteMembers: Boolean = false,
    val canTransferOwnership: Boolean = false,
    val canLeave: Boolean = true,
    val canManageInvites: Boolean = false,
    val isReadOnly: Boolean = false,
    val isEnded: Boolean = false,
)

@Immutable
data class GroupUiState(
    val groupId: String,
    val name: String,
    val initials: String,
    val description: String,
    val members: List<GroupMemberUi>,
    val invites: List<GroupInviteUi> = emptyList(),
    val events: List<ChatSystemEventUi> = emptyList(),
    val chat: ChatUiState,
    val permissions: GroupPermissionsUi = GroupPermissionsUi(),
    val ownerId: String = "",
    val selfId: String = "self",
    val createdAtMs: Long = 0L,
    val muted: Boolean = false,
    val avatarSeed: Int = 0,
    val loadError: String? = null,
) {
    val memberCount: Int get() = members.size

    val onlineCount: Int get() = members.count { it.online }

    val owner: GroupMemberUi? get() = members.firstOrNull { it.id == ownerId }

    val self: GroupMemberUi? get() = members.firstOrNull { it.id == selfId }

    fun member(id: String): GroupMemberUi? = members.firstOrNull { it.id == id }

    fun roleOf(id: String): GroupRole = member(id)?.role ?: GroupRole.MEMBER

    val activeInvites: List<GroupInviteUi>
        get() = invites.filter { !it.revoked }

    /** The event timeline interleaves messages and membership events by time. */
    fun timeline(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): List<ChatTimelineItem> = buildChatTimeline(
        messages = chat.messages,
        systemEvents = events,
        unreadAfterMessageId = chat.unreadAfterMessageId,
        nowMs = nowMs,
        zone = zone,
        locale = locale,
    )

    fun canActOn(member: GroupMemberUi, action: GroupMemberAction): Boolean {
        if (member.isSelf) return false
        return when (action) {
            GroupMemberAction.PROFILE,
            GroupMemberAction.MESSAGE,
            -> true

            GroupMemberAction.MAKE_ADMIN,
            GroupMemberAction.REMOVE_ADMIN,
            -> permissions.canPromoteMembers && member.role != GroupRole.OWNER

            GroupMemberAction.REMOVE ->
                permissions.canRemoveMembers && member.role != GroupRole.OWNER

            GroupMemberAction.TRANSFER_OWNERSHIP ->
                permissions.canTransferOwnership && member.role != GroupRole.OWNER
        }
    }
}

@Immutable
data class GroupActions(
    val chat: ChatActions = ChatActions(),
    val onBack: () -> Unit = {},
    val onOpenInfo: () -> Unit = {},
    val onOpenMembers: () -> Unit = {},
    val onOpenInvites: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onCreateInvite: () -> Unit = {},
    val onCopyInvite: (GroupInviteUi) -> Unit = {},
    val onShareInvite: (GroupInviteUi) -> Unit = {},
    val onRevokeInvite: (GroupInviteUi) -> Unit = {},
    val onApproveJoinRequest: (String) -> Unit = {},
    val onRejectJoinRequest: (String) -> Unit = {},
    val onRetryAddJoinRequest: (String) -> Unit = {},
    val onMemberAction: (GroupMemberUi, GroupMemberAction) -> Unit = { _, _ -> },
    val onUpdateName: (String) -> Unit = {},
    val onUpdateDescription: (String) -> Unit = {},
    val onAddMember: (String) -> Unit = {},
    val onOpenAddMember: () -> Unit = {},
    val onLeaveGroup: () -> Unit = {},
    val onTransferOwnership: (GroupMemberUi) -> Unit = {},
    val onRemoveMember: (GroupMemberUi) -> Unit = {},
    val onMakeAdmin: (GroupMemberUi, Boolean) -> Unit = { _, _ -> },
    val onOpenMedia: () -> Unit = {},
    val onRetry: () -> Unit = {},
)
