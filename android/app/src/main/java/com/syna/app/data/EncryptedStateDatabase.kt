package com.syna.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.system.Os
import java.io.File
import javax.crypto.SecretKey

/**
 * Encrypted row storage for [PersistedState].
 *
 * The live `meta` row holds every flat field, each `servers` row holds one
 * [PersistedServerState], and each `messages` row holds one [ChatMessage].
 * Payloads are AES-GCM blobs tied to the row key, table kind, and row-format
 * schema version by AAD. Message metadata (server/message/peer id, timestamp,
 * outgoing flag, kind, expiry) is plaintext so SQLite can index conversations
 * and expiry; see [MessageRowMetadata] for the documented leak. Message
 * `payload_hash` is an HMAC-SHA256 under a separate Keystore key. The
 * `*_snapshot` tables hold an exact copy of the last successfully committed
 * state so a corrupt or undecryptable live row can fall back to it.
 *
 * ## Save batching and atomicity
 *
 * Saves are diffed per server. The first save (or any save while the snapshot
 * is not valid or the v1→v2 message move is incomplete) runs in one transaction.
 * Normal saves write each changed server, its message rows, and their old
 * snapshot copies in one transaction per server, then a final transaction
 * upserts the new live rows into the snapshot, deletes snapshot rows whose live
 * counterpart is gone, updates the meta row, and clears the `save_in_progress`
 * marker. This bounds transaction work for a 5,000-message server to that
 * server's changed rows. If the process dies between batches,
 * [STORE_META_SAVE_IN_PROGRESS] remains set and the next load restores the
 * last-good snapshot before reading, so a partial batch is never presented as
 * committed state. The final transaction is the only point where the snapshot
 * advances, so after every successful save it equals the live rows and the
 * marker is never cleared before that is true.
 *
 * ## Schema v2 migration
 *
 * `onUpgrade` only creates the new tables. The row move runs once after the
 * database is open, inside a transaction: decrypt each v1 server/meta payload,
 * split out messages, write message rows, rewrite the payloads with empty
 * message arrays, copy the old sealed meta/server bytes into the snapshot
 * tables, and set `messages_migrated`. If any step fails, the transaction rolls
 * back and the v1 rows remain readable through the embedded-message fallback;
 * [SecureStateStore] can then use the v1 last-good snapshot as before.
 *
 * ## Schema v3 migration
 *
 * Schema 3 replaces the unkeyed message SHA-256 with an HMAC under
 * `syna-state-message-hash-v1`. The message ciphertext format did not change,
 * so message AAD stays at [STATE_MESSAGE_AAD_VERSION] (2); only the clear hash
 * column is rewritten. The rehash runs after open in one transaction, rehashes
 * both live and snapshot rows, promotes the snapshot if live was partial or
 * corrupt, refreshes the snapshot from live, and only then writes
 * `payload_hash_version`. A failure rolls everything back and leaves the v2
 * rows readable. The same pass repairs the pre-v3 patchwork snapshot for
 * existing databases.
 */
