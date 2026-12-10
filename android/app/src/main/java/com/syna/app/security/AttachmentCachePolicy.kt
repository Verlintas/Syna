package com.syna.app.security

import java.io.File
import java.io.RandomAccessFile

/**
 * Encrypted attachment cache lifecycle helpers (CLI-08).
 *
 * Decrypted attachments are materialized under `cache/syna-open` only while the
 * UI opens them, and download partials live under `cache/syna-download`. Those
 * files are app-private by Android's sandbox and excluded from backup
 * (`allowBackup=false` plus `data_extraction_rules.xml`). This object adds three
 * things the directory layout alone cannot guarantee:
 *
 * - a short, bounded plaintext lifetime ([OPEN_CACHE_MAX_AGE_MS]),
 * - best-effort overwrite before delete ([erase]),
 * - a startup sweep that also removes files no message references any more.
 *
 * Secure deletion on flash is never absolute: the wear-levelling controller may
 * keep an old block. Overwriting makes recovery materially harder without
 * claiming physical erasure.
 */
object AttachmentCachePolicy {
    /** Plaintext open-copies are deleted after one hour. */
    const val OPEN_CACHE_MAX_AGE_MS = 60L * 60 * 1000

    /** Encrypted download partials may resume for a day. */
    const val DOWNLOAD_PARTIAL_MAX_AGE_MS = 24L * 60 * 60 * 1000

    /** Files eligible for the startup sweep. */
    fun isStaleOpenCopy(
        modifiedMs: Long,
        nowMs: Long,
        maxAgeMs: Long = OPEN_CACHE_MAX_AGE_MS,
    ): Boolean = nowMs - modifiedMs > maxAgeMs

    /** True when a file name could be a materialized plaintext copy. */
    fun isOpenCopyName(name: String): Boolean =
        !name.endsWith(".tmp") && name.isNotBlank()

    /** True when a directory entry is an encrypted download partial. */
    fun isDownloadPartialName(name: String): Boolean = name.endsWith(".ct")

    /** A plaintext cache file must never be readable by other apps. */
    fun isWorldAccessible(file: File): Boolean = runCatching {
        val permissions = java.nio.file.Files.getPosixFilePermissions(file.toPath())
        permissions.any {
            it.name in setOf("OTHERS_READ", "OTHERS_WRITE", "OTHERS_EXECUTE")
        }
    }.getOrDefault(false)

    /**
     * Best-effort erase: overwrite the file with zeros in one pass, flush, then
     * delete. Returns whether the file is gone afterwards. Never throws.
     */
    fun erase(file: File): Boolean {
        if (!file.isFile) return !file.exists()
        return runCatching {
            val length = file.length()
            if (length > 0) {
                RandomAccessFile(file, "rws").use { handle ->
                    val zeros = ByteArray(64 * 1024)
                    var written = 0L
                    while (written < length) {
                        val take = minOf(zeros.size.toLong(), length - written).toInt()
                        handle.write(zeros, 0, take)
                        written += take
                    }
                    handle.fd.sync()
                }
            }
            file.delete()
        }.getOrDefault(false) || !file.exists()
    }

    /** Erases every regular file under [directory] (one level), best effort. */
    fun eraseDirectory(directory: File): Int {
        var erased = 0
        directory.listFiles()?.forEach { entry ->
            if (entry.isFile && erase(entry)) erased += 1
        }
        return erased
    }
}
