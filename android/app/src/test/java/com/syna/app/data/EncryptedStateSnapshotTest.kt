package com.syna.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.spec.SecretKeySpec

/**
 * Deterministic fake-SQL coverage for the F1 last-good snapshot invariant.
 *
 * Android's SQLiteDatabase is not available on the plain JVM and this module
 * has no Robolectric or sqlite-jdbc test dependency. The harness below models
 * the same row tables and batch order as [EncryptedStateDatabase.saveInBatches]
 * and calls the production diff/plan/sync helpers, including
 * [syncSnapshotWithLive]. The real SQL statements and a process kill during a
 * transaction still need an instrumentation test on a device/emulator.
 */
class EncryptedStateSnapshotTest {
    private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val hasher = HmacMessageRowHasher(
        SecretKeySpec(ByteArray(32) { 0x42 }, "HmacSHA256"),
    )

    @Test
    fun threeSavesAdvanceSnapshotAndDeletedMessagesAreNotResurrected() {
        val database = FakeStateDatabase(codec, hasher)
        val a = message("a", timestamp = 1, text = "message A")
        val b = message("b", timestamp = 2, text = "message B")

        database.save(state("s1" to listOf(a)))
        database.assertSnapshotEqualsLive()

        database.save(state("s1" to listOf(a, b)))
        database.assertSnapshotEqualsLive()
        assertEquals(listOf("a", "b"), database.load().messages.map { it.id })

        // Delete A (and therefore burned content must stay deleted).
        database.save(state("s1" to listOf(b)))
        database.assertSnapshotEqualsLive()
        assertEquals(listOf("b"), database.load().messages.map { it.id })

        database.promoteForTest()
        assertEquals(listOf("b"), database.load().messages.map { it.id })
        assertFalse(database.load().messages.any { it.id == "a" })
    }

    @Test
    fun crashBetweenServerBatchesPromotesThePreviousCommittedState() {
        val database = FakeStateDatabase(codec, hasher)
        val a = message("a", timestamp = 1, text = "A")
        val b = message("b", timestamp = 2, text = "B")
        val c = message("c", timestamp = 3, text = "C")
        val d = message("d", timestamp = 4, text = "D")

        val first = state(
            "s1" to listOf(a),
            "s2" to emptyList(),
        )
        val second = state(
            "s1" to listOf(a, b),
            "s2" to listOf(c),
        )
        database.save(first)
        database.save(second)
        database.assertSnapshotEqualsLive()

        // The third save changes s1 (delete A, add D) and s2 (add B). Let the
        // first per-server batch commit, then stop before the second and before
        // the final snapshot/marker transaction.
        val third = state(
            "s1" to listOf(b, d),
            "s2" to listOf(c, message("e", timestamp = 5, text = "E")),
        )
        database.save(third, crashAfterServerBatches = 1)
        assertTrue(database.saveInProgress)
        assertNotEquals(second, database.loadWhileLiveOnly())

        database.promoteForTest()
        val recovered = database.load()
        assertEquals(second, recovered)
        assertEquals(listOf("a", "b"), recovered.messages.map { it.id })
        assertEquals(listOf("c"), recovered.serverStates.getValue("s2").messages.map { it.id })
        assertFalse(recovered.messages.any { it.id == "d" })
    }

    @Test
    fun deletingAServerRemovesItsSnapshotRowsAndMessages() {
        val database = FakeStateDatabase(codec, hasher)
        val a = message("a", timestamp = 1, text = "A")
        val b = message("b", timestamp = 2, text = "B")

        database.save(
            state(
                "s1" to listOf(a),
                "s2" to listOf(b),
            ),
        )
        database.save(state("s1" to listOf(a)))
        database.assertSnapshotEqualsLive()

        val loaded = database.load()
        assertEquals(setOf("s1"), loaded.serverStates.keys)
        assertEquals(listOf("a"), loaded.messages.map { it.id })
        assertFalse(database.snapshotContainsServerForTest("s2"))
        assertFalse(database.snapshotContainsMessageForTest("s2", "b"))
    }

