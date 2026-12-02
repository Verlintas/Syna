package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupPermissionsTest {
    private val owner = "11".repeat(16)
    private val admin = "22".repeat(16)
    private val member = "33".repeat(16)
    private val other = "44".repeat(16)

    private fun members() = listOf(
        GroupMemberRecord(owner, GroupPermissions.OWNER),
        GroupMemberRecord(admin, GroupPermissions.ADMIN),
        GroupMemberRecord(member, GroupPermissions.MEMBER),
        GroupMemberRecord(other, GroupPermissions.MEMBER),
    )

    @Test
    fun rolePolicyMatchesDelegationRules() {
        assertTrue(GroupPermissions.canManage(GroupPermissions.OWNER))
        assertTrue(GroupPermissions.canManage(GroupPermissions.ADMIN))
        assertFalse(GroupPermissions.canManage(GroupPermissions.MEMBER))
        assertFalse(GroupPermissions.canManage(null))

        assertTrue(GroupPermissions.canAddMember(GroupPermissions.OWNER))
        assertTrue(GroupPermissions.canAddMember(GroupPermissions.ADMIN))
        assertFalse(GroupPermissions.canAddMember(GroupPermissions.MEMBER))

        assertTrue(
            GroupPermissions.canRemoveMember(GroupPermissions.OWNER, GroupPermissions.ADMIN),
        )
        assertTrue(
            GroupPermissions.canRemoveMember(GroupPermissions.OWNER, GroupPermissions.MEMBER),
        )
        assertFalse(
            GroupPermissions.canRemoveMember(GroupPermissions.OWNER, GroupPermissions.OWNER),
        )
        assertFalse(
            GroupPermissions.canRemoveMember(GroupPermissions.ADMIN, GroupPermissions.ADMIN),
        )
        assertFalse(
            GroupPermissions.canRemoveMember(GroupPermissions.ADMIN, GroupPermissions.OWNER),
        )
        assertTrue(
            GroupPermissions.canRemoveMember(GroupPermissions.ADMIN, GroupPermissions.MEMBER),
        )
        assertFalse(
            GroupPermissions.canRemoveMember(GroupPermissions.MEMBER, GroupPermissions.MEMBER),
        )

        assertTrue(GroupPermissions.canRename(GroupPermissions.ADMIN))
        assertTrue(GroupPermissions.canChangeAvatar(GroupPermissions.ADMIN))
        assertFalse(GroupPermissions.canRename(GroupPermissions.MEMBER))

        assertTrue(GroupPermissions.canChangeRoles(GroupPermissions.OWNER))
        assertFalse(GroupPermissions.canChangeRoles(GroupPermissions.ADMIN))
        assertTrue(GroupPermissions.canTransferOwnership(GroupPermissions.OWNER))
        assertFalse(GroupPermissions.canTransferOwnership(GroupPermissions.ADMIN))
        assertTrue(GroupPermissions.canManageInvites(GroupPermissions.OWNER))
        assertTrue(GroupPermissions.canManageInvites(GroupPermissions.ADMIN))
        assertFalse(GroupPermissions.canManageInvites(GroupPermissions.MEMBER))
        assertFalse(GroupPermissions.canManageInvites(null))

        assertTrue(GroupPermissions.canCommit(GroupPermissions.OWNER))
        assertTrue(GroupPermissions.canCommit(GroupPermissions.ADMIN))
        assertFalse(GroupPermissions.canCommit(GroupPermissions.MEMBER))
    }

    @Test
    fun promoteAndDemoteAreOwnerOnly() {
        assertTrue(GroupPermissions.canPromote(GroupPermissions.OWNER, GroupPermissions.MEMBER))
        assertFalse(GroupPermissions.canPromote(GroupPermissions.ADMIN, GroupPermissions.MEMBER))
        assertFalse(GroupPermissions.canPromote(GroupPermissions.OWNER, GroupPermissions.ADMIN))
        assertTrue(GroupPermissions.canDemote(GroupPermissions.OWNER, GroupPermissions.ADMIN))
        assertFalse(GroupPermissions.canDemote(GroupPermissions.ADMIN, GroupPermissions.ADMIN))
        assertFalse(GroupPermissions.canDemote(GroupPermissions.OWNER, GroupPermissions.MEMBER))
    }

    @Test
    fun roleLookupAndLabelsUseSignedRoles() {
        val list = members()
        assertEquals(
            GroupPermissions.OWNER,
            GroupPermissions.roleOf(list, owner.uppercase()),
        )
        assertEquals(
            GroupPermissions.ADMIN,
            GroupPermissions.roleOf(list, admin),
        )
        assertEquals(null, GroupPermissions.roleOf(list, "99".repeat(16)))
        assertEquals("Owner", GroupPermissions.roleLabel(" OWNER "))
        assertEquals("Admin", GroupPermissions.roleLabel("admin"))
        assertEquals("Member", GroupPermissions.roleLabel("member"))
        assertEquals("Member", GroupPermissions.roleLabel("unknown"))
    }

    @Test
    fun targetListsExcludeSelfOwnerDuplicatesAndDisallowedRoles() {
        val list = members() + GroupMemberRecord(admin.uppercase(), GroupPermissions.ADMIN)
        val promotable = GroupPermissions.promotableMembers(list, owner)
        assertEquals(listOf(member, other).sorted(), promotable.map { it.synaIdHex })

        val demotable = GroupPermissions.demotableMembers(list, owner)
        assertEquals(listOf(admin), demotable.map { it.synaIdHex })

        val ownerRemovable = GroupPermissions.removableMembers(
            list,
            owner,
            GroupPermissions.OWNER,
        )
        assertEquals(listOf(admin, member, other).sorted(), ownerRemovable.map { it.synaIdHex })

        val adminRemovable = GroupPermissions.removableMembers(
            list,
            admin,
            GroupPermissions.ADMIN,
        )
        assertEquals(listOf(member, other), adminRemovable.map { it.synaIdHex })

        val memberRemovable = GroupPermissions.removableMembers(
            list,
            member,
            GroupPermissions.MEMBER,
        )
        assertTrue(memberRemovable.isEmpty())
    }
}
