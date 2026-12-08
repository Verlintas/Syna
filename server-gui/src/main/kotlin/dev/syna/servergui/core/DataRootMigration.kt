package dev.syna.servergui.core

import java.io.IOException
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
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Stages reported while moving an existing relay into one data root. */
enum class DataRootMigrationStage {
    PREPARING,
    SAFETY_BACKUP,
    DATABASE,
    TLS,
    BLOBS,
    AVATARS,
    VERIFYING,
    FINALIZING,
    DONE,
}

/** A progress update for the Settings screen. */
data class DataRootMigrationProgress(
    val stage: DataRootMigrationStage,
    val message: String,
)

/** A validated, immutable migration plan. */
data class DataRootMigrationPlan(
    val source: AppConfig,
    val sourceDatabase: Path,
    val sourceTls: Path?,
    val sourceBlobs: Path,
    val sourceAvatars: Path,
    val targetRoot: Path,
    val target: DataRootLayout,
    val targetConfig: AppConfig,
    val safetyParent: Path,
    val databaseBytes: Long,
    val tlsBytes: Long,
    val blobBytes: Long,
    val avatarBytes: Long,
    val blobFiles: Long,
    val avatarFiles: Long,
) {
    val totalBytes: Long
        get() = databaseBytes + tlsBytes + blobBytes + avatarBytes
}

/** The outcome of a migration copy. The old data is never deleted. */
data class DataRootMigrationResult(
    val success: Boolean,
    val message: String,
    val targetRoot: Path? = null,
    val targetConfig: AppConfig? = null,
    val safetyBackup: Path? = null,
)

/**
 * Copies an existing relay database, TLS material, blobs, and avatars into one
 * root without deleting the source.
 *
 * Safety rules:
 * - the relay must be stopped by the caller;
 * - the destination must be a new or empty folder and must not overlap a source;
 * - the database and TLS keys are copied to a separate safety folder first;
 * - every copied file is hashed or size-checked before the config is changed;
 * - the source is left untouched, so a failed or interrupted copy is recoverable
 *   by simply keeping the old config.
 */
object DataRootMigration {
    private const val FREE_SPACE_MARGIN_BYTES = 64L * 1024L * 1024L
    private val DATABASE_SIDECARS = listOf("-wal", "-shm", "-journal")
    private val nameFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val manifestJson = Json { prettyPrint = true }

    /** Default place for the small database/TLS safety copy. */
    fun defaultSafetyParent(): Path =
        PlatformPaths.configDirectory().resolve("migration-safety")

    /**
     * Validates a target root and measures the source without copying.
     *
     * [sourceDatabase] lets the operator point at an older `syna.db` whose
     * sibling `tls/`, `blobs/`, and `avatars/` folders are the source layout.
     * Leaving it null migrates the paths already saved in the config.
     */
    fun plan(
        source: AppConfig,
        targetRoot: Path,
        safetyParent: Path = defaultSafetyParent(),
        sourceDatabase: Path? = null,
    ): Result<DataRootMigrationPlan> = runCatching {
        val effective = sourceDatabase?.let { selected ->
            val resolved = selected.toAbsolutePath().normalize()
            val parent = resolved.parent
                ?: throw IOException("The selected database has no parent folder.")
            source.copy(
                storageRoot = "",
                databasePath = resolved.toString(),
                tlsEnabled = source.tlsEnabled,
                tlsDirectory = parent.resolve(DataRootLayout.TLS_DIRECTORY).toString(),
                blobDirectory = parent.resolve(DataRootLayout.BLOB_DIRECTORY).toString(),
                avatarDirectory = parent.resolve(DataRootLayout.AVATAR_DIRECTORY).toString(),
            )
        } ?: source
        buildPlan(effective, targetRoot, safetyParent)
    }