    @Test
    fun corruptLiveRowFallsBackToTheLatestSnapshotNotTheFirstSave() {
        val database = FakeStateDatabase(codec, hasher)
        val a = message("a", timestamp = 1, text = "A")
        val b = message("b", timestamp = 2, text = "B")

        database.save(state("s1" to listOf(a)))
        database.save(state("s1" to listOf(a, b)))

        database.corruptMessage("s1", "b")

        val recovered = database.loadOrPromote()
        assertEquals(listOf("a", "b"), recovered.messages.map { it.id })
        assertEquals(listOf("a", "b"), database.load().messages.map { it.id })
    }

    @Test
    fun corruptLiveRowAfterDeletionDoesNotResurrectDeletedContent() {
        val database = FakeStateDatabase(codec, hasher)
        val a = message("a", timestamp = 1, text = "A")
        val b = message("b", timestamp = 2, text = "B")

        database.save(state("s1" to listOf(a)))
        database.save(state("s1" to listOf(a, b)))
        database.save(state("s1" to listOf(b)))
        database.assertSnapshotEqualsLive()

        database.corruptMessage("s1", "b")

        val recovered = database.loadOrPromote()
        assertEquals(listOf("b"), recovered.messages.map { it.id })
        assertFalse(recovered.messages.any { it.id == "a" })
    }

    @Test
    fun snapshotSyncDeletesStaleRowsAndUpsertsTouchedRows() {
        val live = FakeTables().apply {
            meta = """{"version":2}"""
            servers["s1"] = FakeServerRow(0, """{"serverName":"One"}""")
            messages[MessageRowKey("s1", "kept")] = FakeMessageRow(
                MessageRowMetadata("s1", "kept", "peer", 1, false, "text", 0),
                """{"id":"kept"}""",
            )
        }
        val snapshot = FakeTables().apply {
            meta = """{"version":1}"""
            servers["stale"] = FakeServerRow(0, """{"serverName":"Gone"}""")
            messages[MessageRowKey("s1", "stale")] = FakeMessageRow(
                MessageRowMetadata("s1", "stale", "peer", 1, false, "text", 0),
                """{"id":"stale"}""",
            )
        }

        syncSnapshotWithLive(
            target = FakeSnapshotTarget(live, snapshot),
            serverUpserts = listOf("s1"),
            messageUpserts = listOf(MessageRowKey("s1", "kept")),
        )

        assertEquals(live.meta, snapshot.meta)
        assertEquals(live.servers.keys, snapshot.servers.keys)
        assertEquals(live.messages.keys, snapshot.messages.keys)
        assertFalse(snapshot.messages.containsKey(MessageRowKey("s1", "stale")))
        assertFalse(snapshot.servers.containsKey("stale"))
    }

    @Test
    fun legacyUnkeyedV2HashIsNotAcceptedAfterRehash() {
        val original = message("m", timestamp = 10, text = "hello")
        val row = StateMessageRows.rowsFor("s1", listOf(original), hasher, codec).single()
        val legacyHash = legacyPayloadHash(row.metadata, row.json)

        assertNotEquals(legacyHash, row.payloadHash)
        org.junit.Assert.assertThrows(SecureStoreException::class.java) {
            StateMessageRows.decodeMessage(row.metadata, row.json, legacyHash, hasher, codec)
        }
        assertEquals(
            original,
            StateMessageRows.decodeMessage(row.metadata, row.json, row.payloadHash, hasher, codec),
        )
    }

    private fun state(vararg servers: Pair<String, List<ChatMessage>>): PersistedState {
        val map = LinkedHashMap<String, PersistedServerState>()
        servers.forEach { (id, messages) -> map[id] = PersistedServerState(messages = messages) }
        val active = servers.first().first
        return PersistedState(
            version = CURRENT_PERSISTED_STATE_VERSION,
            activeServerId = active,
            serverIdHex = active,
            messages = map.getValue(active).messages,
            serverStates = map,
        )
    }

