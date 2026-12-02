package com.syna.app.ui

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlin.math.roundToLong

/** Bytes and regular-file count for one local directory tree. */
data class StorageSize(
    val bytes: Long = 0L,
    val files: Int = 0,
    /** True when a tree exceeded [StorageUsage.MAX_ENTRIES] or [StorageUsage.MAX_DEPTH]. */
    val truncated: Boolean = false,
) {
    val isEmpty: Boolean get() = bytes == 0L && files == 0

    companion object {
        val ZERO = StorageSize()
    }
}

/**
 * Sizes of the local directories Syna owns.
 *
 * [appCache] contains [decryptedMedia]; [otherCache] is the remainder, so the
 * categories add up to [localBytes] without counting decrypted copies twice.
 */
data class StorageSnapshot(
    val encryptedAttachments: StorageSize,
    val decryptedMedia: StorageSize,
    val avatarCache: StorageSize,
    val encryptedState: StorageSize,
    val appCache: StorageSize,
) {
    val otherCache: StorageSize
        get() = StorageSize(
            bytes = (appCache.bytes - decryptedMedia.bytes).coerceAtLeast(0L),
            files = (appCache.files - decryptedMedia.files).coerceAtLeast(0),
            truncated = appCache.truncated,
        )

    val localBytes: Long
        get() = encryptedAttachments.bytes + appCache.bytes + avatarCache.bytes + encryptedState.bytes

    val localFiles: Int
        get() = encryptedAttachments.files + appCache.files + avatarCache.files + encryptedState.files
}

/** What [StorageUsage.clear] is allowed to remove. */
enum class StorageClearTarget {
    /** Only `cache/syna-open`, the decrypted attachment copies. */
    TEMPORARY_MEDIA,

    /** Every child of the app cache directory, never the directory itself. */
    APP_CACHE,
}

data class StorageClearResult(
    val deletedBytes: Long,
    val deletedFiles: Int,
    val complete: Boolean,
)

/**
 * Pure local-storage accounting and cleanup.
 *
 * This file deliberately has no Android imports so JVM unit tests can exercise
 * the filesystem behavior directly. Only `files/attachments`, `files/avatars`,
 * `files/secure`, and the app cache are measured. Cleanup is limited to the
 * app cache that the caller passes in; it never deletes `files/`, and it never
 * follows symbolic links.
 */
object StorageUsage {
    /** Stops runaway or looping trees; a truncated result is reported honestly. */
    const val MAX_ENTRIES = 50_000

    /** Depth bound for unusually deep trees. */
    const val MAX_DEPTH = 32

    private val UNITS = listOf("KiB", "MiB", "GiB")