internal class EncryptedStateDatabase(
    private val context: Context,
    private val directory: File,
    private val keyProvider: () -> SecretKey,
    private val hashKeyProvider: () -> SecretKey,
) {
    private val file = File(directory, DATABASE_NAME)
    private var helper: StateDatabaseHelper? = null
    private var rowMigrationsChecked = false

    fun databaseFile(): File = file

    fun exists(): Boolean = file.exists()

    fun hasFiles(): Boolean = DATABASE_FILE_NAME_SUFFIXES.any { suffix ->
        File(directory, DATABASE_NAME + suffix).exists()
    }

    /**
     * Reads only the migration marker. This deliberately does not run the
     * v2 message split or the v3 hash rehash: backend selection must not
     * mutate the database before we know it is authoritative.
     */
    fun migrationComplete(): Boolean = readStoreMeta(
        openDatabase(runRowMigrations = false),
        STORE_META_MIGRATION_COMPLETE,
    ) == "1"

    /**
     * True when the database already holds a live or last-good state row.
     * Used to stop legacy-file adoption from overwriting a newer database
     * whose migration marker was never set.
     */
    fun hasCommittedState(): Boolean {
        val database = openDatabase(runRowMigrations = false)
        return readMetaPayload(database, TABLE_META) != null ||
            readMetaPayload(database, TABLE_META_SNAPSHOT) != null
    }

    fun markMigrationComplete() {
        val database = openDatabase()
        database.beginTransaction()
        try {
            writeStoreMeta(database, STORE_META_MIGRATION_COMPLETE, "1")
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /** True when a batched save did not reach its final marker. */
    fun saveInProgress(): Boolean = readStoreMeta(
        openDatabase(),
        STORE_META_SAVE_IN_PROGRESS,
    ) == "1"

    /** Reads the live rows, or null when no state has been saved yet. */
    fun loadCurrent(): PersistedState? = readState(
        database = openDatabase(),
        metaTable = TABLE_META,
        serverTable = TABLE_SERVERS,
        messageTable = TABLE_MESSAGES,
    )

    /**
     * Reads the previous committed state and, when it is readable, copies it
     * back over the live rows. The copy-back is best-effort: callers still get
     * the recovered state if the disk prevents restoring it.
     */
    fun loadSnapshotAndPromote(): PersistedState? {
        val database = openDatabase()
        return readSnapshotAndPromote(database)
    }

    /**
     * Atomically writes [state], updating only server and message rows whose
     * serialized payload or plaintext metadata changed. Before a row changes,
     * its old committed contents are copied into the snapshot tables.
     */
    fun save(
        state: PersistedState,
        markMigrationComplete: Boolean = false,
        /**
         * Internal instrumentation hook, invoked with the zero-based batch
         * index immediately after that server's transaction has committed and
         * before the final snapshot/meta transaction. Production callers never
         * pass it; see the separate-process crash test.
         */
        afterServerBatch: ((Int) -> Unit)? = null,
    ) {
        val database = openDatabase()

        // A previous batched save did not finish. Restore the last-good
        // snapshot first so the diff never treats a partial batch as committed.
        if (saveInProgress()) {
            if (readSnapshotAndPromote(database) == null || saveInProgress()) {
                throw SecureStoreException(
                    "A previous Syna save did not finish and the last-good state could not be restored.",
                )
            }
        }

        val cipher = AesGcmStateRowCipher(keyProvider())
        val split = StatePayloads.split(state, HmacMessageRowHasher(hashKeyProvider()))
        val now = System.currentTimeMillis()
        val existingMeta = readMetaRow(database)
        val existingServers = readServerRows(database)
        val serverDiff = StatePayloads.diffServerRows(split.serverJsonById, existingServers)
        val messagesMigrated = readStoreMeta(database, STORE_META_MESSAGES_MIGRATED) == "1"
        val snapshotValid = readStoreMeta(database, STORE_META_SNAPSHOT_VALID) == "1"

        if (!messagesMigrated || !snapshotValid || existingMeta == null) {
            // One transaction for the first save, a recovery from an incomplete
            // migration, or a damaged snapshot. It also completes the v1→v2 move.
            saveFullRewrite(
                database = database,
                cipher = cipher,
                split = split,
                serverDiff = serverDiff,
                now = now,
                markMigrationComplete = markMigrationComplete,
            )
            return
        }

        val existingMessages = readStoredMessageRows(database)
        val messageDiffs = LinkedHashMap<String, MessageRowDiff>(split.messageRowsByServerId.size)
        split.messageRowsByServerId.forEach { (serverId, rows) ->
            messageDiffs[serverId] = StateMessageRows.diff(
                desired = rows,
                existing = existingMessages[serverId].orEmpty(),
            )
        }
        val orphanMessageServers = existingMessages.keys
            .filter { it !in split.messageRowsByServerId }
            .filter { it !in serverDiff.deletes }
        val legacySnapshot =
            readStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED) == "1"

        saveInBatches(
            database = database,
            cipher = cipher,
            split = split,
            existingMeta = existingMeta,
            serverDiff = serverDiff,
            messageDiffs = messageDiffs,
            orphanMessageServers = orphanMessageServers,
            legacySnapshot = legacySnapshot,
            now = now,
            markMigrationComplete = markMigrationComplete,
            afterServerBatch = afterServerBatch,
        )
    }

    fun close() {
        helper?.close()
        helper = null
        rowMigrationsChecked = false
    }

    /** Closes the database and deletes the database plus its journal files. */
    fun deleteFiles() {
        close()
        DATABASE_FILE_NAME_SUFFIXES.forEach { suffix ->
            File(directory, DATABASE_NAME + suffix).delete()
        }
    }

    private fun saveFullRewrite(
        database: SQLiteDatabase,
        cipher: AesGcmStateRowCipher,
        split: SplitStatePayload,
        serverDiff: ServerRowDiff,
        now: Long,
        markMigrationComplete: Boolean,
    ) {
        val metaHash = StatePayloads.sha256Hex(split.metaJson)
        database.beginTransaction()
        try {
            val existingMeta = readMetaRow(database)
            if (existingMeta == null || existingMeta.payloadHash != metaHash) {
                writeMetaRow(
                    database = database,
                    sealed = cipher.seal(
                        split.metaJson.toByteArray(Charsets.UTF_8),
                        StateRowAad.meta(STATE_META_SERVER_AAD_VERSION),
                    ),
                    payloadHash = metaHash,
                    updatedAt = now,
                )
            }

            serverDiff.writes.forEach { write ->
                writeServerRow(
                    database = database,
                    serverId = write.serverId,
                    position = write.position,
                    sealed = cipher.seal(
                        write.json.toByteArray(Charsets.UTF_8),
                        StateRowAad.server(STATE_META_SERVER_AAD_VERSION, write.serverId),
                    ),
                    payloadHash = write.payloadHash,
                    updatedAt = now,
                )
            }

            // A full rewrite owns the complete message table. Clearing it is
            // cheaper than reasoning about leftovers from an interrupted or v1
            // layout and keeps the row set exactly equal to the desired state.
            database.delete(TABLE_MESSAGES, null, null)
            split.messageRowsByServerId.forEach { (serverId, rows) ->
                rows.forEach { row ->
                    writeMessageRow(
                        database = database,
                        serverId = serverId,
                        row = row,
                        sealed = cipher.seal(
                            row.json.toByteArray(Charsets.UTF_8),
                            StateRowAad.messageRow(serverId, row.metadata.messageId),
                        ),
                        updatedAt = now,
                    )
                }
            }

            serverDiff.deletes.forEach { serverId ->
                database.delete(TABLE_SERVERS, "$COL_SERVER_ID = ?", arrayOf(serverId))
            }

            replaceSnapshotWithCurrent(database)
            writeStoreMeta(database, STORE_META_SCHEMA_VERSION, STATE_DB_SCHEMA_VERSION.toString())
            writeStoreMeta(database, STORE_META_PAYLOAD_HASH_VERSION, PAYLOAD_HASH_VERSION)
            writeStoreMeta(database, STORE_META_MESSAGES_MIGRATED, "1")
            writeStoreMeta(database, STORE_META_SNAPSHOT_VALID, "1")
            writeStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED, "0")
            writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "0")
            if (markMigrationComplete) {
                writeStoreMeta(database, STORE_META_MIGRATION_COMPLETE, "1")
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun saveInBatches(
        database: SQLiteDatabase,
        cipher: AesGcmStateRowCipher,
        split: SplitStatePayload,
        existingMeta: StoredMetaRow?,
        serverDiff: ServerRowDiff,
        messageDiffs: Map<String, MessageRowDiff>,
        orphanMessageServers: List<String>,
        legacySnapshot: Boolean,
        now: Long,
        markMigrationComplete: Boolean,
        afterServerBatch: ((Int) -> Unit)? = null,
    ) {
        val metaHash = StatePayloads.sha256Hex(split.metaJson)
        val serverWritesById = serverDiff.writes.associateBy { it.serverId }
        val snapshotCopies = serverDiff.snapshotCopies.toHashSet()
        val snapshotDeletes = serverDiff.snapshotDeletes.toHashSet()
        val changedServerIds = LinkedHashSet<String>()
        changedServerIds += serverWritesById.keys
        messageDiffs.forEach { (serverId, diff) ->
            if (!diff.isEmpty) changedServerIds += serverId
        }
        val metaChanged = existingMeta == null || existingMeta.payloadHash != metaHash
        val hasLiveChanges = changedServerIds.isNotEmpty() ||
            serverDiff.deletes.isNotEmpty() ||
            orphanMessageServers.isNotEmpty() ||
            metaChanged

        if (!hasLiveChanges) {
            if (!legacySnapshot && !markMigrationComplete) return
            database.beginTransaction()
            try {
                if (legacySnapshot) {
                    replaceSnapshotWithCurrent(database)
                    writeStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED, "0")
                }
                if (markMigrationComplete) {
                    writeStoreMeta(database, STORE_META_MIGRATION_COMPLETE, "1")
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            return
        }

        // The marker is committed before the first row change. If anything
        // fails, the next open restores snapshot tables, which are still the
        // previous committed state because each batch copies before writing.
        writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "1")

        changedServerIds.forEachIndexed { index, serverId ->
            database.beginTransaction()
            try {
                if (!legacySnapshot) {
                    if (serverId in snapshotDeletes) {
                        database.delete(
                            TABLE_SERVERS_SNAPSHOT,
                            "$COL_SERVER_ID = ?",
                            arrayOf(serverId),
                        )
                        database.delete(
                            TABLE_MESSAGES_SNAPSHOT,
                            "$COL_SERVER_ID = ?",
                            arrayOf(serverId),
                        )
                    }
                    if (serverId in snapshotCopies) {
                        copyServerToSnapshot(database, serverId)
                    }
                }
                messageDiffs[serverId]?.let { diff ->
                    applyMessageDiff(
                        database = database,
                        cipher = cipher,
                        serverId = serverId,
                        diff = diff,
                        copyToSnapshot = !legacySnapshot,
                        updatedAt = now,
                    )
                }
                serverWritesById[serverId]?.let { write ->
                    writeServerRow(
                        database = database,
                        serverId = write.serverId,
                        position = write.position,
                        sealed = cipher.seal(
                            write.json.toByteArray(Charsets.UTF_8),
                            StateRowAad.server(STATE_META_SERVER_AAD_VERSION, write.serverId),
                        ),
                        payloadHash = write.payloadHash,
                        updatedAt = now,
                    )
                }
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
            // Test-only observation point: this batch is durable, but the
            // snapshot has not advanced and save_in_progress is still set.
            afterServerBatch?.invoke(index)
        }

        serverDiff.deletes.forEach { serverId ->
            database.beginTransaction()
            try {
                if (!legacySnapshot) {
                    copyServerToSnapshot(database, serverId)
                    copyMessagesToSnapshot(database, serverId)
                }
                database.delete(TABLE_MESSAGES, "$COL_SERVER_ID = ?", arrayOf(serverId))
                database.delete(TABLE_SERVERS, "$COL_SERVER_ID = ?", arrayOf(serverId))
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }

        orphanMessageServers.forEach { serverId ->
            database.beginTransaction()
            try {
                if (!legacySnapshot) {
                    copyMessagesToSnapshot(database, serverId)
                }
                database.delete(TABLE_MESSAGES, "$COL_SERVER_ID = ?", arrayOf(serverId))
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }

        database.beginTransaction()
        try {
            if (metaChanged) {
                if (!legacySnapshot) {
                    if (existingMeta == null) {
                        database.delete(TABLE_META_SNAPSHOT, null, null)
                    } else {
                        copyMetaToSnapshot(database, existingMeta)
                    }
                }
                writeMetaRow(
                    database = database,
                    sealed = cipher.seal(
                        split.metaJson.toByteArray(Charsets.UTF_8),
                        StateRowAad.meta(STATE_META_SERVER_AAD_VERSION),
                    ),
                    payloadHash = metaHash,
                    updatedAt = now,
                )
            }
            if (legacySnapshot) {
                // The v1 snapshot has messages embedded in its server rows.
                // Replace it with the now fully split live rows so later
                // per-row snapshot maintenance stays consistent.
                replaceSnapshotWithCurrent(database)
                writeStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED, "0")
            } else {
                // The per-server batches only copied old rows into the
                // snapshot so a crash could restore the previous committed
                // state. Now that every live batch has committed, advance the
                // snapshot to the new state: upsert touched rows from live and
                // delete snapshot rows whose live counterpart is gone. The
                // marker below is cleared in the same transaction, so live and
                // last-good can never diverge.
                val (serverUpserts, messageUpserts) = snapshotUpserts(
                    serverWrites = serverWritesById.keys,
                    messageDiffs = messageDiffs,
                )
                syncSnapshotWithLive(
                    target = SqliteSnapshotTarget(database),
                    serverUpserts = serverUpserts,
                    messageUpserts = messageUpserts,
                )
            }
            writeStoreMeta(database, STORE_META_SCHEMA_VERSION, STATE_DB_SCHEMA_VERSION.toString())
            writeStoreMeta(database, STORE_META_PAYLOAD_HASH_VERSION, PAYLOAD_HASH_VERSION)
            writeStoreMeta(database, STORE_META_MESSAGES_MIGRATED, "1")
            writeStoreMeta(database, STORE_META_SNAPSHOT_VALID, "1")
            writeStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED, "0")
            if (markMigrationComplete) {
                writeStoreMeta(database, STORE_META_MIGRATION_COMPLETE, "1")
            }
            writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "0")
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun applyMessageDiff(
        database: SQLiteDatabase,
        cipher: AesGcmStateRowCipher,
        serverId: String,
        diff: MessageRowDiff,
        copyToSnapshot: Boolean,
        updatedAt: Long,
    ) {
        if (copyToSnapshot) {
            diff.snapshotCopies.forEach { key ->
                copyMessageToSnapshot(database, key.serverId, key.messageId)
            }
            diff.snapshotDeletes.forEach { key ->
                database.delete(
                    TABLE_MESSAGES_SNAPSHOT,
                    "$COL_SERVER_ID = ? AND $COL_MESSAGE_ID = ?",
                    arrayOf(key.serverId, key.messageId),
                )
            }
        }
        diff.writes.forEach { row ->
            writeMessageRow(
                database = database,
                serverId = serverId,
                row = row,
                sealed = cipher.seal(
                    row.json.toByteArray(Charsets.UTF_8),
                    StateRowAad.messageRow(serverId, row.metadata.messageId),
                ),
                updatedAt = updatedAt,
            )
        }
        diff.deletes.forEach { row ->
            database.delete(
                TABLE_MESSAGES,
                "$COL_SERVER_ID = ? AND $COL_MESSAGE_ID = ?",
                arrayOf(row.serverId, row.messageId),
            )
        }
    }

    private class SqliteSnapshotTarget(
        private val database: SQLiteDatabase,
    ) : StateSnapshotTarget {
        override fun upsertMetaSnapshotFromLive() {
            database.execSQL(INSERT_META_SNAPSHOT_BY_KEY, arrayOf(STATE_DB_META_KEY))
        }

        override fun upsertServerSnapshotFromLive(serverId: String) {
            database.execSQL(INSERT_SERVER_SNAPSHOT_BY_ID, arrayOf(serverId))
        }

        override fun upsertMessageSnapshotFromLive(serverId: String, messageId: String) {
            database.execSQL(INSERT_MESSAGE_SNAPSHOT_BY_ID, arrayOf(serverId, messageId))
        }

        override fun deleteSnapshotRowsMissingFromLive() {
            database.execSQL(DELETE_META_SNAPSHOT_MISSING_FROM_LIVE)
            database.execSQL(DELETE_SERVERS_SNAPSHOT_MISSING_FROM_LIVE)
            database.execSQL(DELETE_MESSAGES_SNAPSHOT_MISSING_FROM_LIVE)
        }
    }

    private fun readSnapshotAndPromote(database: SQLiteDatabase): PersistedState? {
        val recovered = readState(
            database = database,
            metaTable = TABLE_META_SNAPSHOT,
            serverTable = TABLE_SERVERS_SNAPSHOT,
            messageTable = TABLE_MESSAGES_SNAPSHOT,
        ) ?: return null
        runCatching { promoteSnapshot(database) }
        return recovered
    }

    private fun readState(
        database: SQLiteDatabase,
        metaTable: String,
        serverTable: String,
        messageTable: String,
    ): PersistedState? {
        val cipher = AesGcmStateRowCipher(keyProvider())
        val hasher = HmacMessageRowHasher(hashKeyProvider())
        val sealedMeta = readMetaPayload(database, metaTable) ?: return null
        val metaPlaintext = cipher.open(
            sealedMeta,
            StateRowAad.meta(STATE_META_SERVER_AAD_VERSION),
        )
        val metaJson = try {
            metaPlaintext.toString(Charsets.UTF_8)
        } finally {
            metaPlaintext.fill(0)
        }

        // A state written by a newer build must never be silently downgraded
        // to the snapshot (which would drop fields). Detect that before any
        // other parsing can turn it into an ordinary corruption fallback.
        val version = persistedStateVersionOrNull(metaJson, stateStorageCodec)
        if (version != null && version > CURRENT_PERSISTED_STATE_VERSION) {
            throw StateMigrationException(
                "This Syna state was written by a newer app version (state version $version).",
            )
        }

        val serverJsonById = LinkedHashMap<String, String>()
        database.query(
            serverTable,
            arrayOf(COL_SERVER_ID, COL_PAYLOAD),
            null,
            null,
            null,
            null,
            "$COL_POSITION ASC, $COL_SERVER_ID ASC",
        ).use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(COL_SERVER_ID)
            val payloadColumn = cursor.getColumnIndexOrThrow(COL_PAYLOAD)
            while (cursor.moveToNext()) {
                val serverId = cursor.getString(idColumn)
                val plaintext = cipher.open(
                    cursor.getBlob(payloadColumn),
                    StateRowAad.server(STATE_META_SERVER_AAD_VERSION, serverId),
                )
                serverJsonById[serverId] = try {
                    plaintext.toString(Charsets.UTF_8)
                } finally {
                    plaintext.fill(0)
                }
            }
        }
        val messagesByServerId = readMessages(database, messageTable, cipher, hasher)
        return decodeState(metaJson, serverJsonById, messagesByServerId)
    }

    private fun decodeState(
        metaJson: String,
        serverJsonById: Map<String, String>,
        messagesByServerId: Map<String, List<ChatMessage>>,
    ): PersistedState {
        val merged = try {
            StatePayloads.assembleJson(
                metaJson,
                serverJsonById,
                messagesByServerId,
                stateStorageCodec,
            )
        } catch (failure: SecureStoreException) {
            throw failure
        } catch (failure: Exception) {
            throw SecureStoreException("The encrypted Syna state is not valid JSON.", failure)
        }
        val migrated = try {
            migratePersistedStateJson(merged, stateStorageCodec)
        } catch (failure: StateMigrationException) {
            // The future-version case was rejected above. Anything else is a
            // corrupt row that the last-good snapshot may be able to replace.
            throw SecureStoreException("The encrypted Syna state is not valid.", failure)
        }
        return try {
            stateStorageCodec.decodeFromString(PersistedState.serializer(), migrated)
        } catch (failure: Exception) {
            throw SecureStoreException("The encrypted Syna state could not be decoded.", failure)
        }
    }

    private fun readMessages(
        database: SQLiteDatabase,
        table: String,
        cipher: AesGcmStateRowCipher,
        hasher: MessageRowHasher,
    ): Map<String, List<ChatMessage>> {
        val byServer = LinkedHashMap<String, MutableList<ChatMessage>>()
        database.query(
            table,
            arrayOf(
                COL_SERVER_ID,
                COL_MESSAGE_ID,
                COL_PEER_ID,
                COL_TIMESTAMP,
                COL_OUTGOING,
                COL_KIND,
                COL_EXPIRES_AT,
                COL_PAYLOAD,
                COL_PAYLOAD_HASH,
            ),
            null,
            null,
            null,
            null,
            "$COL_SERVER_ID ASC, $COL_TIMESTAMP ASC, $COL_MESSAGE_ID ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val serverId = cursor.getString(0)
                val messageId = cursor.getString(1)
                val metadata = MessageRowMetadata(
                    serverId = serverId,
                    messageId = messageId,
                    peerId = cursor.getString(2),
                    timestamp = cursor.getLong(3),
                    outgoing = cursor.getInt(4) != 0,
                    kind = cursor.getString(5),
                    expiresAt = cursor.getLong(6),
                )
                val plaintext = cipher.open(
                    cursor.getBlob(7),
                    StateRowAad.messageRow(serverId, messageId),
                )
                val json = try {
                    plaintext.toString(Charsets.UTF_8)
                } finally {
                    plaintext.fill(0)
                }
                val message = StateMessageRows.decodeMessage(
                    metadata = metadata,
                    json = json,
                    storedPayloadHash = cursor.getBlob(8).toHex(),
                    hasher = hasher,
                    codec = stateStorageCodec,
                )
                byServer.getOrPut(serverId) { mutableListOf() } += message
            }
        }
        return byServer.mapValues { (_, messages) -> StateMessageRows.canonical(messages) }
    }

    private fun promoteSnapshot(database: SQLiteDatabase) {
        database.beginTransaction()
        try {
            copySnapshotToLive(database)
            writeStoreMeta(database, STORE_META_SNAPSHOT_VALID, "1")
            writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "0")
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /** Replaces the live tables from the snapshot without opening a transaction. */
    private fun copySnapshotToLive(database: SQLiteDatabase) {
        database.delete(TABLE_META, null, null)
        database.delete(TABLE_SERVERS, null, null)
        database.delete(TABLE_MESSAGES, null, null)
        database.execSQL(INSERT_META_FROM_SNAPSHOT)
        database.execSQL(INSERT_SERVERS_FROM_SNAPSHOT)
        database.execSQL(INSERT_MESSAGES_FROM_SNAPSHOT)
    }

    private fun replaceSnapshotWithCurrent(database: SQLiteDatabase) {
        database.delete(TABLE_META_SNAPSHOT, null, null)
        database.delete(TABLE_SERVERS_SNAPSHOT, null, null)
        database.delete(TABLE_MESSAGES_SNAPSHOT, null, null)
        database.execSQL(INSERT_META_FROM_CURRENT)
        database.execSQL(INSERT_SERVERS_FROM_CURRENT)
        database.execSQL(INSERT_MESSAGES_FROM_CURRENT)
    }

    private fun copyMetaToSnapshot(database: SQLiteDatabase, row: StoredMetaRow) {
        val values = ContentValues().apply {
            put(COL_KEY, STATE_DB_META_KEY)
            put(COL_PAYLOAD, row.payload)
            put(COL_PAYLOAD_HASH, row.payloadHash)
            put(COL_UPDATED_AT, row.updatedAt)
        }
        database.insertWithOnConflict(
            TABLE_META_SNAPSHOT,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun copyServerToSnapshot(database: SQLiteDatabase, serverId: String) {
        database.execSQL(INSERT_SERVER_SNAPSHOT_BY_ID, arrayOf(serverId))
    }

    private fun copyMessagesToSnapshot(database: SQLiteDatabase, serverId: String) {
        database.execSQL(INSERT_MESSAGES_SNAPSHOT_BY_SERVER, arrayOf(serverId))
    }

    private fun copyMessageToSnapshot(
        database: SQLiteDatabase,
        serverId: String,
        messageId: String,
    ) {
        database.execSQL(INSERT_MESSAGE_SNAPSHOT_BY_ID, arrayOf(serverId, messageId))
    }

    private fun writeMetaRow(
        database: SQLiteDatabase,
        sealed: ByteArray,
        payloadHash: String,
        updatedAt: Long,
    ) {
        val values = ContentValues().apply {
            put(COL_KEY, STATE_DB_META_KEY)
            put(COL_PAYLOAD, sealed)
            put(COL_PAYLOAD_HASH, payloadHash)
            put(COL_UPDATED_AT, updatedAt)
        }
        database.insertWithOnConflict(
            TABLE_META,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun writeServerRow(
        database: SQLiteDatabase,
        serverId: String,
        position: Int,
        sealed: ByteArray,
        payloadHash: String,
        updatedAt: Long,
    ) {
        val values = ContentValues().apply {
            put(COL_SERVER_ID, serverId)
            put(COL_POSITION, position)
            put(COL_PAYLOAD, sealed)
            put(COL_PAYLOAD_HASH, payloadHash)
            put(COL_UPDATED_AT, updatedAt)
        }
        database.insertWithOnConflict(
            TABLE_SERVERS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun writeMessageRow(
        database: SQLiteDatabase,
        serverId: String,
        row: MessageRowWrite,
        sealed: ByteArray,
        updatedAt: Long,
    ) {
        val values = ContentValues().apply {
            put(COL_SERVER_ID, serverId)
            put(COL_MESSAGE_ID, row.metadata.messageId)
            put(COL_PEER_ID, row.metadata.peerId)
            put(COL_TIMESTAMP, row.metadata.timestamp)
            put(COL_OUTGOING, if (row.metadata.outgoing) 1 else 0)
            put(COL_KIND, row.metadata.kind)
            put(COL_EXPIRES_AT, row.metadata.expiresAt)
            put(COL_PAYLOAD, sealed)
            put(COL_PAYLOAD_HASH, row.payloadHash.hexToBytes())
            put(COL_UPDATED_AT, updatedAt)
        }
        database.insertWithOnConflict(
            TABLE_MESSAGES,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun readMetaPayload(database: SQLiteDatabase, table: String): ByteArray? =
        database.query(
            table,
            arrayOf(COL_PAYLOAD),
            "$COL_KEY = ?",
            arrayOf(STATE_DB_META_KEY),
            null,
            null,
            null,
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getBlob(0) else null
        }

    private fun readMetaRow(database: SQLiteDatabase): StoredMetaRow? =
        database.query(
            TABLE_META,
            arrayOf(COL_PAYLOAD, COL_PAYLOAD_HASH, COL_UPDATED_AT),
            "$COL_KEY = ?",
            arrayOf(STATE_DB_META_KEY),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                StoredMetaRow(
                    payload = cursor.getBlob(0),
                    payloadHash = cursor.getString(1),
                    updatedAt = cursor.getLong(2),
                )
            }
        }

    private fun readServerRows(database: SQLiteDatabase): List<StoredServerRow> =
        database.query(
            TABLE_SERVERS,
            arrayOf(COL_SERVER_ID, COL_POSITION, COL_PAYLOAD_HASH),
            null,
            null,
            null,
            null,
            "$COL_POSITION ASC, $COL_SERVER_ID ASC",
        ).use { cursor ->
            val rows = ArrayList<StoredServerRow>(cursor.count)
            while (cursor.moveToNext()) {
                rows += StoredServerRow(
                    serverId = cursor.getString(0),
                    position = cursor.getInt(1),
                    payloadHash = cursor.getString(2),
                )
            }
            rows
        }

    private fun readStoredMessageRows(
        database: SQLiteDatabase,
    ): Map<String, List<StoredMessageRow>> {
        val byServer = LinkedHashMap<String, MutableList<StoredMessageRow>>()
        database.query(
            TABLE_MESSAGES,
            arrayOf(COL_SERVER_ID, COL_MESSAGE_ID, COL_PAYLOAD_HASH),
            null,
            null,
            null,
            null,
            "$COL_SERVER_ID ASC, $COL_MESSAGE_ID ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val serverId = cursor.getString(0)
                byServer.getOrPut(serverId) { mutableListOf() } += StoredMessageRow(
                    serverId = serverId,
                    messageId = cursor.getString(1),
                    payloadHash = cursor.getBlob(2).toHex(),
                )
            }
        }
        return byServer
    }

    private fun openDatabase(runRowMigrations: Boolean = true): SQLiteDatabase {
        val active = helper ?: StateDatabaseHelper(context, file.absolutePath)
            .also { helper = it }
        val database = active.writableDatabase
        restrictStorageMode()
        validateStateDatabaseSchemaVersion(database.version)
        readStoreMeta(database, STORE_META_SCHEMA_VERSION)?.toIntOrNull()?.let {
            validateStateDatabaseSchemaVersion(it)
        }
        if (runRowMigrations && !rowMigrationsChecked) {
            // Attempt the row migrations once per open. If either fails, its
            // transaction rolls back and the previous rows (and last-good
            // snapshot) stay readable through the v1 embedded-message fallback
            // in readState.
            rowMigrationsChecked = true
            migrateMessagesIfNeeded(database)
            migratePayloadHashesIfNeeded(database)
            // The hash rehash may have promoted a v1 last-good snapshot. That
            // snapshot has embedded messages, so split it before returning.
            migrateMessagesIfNeeded(database)
        }
        return database
    }

    private fun restrictStorageMode() {
        runCatching { Os.chmod(directory.absolutePath, 448) } // 0700
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            val target = File(directory, DATABASE_NAME + suffix)
            if (!target.exists()) continue
            runCatching { Os.chmod(target.absolutePath, 384) } // 0600
        }
    }

    /**
     * Moves v1 server/meta messages into `messages` rows. Runs once, in one
     * transaction. `onUpgrade` has already created the v2 tables and bumped the
     * database version; this function only changes row contents and markers.
     */
    private fun migrateMessagesIfNeeded(database: SQLiteDatabase) {
        if (readStoreMeta(database, STORE_META_MESSAGES_MIGRATED) == "1") return
        val decision = decideMessageRowMigration(
            schemaVersion = database.version,
            messagesMigrated = false,
        )
        if (decision == MessageRowMigrationDecision.COMPLETE) return

        val cipher = AesGcmStateRowCipher(keyProvider())
        val hasher = HmacMessageRowHasher(hashKeyProvider())
        val now = System.currentTimeMillis()
        database.beginTransaction()
        try {
            val metaRow = readMetaRow(database)
            if (metaRow == null) {
                writeStoreMeta(database, STORE_META_MESSAGES_MIGRATED, "1")
                writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "0")
                database.setTransactionSuccessful()
                return
            }

            val metaPlaintext = cipher.open(
                metaRow.payload,
                StateRowAad.meta(STATE_META_SERVER_AAD_VERSION),
            )
            val metaJson = try {
                metaPlaintext.toString(Charsets.UTF_8)
            } finally {
                metaPlaintext.fill(0)
            }

            val rawServers = readRawServerRows(database)
            val serverJsonById = LinkedHashMap<String, String>(rawServers.size)
            rawServers.forEach { raw ->
                val plaintext = cipher.open(
                    raw.payload,
                    StateRowAad.server(STATE_META_SERVER_AAD_VERSION, raw.serverId),
                )
                serverJsonById[raw.serverId] = try {
                    plaintext.toString(Charsets.UTF_8)
                } finally {
                    plaintext.fill(0)
                }
            }

            val plan = StateMessageRows.planMigration(
                metaJson = metaJson,
                serverJsonById = serverJsonById,
                hasher = hasher,
                codec = stateStorageCodec,
            )

            // Literal old ciphertexts become the last-good snapshot. They still
            // contain embedded messages, hence the legacy snapshot marker.
            database.delete(TABLE_META_SNAPSHOT, null, null)
            database.delete(TABLE_SERVERS_SNAPSHOT, null, null)
            database.delete(TABLE_MESSAGES_SNAPSHOT, null, null)
            database.execSQL(INSERT_META_FROM_CURRENT)
            database.execSQL(INSERT_SERVERS_FROM_CURRENT)

            database.delete(TABLE_MESSAGES, null, null)
            plan.messageRowsByServerId.forEach { (serverId, rows) ->
                rows.forEach { row ->
                    writeMessageRow(
                        database = database,
                        serverId = serverId,
                        row = row,
                        sealed = cipher.seal(
                            row.json.toByteArray(Charsets.UTF_8),
                            StateRowAad.messageRow(serverId, row.metadata.messageId),
                        ),
                        updatedAt = now,
                    )
                }
            }

            writeMetaRow(
                database = database,
                sealed = cipher.seal(
                    plan.metaJson.toByteArray(Charsets.UTF_8),
                    StateRowAad.meta(STATE_META_SERVER_AAD_VERSION),
                ),
                payloadHash = StatePayloads.sha256Hex(plan.metaJson),
                updatedAt = now,
            )

            val positions = rawServers.associate { it.serverId to it.position }
            plan.serverJsonById.forEach { (serverId, json) ->
                val position = positions[serverId] ?: 0
                writeServerRow(
                    database = database,
                    serverId = serverId,
                    position = position,
                    sealed = cipher.seal(
                        json.toByteArray(Charsets.UTF_8),
                        StateRowAad.server(STATE_META_SERVER_AAD_VERSION, serverId),
                    ),
                    payloadHash = StatePayloads.sha256Hex(json),
                    updatedAt = now,
                )
            }

            writeStoreMeta(database, STORE_META_SCHEMA_VERSION, STATE_DB_SCHEMA_VERSION.toString())
            writeStoreMeta(database, STORE_META_MESSAGES_MIGRATED, "1")
            writeStoreMeta(database, STORE_META_SNAPSHOT_VALID, "1")
            writeStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED, "1")
            writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "0")
            database.setTransactionSuccessful()
        } catch (failure: Exception) {
            throw if (failure is StateMigrationException || failure is SecureStoreException) {
                failure
            } else {
                SecureStoreException("Could not migrate the encrypted Syna message rows.", failure)
            }
        } finally {
            database.endTransaction()
        }
    }

    /**
     * Schema 2 stored an unkeyed SHA-256 `payload_hash`; schema 3 stores an
     * HMAC-SHA256 under the separate message-hash key. Rehash every readable
     * live and snapshot row in one transaction, then make the snapshot an
     * exact copy of live. The marker is written last, so a failure rolls the
     * whole upgrade back and the pre-v3 rows remain readable.
     */
    private fun migratePayloadHashesIfNeeded(database: SQLiteDatabase) {
        if (readStoreMeta(database, STORE_META_PAYLOAD_HASH_VERSION) == PAYLOAD_HASH_VERSION) {
            return
        }
        val cipher = AesGcmStateRowCipher(keyProvider())
        val hasher = HmacMessageRowHasher(hashKeyProvider())
        database.beginTransaction()
        try {
            val saveWasInProgress = readStoreMeta(database, STORE_META_SAVE_IN_PROGRESS) == "1"
            val liveFailures = rehashMessageRows(database, TABLE_MESSAGES, cipher, hasher)
            rehashMessageRows(database, TABLE_MESSAGES_SNAPSHOT, cipher, hasher)
            val snapshotReadable = readMetaPayload(database, TABLE_META_SNAPSHOT) != null &&
                runCatching {
                    readState(
                        database = database,
                        metaTable = TABLE_META_SNAPSHOT,
                        serverTable = TABLE_SERVERS_SNAPSHOT,
                        messageTable = TABLE_MESSAGES_SNAPSHOT,
                    )
                }.getOrNull() != null

            val plan = planPayloadHashMigration(
                saveWasInProgress = saveWasInProgress,
                liveFailures = liveFailures,
                snapshotReadable = snapshotReadable,
                snapshotLegacyEmbedded =
                    readStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED) == "1",
            )
            if (plan.promoteSnapshot) {
                // A previous batched save did not commit, or a live row is
                // corrupt. The snapshot has now been rehashed too, so promote
                // it before declaring the schema upgrade complete.
                copySnapshotToLive(database)
                writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "0")
                writeStoreMeta(database, STORE_META_SNAPSHOT_VALID, "1")
            }

            if (plan.resplitMessages) {
                // Live now carries a v1 snapshot's embedded messages. The
                // follow-up migration pass splits them with the keyed hasher.
                writeStoreMeta(database, STORE_META_MESSAGES_MIGRATED, "0")
            } else if (plan.refreshSnapshot) {
                // Live is the newest readable state. Replace the old patchwork
                // or legacy snapshot with an exact copy so the F1 invariant
                // starts clean even for databases written by schema 2.
                replaceSnapshotWithCurrent(database)
                writeStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED, "0")
                writeStoreMeta(database, STORE_META_SNAPSHOT_VALID, "1")
            }
            writeStoreMeta(database, STORE_META_SCHEMA_VERSION, STATE_DB_SCHEMA_VERSION.toString())
            writeStoreMeta(database, STORE_META_PAYLOAD_HASH_VERSION, PAYLOAD_HASH_VERSION)
            database.setTransactionSuccessful()
        } catch (failure: Exception) {
            throw if (failure is StateMigrationException || failure is SecureStoreException) {
                failure
            } else {
                SecureStoreException(
                    "Could not upgrade the encrypted Syna message hashes.",
                    failure,
                )
            }
        } finally {
            database.endTransaction()
        }
    }

    /** Returns how many rows could not be decrypted and rehashed. */
    private fun rehashMessageRows(
        database: SQLiteDatabase,
        table: String,
        cipher: AesGcmStateRowCipher,
        hasher: MessageRowHasher,
    ): Int {
        val rows = ArrayList<StoredMessageCryptoRow>()
        database.query(
            table,
            arrayOf(
                COL_SERVER_ID,
                COL_MESSAGE_ID,
                COL_PEER_ID,
                COL_TIMESTAMP,
                COL_OUTGOING,
                COL_KIND,
                COL_EXPIRES_AT,
                COL_PAYLOAD,
                COL_PAYLOAD_HASH,
            ),
            null,
            null,
            null,
            null,
            "$COL_SERVER_ID ASC, $COL_MESSAGE_ID ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows += StoredMessageCryptoRow(
                    metadata = MessageRowMetadata(
                        serverId = cursor.getString(0),
                        messageId = cursor.getString(1),
                        peerId = cursor.getString(2),
                        timestamp = cursor.getLong(3),
                        outgoing = cursor.getInt(4) != 0,
                        kind = cursor.getString(5),
                        expiresAt = cursor.getLong(6),
                    ),
                    sealed = cursor.getBlob(7),
                    storedHash = cursor.getBlob(8).toHex(),
                )
            }
        }

        var failures = 0
        rows.forEach { row ->
            val plaintext = try {
                cipher.open(
                    row.sealed,
                    StateRowAad.messageRow(row.metadata.serverId, row.metadata.messageId),
                )
            } catch (_: Exception) {
                failures++
                return@forEach
            }
            val json = try {
                plaintext.toString(Charsets.UTF_8)
            } finally {
                plaintext.fill(0)
            }
            val hash = hasher.hash(row.metadata, json)
            val valid = runCatching {
                // Validate JSON and plaintext metadata too, not just decryption:
                // a semantically corrupt row must trigger last-good promotion
                // rather than being copied into the snapshot.
                StateMessageRows.decodeMessage(
                    metadata = row.metadata,
                    json = json,
                    storedPayloadHash = hash,
                    hasher = hasher,
                )
            }.isSuccess
            if (!valid) {
                failures++
                return@forEach
            }
            if (hash != row.storedHash) {
                val values = ContentValues().apply {
                    put(COL_PAYLOAD_HASH, hash.hexToBytes())
                }
                database.update(
                    table,
                    values,
                    "$COL_SERVER_ID = ? AND $COL_MESSAGE_ID = ?",
                    arrayOf(row.metadata.serverId, row.metadata.messageId),
                )
            }
        }
        return failures
    }

    private fun readRawServerRows(database: SQLiteDatabase): List<RawServerRow> =
        database.query(
            TABLE_SERVERS,
            arrayOf(COL_SERVER_ID, COL_POSITION, COL_PAYLOAD),
            null,
            null,
            null,
            null,
            "$COL_POSITION ASC, $COL_SERVER_ID ASC",
        ).use { cursor ->
            val rows = ArrayList<RawServerRow>(cursor.count)
            while (cursor.moveToNext()) {
                rows += RawServerRow(
                    serverId = cursor.getString(0),
                    position = cursor.getInt(1),
                    payload = cursor.getBlob(2),
                )
            }
            rows
        }

    private data class StoredMetaRow(
        val payload: ByteArray,
        val payloadHash: String,
        val updatedAt: Long,
    )

    private data class RawServerRow(
        val serverId: String,
        val position: Int,
        val payload: ByteArray,
    )

    private data class StoredMessageCryptoRow(
        val metadata: MessageRowMetadata,
        val sealed: ByteArray,
        val storedHash: String,
    )
}