    private fun message(id: String, timestamp: Long, text: String): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = "peer",
        outgoing = false,
        text = text,
        timestamp = timestamp,
        status = MessageStatus.RECEIVED,
        kind = "text",
        expiresAt = 0,
    )

    private fun legacyPayloadHash(metadata: MessageRowMetadata, json: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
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

    private data class FakeServerRow(
        val position: Int,
        val json: String,
    )

    private data class FakeMessageRow(
        val metadata: MessageRowMetadata,
        val json: String,
    )

    private class FakeTables {
        var meta: String? = null
        val servers = LinkedHashMap<String, FakeServerRow>()
        val messages = LinkedHashMap<MessageRowKey, FakeMessageRow>()

        fun copyFrom(other: FakeTables) {
            meta = other.meta
            servers.clear()
            servers.putAll(other.servers)
            messages.clear()
            messages.putAll(other.messages)
        }
    }

    private class FakeSnapshotTarget(
        private val live: FakeTables,
        private val snapshot: FakeTables,
    ) : StateSnapshotTarget {
        override fun upsertMetaSnapshotFromLive() {
            snapshot.meta = live.meta
        }

        override fun upsertServerSnapshotFromLive(serverId: String) {
            live.servers[serverId]?.let { snapshot.servers[serverId] = it }
        }

        override fun upsertMessageSnapshotFromLive(serverId: String, messageId: String) {
            val key = MessageRowKey(serverId, messageId)
            live.messages[key]?.let { snapshot.messages[key] = it }
        }

        override fun deleteSnapshotRowsMissingFromLive() {
            if (live.meta == null) snapshot.meta = null
            snapshot.servers.keys.retainAll(live.servers.keys)
            snapshot.messages.keys.retainAll(live.messages.keys)
        }
    }

    /**
     * Mirrors the per-server batch order and final transaction of the
     * production saver, using production diff/plan/sync helpers.
     */
    private class FakeStateDatabase(
        private val codec: Json,
        private val hasher: MessageRowHasher,
    ) {
        private val live = FakeTables()
        private val snapshot = FakeTables()
        var saveInProgress = false
            private set

        fun save(state: PersistedState, crashAfterServerBatches: Int? = null) {
            val split = StatePayloads.split(state, hasher, codec)
            val existingMeta = live.meta
            val existingServers = live.servers.map { (serverId, row) ->
                StoredServerRow(serverId, row.position, StatePayloads.sha256Hex(row.json))
            }
            val serverDiff = StatePayloads.diffServerRows(split.serverJsonById, existingServers)
            val existingMessages = live.messages.entries
                .groupBy({ it.key.serverId }, { it.value })
                .mapValues { (serverId, rows) ->
                    rows.map { row ->
                        StoredMessageRow(
                            serverId,
                            row.metadata.messageId,
                            hasher.hash(row.metadata, row.json),
                        )
                    }
                }
            val messageDiffs = LinkedHashMap<String, MessageRowDiff>()
            split.messageRowsByServerId.forEach { (serverId, rows) ->
                messageDiffs[serverId] = StateMessageRows.diff(
                    desired = rows,
                    existing = existingMessages[serverId].orEmpty(),
                )
            }
            val orphanMessageServers = existingMessages.keys
                .filter { it !in split.messageRowsByServerId }
                .filter { it !in serverDiff.deletes }
            val serverWrites = serverDiff.writes.associateBy { it.serverId }
            val changedServerIds = LinkedHashSet<String>()
            changedServerIds += serverWrites.keys
            messageDiffs.forEach { (serverId, diff) ->
                if (!diff.isEmpty) changedServerIds += serverId
            }
            val metaChanged = existingMeta != split.metaJson
            val hasLiveChanges = changedServerIds.isNotEmpty() ||
                serverDiff.deletes.isNotEmpty() ||
                orphanMessageServers.isNotEmpty() ||
                metaChanged
            if (!hasLiveChanges) return

            saveInProgress = true
            changedServerIds.forEachIndexed { index, serverId ->
                if (crashAfterServerBatches == index) return
                if (serverId in serverDiff.snapshotDeletes) {
                    snapshot.servers.remove(serverId)
                    snapshot.messages.keys.removeAll { it.serverId == serverId }
                }
                if (serverId in serverDiff.snapshotCopies) {
                    live.servers[serverId]?.let { snapshot.servers[serverId] = it }
                    live.messages.forEach { (key, row) ->
                        if (key.serverId == serverId) snapshot.messages[key] = row
                    }
                }
                messageDiffs[serverId]?.let { diff ->
                    diff.snapshotCopies.forEach { key -> live.messages[key]?.let { snapshot.messages[key] = it } }
                    diff.snapshotDeletes.forEach { key -> snapshot.messages.remove(key) }
                    diff.writes.forEach { row ->
                        live.messages[MessageRowKey(serverId, row.metadata.messageId)] =
                            FakeMessageRow(row.metadata, row.json)
                    }
                    diff.deletes.forEach { row ->
                        live.messages.remove(MessageRowKey(row.serverId, row.messageId))
                    }
                }
                serverWrites[serverId]?.let { write ->
                    live.servers[serverId] = FakeServerRow(write.position, write.json)
                }
            }

            serverDiff.deletes.forEach { serverId ->
                live.servers[serverId]?.let { snapshot.servers[serverId] = it }
                live.messages.forEach { (key, row) ->
                    if (key.serverId == serverId) snapshot.messages[key] = row
                }
                live.messages.keys.removeAll { it.serverId == serverId }
                live.servers.remove(serverId)
            }
            orphanMessageServers.forEach { serverId ->
                live.messages.forEach { (key, row) ->
                    if (key.serverId == serverId) snapshot.messages[key] = row
                }
                live.messages.keys.removeAll { it.serverId == serverId }
            }

            if (metaChanged) {
                if (existingMeta == null) {
                    snapshot.meta = null
                } else {
                    snapshot.meta = existingMeta
                }
                live.meta = split.metaJson
            }

            val (serverUpserts, messageUpserts) = snapshotUpserts(
                serverWrites = serverWrites.keys,
                messageDiffs = messageDiffs,
            )
            syncSnapshotWithLive(
                target = FakeSnapshotTarget(live, snapshot),
                serverUpserts = serverUpserts,
                messageUpserts = messageUpserts,
            )
            saveInProgress = false
        }

        fun load(): PersistedState {
            if (saveInProgress) promoteForTest()
            return read(live)
        }

        fun loadWhileLiveOnly(): PersistedState = read(live)

        fun loadOrPromote(): PersistedState {
            if (saveInProgress) promoteForTest()
            return try {
                read(live)
            } catch (failure: Exception) {
                promoteForTest()
                read(live)
            }
        }

        fun promoteForTest() {
            live.copyFrom(snapshot)
            saveInProgress = false
        }

        fun corruptMessage(serverId: String, messageId: String) {
            val key = MessageRowKey(serverId, messageId)
            val row = live.messages.getValue(key)
            live.messages[key] = row.copy(json = "not-json")
        }

        fun assertSnapshotEqualsLive() {
            assertEquals(live.meta, snapshot.meta)
            assertEquals(live.servers, snapshot.servers)
            assertEquals(live.messages, snapshot.messages)
        }

        fun snapshotContainsServerForTest(serverId: String): Boolean =
            snapshot.servers.containsKey(serverId)

        fun snapshotContainsMessageForTest(serverId: String, messageId: String): Boolean =
            snapshot.messages.containsKey(MessageRowKey(serverId, messageId))

        private fun read(tables: FakeTables): PersistedState {
            val metaJson = tables.meta ?: error("missing meta row")
            val serverJsonById = tables.servers.entries
                .sortedWith(compareBy({ it.value.position }, { it.key }))
                .associate { it.key to it.value.json }
            val messagesByServerId = tables.messages.entries
                .groupBy { it.key.serverId }
                .mapValues { (_, rows) ->
                    rows.map { row ->
                        StateMessageRows.decodeMessage(
                            metadata = row.value.metadata,
                            json = row.value.json,
                            storedPayloadHash = hasher.hash(
                                row.value.metadata,
                                row.value.json,
                            ),
                            hasher = hasher,
                            codec = codec,
                        )
                    }
                }
            val merged = StatePayloads.assembleJson(
                metaJson,
                serverJsonById,
                messagesByServerId,
                codec,
            )
            return codec.decodeFromString(
                PersistedState.serializer(),
                migratePersistedStateJson(merged, codec),
            )
        }
    }
}
