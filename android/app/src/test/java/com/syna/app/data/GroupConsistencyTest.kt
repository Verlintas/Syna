package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MET-01: the relay advertises `latest_event_hash`; the client compares it with
 * the event the relay actually served. A mismatch pauses sending, and a missing
 * field must never clear an existing warning.
 */
class GroupConsistencyTest {
    private val hash = "aa".repeat(32)

    @Test
    fun matchingHashesCompareTrueIgnoringCase() {
        assertEquals(true, GroupConsistency.matches(hash, hash.uppercase()))
        assertEquals(true, GroupConsistency.matches(" $hash ", hash))
    }

    @Test
    fun differentHashesCompareFalse() {
        assertEquals(false, GroupConsistency.matches(hash, "bb".repeat(32)))
    }

    @Test
    fun missingValuesAreNotCheckable() {
        assertNull(GroupConsistency.matches(null, hash))
        assertNull(GroupConsistency.matches(hash, null))
        assertNull(GroupConsistency.matches("", hash))
        assertNull(GroupConsistency.matches(hash, "   "))
        assertFalse(GroupConsistency.isCheckable(null, null))
    }

    @Test
    fun aMismatchSetsTheFlag() {
        assertTrue(GroupConsistency.refresh(current = false, comparison = false))
    }

    @Test
    fun aMatchClearsTheFlag() {
        assertFalse(GroupConsistency.refresh(current = true, comparison = true))
    }

    @Test
    fun anUncheckableSyncPreservesTheFlag() {
        // A relay cannot clear a fork warning by omitting the field.
        assertTrue(GroupConsistency.refresh(current = true, comparison = null))
        assertFalse(GroupConsistency.refresh(current = false, comparison = null))
    }
}
