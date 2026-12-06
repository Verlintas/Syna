package com.syna.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarReferenceTest {
    private val hash = "a".repeat(64)
    private val contact = Contact(
        synaIdHex = "peer",
        synaIdHuman = "peer",
        displayName = "Peer",
        avatarHash = hash,
    )

    @Test
    fun activeServerReferencesKeepTheAvatarFile() {
        assertTrue(avatarHashIsReferenced(PersistedState(contacts = listOf(contact)), hash))
        assertTrue(
            avatarHashIsReferenced(
                PersistedState(serverAvatarHash = hash),
                hash,
            ),
        )
        assertTrue(
            avatarHashIsReferenced(
                PersistedState(
                    identity = StoredIdentity(
                        signingSeed = "seed",
                        dhSecret = "dh",
                        identityDoc = "doc",
                        avatarHash = hash,
                    ),
                ),
                hash,
            ),
        )
    }

    @Test
    fun inactiveServerSnapshotKeepsTheAvatarFile() {
        val state = PersistedState(
            serverStates = mapOf(
                "server-b" to PersistedServerState(contacts = listOf(contact)),
            ),
        )
        assertTrue(avatarHashIsReferenced(state, hash))
    }

    @Test
    fun resetStateAndUnknownHashDoNotClaimTheAvatarFile() {
        assertFalse(avatarHashIsReferenced(PersistedState(), hash))
        assertFalse(avatarHashIsReferenced(PersistedState(contacts = listOf(contact)), ""))
    }
}
