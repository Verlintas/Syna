package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroupJoinRequestReviewTest {
    private val groupId = "ab".repeat(16)
    private val ownerId = "cd".repeat(16)
    private val targetId = "ef".repeat(16)
    private val otherId = "12".repeat(16)

    private fun group(members: List<String>): StoredGroup = StoredGroup(
        groupIdHex = groupId,
        name = "Test group",
        epoch = 3,
        revision = 7,
        membershipHashHex = "34".repeat(32),
        ownerIdHex = ownerId,
        members = members.map { GroupMemberRecord(synaIdHex = it, role = "member") },
        state = "",
    )

    private fun request(
        id: String,
        status: String,
        target: String = targetId,
    ): GroupJoinRequest = GroupJoinRequest(
        requestId = id,
        groupIdHex = groupId,
        synaIdHex = target,
        inviteId = "invite",
        createdAt = 1_000,
        status = status,
        decidedBy = ownerId,
        decidedAt = 2_000,
    )

    @Test
    fun pendingRequestsUseTheApproveAction() {
        val action = groupJoinRequestAction(request("pending", "pending"), group(emptyList()))
        assertEquals(GroupJoinRequestAction.APPROVE, action)
    }

    @Test
    fun approvedRequestsStayActionableUntilTheMemberIsAdded() {
        val pendingAdd = request("approved", "approved", targetId)
        val groupWithoutTarget = group(listOf(ownerId, otherId))

        assertEquals(
            GroupJoinRequestAction.RETRY_ADD,
            groupJoinRequestActionForStatus("Approved"),
        )
        assertEquals(
            GroupJoinRequestAction.RETRY_ADD,
            groupJoinRequestAction(pendingAdd, groupWithoutTarget),
        )
        assertEquals(
            listOf(pendingAdd),
            actionableGroupJoinRequests(listOf(pendingAdd), groupWithoutTarget),
        )
    }

    @Test
    fun approvedRequestsForExistingMembersAreHidden() {
        val approved = request("approved", "approved", targetId)
        val groupWithTarget = group(listOf(ownerId, targetId))

        assertNull(groupJoinRequestAction(approved, groupWithTarget))
        assertEquals(emptyList<GroupJoinRequest>(), actionableGroupJoinRequests(
            listOf(approved),
            groupWithTarget,
        ))
    }

    @Test
    fun rejectedExpiredAndUnknownRequestsAreNeverActionable() {
        val requests = listOf(
            request("rejected", "rejected"),
            request("expired", "expired"),
            request("future", "future"),
        )
        assertEquals(emptyList<GroupJoinRequest>(), actionableGroupJoinRequests(
            requests,
            group(emptyList()),
        ))
    }

    @Test
    fun approvedRequestsNeedAKnownGroupToStayActionable() {
        assertNull(groupJoinRequestAction(request("approved", "approved"), null))
    }

    @Test
    fun statusMatchingIsCaseInsensitiveAndOrderIsPreserved() {
        val pending = request("one", "PENDING")
        val approved = request("two", "Approved", "56".repeat(16))
        val rejected = request("three", "Rejected")
        val result = actionableGroupJoinRequests(
            listOf(pending, rejected, approved),
            group(emptyList()),
        )

        assertEquals(listOf(pending, approved), result)
        assertEquals(
            GroupJoinRequestAction.APPROVE,
            groupJoinRequestAction(pending, group(emptyList())),
        )
        assertEquals(
            GroupJoinRequestAction.RETRY_ADD,
            groupJoinRequestAction(approved, group(emptyList())),
        )
    }
}
