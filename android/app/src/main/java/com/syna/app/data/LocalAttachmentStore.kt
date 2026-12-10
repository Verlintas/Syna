package com.syna.app.data

import android.content.Context
import com.syna.app.security.AttachmentCachePolicy
import com.syna.app.security.KeySecurityLevel
import com.syna.app.security.KeystoreKeys
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class LocalAttachmentException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Pure AES-GCM format helpers for local attachment files.
 *
 * Kept separate from [LocalAttachmentStore] so the wire format can be tested
 * on the JVM with an ordinary AES key. On Android the store supplies a
 * non-exportable Keystore key instead.
 *
 * Layout: `[8-byte magic][1-byte version][12-byte nonce][ciphertext + 16-byte tag]`
 */
internal object LocalAttachmentCrypto {
    const val HEADER_LEN = 9
    const val NONCE_LEN = 12
    const val TAG_LEN = 16
    const val FORMAT_VERSION = 1

    val MAGIC = byteArrayOf(
        'S'.code.toByte(),
        'Y'.code.toByte(),
        'N'.code.toByte(),
        'A'.code.toByte(),
        'A'.code.toByte(),
        'T'.code.toByte(),
        'T'.code.toByte(),
        '1'.code.toByte(),
    )

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = TAG_LEN * 8

    fun encrypt(
        key: SecretKey,
        blobId: String,
        plaintext: ByteArray,
        nonce: ByteArray? = null,
    ): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        if (nonce == null) {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } else {
            require(nonce.size == NONCE_LEN) { "The attachment nonce must be $NONCE_LEN bytes." }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        }
        val iv = cipher.iv
        if (iv.size != NONCE_LEN) {
            throw LocalAttachmentException("The cipher produced an unexpected nonce length.")
        }
        val header = header()
        cipher.updateAAD(aad(blobId, header))
        val ciphertext = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(HEADER_LEN + NONCE_LEN + ciphertext.size)
            .put(header)
            .put(iv)
            .put(ciphertext)
            .array()
    }

    fun decrypt(key: SecretKey, blobId: String, payload: ByteArray): ByteArray {
        if (payload.size < HEADER_LEN + NONCE_LEN + TAG_LEN) {
            throw LocalAttachmentException("The encrypted attachment is truncated.")
        }
        val header = payload.copyOfRange(0, HEADER_LEN)
        if (!header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw LocalAttachmentException("The encrypted attachment has an unknown format.")
        }
        val version = header[MAGIC.size].toInt() and 0xff
        if (version != FORMAT_VERSION) {
            throw LocalAttachmentException("Unsupported attachment format version $version.")
        }
        val nonce = payload.copyOfRange(HEADER_LEN, HEADER_LEN + NONCE_LEN)
        val ciphertext = payload.copyOfRange(HEADER_LEN + NONCE_LEN, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad(blobId, header))
        return try {
            cipher.doFinal(ciphertext)
        } catch (error: AEADBadTagException) {
            throw LocalAttachmentException(
                "The encrypted attachment failed authentication.",
                error,
            )
        } catch (error: GeneralSecurityException) {
            throw LocalAttachmentException("The attachment could not be decrypted.", error)
        }
    }

    private fun header(): ByteArray = ByteBuffer.allocate(HEADER_LEN)
        .put(MAGIC)
        .put(FORMAT_VERSION.toByte())
        .array()

    private fun aad(blobId: String, header: ByteArray): ByteArray {
        val id = blobId.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(header.size + 4 + id.size)
            .put(header)
            .putInt(id.size)
            .put(id)
            .array()
    }
}

/**
 * Streaming local attachment format.
 *
 * V1 encrypted one in-memory blob and is kept only to read existing copies.
 * V2 seals independent 256 KiB chunks so [LocalAttachmentStore] can encrypt
 * and decrypt without holding the whole attachment. Layout:
 * `[8-byte magic][1-byte version=2][u64be plaintext size][12-byte file nonce]`
 * followed by chunks of `[12-byte AES-GCM nonce][ciphertext + 16-byte tag]`.
 * The per-chunk nonce is stored because Android Keystore requires it to
 * generate the encryption IV; the header nonce only binds the file AAD.
 */
