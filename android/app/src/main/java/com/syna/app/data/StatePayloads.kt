package com.syna.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest

/** On-disk schema version of `secure/state.db`. Bumped with explicit migrations. */
internal const val STATE_DB_SCHEMA_VERSION = 4

/**
 * AAD schema version of the meta and server rows.
 *
 * Their payload format did not change in database schema 2 (the server JSON
 * still has a `messages` field, it is simply written empty), so keeping the
 * original AAD domain lets a v1 database be opened and migrated without
 * re-encrypting every row.
 */
internal const val STATE_META_SERVER_AAD_VERSION = 1

/**
 * AAD schema version of message rows.
 *
 * Schema 3 only keyed the clear `payload_hash` and did not change the sealed
 * message format, so the AAD stays at the version introduced by schema 2.
 * Using [STATE_DB_SCHEMA_VERSION] here would make every v2 ciphertext
 * undecryptable after the schema bump.
 */
internal const val STATE_MESSAGE_AAD_VERSION = 2

/** Primary key of the single `meta` row that holds every flat state field. */
internal const val STATE_DB_META_KEY = "app"

/**
 * JSON settings shared by the encrypted rows. They must match the legacy
 * `state.bin` codec so a migrated state decodes identically.
 */
internal val stateStorageCodec = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * A [PersistedState] split into the database row layout.
 *
 * [metaJson] holds every flat field (identity, settings, active server id,
 * etc.), an empty top-level `messages` array, and no `serverStates` key.
 * [serverJsonById] holds one `PersistedServerState` JSON document per server,
 * in the state map's order and with `messages` emptied.
 * [messageRowsByServerId] holds the encrypted-row candidates for every server,
 * including the active server whose messages mirror the flat state.
 */
internal data class SplitStatePayload(
    val metaJson: String,
    val serverJsonById: Map<String, String>,
    val messageRowsByServerId: Map<String, List<MessageRowWrite>>,
    val activeMessageServerId: String,
)

/** The hash/position row already committed for one server. */
internal data class StoredServerRow(
    val serverId: String,
    val position: Int,
    val payloadHash: String,
)

/** One server row that must be encrypted and written. */
internal data class ServerRowWrite(
    val serverId: String,
    val position: Int,
    val json: String,
    val payloadHash: String,
)

/**
 * The row changes a save has to perform.
 *
 * Only changed server rows are written. [snapshotCopies] lists existing rows
 * whose *old* contents must be copied into the last-good snapshot before the
 * change, and [snapshotDeletes] lists newly added ids whose stale snapshot row
 * must be removed.
 */
internal data class ServerRowDiff(
    val writes: List<ServerRowWrite>,
    val deletes: List<String>,
    val snapshotCopies: List<String>,
    val snapshotDeletes: List<String>,
    val unchanged: Set<String>,
)

/**
 * The row-level writes needed to make the snapshot tables equal the newly
 * committed live tables. [syncSnapshotWithLive] first upserts every row the
 * save touched from the live table, then removes any snapshot row whose live
 * counterpart no longer exists. Untouched rows were already equal after the
 * previous successful save.
 */
internal interface StateSnapshotTarget {
    fun upsertMetaSnapshotFromLive()

    fun upsertServerSnapshotFromLive(serverId: String)

    fun upsertMessageSnapshotFromLive(serverId: String, messageId: String)

    fun deleteSnapshotRowsMissingFromLive()
}

internal fun syncSnapshotWithLive(
    target: StateSnapshotTarget,
    serverUpserts: Collection<String>,
    messageUpserts: Collection<MessageRowKey>,
) {
    target.upsertMetaSnapshotFromLive()
    serverUpserts.forEach(target::upsertServerSnapshotFromLive)
    messageUpserts.forEach { key ->
        target.upsertMessageSnapshotFromLive(key.serverId, key.messageId)
    }
    target.deleteSnapshotRowsMissingFromLive()
}

/** Snapshot upserts implied by one batched save. */
internal fun snapshotUpserts(
    serverWrites: Collection<String>,
    messageDiffs: Map<String, MessageRowDiff>,
): Pair<List<String>, List<MessageRowKey>> {
    val servers = LinkedHashSet<String>(serverWrites)
    val messages = ArrayList<MessageRowKey>()
    messageDiffs.forEach { (serverId, diff) ->
        if (diff.isEmpty) return@forEach
        diff.writes.forEach { row ->
            messages += MessageRowKey(serverId, row.metadata.messageId)
        }
    }
    return servers.toList() to messages
}

