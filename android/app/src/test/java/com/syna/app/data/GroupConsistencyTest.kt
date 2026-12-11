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
    private val group = "ab".repeat(16)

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

    @Test
    fun peerCheckpointInSameEpochMatches() {
        assertEquals(
            GroupConsistency.PeerVerdict.MATCH,
            GroupConsistency.peerVerdict(
                localGroupIdHex = group,
                localEpoch = 3,
                localRevision = 2,
                localEventHashHex = hash,
                peerGroupIdHex = group.uppercase(),
                peerEpoch = 3,
                peerRevision = 2,
                peerEventHashHex = " $hash ",
            ),
        )
    }

    @Test
    fun peerFromAnotherGroupDiverges() {
        assertEquals(
            GroupConsistency.PeerVerdict.DIVERGED,
            GroupConsistency.peerVerdict(
                localGroupIdHex = group,
                localEpoch = 3,
                localRevision = 2,
                localEventHashHex = hash,
                peerGroupIdHex = "bb".repeat(16),
                peerEpoch = 3,
                peerRevision = 2,
                peerEventHashHex = hash,
            ),
        )
    }

    @Test
    fun sameEpochWithDifferentHashDiverges() {
        assertEquals(
            GroupConsistency.PeerVerdict.DIVERGED,
            GroupConsistency.peerVerdict(
                localGroupIdHex = group,
                localEpoch = 3,
                localRevision = 2,
                localEventHashHex = hash,
                peerGroupIdHex = group,
                peerEpoch = 3,
                peerRevision = 2,
                peerEventHashHex = "cc".repeat(32),
            ),
        )
    }

    @Test
    fun aNewerPeerIsBehind() {
        assertEquals(
            GroupConsistency.PeerVerdict.BEHIND,
            GroupConsistency.peerVerdict(
                localGroupIdHex = group,
                localEpoch = 3,
                localRevision = 2,
                localEventHashHex = hash,
                peerGroupIdHex = group,
                peerEpoch = 4,
                peerRevision = 3,
                peerEventHashHex = "dd".repeat(32),
            ),
        )
    }

    @Test
    fun anUnverifiablePeerMessageDoesNotClearTheFlag() {
        assertTrue(
            GroupConsistency.refreshPeer(
                current = true,
                currentPeerIdHex = "peer",
                verdict = GroupConsistency.PeerVerdict.UNVERIFIABLE,
                signerIdHex = "peer",
            ),
        )
        assertFalse(
            GroupConsistency.refreshPeer(
                current = false,
                currentPeerIdHex = "",
                verdict = GroupConsistency.PeerVerdict.UNVERIFIABLE,
                signerIdHex = "peer",
            ),
        )
    }

    @Test
    fun aPeerDivergenceSetsTheFlagAndOnlyThatPeerCanClearIt() {
        assertTrue(
            GroupConsistency.refreshPeer(
                current = false,
                currentPeerIdHex = "",
                verdict = GroupConsistency.PeerVerdict.DIVERGED,
                signerIdHex = "peer-a",
            ),
        )
        assertFalse(
            GroupConsistency.refreshPeer(
                current = true,
                currentPeerIdHex = "peer-a",
                verdict = GroupConsistency.PeerVerdict.MATCH,
                signerIdHex = "peer-a",
            ),
        )
        // A different peer agreeing with local history does not resolve the
        // fork that peer A reported.
        assertTrue(
            GroupConsistency.refreshPeer(
                current = true,
                currentPeerIdHex = "peer-a",
                verdict = GroupConsistency.PeerVerdict.MATCH,
                signerIdHex = "peer-b",
            ),
        )
    }

    @Test
    fun aPeerMatchDoesNotClearARelayOnlyFork() {
        assertTrue(
            GroupConsistency.refreshPeer(
                current = true,
                currentPeerIdHex = "",
                verdict = GroupConsistency.PeerVerdict.MATCH,
                signerIdHex = "peer",
            ),
        )
    }

    @Test
    fun warningNamesThePeerThatReportedTheFork() {
        assertTrue(
            GroupConsistency.warning("12".repeat(16))
                .contains(shortSynaId("12".repeat(16))),
        )
        assertTrue(GroupConsistency.warning(null).contains("relay's checkpoint"))
    }
}
