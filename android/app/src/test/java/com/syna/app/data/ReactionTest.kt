package com.syna.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReactionTest {
    private val self = "aa".repeat(16)
    private val bob = "bb".repeat(16)
    private val groupId = "cc".repeat(16)

    private fun message(
        id: String,
        peer: String,
        outgoing: Boolean = false,
        protocolId: String? = null,
        groupIdHex: String? = null,
        serverSeq: Long? = null,
        kind: String = "text",
    ) = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = "hello",
        timestamp = 1,
        status = MessageStatus.SENT,
        protocolId = protocolId,
        kind = kind,
        groupIdHex = groupIdHex,
        serverSeq = serverSeq,
    )

    @Test
    fun directTargetUsesSharedProtocolId() {
        val protocolId = "12".repeat(16)
        assertEquals(protocolId, message("uuid", bob, protocolId = protocolId).reactionTargetRef())
        // Incoming messages from older builds stored the envelope message ID as
        // their row ID, so that remains a usable target.
        assertEquals(protocolId, message(protocolId, bob).reactionTargetRef())
        assertNull(message("uuid", bob).reactionTargetRef())
        assertNull(message("not-hex", bob).reactionTargetRef())
    }

    @Test
    fun groupTargetRequiresServerSequenceOrIncomingId() {
        assertNull(
            message("uuid", groupId, outgoing = true, groupIdHex = groupId).reactionTargetRef(),
        )
        assertEquals(
            "mls:$groupId:42",
            message(
                "uuid",
                groupId,
                outgoing = true,
                groupIdHex = groupId,
                serverSeq = 42,
            ).reactionTargetRef(),
        )
        assertEquals(
            "mls:$groupId:7",
            message("mls:$groupId:7", groupId, groupIdHex = groupId).reactionTargetRef(),
        )
        assertEquals("mls:$groupId:7", groupReactionTargetRef(groupId, 7))
        assertNull(groupReactionTargetRef(groupId, 0))
        assertNull(groupReactionTargetRef(groupId, null))
    }

    @Test
    fun reactionValidationMatchesProtocolBounds() {
        assertTrue(isValidReactionTarget("12".repeat(16)))
        assertTrue(isValidReactionTarget("a".repeat(MAX_REACTION_TARGET_BYTES)))
        assertFalse(isValidReactionTarget(""))
        assertFalse(isValidReactionTarget("a".repeat(MAX_REACTION_TARGET_BYTES + 1)))
        assertFalse(isValidReactionTarget("has space"))
        assertFalse(isValidReactionTarget("line\nbreak"))
        assertFalse(isValidReactionTarget("émoji"))
        for (emoji in REACTION_EMOJIS) assertTrue(isValidReactionEmoji(emoji))
        assertFalse(isValidReactionEmoji("😀"))
        assertFalse(isValidReactionEmoji(""))
        assertFalse(isValidReactionEmoji("👍🏽"))
    }

    @Test
    fun toggleKeepsOneReactionPerSender() {
        var reactions = toggleReactionForSender(emptyList(), bob, "👍")
        assertEquals(listOf(MessageReaction(bob, "👍")), reactions)

        // Another emoji from the same sender replaces the first.
        reactions = toggleReactionForSender(reactions, bob, "❤️")
        assertEquals(listOf(MessageReaction(bob, "❤️")), reactions)

        // Tapping the same emoji removes it.
        reactions = toggleReactionForSender(reactions, bob, "❤️")
        assertTrue(reactions.isEmpty())

        // A different sender adds an independent reaction.
        reactions = toggleReactionForSender(reactions, self, "🎉")
        reactions = toggleReactionForSender(reactions, bob, "🎉")
        assertEquals(2, reactions.size)

        // Unknown emoji is ignored rather than stored.
        reactions = toggleReactionForSender(reactions, self, "😀")
        assertEquals(2, reactions.size)
    }

    @Test
    fun chipsAggregateCountsAndSelfState() {
        val reactions = listOf(
            MessageReaction(bob, "👍"),
            MessageReaction(self, "👍"),
            MessageReaction(bob, "❤️"),
            MessageReaction(bob, "😀"),
        )
        val chips = reactionChipsFor(reactions, self)
        assertEquals(listOf("❤️", "👍"), chips.map { it.emoji })
        assertEquals(1, chips[0].count)
        assertFalse(chips[0].selfReacted)
        assertEquals(2, chips[1].count)
        assertTrue(chips[1].selfReacted)
    }

    @Test
    fun chipsIgnoreDuplicateSenders() {
        val chips = reactionChipsFor(
            listOf(
                MessageReaction(bob, "👍"),
                MessageReaction(bob, "👍"),
                MessageReaction(self, "👍"),
            ),
            self,
        )
        assertEquals(1, chips.size)
        assertEquals(2, chips[0].count)
        assertTrue(chips[0].selfReacted)
    }

    @Test
    fun messageLookupUsesTargetAndServerScope() {
        val protocolId = "34".repeat(16)
        val direct = message("uuid", bob, outgoing = true, protocolId = protocolId)
        val group = message(
            "uuid",
            groupId,
            outgoing = true,
            groupIdHex = groupId,
            serverSeq = 9,
        )
        val state = PersistedState(
            messages = listOf(direct, group),
            reactionsByMessage = mapOf(
                protocolId to listOf(MessageReaction(bob, "👍")),
                "mls:$groupId:9" to listOf(MessageReaction(self, "🎉")),
            ),
        )
        assertEquals(1, state.reactionsFor(direct).size)
        assertTrue(state.reactionChipsFor(group, self).single().selfReacted)
        assertEquals(1, state.reactionChipsFor(direct, self).size)
        assertFalse(state.reactionChipsFor(direct, self).single().selfReacted)
    }

    @Test
    fun reactionsAndQueueRoundTripPerServer() {
        val state = PersistedState(
            serverIdHex = "dd".repeat(16),
            reactionsByMessage = mapOf(
                "12".repeat(16) to listOf(MessageReaction(bob, "👍")),
            ),
            pendingReactions = listOf(
                PendingReaction(
                    id = "pending-1",
                    chatIdHex = bob,
                    targetRef = "12".repeat(16),
                    emoji = "👍",
                    envelopeId = "ee".repeat(16),
                    envelope = "ZW52",
                ),
            ),
        )
        val serverState = state.toServerState()
        assertEquals(1, serverState.reactionsByMessage.size)
        assertEquals(1, serverState.pendingReactions.size)
        val restored = PersistedState().withServerState(serverState)
        assertEquals(1, restored.reactionsByMessage.size)
        assertEquals("pending-1", restored.pendingReactions.single().id)

        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(
            PersistedState.serializer(),
            json.encodeToString(PersistedState.serializer(), state),
        )
        assertEquals(1, decoded.reactionsByMessage.size)
        assertEquals(1, decoded.pendingReactions.size)
    }

    @Test
    fun legacyStateWithoutReactionsDecodesEmpty() {
        val decoded = Json { ignoreUnknownKeys = true }
            .decodeFromString<PersistedState>("""{"version":2}""")
        assertTrue(decoded.reactionsByMessage.isEmpty())
        assertTrue(decoded.pendingReactions.isEmpty())
        assertNull(
            ChatMessage(
                id = "uuid",
                peerIdHex = bob,
                outgoing = false,
                text = "hi",
                timestamp = 1,
                status = MessageStatus.RECEIVED,
            ).serverSeq,
        )
    }
}