/**
 * Splits/reassembles the persisted state without touching Android classes, so
 * the row layout can be tested on the JVM.
 */
internal object StatePayloads {
    fun split(
        state: PersistedState,
        hasher: MessageRowHasher,
        codec: Json = stateStorageCodec,
    ): SplitStatePayload {
        val activeServerId = StateMessageRows.activeServerId(state)
        // During an inactive-server background sweep, serverIdHex is the server
        // currently loaded and the flat message list belongs to it, while
        // activeServerId still points at the UI's active server.
        val flatMessageServerId = state.serverIdHex.ifBlank { activeServerId }
        val meta = codec
            .encodeToJsonElement(
                PersistedState.serializer(),
                state.copy(serverStates = emptyMap(), messages = emptyList()),
            )
            .jsonObject
        val metaJson = codec.encodeToString(
            JsonObject.serializer(),
            JsonObject(meta - "serverStates"),
        )
        val servers = LinkedHashMap<String, String>(state.serverStates.size)
        val messagesByServer = LinkedHashMap<String, MutableList<ChatMessage>>(
            state.serverStates.size + 1,
        )
        state.serverStates.forEach { (serverId, serverState) ->
            servers[serverId] = codec.encodeToString(
                PersistedServerState.serializer(),
                serverState.copy(messages = emptyList()),
            )
            messagesByServer.getOrPut(serverId) { mutableListOf() }
                .addAll(serverState.messages)
        }
        // The flat message list mirrors the currently loaded server. Add it
        // last so a duplicate id prefers the authoritative flat copy.
        messagesByServer.getOrPut(flatMessageServerId) { mutableListOf() }
            .addAll(state.messages)

        val messageRows = LinkedHashMap<String, List<MessageRowWrite>>(messagesByServer.size)
        messagesByServer.forEach { (serverId, messages) ->
            messageRows[serverId] = StateMessageRows.rowsFor(serverId, messages, hasher, codec)
        }

        return SplitStatePayload(
            metaJson = metaJson,
            serverJsonById = servers,
            messageRowsByServerId = messageRows,
            activeMessageServerId = activeServerId,
        )
    }

    /**
     * Rebuilds the original single-document JSON without message rows. Kept for
     * callers that only need the flat/server layout and for older tests.
     * Unknown flat fields in the meta row are preserved for
     * [migratePersistedStateJson] to inspect, just like the legacy file format.
     */
    fun assembleJson(
        metaJson: String,
        serverJsonById: Map<String, String>,
        codec: Json = stateStorageCodec,
    ): String = assembleJson(metaJson, serverJsonById, emptyMap(), codec)

    /**
     * Rebuilds the single-document JSON and injects the decrypted message rows.
     * Legacy server/meta payloads that still carry embedded messages keep those
     * messages; this makes a v1 last-good snapshot readable after migration.
     */
    fun assembleJson(
        metaJson: String,
        serverJsonById: Map<String, String>,
        messagesByServerId: Map<String, List<ChatMessage>>,
        codec: Json = stateStorageCodec,
    ): String {
        val meta = codec.parseToJsonElement(metaJson).jsonObject
        // The flat JSON mirrors whichever server is currently loaded, which can
        // differ from activeServerId during a background sweep. Attribute the
        // flat messages to serverIdHex exactly as split() did.
        val metaWithMessages = StateMessageRows.attachMessages(
            meta,
            messagesByServerId[StateMessageRows.flatMessageServerId(meta)].orEmpty(),
            codec,
        )
        val serverStates = JsonObject(
            serverJsonById.mapValues { (serverId, serverJson) ->
                val server = codec.parseToJsonElement(serverJson).jsonObject
                StateMessageRows.attachMessages(
                    server,
                    messagesByServerId[serverId].orEmpty(),
                    codec,
                )
            },
        )
        val merged = buildJsonObject {
            metaWithMessages.forEach { (key, value) ->
                if (key != "serverStates") put(key, value)
            }
            put("serverStates", serverStates)
        }
        return codec.encodeToString(JsonObject.serializer(), merged)
    }

    fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(value.toByteArray(Charsets.UTF_8)).toHex()
    }

    /**
     * Computes which server rows a save must write.
     *
     * Equality is based on the serialized server JSON, so unchanged servers
     * are neither re-encrypted nor rewritten. A position change counts as a
     * change because it preserves the map's iteration order.
     */
    fun diffServerRows(
        desired: Map<String, String>,
        existing: List<StoredServerRow>,
    ): ServerRowDiff {
        val existingById = existing.associateBy { it.serverId }
        val writes = ArrayList<ServerRowWrite>(desired.size)
        val snapshotCopies = LinkedHashSet<String>()
        val snapshotDeletes = LinkedHashSet<String>()
        val unchanged = LinkedHashSet<String>()

        var position = 0
        desired.forEach { (serverId, serverJson) ->
            val hash = sha256Hex(serverJson)
            val current = existingById[serverId]
            if (current == null) {
                writes += ServerRowWrite(
                    serverId = serverId,
                    position = position,
                    json = serverJson,
                    payloadHash = hash,
                )
                snapshotDeletes += serverId
            } else if (current.payloadHash != hash || current.position != position) {
                writes += ServerRowWrite(
                    serverId = serverId,
                    position = position,
                    json = serverJson,
                    payloadHash = hash,
                )
                snapshotCopies += serverId
            } else {
                unchanged += serverId
            }
            position++
        }

        val deletes = existing
            .asSequence()
            .map { it.serverId }
            .filter { it !in desired }
            .toList()
        deletes.forEach { snapshotCopies += it }

        return ServerRowDiff(
            writes = writes,
            deletes = deletes,
            snapshotCopies = snapshotCopies.toList(),
            snapshotDeletes = snapshotDeletes.toList(),
            unchanged = unchanged,
        )
    }
}

/**
 * What the v2→v3 rehash pass must do after rehashing the live and snapshot
 * message rows. [promoteSnapshot] replaces live with the last-good snapshot
 * (previous save was partial, or a live row was corrupt). [resplitMessages] is
 * only set when the promoted snapshot still has v1 embedded messages; a good
 * split live state may legitimately have a legacy snapshot, and re-splitting it
 * would delete its message rows. [refreshSnapshot] replaces the snapshot with
 * an exact copy of live.
 */
internal data class PayloadHashMigrationPlan(
    val promoteSnapshot: Boolean,
    val resplitMessages: Boolean,
    val refreshSnapshot: Boolean,
)

internal fun planPayloadHashMigration(
    saveWasInProgress: Boolean,
    liveFailures: Int,
    snapshotReadable: Boolean,
    snapshotLegacyEmbedded: Boolean,
): PayloadHashMigrationPlan {
    val promote = saveWasInProgress || liveFailures > 0
    if (promote && !snapshotReadable) {
        throw SecureStoreException(
            "The Syna last-good state could not be upgraded to keyed message hashes.",
        )
    }
    if (promote && snapshotLegacyEmbedded) {
        return PayloadHashMigrationPlan(
            promoteSnapshot = true,
            resplitMessages = true,
            refreshSnapshot = false,
        )
    }
    return PayloadHashMigrationPlan(
        promoteSnapshot = promote,
        resplitMessages = false,
        refreshSnapshot = true,
    )
}

/** Which storage backend a launch should use. */
internal enum class StateStorageStart {
    EMPTY,
    DATABASE,
    MIGRATE_LEGACY,
}

/**
 * Decides whether to open the database, migrate the legacy file, or start
 * empty. An existing database is authoritative: `state.bin` is ignored once
 * the migration marker is set, even if the old file was never renamed.
 *
 * [databaseHasCommittedState] covers the mixed-directory case where a previous
 * launch wrote a database but did not finish setting the migration marker.
 * That database is newer than any legacy file and must never be overwritten
 * by legacy adoption merely because the marker is still false.
 */
internal fun decideStateStorageStart(
    databaseExists: Boolean,
    migrationComplete: Boolean,
    legacyFileExists: Boolean,
    databaseHasCommittedState: Boolean = false,
): StateStorageStart = when {
    !databaseExists -> if (legacyFileExists) StateStorageStart.MIGRATE_LEGACY else StateStorageStart.EMPTY
    databaseHasCommittedState -> StateStorageStart.DATABASE
    !migrationComplete && legacyFileExists -> StateStorageStart.MIGRATE_LEGACY
    else -> StateStorageStart.DATABASE
}

/**
 * Rejects schema versions this build cannot read. A newer database is never
 * opened or downgraded; older-than-initial versions are malformed.
 */
internal fun validateStateDatabaseSchemaVersion(version: Int) {
    if (version > STATE_DB_SCHEMA_VERSION) {
        throw StateMigrationException(
            "This Syna state database was written by a newer app version (schema version $version).",
        )
    }
    if (version < 1) {
        throw StateMigrationException("Unsupported Syna state database schema version $version.")
    }
}