private class StateDatabaseHelper(
    context: Context,
    databasePath: String,
) : SQLiteOpenHelper(context, databasePath, null, STATE_DB_SCHEMA_VERSION) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(database: SQLiteDatabase) {
        super.onConfigure(database)
        // Small state: cap the WAL and make commits durable. The checkpoint
        // pragma returns its new value, so read it through a cursor.
        database.execSQL("PRAGMA synchronous = FULL")
        database.rawQuery("PRAGMA wal_autocheckpoint = 256", null).use { it.moveToFirst() }
    }

    override fun onCreate(database: SQLiteDatabase) {
        database.execSQL(CREATE_STORE_META)
        database.execSQL(CREATE_META)
        database.execSQL(CREATE_SERVERS)
        database.execSQL(CREATE_META_SNAPSHOT)
        database.execSQL(CREATE_SERVERS_SNAPSHOT)
        createMessageTables(database)
        database.execSQL(CREATE_META_UPDATED_AT_INDEX)
        database.execSQL(CREATE_SERVERS_SERVER_ID_INDEX)
        database.execSQL(CREATE_SERVERS_UPDATED_AT_INDEX)
        database.execSQL(CREATE_SERVERS_POSITION_INDEX)
        writeStoreMeta(database, STORE_META_SCHEMA_VERSION, STATE_DB_SCHEMA_VERSION.toString())
        writeStoreMeta(database, STORE_META_PAYLOAD_HASH_VERSION, PAYLOAD_HASH_VERSION)
        writeStoreMeta(database, STORE_META_MIGRATION_COMPLETE, "0")
        writeStoreMeta(database, STORE_META_SNAPSHOT_VALID, "0")
        writeStoreMeta(database, STORE_META_MESSAGES_MIGRATED, "1")
        writeStoreMeta(database, STORE_META_SNAPSHOT_LEGACY_EMBEDDED, "0")
        writeStoreMeta(database, STORE_META_SAVE_IN_PROGRESS, "0")
    }

    override fun onUpgrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 1) {
            throw StateMigrationException(
                "Unsupported Syna state database schema version $oldVersion.",
            )
        }
        if (oldVersion < 2) {
            // The schema transaction only adds empty v2 tables. The row move is
            // performed after open so a failure can leave the v1 rows readable
            // through the embedded-message fallback.
            createMessageTables(database)
        }
        if (oldVersion < 3) {
            // Schema 3 only changes the clear `payload_hash` algorithm. The
            // rehash runs after open, inside a transaction, so a failure can
            // leave the v2 rows and last-good snapshot intact. Clear the marker
            // so the upgrade is retried until it commits.
            database.delete(
                TABLE_STORE_META,
                "$COL_KEY = ?",
                arrayOf(STORE_META_PAYLOAD_HASH_VERSION),
            )
        }
        writeStoreMeta(database, STORE_META_SCHEMA_VERSION, STATE_DB_SCHEMA_VERSION.toString())
    }

    override fun onDowngrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw StateMigrationException(
            "This Syna state database was written by a newer app version (schema version $oldVersion).",
        )
    }
}

