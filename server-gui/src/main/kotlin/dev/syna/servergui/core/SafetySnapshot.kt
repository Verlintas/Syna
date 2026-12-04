package dev.syna.servergui.core

import java.io.IOException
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Raw, server-independent snapshot of every live component that exists. It
 * deliberately does not launch the relay, does not read SQLite, and does not
 * consult `tlsEnabled`: a corrupt database or a disabled TLS switch must not
 * prevent the pre-restore safety copy.
 */
object SafetySnapshot {
    private val nameFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun create(
        config: AppConfig,
        destinationParent: Path,
        clock: Clock = Clock.systemUTC(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): BackupResult {
        val normalized = config.normalized()
        val live = try {
            normalized.resolveLivePaths(includeDisabledTls = true)
        } catch (error: Exception) {
            return BackupResult(
                success = false,
                message = "Could not resolve the live paths for the safety backup: " +
                    (error.message ?: "invalid path"),
            )
        }
        val parent = destinationParent.toAbsolutePath().normalize()
        pathSymlinkProblem(parent, "safety backup folder")?.let {
            return BackupResult(success = false, message = it)
        }
        worldWritableParentProblem(parent.resolve("placeholder"), "safety backup folder")?.let {
            return BackupResult(success = false, message = it)
        }

        val destination = parent.resolve(
            "syna-safety-${nameFormat.format(clock.instant().atZone(zone))}",
        )
        try {
            Files.createDirectories(parent)
            Files.createDirectory(destination)
        } catch (error: Exception) {
            return BackupResult(
                success = false,
                destination = destination,
                message = "Could not create the safety backup folder $destination: " +
                    (error.message ?: "I/O error"),
            )
        }

        return try {
            val copied = mutableListOf<String>()
            var databasePresent = false
            var databaseValid: Boolean? = null
            var databaseSha: String? = null
            if (Files.exists(live.database, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(live.database) ||
                    !Files.isRegularFile(live.database, LinkOption.NOFOLLOW_LINKS)
                ) {
                    throw IOException("The live database is not a regular file: ${live.database}")
                }
                val target = destination.resolve(BackupInspector.DATABASE_NAME)
                Files.copy(
                    live.database,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS,
                )
                restrict(target, directory = false)
                Durability.fsyncFile(target, "safety-database")
                databasePresent = true
                databaseValid = BackupInspector.hasSqliteHeader(target)
                databaseSha = BackupInspector.sha256(target)
                copied += "database"
            }

            val treeCopies = buildList {
                live.tlsDirectory?.let { add(BackupInspector.TLS_DIRECTORY to it) }
                add(BackupInspector.BLOB_DIRECTORY to live.blobDirectory)
                add(BackupInspector.AVATAR_DIRECTORY to live.avatarDirectory)
            }
            val copiedTrees = mutableListOf<String>()
            treeCopies.forEach { (label, source) ->
                if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return@forEach
                if (Files.isSymbolicLink(source) ||
                    !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)
                ) {
                    throw IOException("The live $label path is not a real directory: $source")
                }
                val target = destination.resolve(label)
                Files.createDirectory(target)
                restrict(target, directory = true)
                copyTree(source, target)
                Durability.fsyncDirectory(target, "safety-$label")
                copied += label
                copiedTrees += label
            }

            val blobCount = countFiles(destination.resolve(BackupInspector.BLOB_DIRECTORY))
            val avatarCount = countFiles(destination.resolve(BackupInspector.AVATAR_DIRECTORY))
            val tlsPresent = Files.isDirectory(
                destination.resolve(BackupInspector.TLS_DIRECTORY),
                LinkOption.NOFOLLOW_LINKS,
            )
            val treeHashes = copiedTrees.associateWith { label ->
                BackupInspector.treeSha256(destination.resolve(label))
            }
            val manifest = buildJsonObject {
                put("database", BackupInspector.DATABASE_NAME)
                databaseSha?.let { put("database_sha256", it) }
                put("database_present", databasePresent)
                databaseValid?.let { put("database_valid", it) }
                put("blobs", blobCount)
                put("avatars", avatarCount)
                put("tls", tlsPresent)
                put("created_at_ms", clock.millis())
                put("kind", BackupManifest.KIND_SAFETY)
                put("source", "pre-restore safety snapshot")
                putJsonObject("tree_sha256") {
                    treeHashes.forEach { (label, hash) -> put(label, hash) }
                }
            }
            writeManifest(destination.resolve(BackupInspector.MANIFEST_NAME), manifest)
            Durability.fsyncDirectory(destination, "safety-root")
            Durability.fsyncParent(destination)

            val inspection = BackupInspector.inspect(destination)
            if (!inspection.verified) {
                BackupResult(
                    success = false,
                    destination = destination,
                    message = "The safety backup failed verification: " +
                        inspection.problems.joinToString(" "),
                )
            } else {
                BackupResult(
                    success = true,
                    destination = destination,
                    message = "Safety backup written to $destination " +
                        "(${copied.joinToString(", ").ifBlank { "no live components" }}).",
                )
            }
        } catch (error: Exception) {
            BackupResult(
                success = false,
                destination = destination,
                message = "The safety backup failed: " +
                    (error.message ?: error::class.simpleName.orEmpty()),
            )
        }
    }

    /** True if any configured live component exists on disk. */
    fun hasLiveComponents(config: AppConfig): Boolean = runCatching {
        val live = config.normalized().resolveLivePaths(includeDisabledTls = true)
        pathExistsNoFollow(live.database) ||
            live.tlsDirectory?.let { pathExistsNoFollow(it) } == true ||
            pathExistsNoFollow(live.blobDirectory) ||
            pathExistsNoFollow(live.avatarDirectory)
    }.getOrDefault(false)

    private fun copyTree(source: Path, target: Path) {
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
                if (attributes.isSymbolicLink) {
                    throw IOException("The live tree contains a symbolic link: ${source.relativize(file)}")
                }
                if (!attributes.isRegularFile) {
                    throw IOException("The live tree contains a special file: ${source.relativize(file)}")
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
                Durability.fsyncFile(destination, "safety-${source.fileName}-${source.relativize(file)}")
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
                throw IOException("Could not read the live file ${source.relativize(file)}: ${error.message}")
            }
        })
    }

    private fun writeManifest(path: Path, manifest: JsonObject) {
        val parent = path.parent ?: throw IOException("Safety manifest has no parent: $path")
        val temporary = Files.createTempFile(parent, ".syna-safety-", ".tmp")
        try {
            Files.writeString(
                temporary,
                Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), manifest),
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            Durability.fsyncFile(temporary, "safety-manifest")
            moveRestorePath(temporary, path, replace = true)
            Durability.fsyncParent(path)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun countFiles(root: Path): Int {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return 0
        var count = 0
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(
                file: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isRegularFile) count += 1
                return FileVisitResult.CONTINUE
            }
        })
        return count
    }

    private fun restrict(path: Path, directory: Boolean) {
        if (PlatformPaths.isWindows) return
        runCatching {
            Files.setPosixFilePermissions(
                path,
                PosixFilePermissions.fromString(if (directory) "rwx------" else "rw-------"),
            )
        }
    }
}