internal object LocalAttachmentStreamCrypto {
    const val VERSION = 2
    const val CHUNK_BYTES = 256 * 1024
    const val TAG_LEN = 16
    const val NONCE_LEN = 12
    const val MAX_PLAINTEXT_BYTES = 100L * 1024 * 1024
    const val HEADER_LEN = 8 + 1 + 8

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = TAG_LEN * 8

    data class EncryptedChunk(
        val nonce: ByteArray,
        val ciphertext: ByteArray,
    )

    fun header(plaintextSize: Long, nonce: ByteArray): ByteArray {
        require(plaintextSize in 0..MAX_PLAINTEXT_BYTES) {
            "The attachment is too large to store locally."
        }
        require(nonce.size == NONCE_LEN) { "The attachment nonce must be $NONCE_LEN bytes." }
        return ByteBuffer.allocate(HEADER_LEN + NONCE_LEN)
            .put(LocalAttachmentCrypto.MAGIC)
            .put(VERSION.toByte())
            .putLong(plaintextSize)
            .put(nonce)
            .array()
    }

    fun plaintextSize(headerAndNonce: ByteArray): Long {
        require(headerAndNonce.size >= HEADER_LEN + NONCE_LEN) {
            "The encrypted attachment is truncated."
        }
        require(
            headerAndNonce.copyOfRange(0, LocalAttachmentCrypto.MAGIC.size)
                .contentEquals(LocalAttachmentCrypto.MAGIC),
        ) { "The encrypted attachment has an unknown format." }
        val version = headerAndNonce[LocalAttachmentCrypto.MAGIC.size].toInt() and 0xff
        require(version == VERSION) { "Unsupported attachment format version $version." }
        val size = ByteBuffer.wrap(headerAndNonce, 9, 8).long
        require(size in 0..MAX_PLAINTEXT_BYTES) {
            "The encrypted attachment has an invalid size."
        }
        return size
    }

    fun chunkPlaintextLength(index: Long, plaintextSize: Long): Int {
        val start = index * CHUNK_BYTES
        require(index >= 0 && start < plaintextSize) { "Invalid attachment chunk index." }
        return minOf(CHUNK_BYTES.toLong(), plaintextSize - start).toInt()
    }

    fun ciphertextSize(plaintextSize: Long): Long =
        plaintextSize + chunkCount(plaintextSize) * (TAG_LEN + NONCE_LEN)

    fun chunkCount(plaintextSize: Long): Long =
        if (plaintextSize == 0L) 0L else (plaintextSize + CHUNK_BYTES - 1) / CHUNK_BYTES

    fun aad(blobId: String, header: ByteArray, index: Long): ByteArray {
        val id = blobId.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(header.size + 4 + id.size + 8)
            .put(header)
            .putInt(id.size)
            .put(id)
            .putLong(index)
            .array()
    }

    /**
     * Seals one chunk. Pass [nonce] only from tests; production leaves it null
     * so Android Keystore generates the stored IV.
     */
    fun encryptChunk(
        key: SecretKey,
        blobId: String,
        header: ByteArray,
        index: Long,
        plaintext: ByteArray,
        offset: Int,
        length: Int,
        nonce: ByteArray? = null,
    ): EncryptedChunk {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        if (nonce == null) {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } else {
            require(nonce.size == NONCE_LEN) {
                "The attachment nonce must be $NONCE_LEN bytes."
            }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        }
        val iv = cipher.iv
        if (iv.size != NONCE_LEN) {
            throw LocalAttachmentException("The cipher produced an unexpected nonce length.")
        }
        cipher.updateAAD(aad(blobId, header, index))
        return EncryptedChunk(iv, cipher.doFinal(plaintext, offset, length))
    }

    fun decryptChunk(
        key: SecretKey,
        blobId: String,
        header: ByteArray,
        index: Long,
        nonce: ByteArray,
        ciphertext: ByteArray,
        offset: Int,
        length: Int,
    ): ByteArray {
        require(nonce.size == NONCE_LEN) { "The attachment nonce must be $NONCE_LEN bytes." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad(blobId, header, index))
        return try {
            cipher.doFinal(ciphertext, offset, length)
        } catch (error: AEADBadTagException) {
            throw LocalAttachmentException(
                "The encrypted attachment failed authentication.",
                error,
            )
        } catch (error: GeneralSecurityException) {
            throw LocalAttachmentException("The attachment could not be decrypted.", error)
        }
    }
}

