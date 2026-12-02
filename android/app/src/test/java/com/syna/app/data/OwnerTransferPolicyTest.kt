package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerTransferPolicyTest {
    private val self = "11111111111111111111111111111111"

    @Test
    fun acceptsAnotherHexIdentity() {
        assertNull(OwnerTransferPolicy.validateTarget("22222222222222222222222222222222", self))
        assertTrue(
            "targets must be normalized to lowercase hex before validation",
            OwnerTransferPolicy.validateTarget("AAAA000000000000000000000000BBBB", self) != null,
        )
    }

    @Test
    fun rejectsSelfAndMalformedTargets() {
        assertEquals(
            "You cannot transfer ownership to yourself.",
            OwnerTransferPolicy.validateTarget(self, self),
        )
        assertEquals(
            "Enter a valid Syna ID.",
            OwnerTransferPolicy.validateTarget("syna:not-hex", self),
        )
        assertEquals(
            "Enter a valid Syna ID.",
            OwnerTransferPolicy.validateTarget("22", self),
        )
    }

    @Test
    fun typedConfirmationIsExact() {
        assertTrue(OwnerTransferPolicy.isConfirmed("TRANSFER"))
        assertTrue(OwnerTransferPolicy.isConfirmed(" TRANSFER "))
        assertFalse(OwnerTransferPolicy.isConfirmed("transfer"))
        assertFalse(OwnerTransferPolicy.isConfirmed("TRANSFER NOW"))
        assertFalse(OwnerTransferPolicy.isConfirmed(""))
    }

    @Test
    fun transferDemotesCallerAndUnderstandsServerRoles() {
        assertEquals("member", OwnerTransferPolicy.roleAfterTransfer())
        assertTrue(OwnerTransferPolicy.isKnownRole("owner"))
        assertTrue(OwnerTransferPolicy.isKnownRole("member"))
        assertFalse(OwnerTransferPolicy.isKnownRole("admin"))
        assertFalse(OwnerTransferPolicy.isKnownRole(""))
    }
}
