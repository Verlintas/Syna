package com.syna.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class StateMessageRowsTest {
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val hashKey = testKey(0x42)
    private val hasher = HmacMessageRowHasher(hashKey)

    @Test
    fun splitMovesServerAndFlatMessagesIntoRowsWithoutLosingFields() {
        val first = message(
            id = "m2",
            timestamp = 200,
            text = "second",
            outgoing = true,
            kind = "image",
            expiresAt = 500,
            status = MessageStatus.SENT,
        ).copy(
            read = true,
            protocolId = "00112233445566778899aabbccddeeff",
            receiptSent = true,
            groupIdHex = "group-a",
            senderIdHex = "sender-a",
            burnAfterReadMs = 30_000,
            replyToSenderIdHex = "sender-b",
            replyToPreview = "quoted",
            serverSeq = 9,
            editedAt = 300,
            attachment = MessageAttachment(
                blobId = "blob",
                key = "key",
                noncePrefix = "nonce",
                plaintextSize = 10,
                ciphertextSize = 20,
                sha256 = "hash",
                mime = "image/png",
                fileName = "photo.png",
                durationMs = 1_000,
                localPath = "/tmp/blob",
                downloadState = "complete",
                progress = 100,
            ),
        )
        val second = message(id = "m1", timestamp = 100, text = "first")
        val state = PersistedState(
            version = CURRENT_PERSISTED_STATE_VERSION,
            activeServerId = "server-a",
            serverIdHex = "server-a",
            messages = listOf(first, second),
            serverStates = linkedMapOf(
                "server-b" to PersistedServerState(
                    serverName = "Saved",
                    messages = listOf(
                        message(id = "b2", timestamp = 20, text = "b second"),
                        message(id = "b1", timestamp = 10, text = "b first"),
                    ),
                ),
            ),
        )

        val split = StatePayloads.split(state, hasher, codec)

        val meta = codec.parseToJsonElement(split.metaJson).jsonObject
        assertTrue((meta["messages"] as kotlinx.serialization.json.JsonArray).isEmpty())
        val savedServer = codec.decodeFromString(
            PersistedServerState.serializer(),
            split.serverJsonById.getValue("server-b"),
        )
        assertTrue(savedServer.messages.isEmpty())
        assertEquals("Saved", savedServer.serverName)
        assertEquals(setOf("server-a", "server-b"), split.messageRowsByServerId.keys)
        assertEquals(listOf("m1", "m2"), split.messageRowsByServerId.getValue("server-a")
            .map { it.metadata.messageId })
        assertEquals(listOf("b1", "b2"), split.messageRowsByServerId.getValue("server-b")
            .map { it.metadata.messageId })

        val decodedMessages = split.messageRowsByServerId.mapValues { (_, rows) ->
            rows.map { row -> codec.decodeFromString(ChatMessage.serializer(), row.json) }
        }
        val merged = StatePayloads.assembleJson(
            split.metaJson,
            split.serverJsonById,
            decodedMessages,
            codec,
        )
        val decoded = codec.decodeFromString(
            PersistedState.serializer(),
            migratePersistedStateJson(merged, codec),
        )

        assertEquals(listOf(second, first), decoded.messages)
        assertEquals(first.attachment, decoded.messages.last().attachment)
        assertEquals(
            listOf(
                message(id = "b1", timestamp = 10, text = "b first"),
                message(id = "b2", timestamp = 20, text = "b second"),
            ),
            decoded.serverStates.getValue("server-b").messages,
        )
    }

    @Test
    fun equalTimestampsUseMessageIdAsTheDeterministicTieBreaker() {
        val state = PersistedState(
            activeServerId = "s",
            serverIdHex = "s",
            messages = listOf(
                message(id = "c", timestamp = 7),
                message(id = "a", timestamp = 7),
                message(id = "b", timestamp = 7),
            ),
        )

        val split = StatePayloads.split(state, hasher, codec)

        assertEquals(
            listOf("a", "b", "c"),
            split.messageRowsByServerId.getValue("s").map { it.metadata.messageId },
        )
    }

    @Test
    fun emptyMessagesProduceNoRowsAndRoundTrip() {
        val state = PersistedState(
            activeServerId = "s",
            serverIdHex = "s",
            serverStates = linkedMapOf("s" to PersistedServerState(serverName = "Empty")),
        )

        val split = StatePayloads.split(state, hasher, codec)

        assertTrue(split.messageRowsByServerId.getValue("s").isEmpty())
        val merged = StatePayloads.assembleJson(
            split.metaJson,
            split.serverJsonById,
            emptyMap(),
            codec,
        )
        val decoded = codec.decodeFromString(
            PersistedState.serializer(),
            migratePersistedStateJson(merged, codec),
        )
        assertTrue(decoded.messages.isEmpty())
        assertTrue(decoded.serverStates.getValue("s").messages.isEmpty())
    }

    @Test
    fun serverPayloadDoesNotChangeWhenOnlyMessagesChange() {
        val first = PersistedState(
            activeServerId = "other",
            serverStates = linkedMapOf(
                "server" to PersistedServerState(
                    serverName = "Saved",
                    messages = listOf(message(id = "m1", timestamp = 1, text = "one")),
                ),
            ),
        )
        val second = first.copy(
            serverStates = linkedMapOf(
                "server" to first.serverStates.getValue("server").copy(
                    messages = listOf(message(id = "m2", timestamp = 2, text = "two")),
                ),
            ),
        )

        val firstSplit = StatePayloads.split(first, hasher, codec)
        val secondSplit = StatePayloads.split(second, hasher, codec)

        assertEquals(
            firstSplit.serverJsonById.getValue("server"),
            secondSplit.serverJsonById.getValue("server"),
        )
        assertNotEquals(
            firstSplit.messageRowsByServerId.getValue("server").single().payloadHash,
            secondSplit.messageRowsByServerId.getValue("server").single().payloadHash,
        )
        val existing = listOf(
            StoredServerRow(
                serverId = "server",
                position = 0,
                payloadHash = StatePayloads.sha256Hex(
                    firstSplit.serverJsonById.getValue("server"),
                ),
            ),
        )
        assertTrue(
            StatePayloads.diffServerRows(secondSplit.serverJsonById, existing).writes.isEmpty(),
        )
    }

    @Test
    fun keyedPayloadHashBindsSerializedMessageAndEveryPlaintextMetadataField() {
        val original = message(id = "m", timestamp = 10, text = "hello")
        val row = StateMessageRows.rowsFor("server", listOf(original), hasher, codec).single()
        val same = StateMessageRows.rowsFor("server", listOf(original), hasher, codec).single()

        assertEquals(row.payloadHash, same.payloadHash)
        assertNotEquals(
            row.payloadHash,
            StateMessageRows.rowsFor("other-server", listOf(original), hasher, codec).single().payloadHash,
        )
        assertNotEquals(
            row.payloadHash,
            StateMessageRows.rowsFor("server", listOf(original.copy(text = "changed")), hasher, codec)
                .single().payloadHash,
        )
        listOf(
            row.metadata.copy(peerId = "other-peer"),
            row.metadata.copy(timestamp = row.metadata.timestamp + 1),
            row.metadata.copy(outgoing = !row.metadata.outgoing),
            row.metadata.copy(kind = "file"),
            row.metadata.copy(expiresAt = 1),
            row.metadata.copy(messageId = "other-id"),
        ).forEach { changed ->
            assertNotEquals(
                row.payloadHash,
                hasher.hash(changed, row.json),
            )
        }
    }

    @Test
    fun payloadHashIsKeyedAndCannotBeConfirmedFromPlaintextAlone() {
        val original = message(id = "m", timestamp = 10, text = "hello")
        val row = StateMessageRows.rowsFor("server", listOf(original), hasher, codec).single()
        val otherKey = HmacMessageRowHasher(testKey(0x24))
        val otherKeyRow = StateMessageRows.rowsFor(
            "server",
            listOf(original),
            otherKey,
            codec,
        ).single()

        assertNotEquals(row.payloadHash, otherKeyRow.payloadHash)
        assertNotEquals(
            row.payloadHash,
            StateMessageRows.rowsFor(
                "other-server",
                listOf(original),
                hasher,
                codec,
            ).single().payloadHash,
        )
        // The old schema-2 oracle was an unkeyed digest; the keyed value must
        // differ even though the input JSON and metadata are identical.
        assertNotEquals(row.payloadHash, legacyPayloadHash(row.metadata, row.json))
        assertThrows(SecureStoreException::class.java) {
            StateMessageRows.decodeMessage(
                row.metadata,
                row.json,
                legacyPayloadHash(row.metadata, row.json),
                hasher,
                codec,
            )
        }
    }

    @Test
    fun diffWritesOnlyAddedAndChangedRowsAndSnapshotsRemovedOnes() {
        val kept = message(id = "m1", timestamp = 10, text = "kept")
        val edited = message(id = "m2", timestamp = 20, text = "new text")
        val added = message(id = "m3", timestamp = 30, text = "added")
        val removed = message(id = "m4", timestamp = 40, text = "removed")
        val desired = StateMessageRows.rowsFor("server", listOf(kept, edited, added), hasher, codec)
        val existing = listOf(
            stored(kept),
            stored(edited.copy(text = "old text")),
            stored(removed),
        )

        val diff = StateMessageRows.diff(desired, existing)

        assertEquals(listOf("m2", "m3"), diff.writes.map { it.metadata.messageId })
        assertEquals(listOf("m4"), diff.deletes.map { it.messageId })
        assertEquals(setOf("m1"), diff.unchanged)
        assertEquals(
            listOf("m2", "m4"),
            diff.snapshotCopies.map { it.messageId }.sorted(),
        )
        assertEquals(listOf("m3"), diff.snapshotDeletes.map { it.messageId })
        assertFalse(diff.isEmpty)

        assertEquals(listOf(kept, edited, added).map { it.id }, desired.map { it.metadata.messageId })
    }

    @Test
    fun unchangedAndEmptyDiffsDoNoWork() {
        val rows = StateMessageRows.rowsFor(
            "server",
            listOf(message(id = "m", timestamp = 1)),
            hasher,
            codec,
        )
        assertTrue(StateMessageRows.diff(rows, listOf(stored(message(id = "m", timestamp = 1))))
            .isEmpty)

        val empty = StateMessageRows.diff(emptyList(), emptyList())
        assertTrue(empty.isEmpty)
        assertTrue(empty.writes.isEmpty())
        assertTrue(empty.deletes.isEmpty())

        val removed = StateMessageRows.diff(emptyList(), rows.map {
            StoredMessageRow(it.metadata.serverId, it.metadata.messageId, it.payloadHash)
        })
        assertEquals(listOf("m"), removed.deletes.map { it.messageId })
        assertTrue(removed.writes.isEmpty())
    }

    @Test
    fun messageRowsAreScopedToTheirServer() {
        val message = message(id = "same-id", timestamp = 5, text = "shared id")
        val first = StateMessageRows.rowsFor("server-a", listOf(message), hasher, codec).single()
        val second = StateMessageRows.rowsFor("server-b", listOf(message), hasher, codec).single()

        assertEquals("server-a", first.metadata.serverId)
        assertEquals("server-b", second.metadata.serverId)
        assertNotEquals(first.payloadHash, second.payloadHash)
    }

    @Test
    fun migrationPlanSplitsLegacyMetaAndServerPayloads() {
        val active = message(id = "active", timestamp = 20, text = "active message")
        val saved = message(id = "saved", timestamp = 10, text = "saved message")
        val metaJson = codec.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            kotlinx.serialization.json.buildJsonObject {
                put("version", kotlinx.serialization.json.JsonPrimitive(CURRENT_PERSISTED_STATE_VERSION))
                put("activeServerId", kotlinx.serialization.json.JsonPrimitive("server-a"))
                put("serverIdHex", kotlinx.serialization.json.JsonPrimitive("server-a"))
                put("serverName", kotlinx.serialization.json.JsonPrimitive("Active"))
                put("unknown", kotlinx.serialization.json.JsonPrimitive("keep-me"))
                put(
                    "messages",
                    codec.encodeToJsonElement(
                        kotlinx.serialization.builtins.ListSerializer(ChatMessage.serializer()),
                        listOf(active),
                    ),
                )
            },
        )
        val serverJson = codec.encodeToString(
            PersistedServerState.serializer(),
            PersistedServerState(serverName = "Saved", messages = listOf(saved)),
        )

        val plan = StateMessageRows.planMigration(
            metaJson,
            linkedMapOf("server-b" to serverJson),
            hasher,
            codec,
        )

        val migratedMeta = codec.parseToJsonElement(plan.metaJson).jsonObject
        assertTrue((migratedMeta["messages"] as kotlinx.serialization.json.JsonArray).isEmpty())
        assertEquals("keep-me", migratedMeta["unknown"]?.let {
            (it as kotlinx.serialization.json.JsonPrimitive).content
        })
        assertEquals("server-a", plan.activeServerId)
        assertEquals(listOf("active"), plan.messageRowsByServerId.getValue("server-a")
            .map { it.metadata.messageId })
        assertEquals(listOf("saved"), plan.messageRowsByServerId.getValue("server-b")
            .map { it.metadata.messageId })
        val migratedServer = codec.decodeFromString(
            PersistedServerState.serializer(),
            plan.serverJsonById.getValue("server-b"),
        )
        assertEquals("Saved", migratedServer.serverName)
        assertTrue(migratedServer.messages.isEmpty())
    }

    @Test
    fun migrationPlanPrefersFlatActiveMessagesOnDuplicateIds() {
        val flat = message(id = "same", timestamp = 1, text = "flat")
        val snapshot = message(id = "same", timestamp = 1, text = "snapshot")
        val metaJson = codec.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            kotlinx.serialization.json.buildJsonObject {
                put("version", kotlinx.serialization.json.JsonPrimitive(CURRENT_PERSISTED_STATE_VERSION))
                put("activeServerId", kotlinx.serialization.json.JsonPrimitive("s"))
                put(
                    "messages",
                    codec.encodeToJsonElement(
                        kotlinx.serialization.builtins.ListSerializer(ChatMessage.serializer()),
                        listOf(flat),
                    ),
                )
            },
        )
        val serverJson = codec.encodeToString(
            PersistedServerState.serializer(),
            PersistedServerState(messages = listOf(snapshot)),
        )

        val plan = StateMessageRows.planMigration(metaJson, mapOf("s" to serverJson), hasher, codec)

        val row = plan.messageRowsByServerId.getValue("s").single()
        assertEquals("flat", codec.decodeFromString(ChatMessage.serializer(), row.json).text)
    }

    @Test
    fun migrationPlanRejectsMalformedPayloadsBeforeAnyRowsAreCommitted() {
        val metaJson = """{"version":2,"activeServerId":"s","messages":[]}"""
        val original = """{"serverName":"Saved","messages":"not-an-array"}"""

        assertThrows(SecureStoreException::class.java) {
            StateMessageRows.planMigration(metaJson, mapOf("s" to original), hasher, codec)
        }
        // The pure plan never mutates or returns the original inputs.
        assertEquals("""{"serverName":"Saved","messages":"not-an-array"}""", original)
        assertThrows(StateMigrationException::class.java) {
            StateMessageRows.planMigration("""{"version":99}""", emptyMap(), hasher, codec)
        }
    }

    @Test
    fun migrationDecisionMigratesOnceAndRejectsNewerSchemas() {
        assertEquals(
            MessageRowMigrationDecision.MIGRATE,
            decideMessageRowMigration(1, messagesMigrated = false),
        )
        assertEquals(
            MessageRowMigrationDecision.MIGRATE,
            decideMessageRowMigration(1, messagesMigrated = true),
        )
        assertEquals(
            MessageRowMigrationDecision.MIGRATE,
            decideMessageRowMigration(2, messagesMigrated = false),
        )
        assertEquals(
            MessageRowMigrationDecision.COMPLETE,
            decideMessageRowMigration(2, messagesMigrated = true),
        )
        assertEquals(
            MessageRowMigrationDecision.MIGRATE,
            decideMessageRowMigration(3, messagesMigrated = false),
        )
        assertEquals(
            MessageRowMigrationDecision.COMPLETE,
            decideMessageRowMigration(3, messagesMigrated = true),
        )
        assertThrows(StateMigrationException::class.java) {
            decideMessageRowMigration(STATE_DB_SCHEMA_VERSION + 1, messagesMigrated = true)
        }
    }

    @Test
    fun decodeMessageVerifiesHashAndPlaintextMetadata() {
        val row = StateMessageRows.rowsFor(
            "server",
            listOf(message(id = "m", timestamp = 10, text = "hello")),
            hasher,
            codec,
        ).single()

        assertEquals(
            "hello",
            StateMessageRows.decodeMessage(
                row.metadata,
                row.json,
                row.payloadHash,
                hasher,
                codec,
            ).text,
        )
        assertThrows(SecureStoreException::class.java) {
            StateMessageRows.decodeMessage(
                row.metadata.copy(timestamp = row.metadata.timestamp + 1),
                row.json,
                row.payloadHash,
                hasher,
                codec,
            )
        }
        assertThrows(SecureStoreException::class.java) {
            StateMessageRows.decodeMessage(row.metadata, row.json, "00", hasher, codec)
        }
    }

    @Test
    fun assembleJsonKeepsLegacyEmbeddedMessagesWhenThereAreNoRows() {
        val flat = message(id = "flat", timestamp = 1, text = "flat")
        val saved = message(id = "saved", timestamp = 2, text = "saved")
        val metaJson = codec.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            kotlinx.serialization.json.buildJsonObject {
                put("version", kotlinx.serialization.json.JsonPrimitive(CURRENT_PERSISTED_STATE_VERSION))
                put("activeServerId", kotlinx.serialization.json.JsonPrimitive("active"))
                put("serverIdHex", kotlinx.serialization.json.JsonPrimitive("active"))
                put(
                    "messages",
                    codec.encodeToJsonElement(
                        kotlinx.serialization.builtins.ListSerializer(ChatMessage.serializer()),
                        listOf(flat),
                    ),
                )
            },
        )
        val serverJson = codec.encodeToString(
            PersistedServerState.serializer(),
            PersistedServerState(messages = listOf(saved)),
        )

        val merged = StatePayloads.assembleJson(
            metaJson,
            linkedMapOf("saved" to serverJson),
            emptyMap(),
            codec,
        )
        val decoded = codec.decodeFromString(
            PersistedState.serializer(),
            migratePersistedStateJson(merged, codec),
        )

        assertEquals(listOf(flat), decoded.messages)
        assertEquals(listOf(saved), decoded.serverStates.getValue("saved").messages)
    }

    @Test
    fun legacyEmbeddedMessagesWinOverEmptyRowsForLastGoodSnapshots() {
        val embedded = message(id = "legacy", timestamp = 1, text = "legacy")
        val serverJson = codec.encodeToString(
            PersistedServerState.serializer(),
            PersistedServerState(messages = listOf(embedded)),
        )
        val root = codec.parseToJsonElement(serverJson).jsonObject

        val attached = StateMessageRows.attachMessages(
            root,
            listOf(message(id = "row", timestamp = 2, text = "row")),
            codec,
        )

        val decoded = codec.decodeFromString(
            PersistedServerState.serializer(),
            codec.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), attached),
        )
        assertEquals(listOf(embedded), decoded.messages)
    }

    private fun testKey(value: Int): SecretKey =
        SecretKeySpec(ByteArray(32) { value.toByte() }, "HmacSHA256")

    /** The schema-2 unkeyed digest, kept only to prove it is rejected now. */
    private fun legacyPayloadHash(metadata: MessageRowMetadata, json: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun field(value: String) {
            digest.update(value.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        field("SynaMessageRow")
        field("v1")
        field(metadata.serverId)
        field(metadata.messageId)
        field(metadata.peerId)
        field(metadata.timestamp.toString())
        field(if (metadata.outgoing) "1" else "0")
        field(metadata.kind)
        field(metadata.expiresAt.toString())
        field(json)
        return digest.digest().toHex()
    }

    private fun message(
        id: String,
        timestamp: Long,
        peer: String = "peer",
        text: String = id,
        outgoing: Boolean = false,
        kind: String = "text",
        expiresAt: Long = 0,
        status: MessageStatus = MessageStatus.RECEIVED,
    ): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = peer,
        outgoing = outgoing,
        text = text,
        timestamp = timestamp,
        status = status,
        kind = kind,
        expiresAt = expiresAt,
    )

    private fun stored(message: ChatMessage): StoredMessageRow {
        val row = StateMessageRows.rowsFor("server", listOf(message), hasher, codec).single()
        return StoredMessageRow("server", message.id, row.payloadHash)
    }
}
