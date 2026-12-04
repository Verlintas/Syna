package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.spec.SecretKeySpec

/**
 * Pure JVM coverage for the row layout and diff. This module has no
 * Robolectric or instrumentation dependency, so the SQLite wiring itself is
 * verified by compilation/lint rather than executed here; see
 * [EncryptedStateSnapshotTest] for the deterministic save/promote harness.
 */
class StatePayloadsTest {
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val hasher = HmacMessageRowHasher(
        SecretKeySpec(ByteArray(32) { 0x42 }, "HmacSHA256"),
    )

    private fun sampleState(): PersistedState = PersistedState(
        version = CURRENT_PERSISTED_STATE_VERSION,
        activeServerId = "bbbb",
        serverUrl = "https://relay.test",
        serverName = "Syna Test",
        serverIdHex = "bbbb",
        token = "token",
        settings = Settings(
            accent = AccentTheme.TEAL,
            readReceipts = true,
            pinnedConversationKeys = listOf("bbbb:aaaa"),
        ),
        onboardingComplete = true,
        backgroundSync = true,
        serverStates = linkedMapOf(
            "bbbb" to PersistedServerState(
                serverUrl = "https://relay.test",
                serverName = "Syna Test",
                messages = emptyList(),
                draftsByPeer = linkedMapOf("aaaa" to "an unsent draft"),
            ),
            "aaaa" to PersistedServerState(
                serverUrl = "https://other.test",
                serverName = "Other",
                mutedPeerIds = listOf("cccc"),
                mutedUntilByPeer = linkedMapOf("cccc" to 1234L),
            ),
        ),
    )

    @Test
    fun splitAttributesBackgroundSweepMessagesToTheLoadedServer() {
        val state = sampleState().copy(
            activeServerId = "aaaa",
            serverIdHex = "bbbb",
            serverStates = linkedMapOf(
                "aaaa" to PersistedServerState(
                    serverUrl = "https://other.test",
                    serverName = "Other",
                    messages = listOf(message("a-message", "peer-a")),
                ),
                "bbbb" to PersistedServerState(
                    serverUrl = "https://relay.test",
                    serverName = "Syna Test",
                    messages = emptyList(),
                ),
            ),
            messages = listOf(message("b-message", "peer-b")),
        )

        val split = StatePayloads.split(state, hasher, codec)
        val rowsA = split.messageRowsByServerId.getValue("aaaa")
        val rowsB = split.messageRowsByServerId.getValue("bbbb")

        assertEquals(listOf("a-message"), rowsA.map { it.metadata.messageId })
        assertEquals(listOf("b-message"), rowsB.map { it.metadata.messageId })
        assertEquals(setOf("aaaa", "bbbb"), split.messageRowsByServerId.keys)
    }

    @Test
    fun reassemblyKeepsBackgroundSweepMessagesOnTheLoadedServer() {
        val state = sampleState().copy(
            activeServerId = "aaaa",
            serverIdHex = "bbbb",
            serverStates = linkedMapOf(
                "aaaa" to PersistedServerState(
                    serverUrl = "https://other.test",
                    serverName = "Other",
                    messages = listOf(message("a-message", "peer-a")),
                ),
                "bbbb" to PersistedServerState(
                    serverUrl = "https://relay.test",
                    serverName = "Syna Test",
                    messages = emptyList(),
                ),
            ),
            messages = listOf(message("b-message", "peer-b")),
        )
        val split = StatePayloads.split(state, hasher, codec)
        val rowsByServer = split.messageRowsByServerId.mapValues { (_, rows) ->
            rows.map { row ->
                codec.decodeFromString(ChatMessage.serializer(), row.json)
            }
        }
        val merged = StatePayloads.assembleJson(
            metaJson = split.metaJson,
            serverJsonById = split.serverJsonById,
            messagesByServerId = rowsByServer,
            codec = codec,
        )
        val decoded = codec.decodeFromString(
            PersistedState.serializer(),
            migratePersistedStateJson(merged, codec),
        )

        assertEquals("aaaa", decoded.activeServerId)
        assertEquals("bbbb", decoded.serverIdHex)
        assertEquals(listOf("b-message"), decoded.messages.map { it.id })
        assertEquals(
            listOf("a-message"),
            decoded.serverStates.getValue("aaaa").messages.map { it.id },
        )
        assertEquals(
            listOf("b-message"),
            decoded.serverStates.getValue("bbbb").messages.map { it.id },
        )
    }

