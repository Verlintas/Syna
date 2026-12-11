package com.syna.app.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import javax.crypto.spec.SecretKeySpec

/**
 * Real separate-process kill coverage for the last-good snapshot invariant.
 *
 * [StateCrashWriterService] runs in `:state_crash`, saves a stable two-server
 * baseline, then starts a second batched save. Its hook reports after the first
 * per-server transaction has committed, when `save_in_progress=1` and the live
 * rows are already partially updated but the snapshot/meta transaction has not
 * run. This test kills that process with SIGKILL (not close/reopen), waits for
 * death, then opens the same database from the instrumentation process and
 * verifies that promotion restores the baseline and a later save works.
 *
 * This is a process-crash test. It does not simulate power loss, storage
 * controller caching, or media failure.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedStateDatabaseProcessKillInstrumentedTest {
    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var marker: File
    private lateinit var writerProcessName: String
    private val openDatabases = mutableListOf<EncryptedStateDatabase>()
    private var writerPid: Int? = null

    private val aesKey = SecretKeySpec(ByteArray(32) { 0x33 }, "AES")
    private val hashKey = SecretKeySpec(ByteArray(32) { 0x44 }, "HmacSHA256")

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        context = instrumentation.targetContext
        directory = File(context.cacheDir, "state-crash-test-${System.nanoTime()}")
        marker = File(directory, "state-crash-marker")
        writerProcessName = context.packageName + ":state_crash"
        assertTrue("Could not create test directory", directory.mkdirs())
    }

    @After
    fun tearDown() {
        openDatabases.forEach { runCatching { it.close() } }
        openDatabases.clear()
        runCatching {
            context.stopService(Intent(context, StateCrashWriterService::class.java))
        }
        writerPid?.let { pid ->
            // Only kill it if the pid still belongs to our writer process.
            if (processCmdline(pid) == writerProcessName) {
                runCatching { Os.kill(pid, OsConstants.SIGKILL) }
            }
        }
        writerPid = null
        directory.deleteRecursively()
    }

    @Test
    fun sigkillAfterFirstServerBatchRestoresTheLastGoodSnapshot() {
        startWriterService()
        waitForMarker(MARKER_TIMEOUT_MS)

        val markerPid = readMarkerPid()
        val pid = resolveWriterPid(markerPid)
        writerPid = pid
        assertEquals("ActivityManager/marker pid mismatch", markerPid, pid)

        Os.kill(pid, OsConstants.SIGKILL)
        waitForProcessDeath(pid, DEATH_TIMEOUT_MS)

        val database = openDatabase()

        // The final marker transaction never ran, so recovery must be required.
        assertTrue("save_in_progress must survive the SIGKILL", database.saveInProgress())

        // Prove the first per-server batch really reached disk: live rows hold
        // the new s1 while s2 is still the baseline value.
        val interrupted = database.loadCurrent()
        assertNotNull("Interrupted live rows should still be readable", interrupted)
        assertEquals("B", interrupted!!.serverStates.getValue(FIRST_SERVER_ID).serverName)
        assertEquals("C", interrupted.serverStates.getValue(SECOND_SERVER_ID).serverName)
        assertEquals(
            listOf("b1"),
            interrupted.serverStates.getValue(FIRST_SERVER_ID).messages.map { it.id },
        )
        assertEquals(
            listOf("c1"),
            interrupted.serverStates.getValue(SECOND_SERVER_ID).messages.map { it.id },
        )

        // The snapshot still holds the last fully committed save: s1=A, s2=C.
        val restored = database.loadSnapshotAndPromote()
        assertNotNull("The last-good snapshot should be readable", restored)
        assertEquals(baselineState(), restored)
        assertEquals("A", restored!!.serverStates.getValue(FIRST_SERVER_ID).serverName)
        assertEquals("C", restored.serverStates.getValue(SECOND_SERVER_ID).serverName)
        assertEquals(
            listOf("a1"),
            restored.serverStates.getValue(FIRST_SERVER_ID).messages.map { it.id },
        )
        assertEquals(
            listOf("c1"),
            restored.serverStates.getValue(SECOND_SERVER_ID).messages.map { it.id },
        )
        assertFalse("Promotion must clear save_in_progress", database.saveInProgress())
        assertEquals(baselineState(), database.loadCurrent())
        assertLiveAndSnapshotRowsMatch()

        // A new save after recovery must diff against the restored baseline and
        // leave live and snapshot exactly equal.
        val next = targetState()
        database.save(next)
        assertFalse(database.saveInProgress())
        assertEquals(next, database.loadCurrent())
        assertLiveAndSnapshotRowsMatch()
        assertEquals(
            listOf("b1"),
            database.loadCurrent()!!.serverStates.getValue(FIRST_SERVER_ID).messages.map { it.id },
        )
        assertEquals(
            listOf("d1"),
            database.loadCurrent()!!.serverStates.getValue(SECOND_SERVER_ID).messages.map { it.id },
        )
    }

    private fun startWriterService() {
        val intent = Intent(context, StateCrashWriterService::class.java).apply {
            putExtra(StateCrashWriterService.EXTRA_DIRECTORY, directory.absolutePath)
            putExtra(
                StateCrashWriterService.EXTRA_AES_KEY_BASE64,
                Base64.encodeToString(aesKey.encoded, Base64.NO_WRAP),
            )
            putExtra(
                StateCrashWriterService.EXTRA_HASH_KEY_BASE64,
                Base64.encodeToString(hashKey.encoded, Base64.NO_WRAP),
            )
            putExtra(StateCrashWriterService.EXTRA_MARKER_PATH, marker.absolutePath)
        }
        val component = context.startService(intent)
        assertNotNull("The crash writer service did not start", component)
        assertEquals(
            StateCrashWriterService::class.java.name,
            component!!.className,
        )
    }

    private fun waitForMarker(timeoutMs: Long) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (marker.isFile && marker.length() > 0L) return
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        val listed = runningWriterProcess()
        fail(
            "Timed out waiting for the post-batch marker. " +
                "markerExists=${marker.exists()} " +
                "writerProcess=${listed?.pid ?: "absent"}",
        )
    }

    private fun readMarkerPid(): Int {
        val pid = marker.readText(Charsets.UTF_8).trim().toIntOrNull()
        assertTrue("Marker must contain the writer pid", pid != null && pid > 0)
        return pid!!
    }

    private fun resolveWriterPid(markerPid: Int): Int {
        val listed = runningWriterProcess()
        if (listed != null) {
            return listed.pid
        }
        // /proc is still readable for our own UID. Fall back to it and verify
        // that the pid written by the service really is `:state_crash`.
        assertEquals(
            "The marker pid must belong to the :state_crash process",
            writerProcessName,
            processCmdline(markerPid),
        )
        return markerPid
    }

    @Suppress("DEPRECATION")
    private fun runningWriterProcess(): ActivityManager.RunningAppProcessInfo? {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        return manager.runningAppProcesses?.firstOrNull {
            it.processName == writerProcessName
        }
    }

    private fun processCmdline(pid: Int): String? = runCatching {
        File("/proc/$pid/cmdline")
            .readBytes()
            .toString(Charsets.UTF_8)
            .trim('\u0000', '\n')
    }.getOrNull()

    private fun isProcessAlive(pid: Int): Boolean {
        try {
            Os.kill(pid, 0)
        } catch (failure: ErrnoException) {
            return failure.errno != OsConstants.ESRCH
        }
        // A zombie has released its file descriptors; treat it as dead even if
        // it has not been reaped yet.
        val stat = File("/proc/$pid/stat")
        val text = runCatching { stat.readText() }.getOrNull() ?: return stat.exists()
        val close = text.lastIndexOf(')')
        return close < 0 || text.getOrNull(close + 2) != 'Z'
    }

    private fun waitForProcessDeath(pid: Int, timeoutMs: Long) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (!isProcessAlive(pid)) return
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        fail("The :state_crash process $pid was still alive after SIGKILL")
    }

    private fun openDatabase(): EncryptedStateDatabase =
        EncryptedStateDatabase(
            context = context,
            directory = directory,
            keyProvider = { aesKey },
            hashKeyProvider = { hashKey },
            blindIndexKeyProvider = { hashKey },
        ).also { openDatabases += it }

    private fun baselineState(): PersistedState = persistedState(
        firstServerName = "A",
        firstMessage = message(id = "a1", timestamp = 100, text = "server one baseline"),
        secondServerName = "C",
        secondMessage = message(id = "c1", timestamp = 200, text = "server two baseline"),
    )

    private fun targetState(): PersistedState = persistedState(
        firstServerName = "B",
        firstMessage = message(id = "b1", timestamp = 300, text = "server one target"),
        secondServerName = "D",
        secondMessage = message(id = "d1", timestamp = 400, text = "server two target"),
    )

    private fun persistedState(
        firstServerName: String,
        firstMessage: ChatMessage,
        secondServerName: String,
        secondMessage: ChatMessage,
    ): PersistedState {
        val first = PersistedServerState(
            serverName = firstServerName,
            serverIdHex = FIRST_SERVER_ID,
            messages = listOf(firstMessage),
        )
        val second = PersistedServerState(
            serverName = secondServerName,
            serverIdHex = SECOND_SERVER_ID,
            messages = listOf(secondMessage),
        )
        return PersistedState(
            version = CURRENT_PERSISTED_STATE_VERSION,
            activeServerId = FIRST_SERVER_ID,
            serverIdHex = FIRST_SERVER_ID,
            messages = listOf(firstMessage),
            serverStates = linkedMapOf(
                FIRST_SERVER_ID to first,
                SECOND_SERVER_ID to second,
            ),
        )
    }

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

    private fun assertLiveAndSnapshotRowsMatch() {
        assertEquals(0, rowSetDifferenceCount("meta", "meta_snapshot"))
        assertEquals(0, rowSetDifferenceCount("servers", "servers_snapshot"))
        assertEquals(0, rowSetDifferenceCount("messages", "message_snapshot"))
    }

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
        const val FIRST_SERVER_ID = "11111111111111111111111111111111"
        const val SECOND_SERVER_ID = "22222222222222222222222222222222"
        const val PEER_ID = "abcdefabcdefabcdefabcdefabcdefab"
        const val DATABASE_FILE = "state.db"
        const val MARKER_TIMEOUT_MS = 20_000L
        const val DEATH_TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 25L
    }
}
