package dev.syna.servergui.core

import java.io.IOException
import java.nio.channels.FileChannel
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
        livePathOverlap(
            listOf(
                "database path" to database,
                "TLS directory" to tlsDirectory,
                "blob directory" to blobDirectory,
                "avatar directory" to avatarDirectory,
            ),
        )?.let { throw RestoreException(it) }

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

        if (pathIsSameOrInside(safety, root)) {
            throw RestoreException("The safety backup folder must not be inside the backup being restored.")
        }
        listOf(
            "TLS directory" to tlsDirectory,
            "blob directory" to blobDirectory,
            "avatar directory" to avatarDirectory,
        ).forEach { (label, directory) ->
            if (pathIsSameOrInside(safety, directory)) {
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
}

/**
 * Restores a verified backup into the configured live paths.
 *
 * Every component is copied into a staging path before any live path changes.
 * A journal is then written, each component is swapped in while its previous
 * copy is retained, and any failure rolls the replaced components back. A
 * crash leaves the journal behind so [RestoreRecovery] can finish the rollback
 * before the relay starts again.
 */
class RestoreRunner(
    private val safetyBackup: SafetyBackup = SafetyBackup { config, parent ->
        BackupRunner().backup(config, parent)
    },
    /** Test seam; production callers use the default no-op. */
    private val beforeCommit: (String) -> Unit = {},
    /** Test seam called after the previous copy has been moved away. */
    private val afterPreviousMoved: (String) -> Unit = {},
) {
    private data class RestoreComponent(
        val label: String,
        val source: Path,
        val destination: Path,
        val database: Boolean,
        val stage: RestoreStage,
        val progressMessage: String,
        val failureHeadline: String,
    )

    private data class StagedComponent(
        val component: RestoreComponent,
        val staging: Path,
        val previous: Path,
        val hadPrevious: Boolean,
    )

    internal fun recoverInterrupted(config: AppConfig): RestoreRecoveryResult =
        RestoreRecovery.recover(config)

    fun restore(
        config: AppConfig,
        source: Path,
        safetyParent: Path,
        onProgress: (RestoreProgress) -> Unit = {},
    ): RestoreResult {
        onProgress(RestoreProgress(RestoreStage.VERIFYING, "Verifying the backup manifest and database SHA-256…"))
        val recovery = RestoreRecovery.recover(config)
        if (recovery.problems.isNotEmpty()) {
            return RestoreResult(
                success = false,
                source = source.toAbsolutePath().normalize(),
                message = "An interrupted restore must be recovered first. " +
                    recovery.problems.joinToString(" "),
            )
        }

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
        recovery.message?.let { warnings += it }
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

        val components = buildComponents(plan)
        if (!plan.copyTls) {
            warnings += "The backup does not include TLS; the live TLS directory was left unchanged."
        }
        if (!plan.copyBlobs) {
            warnings += "The backup has no blob directory; the live blob directory was left unchanged."
        }
        if (!plan.copyAvatars) {
            warnings += "The backup has no avatar directory; the live avatar directory was left unchanged."
        }

        val staged = mutableListOf<StagedComponent>()
        try {
            components.forEach { component ->
                onProgress(RestoreProgress(component.stage, component.progressMessage))
                val staging = if (component.database) {
                    stageDatabase(component.source, component.destination).also { stagedDatabase ->
                        val expected = plan.inspection.manifest?.databaseSha256
                        if (expected != null &&
                            !BackupInspector.sha256(stagedDatabase)
                                .equals(expected, ignoreCase = true)
                        ) {
                            throw RestoreException(
                                "The database changed after verification and no longer " +
                                    "matches the backup manifest hash.",
                            )
                        }
                    }
                } else {
                    stageTree(component.source, component.destination)
                }
                val parent = component.destination.parent
                    ?: throw RestoreException(
                        "The live ${component.label} path has no parent directory.",
                    )
                staged += StagedComponent(
                    component = component,
                    staging = staging,
                    previous = parent.resolve(
                        ".syna-restore-old-${component.destination.fileName}-${UUID.randomUUID()}",
                    ),
                    hadPrevious = pathExistsNoFollow(component.destination),
                )
            }
        } catch (error: Exception) {
            staged.forEach { item -> runCatching { deleteRestorePath(item.staging) } }
            return failedBeforeLiveChange(
                plan,
                safetyBackupResult,
                warnings,
                "The backup could not be staged",
                error,
            )
        }

        val journal = RestoreJournal(
            source = plan.source.toString(),
            safetyBackup = safetyBackupResult?.destination?.toString(),
            components = staged.map { item ->
                RestoreJournalComponent(
                    label = item.component.label,
                    destination = item.component.destination.toString(),
                    staging = item.staging.toString(),
                    previous = item.previous.toString(),
                    hadPrevious = item.hadPrevious,
                    database = item.component.database,
                )
            },
        )
        val journalPath = RestoreJournalStore.pathFor(plan.database)
        try {
            RestoreJournalStore.write(journalPath, journal)
        } catch (error: Exception) {
            staged.forEach { item -> runCatching { deleteRestorePath(item.staging) } }
            return failedBeforeLiveChange(
                plan,
                safetyBackupResult,
                warnings,
                "The restore journal could not be written",
                error,
            )
        }

        var currentComponent: RestoreComponent? = null
        try {
            staged.forEach { item ->
                currentComponent = item.component
                onProgress(RestoreProgress(item.component.stage, item.component.progressMessage))
                beforeCommit(item.component.label)
                commitComponent(item)
            }
            RestoreJournalStore.write(journalPath, journal.copy(complete = true))
        } catch (error: Exception) {
            val rollbackProblems = RestoreRecovery.rollback(journal)
            if (rollbackProblems.isEmpty()) {
                runCatching { Files.deleteIfExists(journalPath) }
            }
            return failedAfterLiveChange(
                plan,
                safetyBackupResult,
                warnings,
                currentComponent?.failureHeadline ?: "The restore could not be completed",
                error,
                rollbackProblems,
                journalPath,
            )
        }

        val cleanupProblems = mutableListOf<String>()
        staged.forEach { item ->
            try {
                deleteRestorePath(item.previous)
                if (item.component.database) deleteSqliteSidecars(item.previous)
            } catch (error: Exception) {
                cleanupProblems += "Could not remove the previous ${item.component.label}: " +
                    (error.message ?: "I/O error")
            }
        }
        if (cleanupProblems.isEmpty()) {
            runCatching { Files.deleteIfExists(journalPath) }
                .onFailure {
                    cleanupProblems += "Could not remove $journalPath: ${it.message ?: "I/O error"}"
                }
        }
        if (cleanupProblems.isNotEmpty()) {
            warnings += cleanupProblems.joinToString(" ") +
                " The completed restore journal will clean these up on the next start."
        }

        onProgress(RestoreProgress(RestoreStage.DONE, "Restore complete."))
        return RestoreResult(
            success = true,
            source = plan.source,
            message = "Restored ${plan.source.fileName ?: plan.source} into the live data paths.",
            inspection = plan.inspection,
            safetyBackup = safetyBackupResult,
            restoredDatabase = plan.database,
            restoredTrees = components.filterNot { it.database }.map { it.label },
            warnings = warnings,
        )
    }

    private fun buildComponents(plan: RestorePlan): List<RestoreComponent> {
        val components = mutableListOf(
            RestoreComponent(
                label = "database",
                source = plan.source.resolve(BackupInspector.DATABASE_NAME),
                destination = plan.database,
                database = true,
                stage = RestoreStage.COPYING_DATABASE,
                progressMessage = "Replacing the live SQLite database atomically…",
                failureHeadline = "The database could not be replaced",
            ),
        )
        if (plan.copyTls) {
            components += RestoreComponent(
                label = "tls",
                source = plan.source.resolve(BackupInspector.TLS_DIRECTORY),
                destination = plan.tlsDirectory,
                database = false,
                stage = RestoreStage.COPYING_TLS,
                progressMessage = "Restoring the TLS certificate and private key…",
                failureHeadline = "The TLS directory could not be replaced",
            )
        }
        if (plan.copyBlobs) {
            components += RestoreComponent(
                label = "blobs",
                source = plan.source.resolve(BackupInspector.BLOB_DIRECTORY),
                destination = plan.blobDirectory,
                database = false,
                stage = RestoreStage.COPYING_BLOBS,
                progressMessage = "Restoring encrypted blob files…",
                failureHeadline = "The blob directory could not be replaced",
            )
        }
        if (plan.copyAvatars) {
            components += RestoreComponent(
                label = "avatars",
                source = plan.source.resolve(BackupInspector.AVATAR_DIRECTORY),
                destination = plan.avatarDirectory,
                database = false,
                stage = RestoreStage.COPYING_AVATARS,
                progressMessage = "Restoring avatar files…",
                failureHeadline = "The avatar directory could not be replaced",
            )
        }
        return components
    }

    private fun commitComponent(staged: StagedComponent) {
        val component = staged.component
        val destination = component.destination
        val exists = pathExistsNoFollow(destination)

        if (component.database) {
            if (exists) {
                moveSqliteSidecars(destination, staged.previous)
                try {
                    moveRestorePath(destination, staged.previous)
                } catch (error: Exception) {
                    runCatching { moveSqliteSidecars(staged.previous, destination) }
                    throw error
                }
            }
            afterPreviousMoved(component.label)
            moveRestorePath(staged.staging, destination)
            deleteSqliteSidecars(destination)
        } else {
            if (exists) {
                moveRestorePath(destination, staged.previous)
            }
            afterPreviousMoved(component.label)
            moveRestorePath(staged.staging, destination)
        }
    }

    private fun failedBeforeLiveChange(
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
            "The live data was not changed. " +
            "The pre-restore safety backup is at ${safety?.destination ?: "an unavailable path"}.",
    )

    private fun failedAfterLiveChange(
        plan: RestorePlan,
        safety: BackupResult?,
        warnings: List<String>,
        headline: String,
        error: Exception,
        rollbackProblems: List<String>,
        journalPath: Path,
    ): RestoreResult {
        val rollbackMessage = if (rollbackProblems.isEmpty()) {
            "The live data was rolled back to its pre-restore state."
        } else {
            "The live data may be incomplete: ${rollbackProblems.joinToString("; ")}. " +
                "Restart the GUI to finish recovery from $journalPath, or restore the safety backup."
        }
        return RestoreResult(
            success = false,
            source = plan.source,
            inspection = plan.inspection,
            safetyBackup = safety,
            restoredDatabase = null,
            warnings = warnings,
            message = "$headline: ${error.message ?: error::class.simpleName.orEmpty()}. " +
                "$rollbackMessage " +
                "The pre-restore safety backup is at ${safety?.destination ?: "an unavailable path"}.",
        )
    }

    private fun stageDatabase(source: Path, destination: Path): Path {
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

        val temporary = Files.createTempFile(parent, ".syna-restore-db-${destination.fileName}-", ".tmp")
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
            return temporary
        } catch (error: Exception) {
            runCatching { deleteRestorePath(temporary) }
            throw error
        }
    }

    private fun stageTree(source: Path, destination: Path): Path {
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

        val staging = Files.createTempDirectory(parent, ".syna-restore-staging-${destination.fileName}-")
        try {
            restrict(staging, directory = true)
            copyTreeContents(source, staging)
            return staging
        } catch (error: Exception) {
            runCatching { deleteRestorePath(staging) }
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
}
