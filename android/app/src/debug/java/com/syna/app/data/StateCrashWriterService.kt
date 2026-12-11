package com.syna.app.data

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Debug-only helper for the separate-process SIGKILL recovery test.
 *
 * Runs in `:state_crash`, writes a stable two-server baseline, then starts a
 * second batched save. After the first per-server transaction commits, the
 * hook writes [EXTRA_MARKER_PATH] with this process's pid and blocks, leaving
 * `save_in_progress=1`, the partially updated live rows, and the previous
 * last-good snapshot on disk. The instrumentation test kills this process
 * before the final snapshot/meta transaction can run.
 *
 * This service is never part of a release build and is not exported.
 */
class StateCrashWriterService : Service() {
    private val binder = Binder()

    @Volatile
    private var database: EncryptedStateDatabase? = null

    @Volatile
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? {
        startWriter(intent)
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startWriter(intent)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { database?.close() }
        database = null
        super.onDestroy()
    }

    private fun startWriter(intent: Intent?) {
        intent ?: return
        synchronized(this) {
            if (worker != null) return
            val directoryPath = intent.getStringExtra(EXTRA_DIRECTORY) ?: return
            val aesKey = decodeKey(intent.getStringExtra(EXTRA_AES_KEY_BASE64), AES_ALGORITHM)
                ?: return
            val hashKey = decodeKey(
                intent.getStringExtra(EXTRA_HASH_KEY_BASE64),
                MESSAGE_HASH_ALGORITHM,
            ) ?: return
            val markerPath = intent.getStringExtra(EXTRA_MARKER_PATH) ?: return
            val directory = File(directoryPath)
            val marker = File(markerPath)
            worker = Thread(
                {
                    writeUntilKilled(directory, aesKey, hashKey, marker)
                },
                "state-crash-writer",
            ).also { it.start() }
        }
    }

    private fun writeUntilKilled(
        directory: File,
        aesKey: SecretKey,
        hashKey: SecretKey,
        marker: File,
    ) {
        try {
            directory.mkdirs()
            val baselineDatabase = openDatabase(directory, aesKey, hashKey)
            database = baselineDatabase
            baselineDatabase.save(baselineState())
            baselineDatabase.close()

            val crashDatabase = openDatabase(directory, aesKey, hashKey)
            database = crashDatabase
            crashDatabase.save(
                targetState(),
                afterServerBatch = { batch ->
                    if (batch == 0) {
                        // The first server's live rows are committed; s2 and
                        // the snapshot/meta transaction are still pending.
                        writeMarker(marker, Process.myPid())
                        Thread.sleep(MARKER_BLOCK_MS)
                        throw IllegalStateException(
                            "The state crash writer was not killed by the test.",
                        )
                    }
                },
            )
        } finally {
            runCatching { database?.close() }
            database = null
        }
    }

    private fun openDatabase(
        directory: File,
        aesKey: SecretKey,
        hashKey: SecretKey,
    ): EncryptedStateDatabase = EncryptedStateDatabase(
        context = this,
        directory = directory,
        keyProvider = { aesKey },
        hashKeyProvider = { hashKey },
        // Debug-only crash test: the throwaway HMAC key doubles as the blind
        // index key. Production uses a separate Keystore alias.
        blindIndexKeyProvider = { hashKey },
    )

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

    private fun writeMarker(marker: File, pid: Int) {
        marker.parentFile?.mkdirs()
        val temporary = File(marker.parentFile, marker.name + ".tmp")
        FileOutputStream(temporary).use { output ->
            output.write("$pid\n".toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        if (!temporary.renameTo(marker)) {
            temporary.copyTo(marker, overwrite = true)
            temporary.delete()
        }
    }

    private fun decodeKey(encoded: String?, algorithm: String): SecretKey? {
        if (encoded == null) return null
        return SecretKeySpec(Base64.decode(encoded, Base64.NO_WRAP), algorithm)
    }

    companion object {
        const val EXTRA_DIRECTORY = "com.syna.app.extra.STATE_CRASH_DIRECTORY"
        const val EXTRA_AES_KEY_BASE64 = "com.syna.app.extra.STATE_CRASH_AES_KEY"
        const val EXTRA_HASH_KEY_BASE64 = "com.syna.app.extra.STATE_CRASH_HASH_KEY"
        const val EXTRA_MARKER_PATH = "com.syna.app.extra.STATE_CRASH_MARKER"

        private const val FIRST_SERVER_ID = "11111111111111111111111111111111"
        private const val SECOND_SERVER_ID = "22222222222222222222222222222222"
        private const val PEER_ID = "abcdefabcdefabcdefabcdefabcdefab"
        private const val AES_ALGORITHM = "AES"
        private const val MESSAGE_HASH_ALGORITHM = "HmacSHA256"
        private const val MARKER_BLOCK_MS = 120_000L
    }
}