    /**
     * Measures [directory] without following symbolic links.
     *
     * A missing directory is empty, and a plain file counts as one file. This
     * is iterative (no recursion) and bounded by [MAX_ENTRIES]/[MAX_DEPTH].
     */
    fun measure(directory: File?): StorageSize {
        if (directory == null) return StorageSize.ZERO
        val root = runCatching { directory.canonicalFile }.getOrNull() ?: return StorageSize.ZERO
        if (!root.exists()) return StorageSize.ZERO
        if (!root.isDirectory) {
            return StorageSize(
                bytes = root.length().coerceAtLeast(0L),
                files = if (root.isFile) 1 else 0,
            )
        }

        val rootPath = root.path
        val rootPrefix = rootPath + File.separator
        var bytes = 0L
        var files = 0
        var visited = 0
        var truncated = false
        val seen = HashSet<String>()
        seen.add(rootPath)
        val pending = ArrayDeque<Pair<File, Int>>()
        pending.addLast(root to 0)

        while (pending.isNotEmpty()) {
            if (visited >= MAX_ENTRIES) {
                truncated = true
                break
            }
            val (current, depth) = pending.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (visited >= MAX_ENTRIES) {
                    truncated = true
                    break
                }
                visited++
                if (isSymbolicLink(child)) continue
                val canonical = runCatching { child.canonicalPath }.getOrNull()
                if (canonical == null || (canonical != rootPath && !canonical.startsWith(rootPrefix))) {
                    continue
                }
                if (child.isDirectory) {
                    if (depth >= MAX_DEPTH) {
                        truncated = true
                        continue
                    }
                    if (seen.add(canonical)) {
                        pending.addLast(child to depth + 1)
                    }
                } else if (child.isFile) {
                    bytes += child.length().coerceAtLeast(0L)
                    files++
                }
            }
        }
        return StorageSize(bytes = bytes, files = files, truncated = truncated)
    }

    /** Formats bytes as `B`, `KiB`, `MiB`, or `GiB` with at most one decimal. */
    fun format(bytes: Long): String {
        val total = bytes.coerceAtLeast(0L)
        if (total < 1024L) return "$total B"
        var value = total.toDouble() / 1024.0
        var unit = 0
        while (value >= 1024.0 && unit < UNITS.lastIndex) {
            value /= 1024.0
            unit++
        }
        var tenths = (value * 10.0).roundToLong()
        // Rounding can push a value over the unit boundary, e.g. 1023.99 KiB.
        if (tenths >= 10_240L && unit < UNITS.lastIndex) {
            value /= 1024.0
            unit++
            tenths = (value * 10.0).roundToLong()
        }
        return if (tenths % 10L == 0L) {
            "${tenths / 10L} ${UNITS[unit]}"
        } else {
            String.format(Locale.US, "%.1f %s", tenths / 10.0, UNITS[unit])
        }
    }

    /**
     * Measures the four local storage locations. [filesDir] and [cacheDir] are
     * the app's private directories; missing paths measure as empty.
     */
    fun snapshot(filesDir: File, cacheDir: File): StorageSnapshot = StorageSnapshot(
        encryptedAttachments = measure(File(filesDir, "attachments")),
        decryptedMedia = measure(File(cacheDir, "syna-open")),
        avatarCache = measure(File(filesDir, "avatars")),
        encryptedState = measure(File(filesDir, "secure")),
        appCache = measure(cacheDir),
    )

    /**
     * Deletes only temporary cache content.
     *
     * [StorageClearTarget.TEMPORARY_MEDIA] touches `cache/syna-open`;
     * [StorageClearTarget.APP_CACHE] removes every child of [cacheDir] but
     * keeps the cache directory itself. Symbolic links are unlinked, never
     * followed, and anything outside [cacheDir] is untouched.
     */
    fun clear(cacheDir: File, target: StorageClearTarget): StorageClearResult {
        val root = runCatching { cacheDir.canonicalFile }.getOrNull()
            ?: return StorageClearResult(0L, 0, complete = false)
        if (!root.exists()) return StorageClearResult(0L, 0, complete = true)
        // Refuse to treat a regular file as a cache root: only directories hold caches.
        if (!root.isDirectory) return StorageClearResult(0L, 0, complete = false)

        val targetFile = when (target) {
            StorageClearTarget.TEMPORARY_MEDIA -> File(root, "syna-open")
            StorageClearTarget.APP_CACHE -> root
        }
        val before = measure(targetFile)
        val deleted = if (target == StorageClearTarget.APP_CACHE) {
            val children = root.listFiles()
            var allDeleted = children != null
            children?.forEach { child ->
                if (!deleteTreeSafely(child, root.path)) allDeleted = false
            }
            allDeleted
        } else {
            deleteTreeSafely(targetFile, root.path)
        }
        val after = measure(targetFile)
        return StorageClearResult(
            deletedBytes = (before.bytes - after.bytes).coerceAtLeast(0L),
            deletedFiles = (before.files - after.files).coerceAtLeast(0),
            complete = deleted && after.isEmpty,
        )
    }

    private fun deleteTreeSafely(target: File, cacheRootPath: String): Boolean {
        if (isSymbolicLink(target)) {
            // Unlink the link itself; never read or delete its target.
            return target.delete() || !target.exists()
        }
        val canonical = runCatching { target.canonicalPath }.getOrNull() ?: return false
        if (canonical != cacheRootPath && !canonical.startsWith(cacheRootPath + File.separator)) {
            return false
        }
        if (target.isDirectory) {
            var allDeleted = true
            target.listFiles()?.forEach { child ->
                if (!deleteTreeSafely(child, cacheRootPath)) allDeleted = false
            }
            if (canonical == cacheRootPath) return allDeleted
            return target.delete() && allDeleted
        }
        return target.delete() || !target.exists()
    }

    private fun isSymbolicLink(file: File): Boolean =
        runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(true)
}
