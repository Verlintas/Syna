package com.syna.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Exact metadata of one message row, used to compute the keyed `payload_hash`.
 *
 * Schema 4 does not store these fields in clear. The database writes only
 * `peer_bidx`, `group_bidx`, and `time_bucket` (see [StateBlindIndex]); the
 * exact values below are reconstructed from the decrypted [ChatMessage] and
 * checked against the index columns. The `payload_hash` is an HMAC-SHA256 of
 * the canonical row contents under a non-exportable Keystore HMAC key and is
 * stored in clear. It binds a row to its metadata but cannot be recomputed from
 * the plaintext alone, so a DB reader does not get an offline
 * content-confirmation oracle.
 */
internal data class MessageRowMetadata(
    val serverId: String,
    val messageId: String,
    val peerId: String,
    val timestamp: Long,
    val outgoing: Boolean,
    val kind: String,
    val expiresAt: Long,
)

/** One message row that must be encrypted and written. */
internal data class MessageRowWrite(
    val metadata: MessageRowMetadata,
    val json: String,
    val payloadHash: String,
    /** Group id used for the group blind index; null for a 1:1 message. */
    val groupIdHex: String? = null,
)

/**
 * Computes the keyed `payload_hash` stored next to a message row.
 *
 * The production implementation uses a non-exportable Keystore HMAC key.
 * Tests use a plain JVM key with the same algorithm.
 */
internal fun interface MessageRowHasher {
    fun hash(metadata: MessageRowMetadata, json: String): String
}

/** HMAC-SHA256 message-row hasher with a domain-separated message encoding. */
internal class HmacMessageRowHasher(private val key: SecretKey) : MessageRowHasher {
    override fun hash(metadata: MessageRowMetadata, json: String): String =
        StateMessageRows.hmacPayloadHash(key, metadata, json)
}

/** A primary key of a message row, used for snapshot copies and deletes. */
internal data class MessageRowKey(
    val serverId: String,
    val messageId: String,
)

/** The hash/identity row already committed for one message. */
internal data class StoredMessageRow(
    val serverId: String,
    val messageId: String,
    val payloadHash: String,
)

/**
 * The row changes a save has to perform for one server's messages.
 *
 * [snapshotCopies] lists existing rows whose old contents must be copied into
 * `message_snapshot` before they are updated or deleted. [snapshotDeletes]
 * lists new ids whose stale snapshot row must be removed.
 */
internal data class MessageRowDiff(
    val writes: List<MessageRowWrite>,
    val deletes: List<StoredMessageRow>,
    val snapshotCopies: List<MessageRowKey>,
    val snapshotDeletes: List<MessageRowKey>,
    val unchanged: Set<String>,
) {
    val isEmpty: Boolean
        get() = writes.isEmpty() && deletes.isEmpty()
}

/** A legacy server payload split into its message-free form and messages. */
internal data class SplitServerPayload(
    val serverJson: String,
    val messages: List<ChatMessage>,
)

/** A legacy meta payload split into its message-free form and top-level messages. */
internal data class SplitMetaPayload(
    val metaJson: String,
    val activeServerId: String,
    val messages: List<ChatMessage>,
)

/**
 * The complete v1→v2 message-row migration plan.
 *
 * The plan is produced without touching SQLite so it can be tested on the JVM
 * and so the database layer can apply every row change inside one transaction.
 */
internal data class MessageMigrationPlan(
    val metaJson: String,
    val serverJsonById: Map<String, String>,
    val messageRowsByServerId: Map<String, List<MessageRowWrite>>,
    val activeServerId: String,
)

/** Which storage work a schema version needs. */
internal enum class MessageRowMigrationDecision {
    COMPLETE,
    MIGRATE,
}

/**
 * Decides whether a database at [schemaVersion] needs the v1→v2 data move.
 * A schema written by a newer build is rejected before this is used.
 */
internal fun decideMessageRowMigration(
    schemaVersion: Int,
    messagesMigrated: Boolean,
): MessageRowMigrationDecision = when {
    schemaVersion > STATE_DB_SCHEMA_VERSION -> throw StateMigrationException(
        "This Syna state database was written by a newer app version (schema version $schemaVersion).",
    )
    schemaVersion >= 2 && messagesMigrated -> MessageRowMigrationDecision.COMPLETE
    else -> MessageRowMigrationDecision.MIGRATE
}

