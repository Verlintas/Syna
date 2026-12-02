package dev.syna.servergui.core

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

/** A user-facing problem found while preparing or running a restore. */
class RestoreException(message: String) : Exception(message)

enum class RestoreStage {
    PREPARING,
    STOPPING_RELAY,
    VERIFYING,
    SAFETY_BACKUP,
    COPYING_DATABASE,
    COPYING_TLS,
    COPYING_BLOBS,
    COPYING_AVATARS,
    RESTARTING,
    DONE,
}

data class RestoreProgress(
    val stage: RestoreStage,
    val message: String,
)

/**
 * Fully resolved restore. The source folder is only ever read; every copy is
 * staged and moved into a live path.
 */
data class RestorePlan(
    val source: Path,
    val inspection: BackupInspection,
    val database: Path,
    val tlsDirectory: Path,
    val blobDirectory: Path,
    val avatarDirectory: Path,
    val safetyParent: Path,
    val copyTls: Boolean,
    val copyBlobs: Boolean,
    val copyAvatars: Boolean,
)

data class RestoreResult(
    val success: Boolean,
    val message: String,
    val source: Path? = null,
    val inspection: BackupInspection? = null,
    val safetyBackup: BackupResult? = null,
    val restoredDatabase: Path? = null,
    val restoredTrees: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val serverWasRunning: Boolean = false,
    val serverRestarted: Boolean = false,
)

/** Creates a safety backup before live data is replaced. */
fun interface SafetyBackup {
    fun create(config: AppConfig, destinationParent: Path): BackupResult
}

/**
 * Pure validation for restore: verifies the backup, resolves the live paths,
 * and rejects recursive layouts. It does not touch live files.
 */
