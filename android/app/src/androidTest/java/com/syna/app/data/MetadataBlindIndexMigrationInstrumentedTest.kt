package com.syna.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import javax.crypto.spec.SecretKeySpec

/**
 * Device coverage for the v3 -> v4 metadata blind-index migration (MET-02).
 *
 * A real v3 SQLite database is fabricated with the old clear columns
 * (`peer_id`, exact `timestamp`, `outgoing`, `kind`, `expires_at`) and sealed
 * payloads, then opened by the production [EncryptedStateDatabase] with
 * injected keys. The test proves:
 *
 *  - the v3 rows migrate, the staging tables are dropped, and the same
 *    messages still decrypt;
 *  - the v4 index columns hold only `peer_bidx`/`group_bidx`/`time_bucket`, and
 *    no clear cell carries the peer/group id or the exact timestamp;
 *  - a raw copy of the closed database file contains no peer/group id and no
 *    direction/kind or staging-table strings;
 *  - a corrupt legacy row rolls the whole migration back (staging preserved,
 *    no partial v4 rows, no marker) and a later retry succeeds.
 *
 * Keys are plain [SecretKeySpec] values and the database lives under
 * `targetContext.cacheDir`, so the Android Keystore and the app's real state
 * are not touched. Run on the dedicated test emulator/device.
 */
