package com.syna.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Encrypts the complete client state at rest with an Android Keystore key.
 *
 * State lives in a SQLite database of AES-GCM rows: one meta row for the flat
 * fields, one row per server, and one row per message. Message ids, peer ids,
 * timestamps, direction, kind, and expiry are plaintext index metadata; the
 * [ChatMessage] JSON is encrypted. A separate non-exportable HMAC key
 * authenticates the clear index (`payload_hash`), so a database reader cannot
 * recompute it from guessed plaintext. Neither key leaves the device. There is
 * no user backup or recovery path by design. Losing the Keystore key loses the
 * identity, which is the same as reinstalling Syna.
 *
 * A legacy `state.bin`/`state.bin.prev` pair is migrated on first launch. The
 * old primary file is renamed to `state.bin.migrated` and the previous file is
 * retained; once the database migration marker is set, neither is read again.
 */
class SecureStateStore(context: Context) {
    private val directory = File(context.filesDir, "secure")
    private val file = File(directory, "state.bin")
    private val previousFile = File(directory, "state.bin.prev")
    private val migratedFile = File(directory, "state.bin.migrated")
    private val temporaryFile = File(directory, "state.bin.tmp")
    private val database = EncryptedStateDatabase(
        context = context.applicationContext,
        directory = directory,
        keyProvider = { stateKey() },
        hashKeyProvider = { messageHashKey() },
    )
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    @Synchronized
    fun exists(): Boolean = database.exists() || file.exists() || previousFile.exists()

    @Synchronized
    fun load(): PersistedState? {
        val databaseExisted = database.exists()
        val legacyFileExists = file.exists() || previousFile.exists()
        if (!databaseExisted && !legacyFileExists) return null

        val migrationComplete = if (databaseExisted) {
            try {
                // Marker-only read: this must not run the message split or hash
                // rehash before the backend choice is made.
                database.migrationComplete()
            } catch (failure: StateMigrationException) {
                throw failure
            } catch (failure: Exception) {
                // A damaged marker must not hide an otherwise readable live
                // row or last-good snapshot.
                return loadDatabaseState()
            }
        } else {
            false
        }
        val databaseHasCommittedState = if (databaseExisted) {
            try {
                database.hasCommittedState()
            } catch (failure: StateMigrationException) {
                throw failure
            } catch (failure: Exception) {
                // Keep the database authoritative on an I/O error instead of
                // letting legacy adoption overwrite a newer state.
                true
            }
        } else {
            false
        }
        return when (
            decideStateStorageStart(
                databaseExists = databaseExisted,
                migrationComplete = migrationComplete,
                legacyFileExists = legacyFileExists,
                databaseHasCommittedState = databaseHasCommittedState,
            )
        ) {
            StateStorageStart.MIGRATE_LEGACY -> migrateLegacyState()
            StateStorageStart.DATABASE -> loadDatabaseState()
            StateStorageStart.EMPTY -> null
        }
    }

    @Synchronized
    fun save(state: PersistedState) {
        try {
            directory.mkdirs()
            val databaseExisted = database.exists()
            val legacyFileExists = file.exists() || previousFile.exists()
            if (databaseExisted) {
                // Only adopt the legacy file when the database is empty. A
                // database that already holds committed state is newer, even
                // if its migration marker was never set.
                if (!database.hasCommittedState() &&
                    !database.migrationComplete() &&
                    legacyFileExists
                ) {
                    migrateLegacyState()
                }
            } else if (legacyFileExists) {
                migrateLegacyState()
            }
            database.save(state, markMigrationComplete = true)
        } catch (error: Exception) {
            throw SecureStoreException("Could not save the encrypted Syna state.", error)
        }
    }

    @Synchronized
    fun wipe() {
        database.deleteFiles()
        file.delete()
        previousFile.delete()
        temporaryFile.delete()
        migratedFile.delete()
        if (database.hasFiles() ||
            file.exists() ||
            previousFile.exists() ||
            temporaryFile.exists() ||
            migratedFile.exists()
        ) {
            throw SecureStoreException(
                "The encrypted Syna state file could not be deleted. Close other Syna processes and retry.",
            )
        }
        keyStore.deleteEntry(KEY_ALIAS)
        if (keyStore.containsAlias(KEY_ALIAS_MESSAGE_HASH)) {
            keyStore.deleteEntry(KEY_ALIAS_MESSAGE_HASH)
        }
    }

    @VisibleForTesting
    fun stateFile(): File = file

    @VisibleForTesting
    fun databaseFile(): File = database.databaseFile()