private fun createMessageTables(database: SQLiteDatabase) {
    database.execSQL(CREATE_MESSAGES)
    database.execSQL(CREATE_MESSAGES_SNAPSHOT)
    database.execSQL(CREATE_MESSAGES_SERVER_TIMESTAMP_INDEX)
    database.execSQL(CREATE_MESSAGES_SERVER_PEER_TIMESTAMP_INDEX)
    database.execSQL(CREATE_MESSAGES_SERVER_EXPIRES_INDEX)
}

private fun readStoreMeta(database: SQLiteDatabase, key: String): String? =
    database.query(
        TABLE_STORE_META,
        arrayOf(COL_VALUE),
        "$COL_KEY = ?",
        arrayOf(key),
        null,
        null,
        null,
    ).use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }

private fun writeStoreMeta(database: SQLiteDatabase, key: String, value: String) {
    val values = ContentValues().apply {
        put(COL_KEY, key)
        put(COL_VALUE, value)
    }
    database.insertWithOnConflict(
        TABLE_STORE_META,
        null,
        values,
        SQLiteDatabase.CONFLICT_REPLACE,
    )
}

private const val DATABASE_NAME = "state.db"
private val DATABASE_FILE_NAME_SUFFIXES = listOf("", "-wal", "-shm", "-journal")