    private fun message(id: String, peer: String): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = false,
        text = id,
        timestamp = 1,
        status = MessageStatus.RECEIVED,
    )

    @Test
    fun splitSeparatesMetaAndServerRows() {
        val original = sampleState()
        val split = StatePayloads.split(original, hasher, codec)

        assertFalse(split.metaJson.contains("\"serverStates\""))
        assertEquals(listOf("bbbb", "aaaa"), split.serverJsonById.keys.toList())
        assertTrue(split.metaJson.contains("\"activeServerId\":\"bbbb\""))
        assertTrue(split.metaJson.contains("\"readReceipts\":true"))

        val secondServer = codec.decodeFromString(
            PersistedServerState.serializer(),
            split.serverJsonById.getValue("aaaa"),
        )
        assertEquals("Other", secondServer.serverName)
        assertEquals(linkedMapOf("cccc" to 1234L), secondServer.mutedUntilByPeer)
    }

    @Test
    fun reassembledStateMatchesOriginalAndKeepsServerOrder() {
        val original = sampleState()
        val split = StatePayloads.split(original, hasher, codec)
        val merged = StatePayloads.assembleJson(split.metaJson, split.serverJsonById, codec)
        val decoded = codec.decodeFromString(
            PersistedState.serializer(),
            migratePersistedStateJson(merged, codec),
        )

        assertEquals(original, decoded)
        assertEquals(listOf("bbbb", "aaaa"), decoded.serverStates.keys.toList())
        assertEquals(original.activeServerId, decoded.activeServerId)
        assertEquals(original.serverUrl, decoded.serverUrl)
    }

    @Test
    fun unchangedRowsAreNotRewritten() {
        val desired = linkedMapOf(
            "aaaa" to """{"serverName":"A"}""",
            "bbbb" to """{"serverName":"B"}""",
        )
        val existing = listOf(
            storedRow("aaaa", 0, desired.getValue("aaaa")),
            storedRow("bbbb", 1, desired.getValue("bbbb")),
        )

        val diff = StatePayloads.diffServerRows(desired, existing)

        assertTrue(diff.writes.isEmpty())
        assertTrue(diff.deletes.isEmpty())
        assertTrue(diff.snapshotCopies.isEmpty())
        assertTrue(diff.snapshotDeletes.isEmpty())
        assertEquals(setOf("aaaa", "bbbb"), diff.unchanged)
    }

    @Test
    fun changedRowIsRewrittenAndOldValueIsCopiedToSnapshot() {
        val desired = linkedMapOf(
            "aaaa" to """{"serverName":"A2"}""",
            "bbbb" to """{"serverName":"B"}""",
        )
        val existing = listOf(
            storedRow("aaaa", 0, """{"serverName":"A1"}"""),
            storedRow("bbbb", 1, desired.getValue("bbbb")),
        )

        val diff = StatePayloads.diffServerRows(desired, existing)

        assertEquals(listOf("aaaa"), diff.writes.map { it.serverId })
        assertEquals(0, diff.writes.single().position)
        assertEquals("""{"serverName":"A2"}""", diff.writes.single().json)
        assertEquals(listOf("aaaa"), diff.snapshotCopies)
        assertTrue(diff.deletes.isEmpty())
        assertEquals(setOf("bbbb"), diff.unchanged)
    }

    @Test
    fun newRowIsWrittenAndStaleSnapshotRowIsRemoved() {
        val desired = linkedMapOf(
            "aaaa" to """{"serverName":"A"}""",
            "bbbb" to """{"serverName":"B"}""",
        )
        val existing = listOf(storedRow("aaaa", 0, desired.getValue("aaaa")))

        val diff = StatePayloads.diffServerRows(desired, existing)

        assertEquals(listOf("bbbb"), diff.writes.map { it.serverId })
        assertEquals(1, diff.writes.single().position)
        assertEquals(listOf("bbbb"), diff.snapshotDeletes)
        assertTrue(diff.snapshotCopies.isEmpty())
    }

    @Test
    fun deletedRowIsRemovedAndCopiedToSnapshot() {
        val desired = linkedMapOf("aaaa" to """{"serverName":"A"}""")
        val existing = listOf(
            storedRow("aaaa", 0, desired.getValue("aaaa")),
            storedRow("bbbb", 1, """{"serverName":"B"}"""),
        )

        val diff = StatePayloads.diffServerRows(desired, existing)

        assertEquals(listOf("bbbb"), diff.deletes)
        assertEquals(listOf("bbbb"), diff.snapshotCopies)
        assertTrue(diff.writes.isEmpty())
    }

    @Test
    fun reorderingRewritesPositionOfEveryMovedRow() {
        val a = """{"serverName":"A"}"""
        val b = """{"serverName":"B"}"""
        val desired = linkedMapOf("bbbb" to b, "aaaa" to a)
        val existing = listOf(
            storedRow("aaaa", 0, a),
            storedRow("bbbb", 1, b),
        )

        val diff = StatePayloads.diffServerRows(desired, existing)

        assertEquals(listOf("bbbb", "aaaa"), diff.writes.map { it.serverId })
        assertEquals(listOf(0, 1), diff.writes.map { it.position })
        assertEquals(listOf("bbbb", "aaaa"), diff.snapshotCopies)
        assertTrue(diff.unchanged.isEmpty())
    }

    @Test
    fun sha256MatchesKnownValue() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            StatePayloads.sha256Hex("abc"),
        )
    }

    private fun storedRow(serverId: String, position: Int, json: String): StoredServerRow =
        StoredServerRow(
            serverId = serverId,
            position = position,
            payloadHash = StatePayloads.sha256Hex(json),
        )
}