    private fun loadDatabaseState(): PersistedState? {
        // A batched save that did not reach its final marker may have committed
        // some per-server transactions. The snapshot tables still hold the last
        // fully committed state, so restore them before reading live rows.
        if (database.saveInProgress()) {
            val recovered = runCatching { database.loadSnapshotAndPromote() }
            recovered.getOrNull()?.let { return it }
            val failure = recovered.exceptionOrNull()
            if (failure is StateMigrationException) throw failure
            throw SecureStoreException(
                "A previous Syna save did not finish and the last-good state could not be restored.",
                failure,
            )
        }
        val primary = runCatching { database.loadCurrent() }
        primary.getOrNull()?.let { return it }
        val failure = primary.exceptionOrNull() ?: return null
        // A state written by a newer build must never be silently downgraded
        // to an older snapshot; only I/O, decryption, or corruption failures
        // may fall back.
        if (failure is StateMigrationException) throw failure
        val recovered = runCatching { database.loadSnapshotAndPromote() }
        recovered.getOrNull()?.let { return it }
        recovered.exceptionOrNull()?.let { recoveryFailure ->
            if (recoveryFailure is StateMigrationException) throw recoveryFailure
        }
        throw if (failure is SecureStoreException) {
            failure
        } else {
            SecureStoreException(
                "The local encryption key could not open this Syna state. The state was not reset.",
                failure,
            )
        }
    }

    private fun migrateLegacyState(): PersistedState? {
        val legacy = loadLegacyState()
        if (legacy == null) {
            try {
                database.markMigrationComplete()
            } catch (failure: Exception) {
                throw SecureStoreException("Could not migrate the encrypted Syna state.", failure)
            }
            return loadDatabaseState()
        }
        try {
            database.save(legacy, markMigrationComplete = true)
        } catch (failure: Exception) {
            throw if (failure is StateMigrationException) {
                failure
            } else {
                SecureStoreException("Could not migrate the encrypted Syna state.", failure)
            }
        }
        archiveLegacyFiles()
        return loadDatabaseState() ?: legacy
    }

    /**
     * Reads the old single-file state with the previous fallback rules. This
     * is only called while the database migration marker is unset.
     */
    private fun loadLegacyState(): PersistedState? {
        if (!file.exists() && !previousFile.exists()) return null
        val primary = runCatching { loadFile(file) }
        primary.getOrNull()?.let { return it }
        primary.exceptionOrNull()?.let { failure ->
            if (failure is StateMigrationException) throw failure
        }
        if (previousFile.exists()) {
            val recovered = runCatching { loadFile(previousFile) }.getOrNull()
            if (recovered != null) return recovered
        }
        val failure = primary.exceptionOrNull()
        throw if (failure is SecureStoreException || failure is StateMigrationException) {
            failure
        } else {
            SecureStoreException(
                "The local encryption key could not open this Syna state. The state was not reset.",
                failure,
            )
        }
    }

    /**
     * Keeps the old encrypted files as evidence for recovery. The previous
     * file is deliberately not renamed or deleted; `state.bin` becomes
     * `state.bin.migrated` once the database transaction has committed.
     */
    private fun archiveLegacyFiles() {
        temporaryFile.delete()
        if (!file.exists()) return
        runCatching {
            if (migratedFile.exists()) migratedFile.delete()
            if (!file.renameTo(migratedFile)) {
                Files.move(
                    file.toPath(),
                    migratedFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }
    }

    private fun loadFile(target: File): PersistedState {
        val payload = target.readBytes()
        if (payload.size < HEADER_LEN + NONCE_LEN + TAG_BITS / 8) {
            throw SecureStoreException("The encrypted state file is truncated.")
        }
        val buffer = ByteBuffer.wrap(payload)
        val magic = ByteArray(MAGIC.size).also { buffer.get(it) }
        if (!magic.contentEquals(MAGIC)) {
            throw SecureStoreException("The encrypted state file has an unknown format.")
        }
        val version = buffer.get().toInt() and 0xff
        if (version != FORMAT_VERSION) {
            throw SecureStoreException("Unsupported state format version $version.")
        }
        val nonce = ByteArray(NONCE_LEN).also { buffer.get(it) }
        val ciphertext = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, stateKey(), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(HEADER_LEN.let { payload.copyOfRange(0, it) })
        val plaintext = cipher.doFinal(ciphertext)
        var json = plaintext.toString(Charsets.UTF_8)
        try {
            val migrated = migratePersistedStateJson(json, jsonCodec)
            return jsonCodec.decodeFromString(PersistedState.serializer(), migrated)
        } finally {
            json = ""
            plaintext.fill(0)
        }
    }

    private fun stateKey(): SecretKey {
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    /**
     * Separate non-exportable HMAC key for message-row `payload_hash`.
     * Android Keystore keys cannot be exported, so HKDF over the AES key is not
     * available on device; a dedicated key with the documented
     * `Syna/state/message-hash/v1` domain inside the MAC input provides the
     * same key separation.
     */
    private fun messageHashKey(): SecretKey {
        val existing = keyStore.getKey(KEY_ALIAS_MESSAGE_HASH, null)
        if (existing is SecretKey) return existing
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            ANDROID_KEYSTORE,
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS_MESSAGE_HASH,
                KeyProperties.PURPOSE_SIGN,
            )
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "syna-state-v1"
        const val KEY_ALIAS_MESSAGE_HASH = "syna-state-message-hash-v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val NONCE_LEN = 12
        val MAGIC = byteArrayOf('S'.code.toByte(), 'Y'.code.toByte(), 'N'.code.toByte(), 'A'.code.toByte())
        const val FORMAT_VERSION = 1
        const val HEADER_LEN = 5
        val jsonCodec = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
