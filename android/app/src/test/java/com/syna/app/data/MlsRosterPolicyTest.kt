package com.syna.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MlsRosterPolicyTest {
    private val owner = "11".repeat(16)
    private val admin = "22".repeat(16)
    private val member = "33".repeat(16)
    private val stranger = "44".repeat(16)
    private val members = listOf(
        GroupMemberRecord(owner, GroupPermissions.OWNER),
        GroupMemberRecord(admin, GroupPermissions.ADMIN),
        GroupMemberRecord(member, GroupPermissions.MEMBER),
    )

    @Test
    fun acceptsOwnerAndSignedMembersIgnoringHexCase() {
        assertTrue(isMlsSenderInSignedRoster(owner.uppercase(), owner, members))
        assertTrue(isMlsSenderInSignedRoster(admin, owner, members))
        assertTrue(isMlsSenderInSignedRoster(member.uppercase(), owner, members))
    }

    @Test
    fun rejectsSendersOutsideTheSignedRoster() {
        assertFalse(isMlsSenderInSignedRoster(stranger, owner, members))
        assertFalse(isMlsSenderInSignedRoster("", owner, members))
        assertFalse(isMlsSenderInSignedRoster(member, owner, emptyList()))
    }
}
