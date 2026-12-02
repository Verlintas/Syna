package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupOwnerTransferPolicyTest {
    private val self = "11111111111111111111111111111111"
    private val bob = "22222222222222222222222222222222"
    private val carol = "33333333333333333333333333333333"

    private fun member(id: String, role: String = "member") =
        GroupMemberRecord(id, role, joinedAt = 1)

    @Test
    fun eligibleMembersExcludeSelfAndSortById() {
        val eligible = GroupOwnerTransferPolicy.eligibleMembers(
            listOf(member(carol), member(self, "owner"), member(bob)),
            self,
        )
        assertEquals(listOf(bob, carol), eligible.map { it.synaIdHex })
    }

    @Test
    fun eligibleMembersDeDuplicateCaseInsensitively() {
        val eligible = GroupOwnerTransferPolicy.eligibleMembers(
            listOf(member(bob), member(bob.uppercase(), "admin")),
            self,
        )
        assertEquals(1, eligible.size)
    }

    @Test
    fun targetMustBeADifferentCurrentMember() {
        val members = setOf(self, bob)
        assertEquals(
            "You cannot transfer ownership to yourself.",
            GroupOwnerTransferPolicy.validateTarget(self, self, members),
        )
        assertEquals(
            "Choose a current group member.",
            GroupOwnerTransferPolicy.validateTarget(carol, self, members),
        )
        assertEquals(
            "Enter a valid Syna ID.",
            GroupOwnerTransferPolicy.validateTarget("syna:not-hex", self, members),
        )
        assertEquals(
            "Enter a valid Syna ID.",
            GroupOwnerTransferPolicy.validateTarget("22", self, members),
        )
        assertNull(GroupOwnerTransferPolicy.validateTarget(bob.uppercase(), self, members))
    }

    @Test
    fun transferEventLabelNamesBothSides() {
        val label = groupSystemEventLabel(
            GroupSystemEvent(
                eventSeq = 4,
                action = GroupEventAction.TRANSFER_OWNER,
                actorIdHex = self,
                targetIdHex = bob,
                timestamp = 1,
            ),
            actorName = "Alice",
            targetName = "Bob",
        )
        assertEquals("Alice transferred ownership to Bob", label)
    }

    @Test
    fun typedConfirmationIsExact() {
        assertTrue(GroupOwnerTransferPolicy.isConfirmed("TRANSFER"))
        assertTrue(GroupOwnerTransferPolicy.isConfirmed("  TRANSFER  "))
        assertFalse(GroupOwnerTransferPolicy.isConfirmed("transfer"))
        assertFalse(GroupOwnerTransferPolicy.isConfirmed("TRANSFER NOW"))
        assertFalse(GroupOwnerTransferPolicy.isConfirmed(""))
        assertEquals("admin", GroupOwnerTransferPolicy.ROLE_AFTER_TRANSFER)
    }
}