/**
 * Pure JVM helpers for the message-row layout.
 *
 * Messages are written in the deterministic order `(timestamp, id)`. The row
 * table has no position column because timestamp order is the conversation
 * order the app uses; the id tie-breaker makes equal timestamps stable.
 */
internal object StateMessageRows {
    fun canonical(messages: List<ChatMessage>): List<ChatMessage> =
        messages.sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })

    fun activeServerId(state: PersistedState): String =
        state.activeServerId.ifBlank { state.serverIdHex }

    fun activeServerId(meta: JsonObject): String =
        primitive(meta["activeServerId"])?.takeIf { it.isNotBlank() }
            ?: primitive(meta["serverIdHex"])?.takeIf { it.isNotBlank() }
            ?: ""

    /**
     * Server that owns the flat `meta.messages` row. During an inactive-server
     * background sweep [PersistedState.serverIdHex] names the loaded server
     * while `activeServerId` still names the UI's active server. Splitting and
     * reassembly must use the same owner or messages migrate between servers.
     */
    fun flatMessageServerId(meta: JsonObject): String =
        primitive(meta["serverIdHex"])?.takeIf { it.isNotBlank() }
            ?: activeServerId(meta)

    fun metadata(serverId: String, message: ChatMessage): MessageRowMetadata =
        MessageRowMetadata(
            serverId = serverId,
            messageId = message.id,
            peerId = message.peerIdHex,
            timestamp = message.timestamp,
            outgoing = message.outgoing,
            kind = message.kind,
            expiresAt = message.expiresAt,
        )

    fun payloadJson(message: ChatMessage, codec: Json = stateStorageCodec): String =
        codec.encodeToString(ChatMessage.serializer(), message)

    /**
     * HMAC-SHA256 over the domain separator, row-format version, every
     * plaintext metadata field, and the serialized `ChatMessage`. The key is a
     * separate non-exportable Keystore HMAC key (`syna-state-message-hash-v1`),
     * never stored in the database. The domain string is also included so a
     * future key reuse cannot silently produce the same MAC input.
     */
    fun hmacPayloadHash(
        key: SecretKey,
        metadata: MessageRowMetadata,
        json: String,
    ): String {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(key)
        fun field(value: String) {
            mac.update(value.toByteArray(Charsets.UTF_8))
            mac.update(0)
        }
        field(MESSAGE_HASH_DOMAIN)
        field("v2")
        field(metadata.serverId)
        field(metadata.messageId)
        field(metadata.peerId)
        field(metadata.timestamp.toString())
        field(if (metadata.outgoing) "1" else "0")
        field(metadata.kind)
        field(metadata.expiresAt.toString())
        field(json)
        return mac.doFinal().toHex()
    }

    /**
     * Builds the desired rows for one server. Duplicate ids are collapsed with
     * the last occurrence winning; the app never produces duplicates, but a
     * transient snapshot reassembly can contain the same message twice.
     */
    fun rowsFor(
        serverId: String,
        messages: List<ChatMessage>,
        hasher: MessageRowHasher,
        codec: Json = stateStorageCodec,
    ): List<MessageRowWrite> {
        val byId = LinkedHashMap<String, ChatMessage>(messages.size)
        messages.forEach { message -> byId[message.id] = message }
        return canonical(byId.values.toList()).map { message ->
            val metadata = metadata(serverId, message)
            val json = payloadJson(message, codec)
            MessageRowWrite(
                metadata = metadata,
                json = json,
                payloadHash = hasher.hash(metadata, json),
                groupIdHex = message.groupIdHex,
            )
        }
    }

    /**
     * Computes which message rows a save must write. A row is unchanged only
     * when its serialized ChatMessage and every plaintext metadata field match.
     */
    fun diff(
        desired: List<MessageRowWrite>,
        existing: List<StoredMessageRow>,
    ): MessageRowDiff {
        val existingById = existing.associateBy { it.messageId }
        val desiredIds = desired.mapTo(LinkedHashSet(desired.size)) { it.metadata.messageId }
        val writes = ArrayList<MessageRowWrite>()
        val snapshotCopies = LinkedHashSet<MessageRowKey>()
        val snapshotDeletes = LinkedHashSet<MessageRowKey>()
        val unchanged = LinkedHashSet<String>()

        desired.forEach { row ->
            val current = existingById[row.metadata.messageId]
            when {
                current == null -> {
                    writes += row
                    snapshotDeletes += MessageRowKey(row.metadata.serverId, row.metadata.messageId)
                }
                current.payloadHash != row.payloadHash -> {
                    writes += row
                    snapshotCopies += MessageRowKey(current.serverId, current.messageId)
                }
                else -> unchanged += row.metadata.messageId
            }
        }

        val deletes = existing
            .filter { it.messageId !in desiredIds }
            .sortedBy { it.messageId }
        deletes.forEach { snapshotCopies += MessageRowKey(it.serverId, it.messageId) }

        return MessageRowDiff(
            writes = writes,
            deletes = deletes,
            snapshotCopies = snapshotCopies.toList(),
            snapshotDeletes = snapshotDeletes.toList(),
            unchanged = unchanged,
        )
    }

    /** Parses a v1 server row, preserving unknown JSON fields while emptying `messages`. */
    fun splitServerPayload(
        serverJson: String,
        codec: Json = stateStorageCodec,
    ): SplitServerPayload {
        val root = parseObject(serverJson, "server", codec)
        val messages = decodeMessages(root["messages"], codec)
        val empty = JsonObject(
            LinkedHashMap<String, JsonElement>(root).apply {
                put("messages", JsonArray(emptyList()))
            },
        )
        return SplitServerPayload(
            serverJson = codec.encodeToString(JsonObject.serializer(), empty),
            messages = messages,
        )
    }

    /** Parses a v1 meta row, preserving unknown flat fields while emptying `messages`. */
    fun splitMetaPayload(
        metaJson: String,
        codec: Json = stateStorageCodec,
    ): SplitMetaPayload {
        val root = parseObject(metaJson, "meta", codec)
        val messages = decodeMessages(root["messages"], codec)
        val empty = JsonObject(
            LinkedHashMap<String, JsonElement>(root).apply {
                put("messages", JsonArray(emptyList()))
            },
        )
        return SplitMetaPayload(
            metaJson = codec.encodeToString(JsonObject.serializer(), empty),
            activeServerId = activeServerId(root),
            messages = messages,
        )
    }

    /**
     * Builds the v1→v2 plan. Top-level meta messages belong to the active
     * server and are merged with that server's snapshot; later (top-level)
     * entries win when a message id appears twice.
     */
    fun planMigration(
        metaJson: String,
        serverJsonById: Map<String, String>,
        hasher: MessageRowHasher,
        codec: Json = stateStorageCodec,
    ): MessageMigrationPlan {
        val version = persistedStateVersionOrNull(metaJson, codec)
        if (version != null && version > CURRENT_PERSISTED_STATE_VERSION) {
            throw StateMigrationException(
                "This Syna state was written by a newer app version (state version $version).",
            )
        }
        val meta = splitMetaPayload(metaJson, codec)
        val serverSplits = LinkedHashMap<String, SplitServerPayload>(serverJsonById.size)
        serverJsonById.forEach { (serverId, json) ->
            serverSplits[serverId] = splitServerPayload(json, codec)
        }

        val messagesByServer = LinkedHashMap<String, MutableList<ChatMessage>>()
        serverSplits.forEach { (serverId, split) ->
            messagesByServer.getOrPut(serverId) { mutableListOf() }.addAll(split.messages)
        }
        messagesByServer.getOrPut(meta.activeServerId) { mutableListOf() }.addAll(meta.messages)
        val rows = LinkedHashMap<String, List<MessageRowWrite>>(messagesByServer.size)
        messagesByServer.forEach { (serverId, messages) ->
            rows[serverId] = rowsFor(serverId, messages, hasher, codec)
        }

        return MessageMigrationPlan(
            metaJson = meta.metaJson,
            serverJsonById = serverSplits.mapValues { it.value.serverJson },
            messageRowsByServerId = rows,
            activeServerId = meta.activeServerId,
        )
    }

    /**
     * Injects the encrypted row payloads back into a server/meta JSON object.
     * A legacy payload that still carries embedded messages is returned as-is,
     * so a snapshot written before the v2 split remains readable.
     */
    fun attachMessages(
        root: JsonObject,
        messages: List<ChatMessage>,
        codec: Json = stateStorageCodec,
    ): JsonObject {
        val embedded = root["messages"]
        if (embedded != null && embedded !is JsonArray) {
            throw SecureStoreException("The encrypted Syna state has invalid message JSON.")
        }
        if (embedded is JsonArray && embedded.isNotEmpty()) return root
        val array = JsonArray(
            canonical(messages).map { message ->
                codec.encodeToJsonElement(ChatMessage.serializer(), message)
            },
        )
        return JsonObject(
            LinkedHashMap<String, JsonElement>(root).apply {
                put("messages", array)
            },
        )
    }

    /**
     * Decrypts and checks one row. AAD already binds the row to its server and
     * message ids; the plaintext metadata is additionally compared with the
     * decrypted [ChatMessage] and the keyed HMAC row hash, so editing a
     * timestamp, peer id, direction, kind, or expiry in the database is
     * detected rather than silently changing the index order. A pre-v3
     * unkeyed digest is rejected because it cannot match the HMAC.
     */
    fun decodeMessage(
        metadata: MessageRowMetadata,
        json: String,
        storedPayloadHash: String,
        hasher: MessageRowHasher,
        codec: Json = stateStorageCodec,
    ): ChatMessage {
        val message = try {
            codec.decodeFromString(ChatMessage.serializer(), json)
        } catch (failure: Exception) {
            throw SecureStoreException("An encrypted Syna message row is not valid JSON.", failure)
        }
        val actualHash = hasher.hash(metadata, json)
        if (actualHash != storedPayloadHash) {
            throw SecureStoreException("An encrypted Syna message row failed its integrity check.")
        }
        if (message.id != metadata.messageId ||
            message.peerIdHex != metadata.peerId ||
            message.timestamp != metadata.timestamp ||
            message.outgoing != metadata.outgoing ||
            message.kind != metadata.kind ||
            message.expiresAt != metadata.expiresAt
        ) {
            throw SecureStoreException(
                "An encrypted Syna message row does not match its plaintext metadata.",
            )
        }
        return message
    }

    /**
     * Parses a row and checks the clear legacy metadata without checking the
     * stored digest. The v2→v3 keyed-hash migration may run after the v4 blind
     * index migration, so a pre-v3 unkeyed digest is still valid at this point.
     */
    fun decodeMessageIgnoringHash(
        metadata: MessageRowMetadata,
        json: String,
        codec: Json = stateStorageCodec,
    ): ChatMessage {
        val message = try {
            codec.decodeFromString(ChatMessage.serializer(), json)
        } catch (failure: Exception) {
            throw SecureStoreException("An encrypted Syna message row is not valid JSON.", failure)
        }
        if (message.id != metadata.messageId ||
            message.peerIdHex != metadata.peerId ||
            message.timestamp != metadata.timestamp ||
            message.outgoing != metadata.outgoing ||
            message.kind != metadata.kind ||
            message.expiresAt != metadata.expiresAt
        ) {
            throw SecureStoreException(
                "An encrypted Syna message row does not match its plaintext metadata.",
            )
        }
        return message
    }

    /** Computes the index columns for a row from its exact, still-encrypted metadata. */
    fun indexColumns(
        metadata: MessageRowMetadata,
        groupIdHex: String?,
        index: ServerBlindIndex,
    ): MessageIndexColumns = index.columns(metadata, groupIdHex)

    fun decodeMessages(element: JsonElement?, codec: Json = stateStorageCodec): List<ChatMessage> {
        if (element == null) return emptyList()
        if (element !is JsonArray) {
            throw SecureStoreException("The encrypted Syna state has invalid message JSON.")
        }
        return element.map { message ->
            try {
                codec.decodeFromJsonElement(ChatMessage.serializer(), message)
            } catch (failure: Exception) {
                throw SecureStoreException(
                    "The encrypted Syna state contains an invalid message.",
                    failure,
                )
            }
        }
    }

    private fun parseObject(json: String, kind: String, codec: Json): JsonObject =
        try {
            codec.parseToJsonElement(json).jsonObject
        } catch (failure: Exception) {
            throw SecureStoreException("The encrypted Syna $kind row is not valid JSON.", failure)
        }

    private fun primitive(element: JsonElement?): String? =
        (element as? JsonPrimitive)?.contentOrNull

    private const val HMAC_ALGORITHM = "HmacSHA256"
    internal const val MESSAGE_HASH_DOMAIN = "Syna/state/message-hash/v1"
}