    /**
     * Runs a plan. [onProgress] may be called from a background thread; the UI
     * should marshal it to its own state.
     */
    fun execute(
        plan: DataRootMigrationPlan,
        clock: Clock = Clock.systemUTC(),
        zone: ZoneId = ZoneId.systemDefault(),
        onProgress: (DataRootMigrationProgress) -> Unit = {},
    ): DataRootMigrationResult {
        var safetyBackup: Path? = null
        var staging: Path? = null
        return try {
            onProgress(DataRootMigrationProgress(DataRootMigrationStage.PREPARING, "Checking the source and destination."))
            ensureStillEmpty(plan.targetRoot)
            requireSynaDatabase(plan.sourceDatabase)

            onProgress(
                DataRootMigrationProgress(
                    DataRootMigrationStage.SAFETY_BACKUP,
                    "Copying the database and TLS keys to a safety folder.",
                ),
            )
            safetyBackup = createSafetyCopy(plan, clock, zone)

            onProgress(
                DataRootMigrationProgress(
                    DataRootMigrationStage.PREPARING,
                    "Creating a staging folder next to the target.",
                ),
            )
            staging = createStagingDirectory(plan.targetRoot, clock, zone)

            onProgress(DataRootMigrationProgress(DataRootMigrationStage.DATABASE, "Copying the database."))
            val databaseCopy = copyDatabase(plan.sourceDatabase, staging.resolve(DataRootLayout.DATABASE_NAME))
            if (databaseCopy.bytes != plan.databaseBytes) {
                throw IOException(
                    "The database changed size while it was copied " +
                        "(${databaseCopy.bytes} bytes, expected ${plan.databaseBytes}).",
                )
            }

            if (plan.sourceTls != null) {
                onProgress(DataRootMigrationProgress(DataRootMigrationStage.TLS, "Copying TLS keys."))
                val tlsStats = copyTree(
                    plan.sourceTls,
                    staging.resolve(DataRootLayout.TLS_DIRECTORY),
                )
                if (tlsStats.bytes != plan.tlsBytes) {
                    throw IOException("The TLS directory changed while it was copied.")
                }
                verifyTree(
                    staging.resolve(DataRootLayout.TLS_DIRECTORY),
                    TreeStats(files = tlsStats.files, bytes = tlsStats.bytes),
                )
            }

            onProgress(DataRootMigrationProgress(DataRootMigrationStage.BLOBS, "Copying attachments."))
            val blobStats = copyTree(
                plan.sourceBlobs,
                staging.resolve(DataRootLayout.BLOB_DIRECTORY),
            )
            if (blobStats.files != plan.blobFiles || blobStats.bytes != plan.blobBytes) {
                throw IOException(
                    "The blob directory changed while it was copied " +
                        "(${blobStats.files} files/${blobStats.bytes} bytes, " +
                        "expected ${plan.blobFiles}/${plan.blobBytes}).",
                )
            }

            onProgress(DataRootMigrationProgress(DataRootMigrationStage.AVATARS, "Copying avatars."))
            val avatarStats = copyTree(
                plan.sourceAvatars,
                staging.resolve(DataRootLayout.AVATAR_DIRECTORY),
            )
            if (avatarStats.files != plan.avatarFiles || avatarStats.bytes != plan.avatarBytes) {
                throw IOException(
                    "The avatar directory changed while it was copied " +
                        "(${avatarStats.files} files/${avatarStats.bytes} bytes, " +
                        "expected ${plan.avatarFiles}/${plan.avatarBytes}).",
                )
            }

            onProgress(DataRootMigrationProgress(DataRootMigrationStage.VERIFYING, "Verifying the copy."))
            verifyTree(staging.resolve(DataRootLayout.BLOB_DIRECTORY), blobStats)
            verifyTree(staging.resolve(DataRootLayout.AVATAR_DIRECTORY), avatarStats)

            onProgress(
                DataRootMigrationProgress(
                    DataRootMigrationStage.FINALIZING,
                    "Moving the verified copy into the target folder.",
                ),
            )
            if (Files.exists(plan.targetRoot, LinkOption.NOFOLLOW_LINKS)) {
                // plan() and the check above established that it is empty.
                Files.delete(plan.targetRoot)
            }
            moveDirectory(staging, plan.targetRoot)
            Durability.fsyncParent(plan.targetRoot)
            staging = null

            onProgress(DataRootMigrationProgress(DataRootMigrationStage.DONE, "Migration finished."))
            DataRootMigrationResult(
                success = true,
                message = "Data migrated to ${plan.targetRoot}.",
                targetRoot = plan.targetRoot,
                targetConfig = plan.targetConfig,
                safetyBackup = safetyBackup,
            )
        } catch (error: Exception) {
            staging?.let { runCatching { deleteTree(it) } }
            DataRootMigrationResult(
                success = false,
                message = "Migration failed: ${error.message ?: error::class.simpleName.orEmpty()}",
                targetRoot = plan.targetRoot,
                safetyBackup = safetyBackup,
            )
        }
    }