private const val TABLE_STORE_META = "store_meta"
private const val TABLE_META = "meta"
private const val TABLE_SERVERS = "servers"
private const val TABLE_META_SNAPSHOT = "meta_snapshot"
private const val TABLE_SERVERS_SNAPSHOT = "servers_snapshot"
private const val TABLE_MESSAGES = "messages"
private const val TABLE_MESSAGES_SNAPSHOT = "message_snapshot"

private const val COL_KEY = "key"
private const val COL_VALUE = "value"
private const val COL_SERVER_ID = "server_id"
private const val COL_MESSAGE_ID = "message_id"
private const val COL_PEER_ID = "peer_id"
private const val COL_TIMESTAMP = "timestamp"
private const val COL_OUTGOING = "outgoing"
private const val COL_KIND = "kind"
private const val COL_EXPIRES_AT = "expires_at"
private const val COL_POSITION = "position"
private const val COL_PAYLOAD = "payload"
private const val COL_PAYLOAD_HASH = "payload_hash"
private const val COL_UPDATED_AT = "updated_at"

private const val STORE_META_SCHEMA_VERSION = "schema_version"
private const val STORE_META_MIGRATION_COMPLETE = "migration_complete"
private const val STORE_META_SNAPSHOT_VALID = "snapshot_valid"
private const val STORE_META_MESSAGES_MIGRATED = "messages_migrated"
private const val STORE_META_SNAPSHOT_LEGACY_EMBEDDED = "snapshot_legacy_embedded"
private const val STORE_META_SAVE_IN_PROGRESS = "save_in_progress"
private const val STORE_META_PAYLOAD_HASH_VERSION = "payload_hash_version"

