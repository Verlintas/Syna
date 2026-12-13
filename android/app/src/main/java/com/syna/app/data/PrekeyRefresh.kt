package com.syna.app.data

/**
 * Stages freshly generated prekey material before its signed upload.
 *
 * [PersistedState.prekeys] remains the active material until the relay accepts
 * the upload, so messages using the old bundle can still be decrypted if the
 * upload fails. [PersistedState.nextPrekeyId] advances immediately so a later
 * refresh can never reuse an id that may already exist on the relay.
 */
internal fun PersistedState.stagePendingPrekeyRefresh(
    staged: StoredPrekeys,
): PersistedState = copy(
    pendingPrekeys = staged,
    nextPrekeyId = maxOf(nextPrekeyId, staged.signedPrekeyId + 2),
    nextPqPrekeyId = maxOf(
        nextPqPrekeyId,
        staged.pqOneTimePrekeys.maxOfOrNull { pqOpkCounter(it.id) + 1 } ?: nextPqPrekeyId,
    ),
)

/**
 * Promotes staged prekey material after the relay accepts the signed update.
 *
 * A no-op when nothing is staged. The next id never moves backwards.
 */
internal fun PersistedState.commitPendingPrekeyRefresh(): PersistedState {
    val staged = pendingPrekeys ?: return this
    return copy(
        prekeys = staged,
        pendingPrekeys = null,
        nextPrekeyId = maxOf(nextPrekeyId, staged.signedPrekeyId + 2),
        nextPqPrekeyId = maxOf(
            nextPqPrekeyId,
            staged.pqOneTimePrekeys.maxOfOrNull { pqOpkCounter(it.id) + 1 } ?: nextPqPrekeyId,
        ),
    )
}