    private fun buildPlan(
        source: AppConfig,
        targetRoot: Path,
        safetyParent: Path,
    ): DataRootMigrationPlan {
        val normalized = source.normalized()
        val live = normalized.resolveLivePaths(includeDisabledTls = true)
        val database = live.database
        requireSynaDatabase(database)
        pathSymlinkProblem(database, "database")?.let { throw IOException(it) }

        val target = DataRootLayout.forRoot(targetRoot)
        if (target.root.fileName == null) {
            throw IOException("Choose a data folder below a drive or share root.")
        }
        if (target.root.parent == null) {
            throw IOException("The data root has no parent folder.")
        }
        if (DataRootLayout.matches(normalized, target)) {
            throw IOException("The relay already uses this data root.")
        }
        pathSymlinkProblem(target.root, "data root")?.let { throw IOException(it) }
        if (Files.exists(target.root, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(target.root, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("The data root is not a directory.")
            }
            val empty = Files.list(target.root).use { it.findAny().isEmpty }
            if (!empty) {
                throw IOException("Choose a new or empty folder for the data root.")
            }
        }

        if (isSameOrInside(database, target.root)) {
            throw IOException("The data root must not contain the live database.")
        }
        if (target.database.toAbsolutePath().normalize() ==
            database.toAbsolutePath().normalize()
        ) {
            throw IOException("The target database would overwrite the live database.")
        }
        val sourceDirs = buildList {
            live.tlsDirectory?.let { add(it) }
            add(live.blobDirectory)
            add(live.avatarDirectory)
        }.map { it.toAbsolutePath().normalize() }
        sourceDirs.forEach { directory ->
            if (isSameOrInside(target.root, directory) || isSameOrInside(directory, target.root)) {
                throw IOException(
                    "The data root must not overlap live data at $directory. Choose a separate folder.",
                )
            }
        }

        val databaseStats = databaseStats(database)
        val tlsStats = live.tlsDirectory?.let { treeStats(it) } ?: TreeStats()
        val blobStats = treeStats(live.blobDirectory)
        val avatarStats = treeStats(live.avatarDirectory)

        val safetyBytes = databaseStats.bytes + tlsStats.bytes
        val required = databaseStats.bytes + tlsStats.bytes + blobStats.bytes +
            avatarStats.bytes + safetyBytes + FREE_SPACE_MARGIN_BYTES
        val fileStore = Files.getFileStore(nearestExistingAncestor(target.root))
        if (fileStore.usableSpace < required) {
            throw IOException(
                "The target needs about ${formatBytes(required)} free, but " +
                    "${formatBytes(fileStore.usableSpace)} is available.",
            )
        }

        pathSymlinkProblem(safetyParent, "migration safety folder")?.let { throw IOException(it) }
        worldWritableParentProblem(
            safetyParent.resolve("placeholder"),
            "migration safety folder",
        )?.let { throw IOException(it) }

        val targetConfig = normalized.withStorageRoot(target.root.toString()).normalized()
        targetConfig.validate()?.let { throw IOException(it) }

        return DataRootMigrationPlan(
            source = normalized,
            sourceDatabase = database,
            sourceTls = live.tlsDirectory,
            sourceBlobs = live.blobDirectory,
            sourceAvatars = live.avatarDirectory,
            targetRoot = target.root,
            target = target,
            targetConfig = targetConfig,
            safetyParent = safetyParent.toAbsolutePath().normalize(),
            databaseBytes = databaseStats.bytes,
            tlsBytes = tlsStats.bytes,
            blobBytes = blobStats.bytes,
            avatarBytes = avatarStats.bytes,
            blobFiles = blobStats.files,
            avatarFiles = avatarStats.files,
        )
    }

    private fun createSafetyCopy(
        plan: DataRootMigrationPlan,
        clock: Clock,
        zone: ZoneId,
    ): Path {
        Files.createDirectories(plan.safetyParent)
        restrict(plan.safetyParent, directory = true)
        val destination = uniqueDirectory(
            plan.safetyParent,
            "syna-migration-safety-${nameFormat.format(clock.instant().atZone(zone))}",
        )
        Files.createDirectory(destination)
        restrict(destination, directory = true)
        try {
            val databaseCopy = copyDatabase(
                plan.sourceDatabase,
                destination.resolve(DataRootLayout.DATABASE_NAME),
            )
            plan.sourceTls?.let { source ->
                copyTree(source, destination.resolve(DataRootLayout.TLS_DIRECTORY))
            }
            val manifest = buildJsonObject {
                put("kind", "data-root-migration-safety")
                put("created_at_ms", clock.millis())
                put("target_root", plan.targetRoot.toString())
                putJsonObject("source") {
                    put("database", plan.sourceDatabase.toString())
                    put("tls", plan.sourceTls?.toString().orEmpty())
                    put("blobs", plan.sourceBlobs.toString())
                    put("avatars", plan.sourceAvatars.toString())
                }
                put("database_present", true)
                put("database_sha256", databaseCopy.sha256)
                put("database_bytes", databaseCopy.bytes)
                put("tls_present", plan.sourceTls != null)
                put("blobs", plan.blobFiles)
                put("avatars", plan.avatarFiles)
            }
            writeManifest(destination.resolve(SAFETY_MANIFEST), manifest)
            Durability.fsyncDirectory(destination, "migration-safety")
            Durability.fsyncParent(destination)
            return destination
        } catch (error: Exception) {
            runCatching { deleteTree(destination) }
            throw error
        }
    }

    private fun ensureStillEmpty(target: Path) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("The data root is not a directory.")
        }
        val empty = Files.list(target).use { it.findAny().isEmpty }
        if (!empty) {
            throw IOException("The data root is no longer empty.")
        }
    }

    private fun requireSynaDatabase(database: Path) {
        if (Files.isSymbolicLink(database)) {
            throw IOException("The database is a symbolic link.")
        }
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("No existing database was found at $database.")
        }
        if (!ExistingDataDiscovery.looksLikeSynaDatabase(database)) {
            throw IOException("The database at $database is not a Syna database.")
        }
    }

    private data class DatabaseCopy(val bytes: Long, val sha256: String)

    private fun copyDatabase(source: Path, target: Path): DatabaseCopy {
        target.parent?.let(Files::createDirectories)
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS)
        restrict(target, directory = false)
        val sourceHash = BackupInspector.sha256(source)
        val targetHash = BackupInspector.sha256(target)
        if (!sourceHash.equals(targetHash, ignoreCase = true)) {
            throw IOException("The copied database hash does not match the source.")
        }
        var bytes = Files.size(target)
        DATABASE_SIDECARS.forEach { suffix ->
            val sidecar = Path.of("$source$suffix")
            if (Files.isRegularFile(sidecar, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(sidecar)) {
                    throw IOException("The database sidecar $sidecar is a symbolic link.")
                }
                val destination = Path.of("$target$suffix")
                Files.copy(
                    sidecar,
                    destination,
                    StandardCopyOption.REPLACE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS,
                )
                restrict(destination, directory = false)
                if (Files.size(destination) != Files.size(sidecar)) {
                    throw IOException("The database sidecar $sidecar was not copied completely.")
                }
                bytes += Files.size(destination)
                Durability.fsyncFile(destination, "migration-$suffix")
            }
        }
        Durability.fsyncFile(target, "migration-database")
        Durability.fsyncParent(target)
        return DatabaseCopy(bytes, targetHash)
    }

    private data class TreeStats(val files: Long = 0, val bytes: Long = 0)

    private fun databaseStats(database: Path): TreeStats {
        var bytes = Files.size(database)
        DATABASE_SIDECARS.forEach { suffix ->
            val sidecar = Path.of("$database$suffix")
            if (Files.isRegularFile(sidecar, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(sidecar)) {
                    throw IOException("The database sidecar $sidecar is a symbolic link.")
                }
                bytes += Files.size(sidecar)
            }
        }
        return TreeStats(files = 1, bytes = bytes)
    }

    private fun treeStats(root: Path): TreeStats {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return TreeStats()
        if (Files.isSymbolicLink(root) ||
            !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("The live data path is not a real directory: $root")
        }
        var files = 0L
        var bytes = 0L
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                directory: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isSymbolicLink) {
                    throw IOException("The live tree contains a symbolic link: ${root.relativize(directory)}")
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(
                file: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isSymbolicLink || !attributes.isRegularFile) {
                    throw IOException("The live tree contains a non-regular file: ${root.relativize(file)}")
                }
                files += 1
                bytes += attributes.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
                throw IOException("Could not read ${root.relativize(file)}: ${error.message}")
            }
        })
        return TreeStats(files, bytes)
    }

    private fun copyTree(source: Path, target: Path): TreeStats {
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return TreeStats()
        if (Files.isSymbolicLink(source) ||
            !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("The live data path is not a real directory: $source")
        }
        Files.createDirectories(target)
        restrict(target, directory = true)
        var files = 0L
        var bytes = 0L
        Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                directory: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isSymbolicLink) {
                    throw IOException("The live tree contains a symbolic link: ${source.relativize(directory)}")
                }
                val relative = source.relativize(directory)
                val destination = if (relative.toString().isEmpty()) target else target.resolve(relative)
                if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectory(destination)
                    restrict(destination, directory = true)
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(
                file: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isSymbolicLink || !attributes.isRegularFile) {
                    throw IOException("The live tree contains a non-regular file: ${source.relativize(file)}")
                }
                val destination = target.resolve(source.relativize(file))
                destination.parent?.let(Files::createDirectories)
                Files.copy(
                    file,
                    destination,
                    StandardCopyOption.REPLACE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS,
                )
                restrict(destination, directory = false)
                val sourceHash = BackupInspector.sha256(file)
                val targetHash = BackupInspector.sha256(destination)
                if (!sourceHash.equals(targetHash, ignoreCase = true)) {
                    throw IOException("The copied file ${source.relativize(file)} does not match the source.")
                }
                Durability.fsyncFile(destination, "migration-${source.relativize(file)}")
                files += 1
                bytes += attributes.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
                throw IOException("Could not read ${source.relativize(file)}: ${error.message}")
            }
        })
        Durability.fsyncDirectory(target, "migration-tree")
        return TreeStats(files, bytes)
    }

    private fun verifyTree(root: Path, expected: TreeStats) {
        val actual = treeStats(root)
        if (actual.files != expected.files || actual.bytes != expected.bytes) {
            throw IOException(
                "The copied tree $root has ${actual.files} files/${actual.bytes} bytes, " +
                    "expected ${expected.files}/${expected.bytes}.",
            )
        }
    }

    private fun createStagingDirectory(target: Path, clock: Clock, zone: ZoneId): Path {
        val parent = target.parent ?: throw IOException("The data root has no parent folder.")
        Files.createDirectories(parent)
        val name = ".${target.fileName}.syna-migration-${nameFormat.format(clock.instant().atZone(zone))}"
        val staging = uniqueDirectory(parent, name)
        Files.createDirectory(staging)
        restrict(staging, directory = true)
        return staging
    }

    private fun uniqueDirectory(parent: Path, base: String): Path {
        var candidate = parent.resolve(base)
        var suffix = 2
        while (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            candidate = parent.resolve("$base-$suffix")
            suffix += 1
        }
        return candidate
    }

    private fun moveDirectory(source: Path, destination: Path) {
        try {
            Files.move(
                source,
                destination,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, destination)
        }
    }

    private fun writeManifest(path: Path, manifest: kotlinx.serialization.json.JsonObject) {
        val parent = path.parent ?: throw IOException("The migration manifest has no parent.")
        val temporary = Files.createTempFile(parent, ".syna-migration-", ".tmp")
        try {
            Files.writeString(
                temporary,
                manifestJson.encodeToString(
                    kotlinx.serialization.json.JsonObject.serializer(),
                    manifest,
                ),
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            Durability.fsyncFile(temporary, "migration-manifest")
            moveRestorePath(temporary, path, replace = true)
            Durability.fsyncParent(path)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun deleteTree(root: Path) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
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

    private fun nearestExistingAncestor(path: Path): Path {
        var current = path.toAbsolutePath().normalize()
        while (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            current = current.parent ?: return path.toAbsolutePath().normalize()
        }
        return current
    }

    private fun isSameOrInside(child: Path, parent: Path): Boolean =
        child.toAbsolutePath().normalize().startsWith(parent.toAbsolutePath().normalize())

    private fun restrict(path: Path, directory: Boolean) {
        if (PlatformPaths.isWindows) return
        runCatching {
            Files.setPosixFilePermissions(
                path,
                PosixFilePermissions.fromString(if (directory) "rwx------" else "rw-------"),
            )
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L ->
            String.format(java.util.Locale.ROOT, "%.1f GiB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L ->
            String.format(java.util.Locale.ROOT, "%.0f MiB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L ->
            String.format(java.util.Locale.ROOT, "%.0f KiB", bytes / 1024.0)
        else -> "$bytes bytes"
    }

    private const val SAFETY_MANIFEST = "migration-safety.json"
}
