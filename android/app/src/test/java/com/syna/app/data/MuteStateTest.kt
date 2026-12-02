package com.syna.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteStateTest {
    private val alice = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val carol = "cc".repeat(16)
    private val now = 1_000_000L

    private fun message(
        id: String,
        peer: String,
        timestamp: Long,
        outgoing: Boolean = false,
    ) = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = "hello",
        timestamp = timestamp,
        status = if (outgoing) MessageStatus.SENT else MessageStatus.RECEIVED,
    )

    @Test
    fun timedMuteIsActiveUntilTheDeadlineAndInactiveAtIt() {
        val until = now + 1_000
        val state = PersistedState(mutedUntilByPeer = mapOf(bob to until))

        assertTrue(state.isMutedNow(bob, now))
        assertTrue(state.isMutedNow(bob, until - 1))
        assertFalse(state.isMutedNow(bob, until))
        assertFalse(state.isMutedNow(bob, until + 1))
        assertFalse(state.isMutedNow(alice, now))
    }

    @Test
    fun legacyAndPermanentMutesNeverExpire() {
        val legacy = PersistedState(mutedPeerIds = listOf(bob))
        val permanent = PersistedState(mutedUntilByPeer = mapOf(bob to MUTE_UNTIL_ALWAYS))

        assertTrue(legacy.isMutedNow(bob, Long.MAX_VALUE - 1))
        assertTrue(permanent.isMutedNow(bob, Long.MAX_VALUE - 1))
        assertFalse(permanent.isMutedNow(alice, now))
    }

    @Test
    fun muteLabelsCoverEveryChoiceAndExpiry() {
        assertEquals("Off", muteLabel(0, now))
        assertEquals("1 hour", muteLabel(now + MUTE_HOUR_MS, now))
        assertEquals("8 hours", muteLabel(now + 8 * MUTE_HOUR_MS, now))
        assertEquals("1 week", muteLabel(now + MUTE_WEEK_MS, now))
        assertEquals("Always", muteLabel(MUTE_UNTIL_ALWAYS, now))
        assertEquals("expired", muteLabel(now, now))
        assertEquals("expired", muteLabel(now - 1, now))
    }

    @Test
    fun selectionChoicesMapToDeadlines() {
        assertEquals(0L, mutedUntilForSelection(null, now))
        assertEquals(0L, mutedUntilForSelection(0, now))
        assertEquals(MUTE_UNTIL_ALWAYS, mutedUntilForSelection(MUTE_DURATION_ALWAYS, now))
        assertEquals(now + MUTE_HOUR_MS, mutedUntilForSelection(MUTE_DURATION_ONE_HOUR, now))
        assertEquals(
            now + 8 * MUTE_HOUR_MS,
            mutedUntilForSelection(MUTE_DURATION_EIGHT_HOURS, now),
        )
        assertEquals(
            now + MUTE_WEEK_MS,
            mutedUntilForSelection(MUTE_DURATION_ONE_WEEK, now),
        )
    }

    @Test
    fun muteMapRoundTripsThroughJsonAndServerSnapshots() {
        val timedUntil = now + 8 * MUTE_HOUR_MS
        val state = PersistedState(
            serverIdHex = alice,
            activeServerId = alice,
            mutedPeerIds = listOf(bob),
            mutedUntilByPeer = mapOf(
                bob to MUTE_UNTIL_ALWAYS,
                carol to timedUntil,
            ),
        )
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<PersistedState>(json.encodeToString(state))
        assertEquals(MUTE_UNTIL_ALWAYS, decoded.mutedUntilByPeer[bob])
        assertEquals(timedUntil, decoded.mutedUntilByPeer[carol])

        val snapshot = state.toServerState()
        assertEquals(MUTE_UNTIL_ALWAYS, snapshot.mutedUntilByPeer[bob])
        val restored = PersistedState(
            serverIdHex = alice,
            activeServerId = alice,
        ).withServerState(snapshot)
        assertTrue(restored.isMutedNow(bob, timedUntil + 1))
        assertTrue(restored.isMutedNow(carol, timedUntil - 1))
    }

    @Test
    fun muteMapStaysScopedToItsServerSnapshot() {
        val activeUntil = now + MUTE_HOUR_MS
        val otherUntil = now + MUTE_WEEK_MS
        val state = PersistedState(
            activeServerId = alice,
            serverIdHex = alice,
            mutedUntilByPeer = mapOf(bob to activeUntil),
            serverStates = mapOf(
                carol to PersistedServerState(
                    serverIdHex = carol,
                    mutedUntilByPeer = mapOf(bob to otherUntil),
                ),
            ),
        ).restoreActiveServer(now)

        assertEquals(activeUntil, state.mutedUntilByPeer[bob])
        assertEquals(
            otherUntil,
            state.serverStates[carol]?.mutedUntilByPeer?.get(bob),
        )
    }

    @Test
    fun legacyMutedIdsMigrateToPermanentOnRestore() {
        val state = PersistedState(
            activeServerId = alice,
            serverIdHex = alice,
            mutedPeerIds = listOf(bob),
        )
        val restored = state.restoreActiveServer(now)

        assertEquals(MUTE_UNTIL_ALWAYS, restored.mutedUntilByPeer[bob])
        assertTrue(restored.isMutedNow(bob, Long.MAX_VALUE - 1))
    }

    @Test
    fun legacyMutedIdsMigrateInsideInactiveServerSnapshots() {
        val snapshot = PersistedServerState(
            serverIdHex = alice,
            mutedPeerIds = listOf(bob),
        )
        val state = PersistedState(
            activeServerId = bob,
            serverIdHex = bob,
            serverStates = mapOf(alice to snapshot),
        )
        val restored = state.restoreActiveServer(now)

        assertFalse(restored.isMutedNow(carol, now))
        assertEquals(
            MUTE_UNTIL_ALWAYS,
            restored.serverStates[alice]?.mutedUntilByPeer?.get(bob),
        )
    }

    @Test
    fun expiredTimedMutesArePrunedAndActiveOnesKept() {
        val state = PersistedState(
            mutedPeerIds = listOf(bob),
            mutedUntilByPeer = mapOf(
                alice to now,
                carol to now + MUTE_HOUR_MS,
            ),
        )
        val normalized = state.normalizeMutes(now)

        assertFalse(alice in normalized.mutedUntilByPeer)
        assertEquals(now + MUTE_HOUR_MS, normalized.mutedUntilByPeer[carol])
        // A legacy entry with no surviving deadline is still a permanent mute.
        assertEquals(MUTE_UNTIL_ALWAYS, normalized.mutedUntilByPeer[bob])
    }

    @Test
    fun activeTimedDeadlineWinsOverAStaleLegacyEntry() {
        val until = now + MUTE_HOUR_MS
        val state = PersistedState(
            mutedPeerIds = listOf(bob),
            mutedUntilByPeer = mapOf(bob to until),
        )
        val normalized = state.normalizeMutes(now)

        assertFalse(bob in normalized.mutedPeerIds)
        assertEquals(until, normalized.mutedUntilByPeer[bob])
        assertTrue(normalized.isMutedNow(bob, until - 1))
        assertFalse(normalized.isMutedNow(bob, until))
    }

    @Test
    fun notificationSelectorSuppressesOnlyWhileTimedMuteIsActive() {
        val until = now + 1_000
        val servers = listOf(
            NotificationServerState(
                serverId = "s1",
                state = PersistedState(
                    serverIdHex = "s1",
                    serverName = "Server",
                    messages = listOf(message("m1", bob, now)),
                    mutedUntilByPeer = mapOf(bob to until),
                ),
            ),
        )

        val muted = selectNewIncoming(
            previousKeys = emptySet(),
            servers = servers,
            sinceMs = 0,
            isAppVisible = false,
            nowMs = now,
        )
        assertTrue(muted.notifications.isEmpty())
        assertEquals(listOf("s1:m1"), muted.observedKeys)

        val expired = selectNewIncoming(
            previousKeys = emptySet(),
            servers = servers,
            sinceMs = 0,
            isAppVisible = false,
            nowMs = until,
        )
        assertEquals(listOf("s1:m1"), expired.notifications.map { it.key })
    }

    @Test
    fun activeConversationIdsResumeAfterTimedMuteExpires() {
        val until = now + 1_000
        val state = PersistedState(
            messages = listOf(message("m1", bob, now)),
            mutedUntilByPeer = mapOf(bob to until),
        )

        assertTrue(activeConversationIdsFor(state, now).isEmpty())
        assertEquals(setOf(bob), activeConversationIdsFor(state, until))
    }

    @Test
    fun permanentMuteAlwaysSuppressesNotifications() {
        val servers = listOf(
            NotificationServerState(
                serverId = "s1",
                state = PersistedState(
                    serverIdHex = "s1",
                    messages = listOf(message("m1", bob, now)),
                    mutedUntilByPeer = mapOf(bob to MUTE_UNTIL_ALWAYS),
                ),
            ),
        )
        val selection = selectNewIncoming(
            previousKeys = emptySet(),
            servers = servers,
            sinceMs = 0,
            isAppVisible = false,
            nowMs = Long.MAX_VALUE - 1,
        )
        assertTrue(selection.notifications.isEmpty())
    }
}