object RestorePlanner {
    fun plan(config: AppConfig, source: Path, safetyParent: Path): RestorePlan {
        val root = source.toAbsolutePath().normalize()
        val inspection = BackupInspector.inspect(root)
        if (!inspection.verified) {
            throw RestoreException(
                "The backup failed verification:\n" +
                    inspection.problems.joinToString("\n") { "• $it" },
            )
        }

        val normalized = config.normalized()
        val database = resolveLivePath(normalized.databasePath, "database")
        val tlsDirectory = resolveLivePath(normalized.tlsDirectory, "TLS")
        val blobDirectory = resolveLivePath(normalized.blobDirectory, "blob")
        val avatarDirectory = resolveLivePath(normalized.avatarDirectory, "avatar")
        val safety = safetyParent.toAbsolutePath().normalize()

        if (Files.exists(safety, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isDirectory(safety, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw RestoreException("The safety backup folder is not a directory: $safety")
        }

        val destinations = listOf(
            "database" to database,
            "TLS directory" to tlsDirectory,
            "blob directory" to blobDirectory,
            "avatar directory" to avatarDirectory,
        )
        destinations.forEach { (label, destination) ->
            if (Files.isSymbolicLink(destination)) {
                throw RestoreException(
                    "The live $label is a symbolic link; refusing to replace it: $destination",
                )
            }
            if (pathsOverlap(root, destination)) {
                throw RestoreException(
                    "The backup folder overlaps the live $label ($destination). " +
                        "Choose a backup folder outside the live data paths.",
                )
            }
        }

        if (Files.exists(database, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw RestoreException("The live database path is not a regular file: $database")
        }
        listOf(
            "TLS directory" to tlsDirectory,
            "blob directory" to blobDirectory,
            "avatar directory" to avatarDirectory,
        ).forEach { (label, directory) ->
            if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
            ) {
                throw RestoreException("The live $label is not a directory: $directory")
            }
        }

        if (sameOrInside(safety, root)) {
            throw RestoreException("The safety backup folder must not be inside the backup being restored.")
        }
        listOf(
            "TLS directory" to tlsDirectory,
            "blob directory" to blobDirectory,
            "avatar directory" to avatarDirectory,
        ).forEach { (label, directory) ->
            if (sameOrInside(safety, directory)) {
                throw RestoreException(
                    "The safety backup folder must not be inside the live $label: $safety",
                )
            }
        }

        return RestorePlan(
            source = root,
            inspection = inspection,
            database = database,
            tlsDirectory = tlsDirectory,
            blobDirectory = blobDirectory,
            avatarDirectory = avatarDirectory,
            safetyParent = safety,
            copyTls = inspection.manifest?.tls == true &&
                Files.isDirectory(root.resolve(BackupInspector.TLS_DIRECTORY), LinkOption.NOFOLLOW_LINKS),
            copyBlobs = Files.isDirectory(root.resolve(BackupInspector.BLOB_DIRECTORY), LinkOption.NOFOLLOW_LINKS),
            copyAvatars = Files.isDirectory(root.resolve(BackupInspector.AVATAR_DIRECTORY), LinkOption.NOFOLLOW_LINKS),
        )
    }

    private fun resolveLivePath(raw: String, label: String): Path {
        if (raw.isBlank()) throw RestoreException("Choose a $label path before restoring.")
        return try {
            PlatformPaths.resolveUserPath(raw)
        } catch (error: Exception) {
            throw RestoreException("The $label path is not valid: ${error.message ?: "invalid path"}")
        }
    }

    private fun pathsOverlap(first: Path, second: Path): Boolean {
        val a = comparable(first)
        val b = comparable(second)
        return a == b || a.startsWith(b) || b.startsWith(a)
    }

    private fun sameOrInside(child: Path, parent: Path): Boolean =
        comparable(child).startsWith(comparable(parent))

    /**
     * Resolves the nearest existing ancestor so overlaps are caught across
     * `..`, absolute/relative differences, and existing symlinked parents.
     */
    private fun comparable(path: Path): Path {
        val absolute = path.toAbsolutePath().normalize()
        runCatching { absolute.toRealPath() }.getOrNull()?.let { return it }
        val parent = absolute.parent ?: return absolute
        val realParent = runCatching { parent.toRealPath() }.getOrElse { parent }
        return realParent.resolve(absolute.fileName ?: return realParent).normalize()
    }
}

/**
 * Restores a verified backup into the configured live paths.
 *
 * The live database is copied to a temporary file in its destination folder,
 * fsynced, and moved into place. Each tree is copied into a staging folder and
 * swapped in. Existing entries are never traversed through symlinks, and the
 * backup source is never written to.
 */
class RestoreRunner(
    private val safetyBackup: SafetyBackup = SafetyBackup { config, parent ->
        BackupRunner().backup(config, parent)
    },
) {
    fun restore(
        config: AppConfig,
        source: Path,
        safetyParent: Path,
        onProgress: (RestoreProgress) -> Unit = {},
    ): RestoreResult {
        onProgress(RestoreProgress(RestoreStage.VERIFYING, "Verifying the backup manifest and database SHA-256…"))
        val plan = try {
            RestorePlanner.plan(config, source, safetyParent)
        } catch (error: RestoreException) {
            return RestoreResult(
                success = false,
                source = source.toAbsolutePath().normalize(),
                message = error.message ?: "The backup could not be verified.",
            )
        } catch (error: Exception) {
            return RestoreResult(
                success = false,
                source = source.toAbsolutePath().normalize(),
                message = "The backup could not be verified: " +
                    (error.message ?: error::class.simpleName.orEmpty()),
            )
        }

        val warnings = plan.inspection.warnings.toMutableList()
        val liveDatabaseExists = Files.isRegularFile(plan.database, LinkOption.NOFOLLOW_LINKS)
        var safetyBackupResult: BackupResult? = null

        if (liveDatabaseExists) {
            onProgress(
                RestoreProgress(
                    RestoreStage.SAFETY_BACKUP,
                    "Creating a safety backup of the current data before replacing anything…",
                ),
            )
            safetyBackupResult = try {
                ensureDirectory(plan.safetyParent)
                safetyBackup.create(config, plan.safetyParent)
            } catch (error: Exception) {
                BackupResult(
                    success = false,
                    message = "The safety backup failed: " +
                        (error.message ?: error::class.simpleName.orEmpty()),
                )
            }
            if (safetyBackupResult?.success != true) {
                return RestoreResult(
                    success = false,
                    source = plan.source,
                    inspection = plan.inspection,
                    safetyBackup = safetyBackupResult,
                    message = "Restore aborted before changing live data because the safety backup failed. " +
                        (safetyBackupResult?.message ?: "No safety backup was written."),
                    warnings = warnings,
                )
            }
        } else {
            warnings += "No live database was found, so no safety backup was needed."
        }

        onProgress(RestoreProgress(RestoreStage.COPYING_DATABASE, "Replacing the live SQLite database atomically…"))
        try {
            copyDatabaseAtomic(plan.source.resolve(BackupInspector.DATABASE_NAME), plan.database)
        } catch (error: Exception) {
            return failedAfterSafety(plan, safetyBackupResult, warnings, "The database could not be replaced", error)
        }

        val restoredTrees = mutableListOf<String>()
        if (plan.copyTls) {
            onProgress(RestoreProgress(RestoreStage.COPYING_TLS, "Restoring the TLS certificate and private key…"))
            try {
                copyTreeReplace(plan.source.resolve(BackupInspector.TLS_DIRECTORY), plan.tlsDirectory)
                restoredTrees += "tls"
            } catch (error: Exception) {
                return failedAfterSafety(plan, safetyBackupResult, warnings, "The TLS directory could not be replaced", error)
            }
        } else {
            warnings += "The backup does not include TLS; the live TLS directory was left unchanged."
        }

        if (plan.copyBlobs) {
            onProgress(RestoreProgress(RestoreStage.COPYING_BLOBS, "Restoring encrypted blob files…"))
            try {
                copyTreeReplace(plan.source.resolve(BackupInspector.BLOB_DIRECTORY), plan.blobDirectory)
                restoredTrees += "blobs"
            } catch (error: Exception) {
                return failedAfterSafety(plan, safetyBackupResult, warnings, "The blob directory could not be replaced", error)
            }
        } else {
            warnings += "The backup has no blob directory; the live blob directory was left unchanged."
        }

        if (plan.copyAvatars) {
            onProgress(RestoreProgress(RestoreStage.COPYING_AVATARS, "Restoring avatar files…"))
            try {
                copyTreeReplace(plan.source.resolve(BackupInspector.AVATAR_DIRECTORY), plan.avatarDirectory)
                restoredTrees += "avatars"
            } catch (error: Exception) {
                return failedAfterSafety(plan, safetyBackupResult, warnings, "The avatar directory could not be replaced", error)
            }
        } else {
            warnings += "The backup has no avatar directory; the live avatar directory was left unchanged."
        }

        onProgress(RestoreProgress(RestoreStage.DONE, "Restore complete."))
        return RestoreResult(
            success = true,
            source = plan.source,
            message = "Restored ${plan.source.fileName ?: plan.source} into the live data paths.",
            inspection = plan.inspection,
            safetyBackup = safetyBackupResult,
            restoredDatabase = plan.database,
            restoredTrees = restoredTrees,
            warnings = warnings,
        )
    }

    private fun failedAfterSafety(
        plan: RestorePlan,
        safety: BackupResult?,
        warnings: List<String>,
        headline: String,
        error: Exception,
    ): RestoreResult = RestoreResult(
        success = false,
        source = plan.source,
        inspection = plan.inspection,
        safetyBackup = safety,
        restoredDatabase = null,
        warnings = warnings,
        message = "$headline: ${error.message ?: error::class.simpleName.orEmpty()}. " +
            "The pre-restore safety backup is at ${safety?.destination ?: "an unavailable path"}.",
    )

    private fun copyDatabaseAtomic(source: Path, destination: Path) {
        requireRegularFile(source, "The backup database")
        val parent = destination.toAbsolutePath().normalize().parent
            ?: throw RestoreException("The live database path has no parent directory.")
        ensureDirectory(parent)

        if (Files.isSymbolicLink(destination)) {
            throw RestoreException("The live database is a symbolic link; refusing to replace it.")
        }
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw RestoreException("The live database path is not a regular file: $destination")
        }

        val temporary = Files.createTempFile(parent, ".syna-restore-", ".db.tmp")
        try {
            restrict(temporary, directory = false)
            Files.copy(
                source,
                temporary,
                StandardCopyOption.REPLACE_EXISTING,
                LinkOption.NOFOLLOW_LINKS,
            )
            restrict(temporary, directory = false)
            FileChannel.open(temporary, StandardOpenOption.WRITE).use { channel ->
                channel.force(true)
            }

            try {
                Files.move(
                    temporary,
                    destination,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
            }
            restrict(destination, directory = false)
            removeSqliteSidecars(destination)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /**
     * A WAL or shared-memory file from the previous database must not survive
     * next to a freshly restored database. The server is stopped at this point.
     */
    private fun removeSqliteSidecars(database: Path) {
        val name = database.fileName?.toString() ?: return
        listOf("$name-wal", "$name-shm", "$name-journal").forEach { sidecar ->
            val path = database.resolveSibling(sidecar)
            try {
                Files.deleteIfExists(path)
            } catch (error: Exception) {
                throw RestoreException(
                    "Could not remove the stale SQLite sidecar $path: " +
                        (error.message ?: "I/O error"),
                )
            }
        }
    }

    private fun copyTreeReplace(source: Path, destination: Path) {
        requireDirectory(source, "The backup tree")
        val parent = destination.toAbsolutePath().normalize().parent
            ?: throw RestoreException("The live path has no parent directory: $destination")
        ensureDirectory(parent)

        if (Files.isSymbolicLink(destination)) {
            throw RestoreException("The live path is a symbolic link; refusing to replace it: $destination")
        }
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS) &&
            !Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw RestoreException("The live path is not a directory: $destination")
        }

        val staging = Files.createTempDirectory(parent, ".syna-restore-${destination.fileName}-")
        try {
            restrict(staging, directory = true)
            copyTreeContents(source, staging)
            replaceDirectory(staging, destination)
        } catch (error: Exception) {
            deleteTreeNoFollow(staging)
            throw error
        }
    }

    private fun copyTreeContents(source: Path, staging: Path) {
        Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                directory: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isSymbolicLink) {
                    throw RestoreException(
                        "The backup contains a symbolic link: ${source.relativize(directory)}",
                    )
                }
                val relative = source.relativize(directory)
                val target = if (relative.toString().isEmpty()) staging else staging.resolve(relative)
                Files.createDirectories(target)
                restrict(target, directory = true)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(
                file: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isSymbolicLink) {
                    throw RestoreException(
                        "The backup contains a symbolic link: ${source.relativize(file)}",
                    )
                }
                if (!attributes.isRegularFile) {
                    throw RestoreException(
                        "The backup contains an unsupported special file: ${source.relativize(file)}",
                    )
                }
                val target = staging.resolve(source.relativize(file))
                target.parent?.let { parent ->
                    Files.createDirectories(parent)
                    restrict(parent, directory = true)
                }
                Files.copy(
                    file,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS,
                )
                restrict(target, directory = false)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
                throw RestoreException(
                    "Could not read the backup file ${source.relativize(file)}: " +
                        (error.message ?: "I/O error"),
                )
            }
        })
    }

    private fun replaceDirectory(staging: Path, destination: Path) {
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            move(staging, destination)
            return
        }

        val parent = destination.parent
            ?: throw RestoreException("The live path has no parent directory: $destination")
        val previous = parent.resolve(".syna-restore-old-${destination.fileName}-${UUID.randomUUID()}")
        move(destination, previous)
        try {
            move(staging, destination)
        } catch (error: Exception) {
            runCatching { move(previous, destination) }
            throw error
        }
        runCatching { deleteTreeNoFollow(previous) }
    }

    private fun move(source: Path, destination: Path) {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, destination)
        }
    }

    private fun requireRegularFile(path: Path, label: String) {
        if (Files.isSymbolicLink(path)) {
            throw RestoreException("$label is a symbolic link: $path")
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw RestoreException("$label is missing or not a regular file: $path")
        }
    }

    private fun requireDirectory(path: Path, label: String) {
        if (Files.isSymbolicLink(path)) {
            throw RestoreException("$label is a symbolic link: $path")
        }
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw RestoreException("$label is missing or not a directory: $path")
        }
    }

    /** Creates a missing parent with owner-only permissions; never chmods an existing parent. */
    private fun ensureDirectory(path: Path) {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        Files.createDirectories(path)
        restrict(path, directory = true)
    }

    private fun restrict(path: Path, directory: Boolean) {
        if (PlatformPaths.isWindows) return
        runCatching {
            val permissions = if (directory) "rwx------" else "rw-------"
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions))
        }
    }

    private fun deleteTreeNoFollow(path: Path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(
                file: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(
                directory: Path,
                error: IOException?,
            ): FileVisitResult {
                if (error != null) throw error
                Files.deleteIfExists(directory)
                return FileVisitResult.CONTINUE
            }
        })
    }
}
