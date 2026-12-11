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
 * schema version by AAD. Schema 4 stores only blind conversation indexes
 * (`peer_bidx`, `group_bidx`) and a six-hour `time_bucket` in clear; the exact
 * peer/group id, timestamp, direction, kind, and expiry stay inside the sealed
 * [ChatMessage]. See [StateBlindIndex] for the scheme, leakage, and collision
 * notes. Message `payload_hash` is an HMAC-SHA256 under a separate Keystore key.
 * The `*_snapshot` tables hold an exact copy of the last successfully committed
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
 *
 * ## Schema v4 migration
 *
 * Schema 4 replaces the clear conversation/timestamp/direction/kind columns
 * with `peer_bidx`, `group_bidx`, and `time_bucket`. `onUpgrade` renames the v3
 * message tables to `*_pre_v4` and creates the v4 tables empty; the post-open
 * migration then decrypts each legacy row, verifies its plaintext metadata,
 * computes the blind index and bucket, writes both live and snapshot rows, and
 * verifies the counts in one transaction. The staging tables are dropped and
 * the marker is written last. Any failure rolls the whole transaction back,
 * leaving the pre-v4 rows and the last-good snapshot untouched. A database with
 * staging rows and a non-empty v4 table is rejected as mixed rather than read.
 */
internal class EncryptedStateDatabase(
    private val context: Context,
    private val directory: File,
    private val keyProvider: () -> SecretKey,
    private val hashKeyProvider: () -> SecretKey,
    private val blindIndexKeyProvider: () -> SecretKey,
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
     * Index-only conversation summaries for the chat list.
     *
     * Reads `peer_bidx`, `group_bidx`, and `time_bucket` for the server, counts
     * matching rows without payload access, then decrypts exactly one row per
     * conversation for the preview. The count leaks conversation size (as the
     * full state already does in memory); direction and read state remain
     * sealed, so callers must not derive unread counts from this query.
     */
    fun conversationSummaries(
        serverId: String,
        conversationIds: Collection<String>,
    ): List<StoredConversationSummary> {
        if (conversationIds.isEmpty()) return emptyList()
        val database = openDatabase()
        val indexKey = blindIndexKeyProvider()
        val blindIndex = indexesFor(serverId, indexKey)
        val targets = conversationIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .map { conversationId ->
                ConversationIndexTarget(
                    conversationId = conversationId,
                    peerBidx = blindIndex.peer(conversationId),
                    groupBidx = blindIndex.group(conversationId),
                )
            }
        if (targets.isEmpty()) return emptyList()
        val rows = readIndexRows(database, TABLE_MESSAGES, serverId)
        val summaries = ConversationIndexRows.summarize(rows, targets)
        val cipher = AesGcmStateRowCipher(keyProvider())
        val hasher = HmacMessageRowHasher(hashKeyProvider())
        return summaries.map { summary ->
            val latest = summary.latestMessageId?.let { messageId ->
                readIndexedMessage(
                    database = database,
                    table = TABLE_MESSAGES,
                    serverId = serverId,
                    messageId = messageId,
                    cipher = cipher,
                    hasher = hasher,
                    blindIndex = blindIndex,
                )
            }
            StoredConversationSummary(
                serverId = serverId,
                conversationId = summary.conversationId,
                messageCount = summary.messageCount,
                latestMessage = latest,
                latestTimeBucket = summary.latestTimeBucket,
            )
        }
    }

    /**
     * One conversation page, newest bucket first. Passing the oldest bucket of
     * the previous page as [beforeTimeBucket] pages across bucket boundaries.
     */
    fun conversationWindow(
        serverId: String,
        conversationId: String,
        beforeTimeBucket: Long? = null,
        beforeMessageId: String? = null,
        limit: Int = CONVERSATION_PAGE_SIZE,
    ): List<ChatMessage> {
        val count = limit.coerceIn(1, MAX_CONVERSATION_PAGE_SIZE)
        val database = openDatabase()
        val indexKey = blindIndexKeyProvider()
        val blindIndex = indexesFor(serverId, indexKey)
        val selection = buildString {
            append("$COL_SERVER_ID = ? AND ($COL_PEER_BIDX = ? OR $COL_GROUP_BIDX = ?)")
            if (beforeTimeBucket != null && beforeMessageId != null) {
                append(
                    " AND ($COL_TIME_BUCKET < ? OR " +
                        "($COL_TIME_BUCKET = ? AND $COL_MESSAGE_ID < ?))",
                )
            } else if (beforeTimeBucket != null) {
                append(" AND $COL_TIME_BUCKET < ?")
            }
        }
        val args = buildList {
            add(serverId)
            add(blindIndex.peer(conversationId).toHex())
            add(blindIndex.group(conversationId).toHex())
            if (beforeTimeBucket != null && beforeMessageId != null) {
                add(beforeTimeBucket.toString())
                add(beforeTimeBucket.toString())
                add(beforeMessageId)
            } else if (beforeTimeBucket != null) {
                add(beforeTimeBucket.toString())
            }
        }.toTypedArray()
        val messages = ArrayList<ChatMessage>(count)
        val cipher = AesGcmStateRowCipher(keyProvider())
        val hasher = HmacMessageRowHasher(hashKeyProvider())
        database.query(
            TABLE_MESSAGES,
            MESSAGE_INDEX_COLUMNS + COL_PAYLOAD + COL_PAYLOAD_HASH,
            selection,
            args,
            null,
            null,
            "$COL_TIME_BUCKET DESC, $COL_MESSAGE_ID DESC",
            count.toString(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val row = indexedRowFromCursor(cursor, serverId)
                messages += openIndexedMessage(
                    row = row,
                    sealed = cursor.getBlob(5),
                    storedPayloadHash = cursor.getBlob(6).toHex(),
                    cipher = cipher,
                    hasher = hasher,
                    blindIndex = blindIndex,
                    verifyStoredHash = true,
                ).message
            }
        }
        return StateMessageRows.canonical(messages)
    }

    /**
     * Messages whose six-hour bucket can overlap [sinceTimestamp]. The caller
     * must still filter by the exact sealed timestamp; search is intentionally
     * limited to the open conversation or this recent window.
     */
    fun recentMessages(
        serverId: String,
        sinceTimestamp: Long,
        limit: Int = CONVERSATION_PAGE_SIZE,
    ): List<ChatMessage> {
        val count = limit.coerceIn(1, MAX_CONVERSATION_PAGE_SIZE)
        val database = openDatabase()
        val indexKey = blindIndexKeyProvider()
        val blindIndex = indexesFor(serverId, indexKey)
        val messages = ArrayList<ChatMessage>(count)
        val cipher = AesGcmStateRowCipher(keyProvider())
        val hasher = HmacMessageRowHasher(hashKeyProvider())
        database.query(
            TABLE_MESSAGES,
            MESSAGE_INDEX_COLUMNS + COL_PAYLOAD + COL_PAYLOAD_HASH,
            "$COL_SERVER_ID = ? AND $COL_TIME_BUCKET >= ?",
            arrayOf(serverId, stateTimeBucket(sinceTimestamp).toString()),
            null,
            null,
            "$COL_TIME_BUCKET DESC, $COL_MESSAGE_ID DESC",
        ).use { cursor ->
            while (cursor.moveToNext() && messages.size < count) {
                val row = indexedRowFromCursor(cursor, serverId)
                val message = openIndexedMessage(
                    row = row,
                    sealed = cursor.getBlob(5),
                    storedPayloadHash = cursor.getBlob(6).toHex(),
                    cipher = cipher,
                    hasher = hasher,
                    blindIndex = blindIndex,
                    verifyStoredHash = true,
                ).message
                if (message.timestamp >= sinceTimestamp) messages += message
            }
        }
        return StateMessageRows.canonical(messages)
    }

    private fun readIndexRows(
        database: SQLiteDatabase,
        table: String,
        serverId: String,
    ): List<IndexedMessageRow> {
        val rows = ArrayList<IndexedMessageRow>()
        database.query(
            table,
            MESSAGE_INDEX_COLUMNS,
            "$COL_SERVER_ID = ?",
            arrayOf(serverId),
            null,
            null,
            "$COL_TIME_BUCKET ASC, $COL_MESSAGE_ID ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) rows += indexedRowFromCursor(cursor, serverId)
        }
        return rows
    }

    private fun indexedRowFromCursor(
        cursor: android.database.Cursor,
        serverId: String,
    ): IndexedMessageRow = IndexedMessageRow(
        serverId = serverId,
        messageId = cursor.getString(1),
        peerBidx = cursor.getString(2).hexToBytes(),
        groupBidx = if (cursor.isNull(3)) null else cursor.getString(3).hexToBytes(),
        timeBucket = cursor.getLong(4),
    )

    private fun readIndexedMessage(
        database: SQLiteDatabase,
        table: String,
        serverId: String,
        messageId: String,
        cipher: AesGcmStateRowCipher,
        hasher: MessageRowHasher,
        blindIndex: ServerBlindIndex,
    ): ChatMessage? = database.query(
        table,
        MESSAGE_INDEX_COLUMNS + COL_PAYLOAD + COL_PAYLOAD_HASH,
        "$COL_SERVER_ID = ? AND $COL_MESSAGE_ID = ?",
        arrayOf(serverId, messageId),
        null,
        null,
        null,
        "1",
    ).use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        openIndexedMessage(
            row = indexedRowFromCursor(cursor, serverId),
            sealed = cursor.getBlob(5),
            storedPayloadHash = cursor.getBlob(6).toHex(),
            cipher = cipher,
            hasher = hasher,
            blindIndex = blindIndex,
            verifyStoredHash = true,
        ).message
    }

    private fun indexesFor(serverId: String, indexKey: SecretKey): ServerBlindIndex =
        ServerBlindIndex(indexKey, serverId)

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
        val blindIndexKey = blindIndexKeyProvider()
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
                blindIndexKey = blindIndexKey,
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
            blindIndexKey = blindIndexKey,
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
        blindIndexKey: SecretKey,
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
                        blindIndex = ServerBlindIndex(blindIndexKey, serverId),
                        groupIdHex = row.groupIdHex,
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
        blindIndexKey: SecretKey,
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
                        blindIndex = ServerBlindIndex(blindIndexKey, serverId),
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
        blindIndex: ServerBlindIndex,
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
                blindIndex = blindIndex,
                groupIdHex = row.groupIdHex,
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
        val indexKey = blindIndexKeyProvider()
        val indexes = HashMap<String, ServerBlindIndex>()
        database.query(
            table,
            MESSAGE_INDEX_COLUMNS + COL_PAYLOAD + COL_PAYLOAD_HASH,
            null,
            null,
            null,
            null,
            "$COL_SERVER_ID ASC, $COL_TIME_BUCKET ASC, $COL_MESSAGE_ID ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val serverId = cursor.getString(0)
                val messageId = cursor.getString(1)
                val index = IndexedMessageRow(
                    serverId = serverId,
                    messageId = messageId,
                    peerBidx = cursor.getString(2).hexToBytes(),
                    groupBidx = if (cursor.isNull(3)) null else cursor.getString(3).hexToBytes(),
                    timeBucket = cursor.getLong(4),
                )
                val opened = openIndexedMessage(
                    row = index,
                    sealed = cursor.getBlob(5),
                    storedPayloadHash = cursor.getBlob(6).toHex(),
                    cipher = cipher,
                    hasher = hasher,
                    blindIndex = indexes.getOrPut(serverId) {
                        ServerBlindIndex(indexKey, serverId)
                    },
                    verifyStoredHash = true,
                )
                byServer.getOrPut(serverId) { mutableListOf() } += opened.message
            }
        }
        return byServer.mapValues { (_, messages) -> StateMessageRows.canonical(messages) }
    }

    /**
     * Decrypts one indexed row and checks that its clear blind indexes and
     * bucket match the sealed payload. A copied database can change an index
     * column, but the row then fails to load instead of moving to another
     * conversation or time.
     */
    private fun openIndexedMessage(
        row: IndexedMessageRow,
        sealed: ByteArray,
        storedPayloadHash: String,
        cipher: AesGcmStateRowCipher,
        hasher: MessageRowHasher,
        blindIndex: ServerBlindIndex,
        verifyStoredHash: Boolean,
    ): OpenedMessage {
        val plaintext = cipher.open(
            sealed,
            StateRowAad.messageRow(row.serverId, row.messageId),
        )
        val json = try {
            plaintext.toString(Charsets.UTF_8)
        } finally {
            plaintext.fill(0)
        }
        val message = try {
            stateStorageCodec.decodeFromString(ChatMessage.serializer(), json)
        } catch (failure: Exception) {
            throw SecureStoreException(
                "An encrypted Syna message row is not valid JSON.",
                failure,
            )
        }
        val metadata = StateMessageRows.metadata(row.serverId, message)
        if (message.id != row.messageId) {
            throw SecureStoreException(
                "An encrypted Syna message row does not match its plaintext metadata.",
            )
        }
        val actualHash = hasher.hash(metadata, json)
        if (verifyStoredHash && actualHash != storedPayloadHash) {
            throw SecureStoreException("An encrypted Syna message row failed its integrity check.")
        }
        val expectedIndex = blindIndex.columns(metadata, message.groupIdHex)
        if (expectedIndex.peerBidx.contentEquals(row.peerBidx).not() ||
            expectedIndex.timeBucket != row.timeBucket ||
            when {
                expectedIndex.groupBidx == null && row.groupBidx == null -> false
                expectedIndex.groupBidx == null || row.groupBidx == null -> true
                else -> expectedIndex.groupBidx.contentEquals(row.groupBidx).not()
            }
        ) {
            throw SecureStoreException(
                "An encrypted Syna message row does not match its blind index.",
            )
        }
        return OpenedMessage(
            message = message,
            metadata = metadata,
            json = json,
            payloadHash = actualHash,
        )
    }

    private data class OpenedMessage(
        val message: ChatMessage,
        val metadata: MessageRowMetadata,
        val json: String,
        val payloadHash: String,
    )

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
        blindIndex: ServerBlindIndex,
        groupIdHex: String? = row.groupIdHex,
    ) {
        val index = blindIndex.columns(row.metadata, groupIdHex)
        val values = ContentValues().apply {
            put(COL_SERVER_ID, serverId)
            put(COL_MESSAGE_ID, row.metadata.messageId)
            put(COL_PEER_BIDX, index.peerBidx.toHex())
            if (index.groupBidx == null) {
                putNull(COL_GROUP_BIDX)
            } else {
                put(COL_GROUP_BIDX, index.groupBidx.toHex())
            }
            put(COL_TIME_BUCKET, index.timeBucket)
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
            // Attempt the row migrations once per open. Each runs in its own
            // transaction and rolls back on failure. The blind-index move runs
            // first: it converts the v3 staging tables to the v4 row layout,
            // then the v1 split and the keyed-hash rehash operate on v4 rows.
            rowMigrationsChecked = true
            migrateBlindIndexesIfNeeded(database)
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

    /** True when the v4 blind-index row layout has been committed. */
    fun blindIndexComplete(): Boolean = readStoreMeta(
        openDatabase(runRowMigrations = false),
        STORE_META_BLIND_INDEX_VERSION,
    ) == STATE_BLIND_INDEX_VERSION

    /**
     * Converts the v3 staging tables (`messages_pre_v4`) to the v4 blind-index
     * layout. The whole conversion, including both live and snapshot rows, the
     * staging-table drops, and the marker, is one transaction. A decrypt,
     * metadata, count, or mixed-layout failure throws before commit, so the
     * previous database and last-good snapshot remain exactly as they were.
     */
    private fun migrateBlindIndexesIfNeeded(database: SQLiteDatabase) {
        if (readStoreMeta(database, STORE_META_BLIND_INDEX_VERSION) ==
            STATE_BLIND_INDEX_VERSION
        ) {
            return
        }
        val hasLegacyLive = tableExists(database, TABLE_MESSAGES_PRE_V4)
        val hasLegacySnapshot = tableExists(database, TABLE_MESSAGES_SNAPSHOT_PRE_V4)
        val cipher = AesGcmStateRowCipher(keyProvider())
        val hasher = HmacMessageRowHasher(hashKeyProvider())
        val indexKey = blindIndexKeyProvider()
        database.beginTransaction()
        try {
            if (hasLegacyLive || hasLegacySnapshot) {
                // The upgrade creates the v4 tables empty. A non-empty v4 table
                // alongside staging rows is a mixed database, not something to
                // silently merge.
                if (countRows(database, TABLE_MESSAGES) > 0 ||
                    countRows(database, TABLE_MESSAGES_SNAPSHOT) > 0
                ) {
                    throw SecureStoreException(
                        "The Syna metadata index migration found both legacy and v4 " +
                            "message rows; the database was not changed.",
                    )
                }
                migrateStagedTable(
                    database = database,
                    source = TABLE_MESSAGES_PRE_V4,
                    destination = TABLE_MESSAGES,
                    cipher = cipher,
                    hasher = hasher,
                    indexKey = indexKey,
                )
                migrateStagedTable(
                    database = database,
                    source = TABLE_MESSAGES_SNAPSHOT_PRE_V4,
                    destination = TABLE_MESSAGES_SNAPSHOT,
                    cipher = cipher,
                    hasher = hasher,
                    indexKey = indexKey,
                )
                database.execSQL("DROP TABLE IF EXISTS $TABLE_MESSAGES_PRE_V4")
                database.execSQL("DROP TABLE IF EXISTS $TABLE_MESSAGES_SNAPSHOT_PRE_V4")
            } else {
                // A v4 database written by this build always sets the marker in
                // onCreate or in the migration transaction above. If rows exist
                // without it, verify them rather than trusting a partial layout.
                if (countRows(database, TABLE_MESSAGES) > 0 ||
                    countRows(database, TABLE_MESSAGES_SNAPSHOT) > 0
                ) {
                    val live = readMessages(database, TABLE_MESSAGES, cipher, hasher)
                    val snapshot = readMessages(
                        database,
                        TABLE_MESSAGES_SNAPSHOT,
                        cipher,
                        hasher,
                    )
                    if (live.isEmpty() && snapshot.isEmpty()) {
                        throw SecureStoreException(
                            "The Syna metadata index could not verify the existing rows.",
                        )
                    }
                }
            }
            writeStoreMeta(
                database,
                STORE_META_BLIND_INDEX_VERSION,
                STATE_BLIND_INDEX_VERSION,
            )
            database.setTransactionSuccessful()
        } catch (failure: Exception) {
            throw if (failure is StateMigrationException || failure is SecureStoreException) {
                failure
            } else {
                SecureStoreException(
                    "Could not blind-index the encrypted Syna message rows.",
                    failure,
                )
            }
        } finally {
            database.endTransaction()
        }
    }

    private fun migrateStagedTable(
        database: SQLiteDatabase,
        source: String,
        destination: String,
        cipher: AesGcmStateRowCipher,
        hasher: MessageRowHasher,
        indexKey: SecretKey,
    ) {
        val legacyRows = readLegacyMessageRows(database, source)
        val indexes = HashMap<String, ServerBlindIndex>()
        val migrated = StateBlindIndexMigration.plan(
            rows = legacyRows,
            cipher = cipher,
            hasher = hasher,
            indexFor = { serverId ->
                indexes.getOrPut(serverId) { ServerBlindIndex(indexKey, serverId) }
            },
        )
        migrated.forEach { row ->
            val values = ContentValues().apply {
                put(COL_SERVER_ID, row.serverId)
                put(COL_MESSAGE_ID, row.messageId)
                put(COL_PEER_BIDX, row.index.peerBidx.toHex())
                if (row.index.groupBidx == null) {
                    putNull(COL_GROUP_BIDX)
                } else {
                    put(COL_GROUP_BIDX, row.index.groupBidx.toHex())
                }
                put(COL_TIME_BUCKET, row.index.timeBucket)
                put(COL_PAYLOAD, row.sealed)
                put(COL_PAYLOAD_HASH, row.payloadHash.hexToBytes())
                put(COL_UPDATED_AT, System.currentTimeMillis())
            }
            database.insertWithOnConflict(
                destination,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        val written = countRows(database, destination)
        if (written != legacyRows.size) {
            throw SecureStoreException(
                "The Syna metadata index migration wrote $written of " +
                    "${legacyRows.size} message rows; the database was not changed.",
            )
        }
    }

    private fun readLegacyMessageRows(
        database: SQLiteDatabase,
        table: String,
    ): List<LegacyMessageRow> {
        val rows = ArrayList<LegacyMessageRow>()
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
                val serverId = cursor.getString(0)
                val messageId = cursor.getString(1)
                rows += LegacyMessageRow(
                    serverId = serverId,
                    messageId = messageId,
                    metadata = MessageRowMetadata(
                        serverId = serverId,
                        messageId = messageId,
                        peerId = cursor.getString(2),
                        timestamp = cursor.getLong(3),
                        outgoing = cursor.getInt(4) != 0,
                        kind = cursor.getString(5),
                        expiresAt = cursor.getLong(6),
                    ),
                    sealed = cursor.getBlob(7),
                    payloadHash = cursor.getBlob(8).toHex(),
                )
            }
        }
        return rows
    }

    private fun countRows(database: SQLiteDatabase, table: String): Int =
        database.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private fun tableExists(database: SQLiteDatabase, table: String): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table),
        ).use { cursor -> cursor.moveToFirst() }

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
        val blindIndexKey = blindIndexKeyProvider()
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
                        blindIndex = ServerBlindIndex(blindIndexKey, serverId),
                        groupIdHex = row.groupIdHex,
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
            MESSAGE_INDEX_COLUMNS + COL_PAYLOAD + COL_PAYLOAD_HASH,
            null,
            null,
            null,
            null,
            "$COL_SERVER_ID ASC, $COL_MESSAGE_ID ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows += StoredMessageCryptoRow(
                    row = IndexedMessageRow(
                        serverId = cursor.getString(0),
                        messageId = cursor.getString(1),
                        peerBidx = cursor.getString(2).hexToBytes(),
                        groupBidx = if (cursor.isNull(3)) null else cursor.getString(3).hexToBytes(),
                        timeBucket = cursor.getLong(4),
                    ),
                    sealed = cursor.getBlob(5),
                    storedHash = cursor.getBlob(6).toHex(),
                )
            }
        }

        val indexKey = blindIndexKeyProvider()
        val indexes = HashMap<String, ServerBlindIndex>()
        var failures = 0
        rows.forEach { row ->
            val opened = try {
                openIndexedMessage(
                    row = row.row,
                    sealed = row.sealed,
                    storedPayloadHash = row.storedHash,
                    cipher = cipher,
                    hasher = hasher,
                    blindIndex = indexes.getOrPut(row.row.serverId) {
                        ServerBlindIndex(indexKey, row.row.serverId)
                    },
                    // A v2 database still has the old unkeyed digest. The
                    // point of this pass is to replace it, so do not verify it.
                    verifyStoredHash = false,
                )
            } catch (_: Exception) {
                failures++
                return@forEach
            }
            if (opened.payloadHash != row.storedHash) {
                val values = ContentValues().apply {
                    put(COL_PAYLOAD_HASH, opened.payloadHash.hexToBytes())
                }
                database.update(
                    table,
                    values,
                    "$COL_SERVER_ID = ? AND $COL_MESSAGE_ID = ?",
                    arrayOf(row.row.serverId, row.row.messageId),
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
        val row: IndexedMessageRow,
        val sealed: ByteArray,
        val storedHash: String,
    )
}

/** One conversation summary produced from index columns plus one preview row. */
data class StoredConversationSummary(
    val serverId: String,
    val conversationId: String,
    val messageCount: Int,
    val latestMessage: ChatMessage?,
    val latestTimeBucket: Long?,
)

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
        // The v4 migration drops tables that held plaintext peer ids and exact
        // timestamps. Overwrite deleted content so it does not linger in free
        // pages of a copied database. The pragma returns its new value, so it
        // must run through rawQuery; execSQL rejects any row-returning statement.
        database.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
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
        writeStoreMeta(database, STORE_META_BLIND_INDEX_VERSION, STATE_BLIND_INDEX_VERSION)
    }

    override fun onUpgrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 1) {
            throw StateMigrationException(
                "Unsupported Syna state database schema version $oldVersion.",
            )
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
        if (oldVersion < 4) {
            // Schema 4 removes peer_id, timestamp, outgoing, kind, and expiry
            // from the clear index. Rename the v2/v3 tables to staging names and
            // create empty v4 tables. The post-open migration decrypts the
            // staging rows and fills peer_bidx/group_bidx/time_bucket in one
            // transaction, then drops the staging tables. A v1 database has no
            // message table yet; the v1 split writes v4 rows directly.
            if (oldVersion >= 2) {
                dropMessageIndexes(database)
                database.execSQL(
                    "ALTER TABLE $TABLE_MESSAGES RENAME TO $TABLE_MESSAGES_PRE_V4",
                )
                database.execSQL(
                    "ALTER TABLE $TABLE_MESSAGES_SNAPSHOT RENAME TO " +
                        TABLE_MESSAGES_SNAPSHOT_PRE_V4,
                )
            }
            createMessageTables(database)
            database.delete(
                TABLE_STORE_META,
                "$COL_KEY = ?",
                arrayOf(STORE_META_BLIND_INDEX_VERSION),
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
    database.execSQL(CREATE_MESSAGES_SERVER_GROUP_TIMESTAMP_INDEX)
}

/** Drops both the current and pre-v4 index names before a table rebuild. */
private fun dropMessageIndexes(database: SQLiteDatabase) {
    database.execSQL("DROP INDEX IF EXISTS index_messages_server_timestamp")
    database.execSQL("DROP INDEX IF EXISTS index_messages_server_peer_timestamp")
    database.execSQL("DROP INDEX IF EXISTS index_messages_server_group_timestamp")
    database.execSQL("DROP INDEX IF EXISTS index_messages_server_expires")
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

/** Default conversation page and hard cap for one window read. */
private const val CONVERSATION_PAGE_SIZE = 60
private const val MAX_CONVERSATION_PAGE_SIZE = 500

private const val TABLE_STORE_META = "store_meta"
private const val TABLE_META = "meta"
private const val TABLE_SERVERS = "servers"
private const val TABLE_META_SNAPSHOT = "meta_snapshot"
private const val TABLE_SERVERS_SNAPSHOT = "servers_snapshot"
private const val TABLE_MESSAGES = "messages"
private const val TABLE_MESSAGES_SNAPSHOT = "message_snapshot"
private const val TABLE_MESSAGES_PRE_V4 = "messages_pre_v4"
private const val TABLE_MESSAGES_SNAPSHOT_PRE_V4 = "message_snapshot_pre_v4"

private const val COL_KEY = "key"
private const val COL_VALUE = "value"
private const val COL_SERVER_ID = "server_id"
private const val COL_MESSAGE_ID = "message_id"
private const val COL_PEER_BIDX = "peer_bidx"
private const val COL_GROUP_BIDX = "group_bidx"
private const val COL_TIME_BUCKET = "time_bucket"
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
private const val STORE_META_BLIND_INDEX_VERSION = "blind_index_version"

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
        $COL_PEER_BIDX TEXT NOT NULL,
        $COL_GROUP_BIDX TEXT,
        $COL_TIME_BUCKET INTEGER NOT NULL,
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
        $COL_PEER_BIDX TEXT NOT NULL,
        $COL_GROUP_BIDX TEXT,
        $COL_TIME_BUCKET INTEGER NOT NULL,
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
        "ON $TABLE_MESSAGES($COL_SERVER_ID, $COL_TIME_BUCKET)"

private const val CREATE_MESSAGES_SERVER_PEER_TIMESTAMP_INDEX =
    "CREATE INDEX IF NOT EXISTS index_messages_server_peer_timestamp " +
        "ON $TABLE_MESSAGES($COL_SERVER_ID, $COL_PEER_BIDX, $COL_TIME_BUCKET)"

private const val CREATE_MESSAGES_SERVER_GROUP_TIMESTAMP_INDEX =
    "CREATE INDEX IF NOT EXISTS index_messages_server_group_timestamp " +
        "ON $TABLE_MESSAGES($COL_SERVER_ID, $COL_GROUP_BIDX, $COL_TIME_BUCKET)"

private const val INSERT_COLUMNS =
    "$COL_SERVER_ID, $COL_POSITION, $COL_PAYLOAD, $COL_PAYLOAD_HASH, $COL_UPDATED_AT"
private const val META_COLUMNS =
    "$COL_KEY, $COL_PAYLOAD, $COL_PAYLOAD_HASH, $COL_UPDATED_AT"
private const val MESSAGE_COLUMNS =
    "$COL_SERVER_ID, $COL_MESSAGE_ID, $COL_PEER_BIDX, $COL_GROUP_BIDX, $COL_TIME_BUCKET, " +
        "$COL_PAYLOAD, $COL_PAYLOAD_HASH, $COL_UPDATED_AT"

private val MESSAGE_INDEX_COLUMNS = arrayOf(
    COL_SERVER_ID,
    COL_MESSAGE_ID,
    COL_PEER_BIDX,
    COL_GROUP_BIDX,
    COL_TIME_BUCKET,
)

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
