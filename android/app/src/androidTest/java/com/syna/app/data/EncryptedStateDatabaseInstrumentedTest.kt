package com.syna.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.spec.SecretKeySpec

/**
 * Real-device SQLite coverage for [EncryptedStateDatabase].
 *
 * These tests exercise the production row layout, AES-GCM row cipher, keyed
 * message hashes, batched saves, WAL close/reopen, and last-good snapshot
 * promotion against Android's actual SQLite implementation. Keys are injected
 * as [SecretKeySpec] values and the database lives in a per-test directory under
 * `targetContext.cacheDir`, so neither the Android Keystore nor the app's real
 * `files/secure/state.db` is touched.
 *
 * Run this suite on a dedicated test emulator/device. The Android Gradle Plugin
 * may uninstall the app after a connected run, which clears the app's private
 * state; these tests themselves only use their own cache directory.
 *
 * A process kill in the middle of a batched save is still not simulated here:
 * the tests can force the same on-disk `save_in_progress=1` state and verify
 * recovery, but they cannot stop the process between two committed batch
 * transactions. The v2→v3 keyed-hash migration fixture is also not fabricated
 * here because it needs a pre-v3 database sealed with the old row hashes.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedStateDatabaseInstrumentedTest {
    private lateinit var context: Context
    private lateinit var directory: File
    private val openDatabases = mutableListOf<EncryptedStateDatabase>()

    private val aesKey = SecretKeySpec(ByteArray(32) { 0x11 }, "AES")
    private val hashKey = SecretKeySpec(ByteArray(32) { 0x22 }, "HmacSHA256")

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(context.cacheDir, "encrypted-state-test-${System.nanoTime()}")
        assertTrue("Could not create test directory", directory.mkdirs())
    }

    @After
    fun tearDown() {
        openDatabases.forEach { runCatching { it.close() } }
        openDatabases.clear()
        directory.deleteRecursively()
    }

    @Test
    fun emptyDirectoryHasNoStateAndFirstSaveRoundTripsMessages() {
        val database = openDatabase()

        assertFalse(database.exists())
        assertNull(database.loadCurrent())

        val first = message(id = "a", timestamp = 1, text = "message A")
        val second = message(id = "b", timestamp = 2, text = "message B")
        val expected = state(first, second)

        database.save(expected)

        assertTrue(database.exists())
        assertEquals(expected, database.loadCurrent())
        assertEquals(listOf("a", "b"), database.loadCurrent()!!.messages.map { it.id })
    }

    @Test
    fun incrementalSaveAppendsMessageRowsUnderTheMessageAadVersion() {
        val database = openDatabase()
        val first = message(id = "a", timestamp = 1, text = "message A")
        val second = message(id = "b", timestamp = 2, text = "message B")
        val third = message(id = "c", timestamp = 3, text = "message C")

        // First save takes the full-rewrite path; the second save is the
        // incremental per-server batched path.
        database.save(state(first, second))
        database.save(state(first, second, third))

        val loaded = database.loadCurrent()
        assertNotNull(loaded)
        assertEquals(listOf("a", "b", "c"), loaded!!.messages.map { it.id })
        assertEquals(state(first, second, third), loaded)
        assertEquals(3, count("messages"))
        assertEquals(3, count("message_snapshot"))
        assertEquals(0, rowSetDifferenceCount("messages", "message_snapshot"))

        // The incrementally written C row must be sealed with the dedicated
        // message AAD version. If a regression seals it with the DB schema
        // version, loadCurrent() above already throws; this assertion names the
        // exact boundary and also fails for a wrong incremental call site.
        val sealed = messagePayload("c")
        val cipher = AesGcmStateRowCipher(aesKey)
        val plaintext = cipher.open(sealed, StateRowAad.messageRow(SERVER_ID, "c"))
        val json = try {
            plaintext.toString(Charsets.UTF_8)
        } finally {
            plaintext.fill(0)
        }
        assertEquals(
            third,
            stateStorageCodec.decodeFromString(ChatMessage.serializer(), json),
        )
        assertThrows(GeneralSecurityException::class.java) {
            cipher.open(
                sealed,
                StateRowAad.message(STATE_DB_SCHEMA_VERSION, SERVER_ID, "c"),
            )
        }
    }

    @Test
    fun closeAndReopenOnTheSameDirectoryReadsCommittedState() {
        val expected = state(
            message(id = "a", timestamp = 1, text = "message A"),
            message(id = "b", timestamp = 2, text = "message B"),
        )
        val first = openDatabase()
        first.save(expected)
        first.close()

        // This exercises WAL close/reopen, commit, and read. It is not a
        // process-kill test: the process and its SQLite library stay alive.
        val second = openDatabase()
        try {
            assertEquals(expected, second.loadCurrent())
            assertEquals(2, count("messages"))
            assertEquals(4, userVersion())
        } finally {
            second.close()
        }
    }

    @Test
    fun deletingAMessageDoesNotResurrectItFromTheSnapshot() {
        val database = openDatabase()
        val first = message(id = "a", timestamp = 1, text = "message A")
        val second = message(id = "b", timestamp = 2, text = "message B")

        database.save(state(first, second))
        database.save(state(second))

        val live = database.loadCurrent()
        assertNotNull(live)
        assertEquals(listOf("b"), live!!.messages.map { it.id })
        assertFalse(live.messages.any { it.id == "a" })

        val promoted = database.loadSnapshotAndPromote()
        assertNotNull(promoted)
        assertEquals(listOf("b"), promoted!!.messages.map { it.id })
        assertFalse(promoted.messages.any { it.id == "a" })

        assertEquals(1, count("messages"))
        assertEquals(1, count("message_snapshot"))
        assertEquals(0, rowSetDifferenceCount("messages", "message_snapshot"))
    }

    @Test
    fun corruptLiveMessageRowFailsLoadAndPromotesTheLastGoodSnapshot() {
        val database = openDatabase()
        val first = message(id = "a", timestamp = 1, text = "message A")
        val second = message(id = "b", timestamp = 2, text = "message B")
        val expected = state(first, second)
        database.save(expected)

        withRawDatabase { raw ->
            val updated = raw.update(
                "messages",
                ContentValues().apply { put("payload", byteArrayOf(0x00, 0x13, 0x37)) },
                "server_id = ? AND message_id = ?",
                arrayOf(SERVER_ID, "b"),
            )
            assertEquals(1, updated)
        }

        assertThrows(SecureStoreException::class.java) {
            database.loadCurrent()
        }

        val recovered = database.loadSnapshotAndPromote()
        assertEquals(expected, recovered)
        assertEquals(listOf("a", "b"), recovered!!.messages.map { it.id })

        // Promotion must copy the last-good snapshot back over live, so both
        // tables contain the same complete row set afterwards.
        assertEquals(2, count("messages"))
        assertEquals(2, count("message_snapshot"))
        assertEquals(0, rowSetDifferenceCount("messages", "message_snapshot"))
        assertEquals(expected, database.loadCurrent())
    }

    @Test
    fun saveInProgressMarkerRestoresSnapshotAndClearsMarker() {
        val database = openDatabase()
        val first = message(id = "a", timestamp = 1, text = "message A")
        val second = message(id = "b", timestamp = 2, text = "message B")
        val expected = state(first, second)
        database.save(expected)

        setSaveInProgress()
        assertTrue(database.saveInProgress())

        val recovered = database.loadSnapshotAndPromote()
        assertEquals(expected, recovered)
        assertFalse(database.saveInProgress())
        assertEquals(0, rowSetDifferenceCount("messages", "message_snapshot"))

        // The same stuck marker must also be handled by the next save: it
        // restores the snapshot before diffing, then commits the new state.
        setSaveInProgress()
        assertTrue(database.saveInProgress())
        val third = message(id = "c", timestamp = 3, text = "message C")
        database.save(state(first, second, third))

        assertFalse(database.saveInProgress())
        assertEquals(
            listOf("a", "b", "c"),
            database.loadCurrent()!!.messages.map { it.id },
        )
        assertEquals(0, rowSetDifferenceCount("messages", "message_snapshot"))
    }

    @Test
    fun schemaAndRecoveryMarkersAreCommittedAfterSaves() {
        val database = openDatabase()
        val first = message(id = "a", timestamp = 1, text = "message A")
        val second = message(id = "b", timestamp = 2, text = "message B")

        database.save(state(first))
        database.save(state(first, second))

        assertEquals(4, userVersion())
        assertEquals("4", storeMeta("schema_version"))
        assertEquals("1", storeMeta("payload_hash_version"))
        assertEquals("1", storeMeta("snapshot_valid"))
        assertEquals("0", storeMeta("save_in_progress"))
        assertEquals("1", storeMeta("blind_index_version"))
    }

    private fun openDatabase(): EncryptedStateDatabase =
        EncryptedStateDatabase(
            context = context,
            directory = directory,
            keyProvider = { aesKey },
            hashKeyProvider = { hashKey },
            blindIndexKeyProvider = { hashKey },
        ).also { openDatabases += it }

    private fun state(vararg messages: ChatMessage): PersistedState {
        val messageList = messages.toList()
        return PersistedState(
            version = CURRENT_PERSISTED_STATE_VERSION,
            activeServerId = SERVER_ID,
            serverIdHex = SERVER_ID,
            messages = messageList,
            serverStates = mapOf(SERVER_ID to serverState(*messages)),
        )
    }

    private fun serverState(vararg messages: ChatMessage): PersistedServerState =
        PersistedServerState(
            serverName = "Instrumentation server",
            serverIdHex = SERVER_ID,
            messages = messages.toList(),
        )

    private fun message(id: String, timestamp: Long, text: String): ChatMessage = ChatMessage(
        id = id,
        peerIdHex = PEER_ID,
        outgoing = false,
        text = text,
        timestamp = timestamp,
        status = MessageStatus.RECEIVED,
        kind = "text",
        expiresAt = 0,
    )

    private fun <T> withRawDatabase(block: (SQLiteDatabase) -> T): T {
        val raw = SQLiteDatabase.openDatabase(
            File(directory, DATABASE_FILE).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        return try {
            block(raw)
        } finally {
            raw.close()
        }
    }

    private fun count(table: String): Int = withRawDatabase { raw ->
        raw.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
    }

    private fun userVersion(): Int = withRawDatabase { raw -> raw.version }

    private fun storeMeta(key: String): String? = withRawDatabase { raw ->
        raw.rawQuery(
            "SELECT value FROM store_meta WHERE key = ?",
            arrayOf(key),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    private fun messagePayload(messageId: String): ByteArray = withRawDatabase { raw ->
        raw.rawQuery(
            "SELECT payload FROM messages WHERE server_id = ? AND message_id = ?",
            arrayOf(SERVER_ID, messageId),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getBlob(0)
        }
    }

    private fun setSaveInProgress() {
        withRawDatabase { raw ->
            val updated = raw.update(
                "store_meta",
                ContentValues().apply { put("value", "1") },
                "key = ?",
                arrayOf("save_in_progress"),
            )
            assertEquals(1, updated)
        }
    }

    /** Number of distinct rows that differ in either direction. */
    private fun rowSetDifferenceCount(live: String, snapshot: String): Int =
        withRawDatabase { raw ->
            val liveOnly = raw.rawQuery(
                "SELECT COUNT(*) FROM (SELECT * FROM $live EXCEPT SELECT * FROM $snapshot)",
                null,
            ).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
            val snapshotOnly = raw.rawQuery(
                "SELECT COUNT(*) FROM (SELECT * FROM $snapshot EXCEPT SELECT * FROM $live)",
                null,
            ).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
            liveOnly + snapshotOnly
        }

    private companion object {
        const val SERVER_ID = "0123456789abcdef0123456789abcdef"
        const val PEER_ID = "fedcba9876543210fedcba9876543210"
        const val DATABASE_FILE = "state.db"
    }
}