/**
 * Version of the keyed message-row hash. `onUpgrade` clears the marker and the
 * post-open migration rehashes rows with HMAC-SHA256 before setting it again.
 */
private const val PAYLOAD_HASH_VERSION = "1"

private const val CREATE_STORE_META = """
    CREATE TABLE IF NOT EXISTS $TABLE_STORE_META (
        $COL_KEY TEXT NOT NULL PRIMARY KEY,
        $COL_VALUE TEXT NOT NULL
    )
"""

private const val CREATE_META = """
    CREATE TABLE IF NOT EXISTS $TABLE_META (
        $COL_KEY TEXT NOT NULL PRIMARY KEY,
        $COL_PAYLOAD BLOB NOT NULL,
        $COL_PAYLOAD_HASH TEXT NOT NULL,
        $COL_UPDATED_AT INTEGER NOT NULL
    )
"""

private const val CREATE_SERVERS = """
    CREATE TABLE IF NOT EXISTS $TABLE_SERVERS (
        $COL_SERVER_ID TEXT NOT NULL PRIMARY KEY,
        $COL_POSITION INTEGER NOT NULL,
        $COL_PAYLOAD BLOB NOT NULL,
        $COL_PAYLOAD_HASH TEXT NOT NULL,
        $COL_UPDATED_AT INTEGER NOT NULL
    )
"""