/**
 * Encrypts local attachment bytes at rest and materializes plaintext copies
 * into the cache only while the UI needs to open them.
 *
 * The encryption key lives in the Android Keystore under an alias separate
 * from the one used by [SecureStateStore]. It is non-exportable; deleting the
 * app or calling [wipe] makes the local attachment files unrecoverable.
 */
class LocalAttachmentStore internal constructor(
    private val attachmentsDirectory: File,
    private val openDirectory: File,
    private val keystoreContext: Context? = null,
) {
    constructor(context: Context) : this(
        File(context.applicationContext.filesDir, "attachments"),
        File(context.applicationContext.cacheDir, "syna-open"),
        context.applicationContext,
    )

    private val keyStore by lazy {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }
    @Volatile
    private var cachedKey: SecretKey? = null

    /**
     * Server whose namespace blank-server UI calls resolve against. Repository
     * code always passes an explicit server id; this only keeps legacy UI
     * call sites from searching another server's blobs for the same blob id.
     */
    @Volatile
    private var activeServerId: String = ""

    private val downloadDirectory = File(openDirectory.parentFile ?: openDirectory, "syna-download")

    init {
        // Plaintext copies left by a killed process: overwrite then delete
        // every entry at startup. A live UI re-materializes on demand, and the
        // download partials (already ciphertext) live in another directory.
        // Tests that only exercise path handling pass no Context and are not
        // wiped here.
        if (keystoreContext != null && openDirectory.isDirectory) {
            AttachmentCachePolicy.eraseDirectory(openDirectory)
        }
    }

    /** Marks the server whose namespaced blobs blank-server UI calls resolve. */
    fun setActiveServer(serverId: String) {
        activeServerId = safeServerIdOrNull(serverId).orEmpty()
    }

    /**
     * Encrypts [plaintext] into `attachments/<serverId>/<blobId>.enc` and
     * returns the encrypted file path. The path is stored in
     * `MessageAttachment.localPath` for state compatibility; UI readers resolve
     * by blob id instead. An empty [serverId] uses the active server.
     */
    fun put(blobId: String, plaintext: ByteArray, serverId: String = ""): String {
        val writer = beginPut(blobId, plaintext.size.toLong(), serverId)
        return try {
            writer.write(plaintext)
            writer.commit()
        } finally {
            writer.close()
        }
    }

    /**
     * Starts a streaming encrypted-at-rest write. The caller may write any
     * number of byte slices; only the final short chunk is buffered.
     *
     * Nothing is visible at `attachments/<serverId>/<blobId>.enc` until
     * [commit] renames the temporary file atomically. [close] without a commit
     * removes it. An existing completed blob is never overwritten unless
     * [replaceExisting] is true; callers must first prove no other attachment
     * still references it.
     */
    fun beginPut(
        blobId: String,
        plaintextSize: Long,
        serverId: String = "",
        replaceExisting: Boolean = false,
    ): AttachmentWriter {
        val safeId = requireSafeBlobId(blobId)
        require(plaintextSize in 0..LocalAttachmentStreamCrypto.MAX_PLAINTEXT_BYTES) {
            "The attachment is too large to store locally."
        }
        val target = encryptedFile(effectiveServerId(serverId), safeId)
        if (target.exists() && !replaceExisting) {
            throw LocalAttachmentException(
                "An attachment with this blob id already exists on this server.",
            )
        }
        target.parentFile?.mkdirs()
        val temporary = File(
            target.parentFile,
            "${target.name}.${UUID.randomUUID()}.tmp",
        )
        return AttachmentWriter(safeId, plaintextSize, target, temporary)
    }

    /** Streams a plaintext file into the local encrypted store. */
    fun putFromFile(
        blobId: String,
        plaintext: File,
        plaintextSize: Long,
        serverId: String = "",
    ) {
        require(plaintext.isFile && plaintext.length() == plaintextSize) {
            "The attachment changed while it was being saved."
        }
        val writer = beginPut(blobId, plaintextSize, serverId)
        try {
            FileInputStream(plaintext).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    writer.write(buffer, 0, read)
                }
                buffer.fill(0)
            }
            writer.commit()
        } finally {
            writer.close()
        }
    }

    /** Encrypted staging file for an in-progress relay upload on [serverId]. */
    fun uploadStagingFile(uploadId: String, serverId: String = ""): File {
        val safeId = requireSafeBlobId(uploadId)
        val directory = serverDirectory(effectiveServerId(serverId))
        directory.mkdirs()
        return File(directory, ".upload-$safeId.ct")
    }

    fun deleteUploadStaging(uploadId: String, serverId: String = "") {
        val safeId = safeBlobIdOrNull(uploadId) ?: return
        val effectiveServerId = effectiveServerId(serverId)
        runCatching {
            File(serverDirectory(effectiveServerId), ".upload-$safeId.ct").delete()
        }
        // Pre-namespace staging files lived directly under attachments/.
        if (effectiveServerId.isNotBlank()) {
            runCatching { File(attachmentsDirectory, ".upload-$safeId.ct").delete() }
        }
    }

    /**
     * Ciphertext partial used while downloading a relay blob. It lives in the
     * cache because the relay copy is already encrypted; no plaintext is kept
     * outside `cache/syna-open`. The server directory keeps a same blob id on
     * two relays from resuming into each other's ciphertext.
     */
    fun downloadPartialFile(blobId: String, serverId: String = ""): File {
        val safeId = requireSafeBlobId(blobId)
        val effectiveServerId = effectiveServerId(serverId)
        val directory = if (effectiveServerId.isBlank()) {
            downloadDirectory
        } else {
            File(downloadDirectory, requireSafeServerId(effectiveServerId))
        }
        directory.mkdirs()
        return File(directory, "$safeId.ct")
    }

    fun discardDownloadPartial(blobId: String, serverId: String = "") {
        val safeId = safeBlobIdOrNull(blobId) ?: return
        val effectiveServerId = effectiveServerId(serverId)
        val file = if (effectiveServerId.isBlank()) {
            File(downloadDirectory, "$safeId.ct")
        } else {
            File(File(downloadDirectory, requireSafeServerId(effectiveServerId)), "$safeId.ct")
        }
        runCatching { file.delete() }
    }

    /** Namespaced encrypted path used by tests and migration diagnostics. */
    internal fun encryptedPath(serverId: String, blobId: String): File =
        encryptedFile(effectiveServerId(serverId), requireSafeBlobId(blobId))

    fun has(blobId: String, serverId: String = ""): Boolean {
        val safeId = safeBlobIdOrNull(blobId) ?: return false
        val effectiveServerId = effectiveServerId(serverId)
        if (effectiveServerId.isNotBlank()) {
            if (encryptedFile(effectiveServerId, safeId).isUsableEncryptedFile()) return true
            // Legacy root copies are migrated into the active namespace on the
            // first materialization, but they still count as present.
            return if (serverId.isBlank()) {
                legacyEncryptedFile(safeId).isUsableEncryptedFile() ||
                    legacyFile(safeId).isFile
            } else {
                false
            }
        }
        // No active server known yet (legacy callers/tests): any namespace.
        if (legacyEncryptedFile(safeId).isUsableEncryptedFile() || legacyFile(safeId).isFile) {
            return true
        }
        return serverDirectories().any { encryptedFile(it.name, safeId).isUsableEncryptedFile() }
    }

    fun delete(blobId: String, serverId: String = "") {
        val safeId = safeBlobIdOrNull(blobId) ?: return
        val effectiveServerId = effectiveServerId(serverId)
        if (effectiveServerId.isBlank()) {
            runCatching { legacyEncryptedFile(safeId).delete() }
            runCatching { legacyFile(safeId).delete() }
            serverDirectories().forEach { directory ->
                runCatching { File(directory, "$safeId.enc").delete() }
                deleteTemporaryFiles(directory, safeId)
            }
        } else {
            runCatching { encryptedFile(effectiveServerId, safeId).delete() }
            deleteTemporaryFiles(serverDirectory(effectiveServerId), safeId)
            runCatching { legacyFile(safeId).delete() }
        }
        deleteOpenCopy(safeId)
    }
    /** Removes every local blob, staging file, and plaintext open copy for one server. */
    fun wipeServer(serverId: String) {
        val safeId = safeServerIdOrNull(serverId) ?: return
        val directory = File(attachmentsDirectory, safeId)
        directory.listFiles()?.forEach { file ->
            if (file.name.endsWith(".enc")) {
                deleteOpenCopy(file.name.removeSuffix(".enc"))
            }
        }
        runCatching { directory.deleteRecursively() }
        runCatching { File(downloadDirectory, safeId).deleteRecursively() }
    }

    /**
     * Decrypts into `cache/syna-open/<blobId>` and atomically replaces any
     * previous cache copy. This compatibility overload resolves the active
     * server; callers that know the message server should use the explicit
     * [materialize] overload below.
     *
     * Returns null when the encrypted file is missing or fails authentication,
     * so the UI can fall back to its download state.
     */
    fun materialize(blobId: String): File? = materialize(blobId, activeServerId)

    /**
     * Explicit-server materialization. Only [serverIdHex]'s namespace (plus a
     * pre-namespace root copy during migration) can satisfy the request, so a
     * same blob id on another server is never decrypted as this attachment.
     */
    fun materialize(blobId: String, serverIdHex: String): File? {
        val safeId = safeBlobIdOrNull(blobId) ?: return null
        val effectiveServerId = effectiveServerId(serverIdHex)
        if (!ensureEncrypted(safeId, effectiveServerId)) return null
        val encrypted = findEncryptedFile(safeId, effectiveServerId) ?: return null
        return try {
            openDirectory.mkdirs()
            val temporary = File(openDirectory, "$safeId.${UUID.randomUUID()}.tmp")
            try {
                if (isStreamingFormat(encrypted)) {
                    decryptStreaming(safeId, encrypted, temporary)
                } else {
                    decryptLegacy(safeId, encrypted, temporary)
                }
                moveAtomically(temporary, openFile(safeId))
                openFile(safeId)
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decryptStreaming(safeId: String, source: File, target: File) {
        FileInputStream(source).use { input ->
            val headerAndNonce = ByteArray(
                LocalAttachmentStreamCrypto.HEADER_LEN +
                    LocalAttachmentStreamCrypto.NONCE_LEN,
            )
            readFully(input, headerAndNonce)
            val plaintextSize = LocalAttachmentStreamCrypto.plaintextSize(headerAndNonce)
            val header = headerAndNonce
            FileOutputStream(target).use { output ->
                val remaining = LocalAttachmentStreamCrypto.chunkCount(plaintextSize)
                var chunkIndex = 0L
                while (chunkIndex < remaining) {
                    val plainLength = LocalAttachmentStreamCrypto.chunkPlaintextLength(
                        chunkIndex,
                        plaintextSize,
                    )
                    val nonce = ByteArray(LocalAttachmentStreamCrypto.NONCE_LEN)
                    readFully(input, nonce)
                    val ciphertext = ByteArray(
                        plainLength + LocalAttachmentStreamCrypto.TAG_LEN,
                    )
                    readFully(input, ciphertext)
                    val plaintext = LocalAttachmentStreamCrypto.decryptChunk(
                        attachmentKey(),
                        safeId,
                        header,
                        chunkIndex,
                        nonce,
                        ciphertext,
                        0,
                        ciphertext.size,
                    )
                    try {
                        output.write(plaintext)
                    } finally {
                        plaintext.fill(0)
                    }
                    chunkIndex += 1
                }
                if (input.read() != -1) {
                    throw LocalAttachmentException(
                        "The encrypted attachment has trailing data.",
                    )
                }
                output.flush()
                output.fd.sync()
            }
        }
    }

    private fun decryptLegacy(safeId: String, source: File, target: File) {
        val payload = runCatching { source.readBytes() }.getOrNull()
            ?: throw LocalAttachmentException("The encrypted attachment could not be read.")
        val plaintext = try {
            LocalAttachmentCrypto.decrypt(attachmentKey(), safeId, payload)
        } finally {
            payload.fill(0)
        }
        try {
            FileOutputStream(target).use { output ->
                output.write(plaintext)
                output.flush()
                output.fd.sync()
            }
        } finally {
            plaintext.fill(0)
        }
    }

    private fun isStreamingFormat(file: File): Boolean {
        if (file.length() < LocalAttachmentStreamCrypto.HEADER_LEN) return false
        FileInputStream(file).use { input ->
            val prefix = ByteArray(LocalAttachmentCrypto.MAGIC.size + 1)
            if (input.read(prefix) != prefix.size) return false
            return prefix.copyOfRange(0, LocalAttachmentCrypto.MAGIC.size)
                .contentEquals(LocalAttachmentCrypto.MAGIC) &&
                (prefix[LocalAttachmentCrypto.MAGIC.size].toInt() and 0xff) ==
                LocalAttachmentStreamCrypto.VERSION
        }
    }

    /**
     * Migrates a pre-namespace encrypted or plaintext copy into [serverId]'s
     * directory without materializing a cache copy. Legacy root files are
     * removed only after the namespaced copy exists.
     */
    fun migrateLegacy(blobId: String, serverId: String = "") {
        val safeId = safeBlobIdOrNull(blobId) ?: return
        // Without a target server a legacy plaintext file cannot be assigned
        // safely; leave it for the per-server migration pass.
        val targetServerId = effectiveServerId(serverId)
        if (targetServerId.isBlank()) return
        val target = encryptedFile(targetServerId, safeId)
        if (target.isFile) {
            // A crash between the encrypted write and the legacy cleanup must
            // not leave plaintext behind.
            runCatching { legacyFile(safeId).delete() }
            runCatching { legacyEncryptedFile(safeId).delete() }
            return
        }
        val legacyEncrypted = legacyEncryptedFile(safeId)
        if (legacyEncrypted.isFile) {
            target.parentFile?.mkdirs()
            runCatching { moveAtomically(legacyEncrypted, target) }
                .onSuccess { runCatching { legacyFile(safeId).delete() } }
            if (target.isFile) return
        }
        ensureEncrypted(safeId, targetServerId)
    }

    /** Drops decrypted cache copies that have not been used recently. */
    fun pruneOpenCache(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = OPEN_CACHE_MAX_AGE_MS,
    ) {
        openDirectory.listFiles()?.forEach { entry ->
            if (entry.isFile && AttachmentCachePolicy.isStaleOpenCopy(
                    modifiedMs = entry.lastModified(),
                    nowMs = nowMs,
                    maxAgeMs = maxAgeMs,
                )
            ) {
                // Best-effort overwrite before delete; plaintext media is the
                // most sensitive thing in the cache.
                AttachmentCachePolicy.erase(entry)
            }
        }
        // Encrypted download partials survive the startup open-cache wipe so a
        // Range resume still works after a process restart. Partials are
        // namespaced by server, so descend one directory level.
        val downloadMaxAge = if (maxAgeMs < 0) DOWNLOAD_PARTIAL_MAX_AGE_MS else maxAgeMs
        fun pruneDownloadEntry(entry: File) {
            if (entry.isFile && nowMs - entry.lastModified() > downloadMaxAge) {
                runCatching { entry.delete() }
            }
        }
        downloadDirectory.listFiles()?.forEach { entry ->
            if (entry.isDirectory) {
                entry.listFiles()?.forEach(::pruneDownloadEntry)
            } else {
                pruneDownloadEntry(entry)
            }
        }
    }

    /**
     * Removes plaintext open-copies for blobs no message references any more
     * (for example a cache copy left after its message was deleted while the
     * process was killed). Encrypted attachments are not touched.
     */
    fun pruneUnreferencedOpenCopies(referencedBlobIds: Set<String>): Int {
        var removed = 0
        openDirectory.listFiles()?.forEach { entry ->
            if (!entry.isFile) return@forEach
            val blobId = entry.name.substringBefore('.')
            if (blobId !in referencedBlobIds) {
                if (AttachmentCachePolicy.erase(entry)) removed += 1
            }
        }
        return removed
    }

    /** Removes all encrypted attachments, legacy plaintext files, and the open cache. */
    fun wipe() {
        attachmentsDirectory.listFiles()?.forEach { entry ->
            runCatching {
                if (entry.isDirectory) entry.deleteRecursively() else entry.delete()
            }
        }
        runCatching { openDirectory.deleteRecursively() }
        runCatching { downloadDirectory.deleteRecursively() }
        synchronized(this) {
            cachedKey = null
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
        }
    }

    /**
     * Streaming encrypted-at-rest writer. One 256 KiB plaintext chunk is held
     * in memory; ciphertext is appended to a temporary file and renamed only
     * after [commit].
     */
    inner class AttachmentWriter internal constructor(
        private val safeId: String,
        private val plaintextSize: Long,
        private val target: File,
        private val temporary: File,
    ) : Closeable {
        private val key = attachmentKey()
        private val fileNonce = ByteArray(LocalAttachmentStreamCrypto.NONCE_LEN).also {
            SecureRandom().nextBytes(it)
        }
        private val header = LocalAttachmentStreamCrypto.header(plaintextSize, fileNonce)
        private val output = FileOutputStream(temporary)
        private val buffer = ByteArray(LocalAttachmentStreamCrypto.CHUNK_BYTES)
        private var buffered = 0
        private var chunkIndex = 0L
        private var written = 0L
        private var committed = false

        init {
            output.write(header)
        }

        @Synchronized
        fun write(data: ByteArray, offset: Int = 0, length: Int = data.size) {
            require(!committed) { "The attachment writer is already committed." }
            require(offset >= 0 && length >= 0 && offset + length <= data.size) {
                "Invalid attachment write range."
            }
            require(written + buffered + length <= plaintextSize) {
                "The attachment changed while it was being encrypted."
            }
            var position = offset
            var remaining = length
            while (remaining > 0) {
                val take = minOf(
                    LocalAttachmentStreamCrypto.CHUNK_BYTES - buffered,
                    remaining,
                )
                System.arraycopy(data, position, buffer, buffered, take)
                buffered += take
                position += take
                remaining -= take
                if (buffered == LocalAttachmentStreamCrypto.CHUNK_BYTES) {
                    flushChunk()
                }
            }
        }

        @Synchronized
        fun commit(): String {
            if (committed) return target.absolutePath
            check(written + buffered == plaintextSize) {
                "The attachment changed while it was being encrypted."
            }
            if (buffered > 0) flushChunk()
            output.flush()
            output.fd.sync()
            output.close()
            moveAtomically(temporary, target)
            committed = true
            buffer.fill(0)
            // A crash after the encrypted write but before the legacy cleanup
            // must not leave plaintext beside the encrypted copy.
            runCatching { legacyFile(safeId).delete() }
            // A re-put always supersedes any previously materialized plaintext.
            deleteOpenCopy(safeId)
            return target.absolutePath
        }

        @Synchronized
        fun abort() {
            if (committed) return
            runCatching { output.close() }
            runCatching { temporary.delete() }
            buffer.fill(0)
        }

        override fun close() {
            if (!committed) abort()
        }

        private fun flushChunk() {
            if (buffered == 0) return
            val chunk = LocalAttachmentStreamCrypto.encryptChunk(
                key,
                safeId,
                header,
                chunkIndex,
                buffer,
                0,
                buffered,
            )
            try {
                output.write(chunk.nonce)
                output.write(chunk.ciphertext)
            } finally {
                chunk.ciphertext.fill(0)
            }
            written += buffered
            buffered = 0
            chunkIndex += 1
            buffer.fill(0)
        }
    }

    private fun ensureEncrypted(safeId: String, serverId: String): Boolean {
        if (findEncryptedFile(safeId, serverId) != null) return true
        val legacy = legacyFile(safeId)
        if (!legacy.isFile || serverId.isBlank()) return false
        val bytes = runCatching { legacy.readBytes() }.getOrNull() ?: return false
        return try {
            put(safeId, bytes, serverId)
            runCatching { legacy.delete() }
            true
        } catch (_: Exception) {
            false
        } finally {
            bytes.fill(0)
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    /** Drops any plaintext open-copy for [blobId] from the cache. */
    private fun deleteOpenCopy(safeId: String) {
        runCatching { openFile(safeId).delete() }
        openDirectory.listFiles()?.forEach { file ->
            if (file.name.startsWith("$safeId.") && file.name.endsWith(".tmp")) {
                runCatching { file.delete() }
            }
        }
    }

    private fun effectiveServerId(serverId: String): String =
        serverId.ifBlank { activeServerId }

    private fun serverDirectory(serverId: String): File =
        if (serverId.isBlank()) {
            attachmentsDirectory
        } else {
            File(attachmentsDirectory, requireSafeServerId(serverId))
        }

    private fun serverDirectories(): List<File> =
        attachmentsDirectory.listFiles()?.filter { it.isDirectory }.orEmpty()

    private fun encryptedFile(serverId: String, safeId: String): File =
        File(serverDirectory(serverId), "$safeId.enc")

    /** Root-layout encrypted file written before per-server namespacing. */
    private fun legacyEncryptedFile(safeId: String): File =
        File(attachmentsDirectory, "$safeId.enc")

    private fun legacyFile(safeId: String): File = File(attachmentsDirectory, safeId)

    private fun findEncryptedFile(safeId: String, serverId: String): File? {
        if (serverId.isNotBlank()) {
            return encryptedFile(serverId, safeId).takeIf { it.isFile }
        }
        if (legacyEncryptedFile(safeId).isFile) return legacyEncryptedFile(safeId)
        return serverDirectories()
            .sortedBy { it.name }
            .asSequence()
            .map { File(it, "$safeId.enc") }
            .firstOrNull { it.isFile }
    }

    private fun deleteTemporaryFiles(directory: File, safeId: String) {
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith("$safeId.enc.") && file.name.endsWith(".tmp")) {
                runCatching { file.delete() }
            }
        }
    }

    private fun openFile(safeId: String): File = File(openDirectory, safeId)

    @Synchronized
    private fun attachmentKey(): SecretKey {
        cachedKey?.let { return it }
        val context = keystoreContext
            ?: throw LocalAttachmentException("The Android Keystore is unavailable.")
        return KeystoreKeys.aesGcmKey(context, KEY_ALIAS).also { cachedKey = it }
    }

    /** Hardware protection of the attachment key, or UNKNOWN when unreadable. */
    fun keySecurityLevel(): KeySecurityLevel = KeystoreKeys.securityLevelOf(KEY_ALIAS)

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "syna-attachment-v1"
        private const val OPEN_CACHE_MAX_AGE_MS = AttachmentCachePolicy.OPEN_CACHE_MAX_AGE_MS
        private const val DOWNLOAD_PARTIAL_MAX_AGE_MS =
            AttachmentCachePolicy.DOWNLOAD_PARTIAL_MAX_AGE_MS

        @Volatile
        private var shared: LocalAttachmentStore? = null

        fun forContext(context: Context): LocalAttachmentStore =
            shared ?: synchronized(this) {
                shared ?: LocalAttachmentStore(context.applicationContext).also { shared = it }
            }

        private fun safeBlobIdOrNull(blobId: String): String? =
            blobId.takeIf { it.matches(SAFE_BLOB_ID) }

        private fun requireSafeBlobId(blobId: String): String =
            safeBlobIdOrNull(blobId)
                ?: throw IllegalArgumentException("Invalid attachment blob id.")

        private fun safeServerIdOrNull(serverId: String): String? =
            serverId.takeIf { it.matches(SAFE_SERVER_ID) }

        private fun requireSafeServerId(serverId: String): String =
            safeServerIdOrNull(serverId)
                ?: throw IllegalArgumentException("Invalid attachment server id.")

        private val SAFE_BLOB_ID = Regex("^[A-Za-z0-9_-]{1,128}$")
        private val SAFE_SERVER_ID = Regex("^[A-Za-z0-9_-]{1,128}$")
    }
}

private fun File.isUsableEncryptedFile(): Boolean =
    isFile && length() >= LocalAttachmentStreamCrypto.HEADER_LEN +
        LocalAttachmentStreamCrypto.NONCE_LEN

private fun readFully(input: InputStream, destination: ByteArray) {
    var offset = 0
    while (offset < destination.size) {
        val read = input.read(destination, offset, destination.size - offset)
        if (read < 0) {
            throw LocalAttachmentException("The encrypted attachment is truncated.")
        }
        offset += read
    }
}
