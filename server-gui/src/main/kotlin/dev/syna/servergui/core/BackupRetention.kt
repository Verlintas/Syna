package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Comparator

/** Outcome of a retention pass. Failures are reported, never thrown. */
data class RetentionResult(
    val deleted: List<Path> = emptyList(),
    val kept: List<Path> = emptyList(),
    val failures: List<String> = emptyList(),
) {
    val warning: String?
        get() = failures.takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/**
 * Removes the oldest automatic-backup folders and keeps the newest [keep].
 *
 * Safety rules:
 * - only direct children of the configured parent are considered;
 * - the name must be exactly `syna-backup-yyyyMMdd-HHmmss`;
 * - the entry must be a real directory (a symlink is ignored);
 * - a real `backup.json` manifest must exist inside it and must say
 *   `"kind": "automatic"`.
 *
 * Manual backups, safety snapshots, legacy manifests without a kind, failed or
 * partial folders, and anything else in the parent are never pruned. Deletion
 * failures are collected and do not stop the remaining candidates.
 */
object BackupRetention {
    private val managedName = Regex("^syna-backup-\\d{8}-\\d{6}$")
    private const val MANIFEST = "backup.json"

    fun isManagedBackupName(name: String): Boolean = managedName.matches(name)

    fun prune(parent: Path, keep: Int): RetentionResult {
        val root = parent.toAbsolutePath().normalize()
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return RetentionResult(
                failures = listOf("The automatic backup folder is not a directory: $root"),
            )
        }

        val keepCount = BackupSchedule.clampRetention(keep)
        val candidates = mutableListOf<Path>()
        try {
            Files.newDirectoryStream(root).use { entries ->
                for (entry in entries) {
                    val name = entry.fileName?.toString() ?: continue
                    if (!isManagedBackupName(name)) continue
                    if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue
                    val manifest = entry.resolve(MANIFEST)
                    if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) continue
                    if (Files.size(manifest) > BackupInspector.MAX_MANIFEST_BYTES) continue
                    val kind = runCatching {
                        BackupManifestParser.parse(Files.readString(manifest)).kind
                    }.getOrNull() ?: continue
                    if (kind != BackupManifest.KIND_AUTOMATIC) continue
                    candidates.add(entry)
                }
            }
        } catch (error: Exception) {
            return RetentionResult(
                failures = listOf(
                    "Could not list $root for retention cleanup: " +
                        (error.message ?: error::class.simpleName.orEmpty()),
                ),
            )
        }

        // Timestamped names sort chronologically as plain strings.
        val newestFirst = candidates.sortedByDescending { it.fileName.toString() }
        val kept = newestFirst.take(keepCount)
        val failures = mutableListOf<String>()
        val deleted = mutableListOf<Path>()

        for (candidate in newestFirst.drop(keepCount)) {
            val target = candidate.toAbsolutePath().normalize()
            if (target.parent != root) {
                failures += "Refused to delete a folder outside $root: $target"
                continue
            }
            try {
                deleteTree(target)
                deleted.add(target)
            } catch (error: Exception) {
                failures += "Could not delete ${target.fileName}: " +
                    (error.message ?: error::class.simpleName.orEmpty())
            }
        }

        return RetentionResult(
            deleted = deleted,
            kept = kept.map { it.toAbsolutePath().normalize() },
            failures = failures,
        )
    }

    private fun deleteTree(root: Path) {
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { path ->
                Files.deleteIfExists(path)
            }
        }
    }
}