private const val CREATE_META_SNAPSHOT = """
    CREATE TABLE IF NOT EXISTS $TABLE_META_SNAPSHOT (
        $COL_KEY TEXT NOT NULL PRIMARY KEY,
        $COL_PAYLOAD BLOB NOT NULL,
        $COL_PAYLOAD_HASH TEXT NOT NULL,
        $COL_UPDATED_AT INTEGER NOT NULL
    )
"""

private const val CREATE_SERVERS_SNAPSHOT = """
    CREATE TABLE IF NOT EXISTS $TABLE_SERVERS_SNAPSHOT (
        $COL_SERVER_ID TEXT NOT NULL PRIMARY KEY,
        $COL_POSITION INTEGER NOT NULL,
        $COL_PAYLOAD BLOB NOT NULL,
        $COL_PAYLOAD_HASH TEXT NOT NULL,
        $COL_UPDATED_AT INTEGER NOT NULL
    )
"""

private const val CREATE_MESSAGES = """
    CREATE TABLE IF NOT EXISTS $TABLE_MESSAGES (
        $COL_SERVER_ID TEXT NOT NULL,
        $COL_MESSAGE_ID TEXT NOT NULL,
        $COL_PEER_ID TEXT NOT NULL,
        $COL_TIMESTAMP INTEGER NOT NULL,
        $COL_OUTGOING INTEGER NOT NULL,
        $COL_KIND TEXT NOT NULL,
        $COL_EXPIRES_AT INTEGER NOT NULL,
        $COL_PAYLOAD BLOB NOT NULL,
        $COL_PAYLOAD_HASH BLOB NOT NULL,
        $COL_UPDATED_AT INTEGER NOT NULL,
        PRIMARY KEY($COL_SERVER_ID, $COL_MESSAGE_ID)
    )
"""