@RunWith(AndroidJUnit4::class)
class MetadataBlindIndexMigrationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var directory: File
    private val openDatabases = mutableListOf<EncryptedStateDatabase>()

    private val aesKey = SecretKeySpec(ByteArray(32) { 0x11 }, "AES")
    private val hashKey = SecretKeySpec(ByteArray(32) { 0x22 }, "HmacSHA256")
    private val blindIndexKey = SecretKeySpec(ByteArray(32) { 0x33 }, "HmacSHA256")

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(context.cacheDir, "met02-migration-${System.nanoTime()}")
        assertTrue("Could not create test directory", directory.mkdirs())
    }

    @After
    fun tearDown() {
        openDatabases.forEach { runCatching { it.close() } }
        openDatabases.clear()
        directory.deleteRecursively()
    }

    @Test
    fun v3DatabaseMigratesToBlindIndexAndStaysReadable() {
        val expected = fixtureState()
        createV3Database(expected)

        val database = openDatabase()
        assertEquals(expected, database.loadCurrent())
        assertTrue(database.blindIndexComplete())

        val raw = openRaw()
        try {
            assertEquals(4, raw.version)
            assertEquals("4", storeMeta(raw, "schema_version"))
            assertEquals("1", storeMeta(raw, "blind_index_version"))
            assertFalse(tableExists(raw, TABLE_MESSAGES_PRE_V4))
            assertFalse(tableExists(raw, TABLE_MESSAGES_SNAPSHOT_PRE_V4))
            assertEquals(4, countRows(raw, "messages"))
            assertEquals(4, countRows(raw, "message_snapshot"))

            val columns = tableColumns(raw, "messages")
            assertEquals(
                listOf(
                    "server_id",
                    "message_id",
                    "peer_bidx",
                    "group_bidx",
                    "time_bucket",
                    "payload",
                    "payload_hash",
                    "updated_at",
                ),
                columns,
            )
            listOf("peer_id", "timestamp", "outgoing", "kind", "expires_at").forEach {
                assertFalse("clear column $it must be gone", columns.contains(it))
            }

            // The index values are the documented scheme's HMAC truncations,
            // not the raw ids, and the bucket is the six-hour floor.
            val index = ServerBlindIndex(blindIndexKey, SERVER_ID)
            val direct = indexRow(raw, "messages", "m3")
            assertEquals(index.peer(PEER_ID).toHex(), direct.peerBidx)
            assertNull(direct.groupBidx)
            assertEquals(stateTimeBucket(TS_M3), direct.timeBucket)
            assertNotEquals(PEER_ID, direct.peerBidx)

            val group = indexRow(raw, "messages", "m4")
            assertEquals(index.peer(GROUP_ID).toHex(), group.peerBidx)
            assertEquals(index.group(GROUP_ID).toHex(), group.groupBidx)
            assertEquals(stateTimeBucket(TS_M4), group.timeBucket)

            // No clear cell carries an id or an exact timestamp.
            val exactTimestamps = setOf(TS_M1, TS_M2, TS_M3, TS_M4)
            raw.query("messages", null, null, null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    for (column in 0 until cursor.columnCount) {
                        when (cursor.getType(column)) {
                            Cursor.FIELD_TYPE_STRING -> {
                                val value = cursor.getString(column)
                                assertFalse(value.contains(PEER_ID))
                                assertFalse(value.contains(GROUP_ID))
                            }
                            Cursor.FIELD_TYPE_INTEGER -> {
                                val value = cursor.getLong(column)
                                assertFalse(
                                    "exact timestamp leaked into a clear column",
                                    exactTimestamps.contains(value),
                                )
                            }
                        }
                    }
                }
            }
        } finally {
            raw.close()
        }

        // The chat-list and window entry points used by the UI read the index.
        val summaries = database.conversationSummaries(SERVER_ID, listOf(PEER_ID, GROUP_ID))
        val directSummary = summaries.first { it.conversationId == PEER_ID }
        assertEquals(3, directSummary.messageCount)
        assertEquals("m3", directSummary.latestMessage?.id)
        assertEquals(stateTimeBucket(TS_M3), directSummary.latestTimeBucket)
        val groupSummary = summaries.first { it.conversationId == GROUP_ID }
        assertEquals(1, groupSummary.messageCount)
        assertEquals("m4", groupSummary.latestMessage?.id)

        val firstPage = database.conversationWindow(SERVER_ID, PEER_ID, limit = 2)
        assertEquals(listOf("m2", "m3"), firstPage.map { it.id })
        val older = firstPage.first()
        val secondPage = database.conversationWindow(
            serverId = SERVER_ID,
            conversationId = PEER_ID,
            beforeTimeBucket = stateTimeBucket(older.timestamp),
            beforeMessageId = older.id,
            limit = 2,
        )
        assertEquals(listOf("m1"), secondPage.map { it.id })

        val recent = database.recentMessages(SERVER_ID, TS_M2)
        assertEquals(listOf("m2", "m3", "m4"), recent.map { it.id })
    }

    @Test
    fun copiedDatabaseFileHasNoPlaintextConversationMetadata() {
        val expected = fixtureState()
        createV3Database(expected)
        val database = openDatabase()
        assertEquals(expected, database.loadCurrent())
        database.close()

        val source = File(directory, "state.db")
        checkpoint(source)
        val copy = File(directory, "stolen-copy.db")
        source.copyTo(copy, overwrite = true)
        assertTrue(copy.isFile)

        val bytes = copy.readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertFalse("raw peer id in the copied file", text.contains(PEER_ID))
        assertFalse("raw group id in the copied file", text.contains(GROUP_ID))
        assertFalse("staging table survived", text.contains(TABLE_MESSAGES_PRE_V4))
        assertFalse("sealed direction key leaked", text.contains("\"outgoing\""))
        assertFalse("sealed kind key leaked", text.contains("\"kind\""))

        // The copied file is a normal v4 database: its visible columns are the
        // index only, and the rows cannot be attributed to an id without the
        // two HMAC keys (which never enter the database).
        val stolen = SQLiteDatabase.openDatabase(
            copy.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        )
        try {
            assertEquals(
                listOf(
                    "server_id",
                    "message_id",
                    "peer_bidx",
                    "group_bidx",
                    "time_bucket",
                    "payload",
                    "payload_hash",
                    "updated_at",
                ),
                tableColumns(stolen, "messages"),
            )
            assertEquals(4, countRows(stolen, "messages"))
            stolen.query("messages", arrayOf("peer_bidx"), null, null, null, null, null)
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        assertFalse(cursor.getString(0).contains(PEER_ID))
                        assertFalse(cursor.getString(0).contains(GROUP_ID))
                    }
                }
        } finally {
            stolen.close()
        }
    }

    @Test
    fun corruptLegacyRowRollsBackTheMigrationAndALaterRetrySucceeds() {
        val expected = fixtureState()
        val original = createV3Database(expected)

        // Break the sealed payload of one staging row before the store opens.
        val raw = openRaw()
        try {
            assertEquals(
                1,
                raw.update(
                    "messages",
                    ContentValues().apply { put("payload", byteArrayOf(0x00, 0x13, 0x37)) },
                    "server_id = ? AND message_id = ?",
                    arrayOf(SERVER_ID, "m2"),
                ),
            )
            raw.update(
                "message_snapshot",
                ContentValues().apply { put("payload", byteArrayOf(0x00, 0x13, 0x37)) },
                "server_id = ? AND message_id = ?",
                arrayOf(SERVER_ID, "m2"),
            )
        } finally {
            raw.close()
        }

        val failing = openDatabase()
        assertThrows(SecureStoreException::class.java) { failing.loadCurrent() }
        failing.close()
        openDatabases.remove(failing)

        val check = openRaw()
        try {
            // The upgrade renamed the tables, but the row transaction rolled
            // back: the staged rows are intact, no v4 row was written, and no
            // marker claims success.
            assertTrue(tableExists(check, TABLE_MESSAGES_PRE_V4))
            assertTrue(tableExists(check, TABLE_MESSAGES_SNAPSHOT_PRE_V4))
            assertEquals(4, countRows(check, TABLE_MESSAGES_PRE_V4))
            assertEquals(4, countRows(check, TABLE_MESSAGES_SNAPSHOT_PRE_V4))
            assertEquals(0, countRows(check, "messages"))
            assertEquals(0, countRows(check, "message_snapshot"))
            assertNull(storeMeta(check, "blind_index_version"))

            // Restore the original row exactly as the app would after fixing
            // the disk, then reopen: the retry must complete.
            check.update(
                TABLE_MESSAGES_PRE_V4,
                ContentValues().apply { put("payload", original["m2"]) },
                "server_id = ? AND message_id = ?",
                arrayOf(SERVER_ID, "m2"),
            )
            check.update(
                TABLE_MESSAGES_SNAPSHOT_PRE_V4,
                ContentValues().apply { put("payload", original["m2"]) },
                "server_id = ? AND message_id = ?",
                arrayOf(SERVER_ID, "m2"),
            )
        } finally {
            check.close()
        }

        val retried = openDatabase()
        assertEquals(expected, retried.loadCurrent())
        assertTrue(retried.blindIndexComplete())
        val after = openRaw()
        try {
            assertFalse(tableExists(after, TABLE_MESSAGES_PRE_V4))
            assertFalse(tableExists(after, TABLE_MESSAGES_SNAPSHOT_PRE_V4))
            assertEquals(4, countRows(after, "messages"))
            assertEquals("1", storeMeta(after, "blind_index_version"))
        } finally {
            after.close()
        }
    }

    /* --------------------------------------------------------------------- */
    /* v3 fixture                                                             */
    /* --------------------------------------------------------------------- */

    /**
     * Builds a real v3 database on disk and returns the sealed payload of each
     * message id so a test can restore one row.
     */
    private fun createV3Database(state: PersistedState): Map<String, ByteArray> {
        val file = File(directory, "state.db")
        directory.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        val sealedById = LinkedHashMap<String, ByteArray>()
        try {
            raw.version = 3
            assertFalse(raw.isReadOnly)
            raw.execSQL(CREATE_STORE_META)
            raw.execSQL(CREATE_META)
            raw.execSQL(CREATE_SERVERS)
            raw.execSQL(CREATE_MESSAGES_V3)
            raw.execSQL(CREATE_MESSAGES_SNAPSHOT_V3)
            listOf(
                "schema_version" to "3",
                "migration_complete" to "1",
                "snapshot_valid" to "1",
                "messages_migrated" to "1",
                "snapshot_legacy_embedded" to "0",
                "save_in_progress" to "0",
                "payload_hash_version" to "1",
            ).forEach { (key, value) -> writeStoreMeta(raw, key, value) }

            val cipher = AesGcmStateRowCipher(aesKey)
            val hasher = HmacMessageRowHasher(hashKey)
            val split = StatePayloads.split(state, hasher)

            raw.insert(
                "meta",
                null,
                ContentValues().apply {
                    put("key", STATE_DB_META_KEY)
                    put(
                        "payload",
                        cipher.seal(
                            split.metaJson.toByteArray(Charsets.UTF_8),
                            StateRowAad.meta(STATE_META_SERVER_AAD_VERSION),
                        ),
                    )
                    put("payload_hash", StatePayloads.sha256Hex(split.metaJson))
                    put("updated_at", 1L)
                },
            )
            split.serverJsonById.entries.forEachIndexed { position, (serverId, json) ->
                raw.insert(
                    "servers",
                    null,
                    ContentValues().apply {
                        put("server_id", serverId)
                        put("position", position)
                        put(
                            "payload",
                            cipher.seal(
                                json.toByteArray(Charsets.UTF_8),
                                StateRowAad.server(STATE_META_SERVER_AAD_VERSION, serverId),
                            ),
                        )
                        put("payload_hash", StatePayloads.sha256Hex(json))
                        put("updated_at", 1L)
                    },
                )
            }
            split.messageRowsByServerId.forEach { (serverId, rows) ->
                rows.forEach { row ->
                    val sealed = cipher.seal(
                        row.json.toByteArray(Charsets.UTF_8),
                        StateRowAad.messageRow(serverId, row.metadata.messageId),
                    )
                    sealedById[row.metadata.messageId] = sealed
                    insertLegacyMessage(raw, "messages", serverId, row, sealed)
                    insertLegacyMessage(raw, "message_snapshot", serverId, row, sealed)
                }
            }
            assertEquals(3, raw.version)
            assertEquals(1, countRows(raw, "meta"))
            assertEquals(4, countRows(raw, "messages"))
            assertEquals(4, countRows(raw, "message_snapshot"))
        } finally {
            raw.close()
        }
        return sealedById
    }

    private fun insertLegacyMessage(
        database: SQLiteDatabase,
        table: String,
        serverId: String,
        row: MessageRowWrite,
        sealed: ByteArray,
    ) {
        val metadata = row.metadata
        database.insert(
            table,
            null,
            ContentValues().apply {
                put("server_id", serverId)
                put("message_id", metadata.messageId)
                put("peer_id", metadata.peerId)
                put("timestamp", metadata.timestamp)
                put("outgoing", if (metadata.outgoing) 1 else 0)
                put("kind", metadata.kind)
                put("expires_at", metadata.expiresAt)
                put("payload", sealed)
                put("payload_hash", row.payloadHash.hexToBytes())
                put("updated_at", 1L)
            },
        )
    }

    private fun fixtureState(): PersistedState {
        val messages = listOf(
            message("m1", TS_M1, "first"),
            message("m2", TS_M2, "second"),
            message("m3", TS_M3, "third"),
            message("m4", TS_M4, "group hello", groupIdHex = GROUP_ID),
        )
        return PersistedState(
            version = CURRENT_PERSISTED_STATE_VERSION,
            activeServerId = SERVER_ID,
            serverIdHex = SERVER_ID,
            messages = messages,
            serverStates = mapOf(
                SERVER_ID to PersistedServerState(
                    serverName = "Instrumentation server",
                    serverIdHex = SERVER_ID,
                    messages = messages,
                ),
            ),
        )
    }

    private fun message(
        id: String,
        timestamp: Long,
        text: String,
        groupIdHex: String? = null,
    ): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = groupIdHex ?: PEER_ID,
        outgoing = id == "m2" || id == "m4",
        text = text,
        timestamp = timestamp,
        status = MessageStatus.RECEIVED,
        kind = if (id == "m3") "image" else "text",
        groupIdHex = groupIdHex,
        expiresAt = if (id == "m1") TS_M1 + 86_400_000L else 0L,
    )

    /* --------------------------------------------------------------------- */
    /* Raw SQLite helpers                                                     */
    /* --------------------------------------------------------------------- */

    private fun openDatabase(): EncryptedStateDatabase =
        EncryptedStateDatabase(
            context = context,
            directory = directory,
            keyProvider = { aesKey },
            hashKeyProvider = { hashKey },
            blindIndexKeyProvider = { blindIndexKey },
        ).also { openDatabases += it }

    private fun openRaw(): SQLiteDatabase = SQLiteDatabase.openDatabase(
        File(directory, "state.db").absolutePath,
        null,
        SQLiteDatabase.OPEN_READWRITE,
    )

    private fun checkpoint(file: File) {
        val raw = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            raw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        } finally {
            raw.close()
        }
    }

    private fun tableExists(database: SQLiteDatabase, table: String): Boolean =
        database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table),
        ).use { it.moveToFirst() }

    private fun tableColumns(database: SQLiteDatabase, table: String): List<String> =
        database.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val names = ArrayList<String>()
            while (cursor.moveToNext()) names += cursor.getString(1)
            names
        }

    private fun countRows(database: SQLiteDatabase, table: String): Int =
        database.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private fun storeMeta(database: SQLiteDatabase, key: String): String? =
        database.query(
            "store_meta",
            arrayOf("value"),
            "key = ?",
            arrayOf(key),
            null,
            null,
            null,
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun writeStoreMeta(database: SQLiteDatabase, key: String, value: String) {
        database.insertWithOnConflict(
            "store_meta",
            null,
            ContentValues().apply {
                put("key", key)
                put("value", value)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private data class IndexRow(
        val peerBidx: String,
        val groupBidx: String?,
        val timeBucket: Long,
    )

    private fun indexRow(database: SQLiteDatabase, table: String, messageId: String): IndexRow =
        database.query(
            table,
            arrayOf("peer_bidx", "group_bidx", "time_bucket"),
            "server_id = ? AND message_id = ?",
            arrayOf(SERVER_ID, messageId),
            null,
            null,
            null,
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            IndexRow(
                peerBidx = cursor.getString(0),
                groupBidx = if (cursor.isNull(1)) null else cursor.getString(1),
                timeBucket = cursor.getLong(2),
            )
        }

    private companion object {
        const val SERVER_ID = "0123456789abcdef0123456789abcdef"
        const val PEER_ID = "fedcba9876543210fedcba9876543210"
        const val GROUP_ID = "aabbccddeeff00112233445566778899"
        const val TABLE_MESSAGES_PRE_V4 = "messages_pre_v4"
        const val TABLE_MESSAGES_SNAPSHOT_PRE_V4 = "message_snapshot_pre_v4"

        /** Three rows in two buckets for the direct chat, one for the group. */
        const val TS_M1 = 1_700_000_000_123L
        const val TS_M2 = TS_M1 + 60_000L
        const val TS_M3 = TS_M1 + 7L * 60L * 60L * 1000L
        const val TS_M4 = TS_M3 + 60L * 60L * 1000L

        const val CREATE_STORE_META = """
            CREATE TABLE store_meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)
        """
        const val CREATE_META = """
            CREATE TABLE meta (
                key TEXT NOT NULL PRIMARY KEY,
                payload BLOB NOT NULL,
                payload_hash TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
        """
        const val CREATE_SERVERS = """
            CREATE TABLE servers (
                server_id TEXT NOT NULL PRIMARY KEY,
                position INTEGER NOT NULL,
                payload BLOB NOT NULL,
                payload_hash TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
        """
        const val CREATE_MESSAGES_V3 = """
            CREATE TABLE messages (
                server_id TEXT NOT NULL,
                message_id TEXT NOT NULL,
                peer_id TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                outgoing INTEGER NOT NULL,
                kind TEXT NOT NULL,
                expires_at INTEGER NOT NULL,
                payload BLOB NOT NULL,
                payload_hash BLOB NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(server_id, message_id)
            )
        """
        const val CREATE_MESSAGES_SNAPSHOT_V3 = """
            CREATE TABLE message_snapshot (
                server_id TEXT NOT NULL,
                message_id TEXT NOT NULL,
                peer_id TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                outgoing INTEGER NOT NULL,
                kind TEXT NOT NULL,
                expires_at INTEGER NOT NULL,
                payload BLOB NOT NULL,
                payload_hash BLOB NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(server_id, message_id)
            )
        """
    }
}
