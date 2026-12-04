package com.syna.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupEndedStateTest {
    private val groupId = "44".repeat(16)
    private val selfId = "11".repeat(16)
    private val otherId = "22".repeat(16)

    @Test
    fun terminalZeroMemberStateIsEndedAndReadOnly() {
        val ended = group(members = emptyList(), owner = "", left = true)

        assertTrue(ended.isEnded)
        assertTrue(ended.isReadOnly)
    }

    @Test
    fun aRemovedMemberIsReadOnlyButTheGroupHasNotEnded() {
        // Being removed keeps the remote owner id in local history, so the
        // conversation is read-only for this device but is not a zero-owner
        // terminal group.
        val removed = group(
            members = emptyList(),
            owner = otherId,
            left = true,
        )

        assertFalse(removed.isEnded)
        assertTrue(removed.isReadOnly)
    }

    @Test
    fun anActiveGroupIsWritable() {
        val active = group(
            members = listOf(
                GroupMemberRecord(selfId, "owner"),
                GroupMemberRecord(otherId, "member"),
            ),
            owner = selfId,
        )

        assertFalse(active.isEnded)
        assertFalse(active.isReadOnly)
    }

    @Test
    fun theSoleOwnerLeavingTurnsTheStoredGroupReadOnly() {
        val before = group(
            members = listOf(GroupMemberRecord(selfId, "owner")),
            owner = selfId,
        )
        val after = before.copy(
            members = emptyList(),
            ownerIdHex = "",
            left = true,
        )

        assertFalse(before.isReadOnly)
        assertTrue(after.isEnded)
        assertTrue(after.isReadOnly)
    }

    private fun group(
        members: List<GroupMemberRecord>,
        owner: String,
        left: Boolean = false,
    ) = StoredGroup(
        groupIdHex = groupId,
        name = "Core Team",
        epoch = 1,
        revision = 2,
        membershipHashHex = "dd".repeat(32),
        ownerIdHex = owner,
        members = members,
        state = "",
        left = left,
    )
}