private const val CREATE_MESSAGES_SNAPSHOT = """
    CREATE TABLE IF NOT EXISTS $TABLE_MESSAGES_SNAPSHOT (
        $COL_SERVER_ID TEXT NOT NULL,
        $COL_MESSAGE_ID TEXT NOT NULL,
        $COL_PEER_ID TEXT NOT NULL,
        $COL_TIMESTAMP INTEGER NOT NULL,
        $COL_OUTGOING INTEGER NOT NULL,
        $COL_KIND TEXT NOT NULL,
        $COL_EXPIRES_AT INTEGER NOT NULL,
        $COL_PAYLOAD BLOB NOT NULL,
        $COL_PAYLOAD_HASH BLOB NOT NULL,
        $COL_UPDATED_AT INTEGER NOT NULL,
        PRIMARY KEY($COL_SERVER_ID, $COL_MESSAGE_ID)
    )
"""

private const val CREATE_META_UPDATED_AT_INDEX =
    "CREATE INDEX IF NOT EXISTS index_meta_updated_at ON $TABLE_META($COL_UPDATED_AT)"

private const val CREATE_SERVERS_SERVER_ID_INDEX =
    "CREATE INDEX IF NOT EXISTS index_servers_server_id ON $TABLE_SERVERS($COL_SERVER_ID, $COL_POSITION)"

private const val CREATE_SERVERS_UPDATED_AT_INDEX =
    "CREATE INDEX IF NOT EXISTS index_servers_updated_at ON $TABLE_SERVERS($COL_UPDATED_AT)"

private const val CREATE_SERVERS_POSITION_INDEX =
    "CREATE INDEX IF NOT EXISTS index_servers_position ON $TABLE_SERVERS($COL_POSITION)"

private const val CREATE_MESSAGES_SERVER_TIMESTAMP_INDEX =
    "CREATE INDEX IF NOT EXISTS index_messages_server_timestamp " +
        "ON $TABLE_MESSAGES($COL_SERVER_ID, $COL_TIMESTAMP)"

private const val CREATE_MESSAGES_SERVER_PEER_TIMESTAMP_INDEX =
    "CREATE INDEX IF NOT EXISTS index_messages_server_peer_timestamp " +
        "ON $TABLE_MESSAGES($COL_SERVER_ID, $COL_PEER_ID, $COL_TIMESTAMP)"

private const val CREATE_MESSAGES_SERVER_EXPIRES_INDEX =
    "CREATE INDEX IF NOT EXISTS index_messages_server_expires " +
        "ON $TABLE_MESSAGES($COL_SERVER_ID, $COL_EXPIRES_AT)"

private const val INSERT_COLUMNS =
    "$COL_SERVER_ID, $COL_POSITION, $COL_PAYLOAD, $COL_PAYLOAD_HASH, $COL_UPDATED_AT"
private const val META_COLUMNS =
    "$COL_KEY, $COL_PAYLOAD, $COL_PAYLOAD_HASH, $COL_UPDATED_AT"
private const val MESSAGE_COLUMNS =
    "$COL_SERVER_ID, $COL_MESSAGE_ID, $COL_PEER_ID, $COL_TIMESTAMP, $COL_OUTGOING, " +
        "$COL_KIND, $COL_EXPIRES_AT, $COL_PAYLOAD, $COL_PAYLOAD_HASH, $COL_UPDATED_AT"

private const val INSERT_META_FROM_CURRENT =
    "INSERT INTO $TABLE_META_SNAPSHOT ($META_COLUMNS) " +
        "SELECT $META_COLUMNS FROM $TABLE_META"

private const val INSERT_SERVERS_FROM_CURRENT =
    "INSERT INTO $TABLE_SERVERS_SNAPSHOT ($INSERT_COLUMNS) " +
        "SELECT $INSERT_COLUMNS FROM $TABLE_SERVERS"

private const val INSERT_MESSAGES_FROM_CURRENT =
    "INSERT INTO $TABLE_MESSAGES_SNAPSHOT ($MESSAGE_COLUMNS) " +
        "SELECT $MESSAGE_COLUMNS FROM $TABLE_MESSAGES"

private const val INSERT_META_FROM_SNAPSHOT =
    "INSERT INTO $TABLE_META ($META_COLUMNS) " +
        "SELECT $META_COLUMNS FROM $TABLE_META_SNAPSHOT"

private const val INSERT_SERVERS_FROM_SNAPSHOT =
    "INSERT INTO $TABLE_SERVERS ($INSERT_COLUMNS) " +
        "SELECT $INSERT_COLUMNS FROM $TABLE_SERVERS_SNAPSHOT"

private const val INSERT_MESSAGES_FROM_SNAPSHOT =
    "INSERT INTO $TABLE_MESSAGES ($MESSAGE_COLUMNS) " +
        "SELECT $MESSAGE_COLUMNS FROM $TABLE_MESSAGES_SNAPSHOT"

private const val INSERT_META_SNAPSHOT_BY_KEY =
    "INSERT OR REPLACE INTO $TABLE_META_SNAPSHOT ($META_COLUMNS) " +
        "SELECT $META_COLUMNS FROM $TABLE_META WHERE $COL_KEY = ?"

private const val INSERT_SERVER_SNAPSHOT_BY_ID =
    "INSERT OR REPLACE INTO $TABLE_SERVERS_SNAPSHOT ($INSERT_COLUMNS) " +
        "SELECT $INSERT_COLUMNS FROM $TABLE_SERVERS WHERE $COL_SERVER_ID = ?"

private const val INSERT_MESSAGES_SNAPSHOT_BY_SERVER =
    "INSERT OR REPLACE INTO $TABLE_MESSAGES_SNAPSHOT ($MESSAGE_COLUMNS) " +
        "SELECT $MESSAGE_COLUMNS FROM $TABLE_MESSAGES WHERE $COL_SERVER_ID = ?"

private const val INSERT_MESSAGE_SNAPSHOT_BY_ID =
    "INSERT OR REPLACE INTO $TABLE_MESSAGES_SNAPSHOT ($MESSAGE_COLUMNS) " +
        "SELECT $MESSAGE_COLUMNS FROM $TABLE_MESSAGES " +
        "WHERE $COL_SERVER_ID = ? AND $COL_MESSAGE_ID = ?"

private const val DELETE_META_SNAPSHOT_MISSING_FROM_LIVE =
    "DELETE FROM $TABLE_META_SNAPSHOT " +
        "WHERE $COL_KEY NOT IN (SELECT $COL_KEY FROM $TABLE_META)"

private const val DELETE_SERVERS_SNAPSHOT_MISSING_FROM_LIVE =
    "DELETE FROM $TABLE_SERVERS_SNAPSHOT " +
        "WHERE $COL_SERVER_ID NOT IN (SELECT $COL_SERVER_ID FROM $TABLE_SERVERS)"

private const val DELETE_MESSAGES_SNAPSHOT_MISSING_FROM_LIVE =
    "DELETE FROM $TABLE_MESSAGES_SNAPSHOT " +
        "WHERE NOT EXISTS (" +
        "SELECT 1 FROM $TABLE_MESSAGES " +
        "WHERE $TABLE_MESSAGES.$COL_SERVER_ID = $TABLE_MESSAGES_SNAPSHOT.$COL_SERVER_ID " +
        "AND $TABLE_MESSAGES.$COL_MESSAGE_ID = $TABLE_MESSAGES_SNAPSHOT.$COL_MESSAGE_ID" +
        ")"
