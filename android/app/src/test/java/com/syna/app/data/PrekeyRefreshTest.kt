package com.syna.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PrekeyRefreshTest {
    private fun prekeys(id: Long, bundle: String): StoredPrekeys = StoredPrekeys(
        bundle = bundle,
        signedPrekeyId = id,
        signedPrekeySecret = "spk-secret-$id",
        oneTimePrekeyId = id + 1,
        oneTimePrekeySecret = "opk-secret-$id",
        createdAt = 100,
        expiresAt = 200,
    )

    @Test
    fun stagedRefreshSurvivesRestartAndCommitsAfterUpload() {
        val old = prekeys(1, "old-bundle")
        val fresh = prekeys(3, "fresh-bundle")
        var state = PersistedState(prekeys = old, nextPrekeyId = 3)

        state = state.stagePendingPrekeyRefresh(fresh)

        // The old material stays active until the relay accepts the upload.
        assertEquals(old, state.prekeys)
        assertEquals(fresh, state.pendingPrekeys)
        assertEquals(5, state.nextPrekeyId)

        // A crash after staging restores the same pending bundle and id.
        val restored = stateStorageCodec.decodeFromString(
            PersistedState.serializer(),
            stateStorageCodec.encodeToString(PersistedState.serializer(), state),
        )
        assertEquals(old, restored.prekeys)
        assertEquals(fresh, restored.pendingPrekeys)
        assertEquals(5, restored.nextPrekeyId)

        // A failed upload retries this material; success then promotes it.
        assertEquals(fresh, restored.pendingPrekeys)
        val committed = restored.commitPendingPrekeyRefresh()
        assertEquals(fresh, committed.prekeys)
        assertEquals(null, committed.pendingPrekeys)
        assertEquals(5, committed.nextPrekeyId)
        assertEquals(committed, committed.commitPendingPrekeyRefresh())
    }

    @Test
    fun stagingNeverMovesTheNextIdBackwards() {
        val staged = prekeys(3, "fresh-bundle")
        val state = PersistedState(nextPrekeyId = 9).stagePendingPrekeyRefresh(staged)

        assertEquals(9, state.nextPrekeyId)
        assertEquals(9, state.commitPendingPrekeyRefresh().nextPrekeyId)
    }

    @Test
    fun serverSnapshotCarriesPendingMaterial() {
        val fresh = prekeys(3, "fresh-bundle")
        val snapshot = PersistedServerState(pendingPrekeys = fresh)
        val state = PersistedState().withServerState(snapshot)

        assertEquals(fresh, state.pendingPrekeys)
        assertEquals(fresh, state.toServerState().pendingPrekeys)
    }
}
