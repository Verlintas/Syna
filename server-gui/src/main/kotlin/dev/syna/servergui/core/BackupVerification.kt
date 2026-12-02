package dev.syna.servergui.core

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Parsed `backup.json` from a Syna backup folder. */
data class BackupManifest(
    val database: String,
    val databaseSha256: String,
    val blobs: Int,
    val avatars: Int,
    val tls: Boolean,
    val createdAtMs: Long?,
)

@Serializable
private data class RawBackupManifest(
    val database: String? = null,
    @SerialName("database_sha256") val databaseSha256: String? = null,
    val blobs: Int? = null,
    val avatars: Int? = null,
    val tls: Boolean? = null,
    @SerialName("created_at_ms") val createdAtMs: Long? = null,
)

/** Strict reader for the small manifest written by `server/src/backup.rs`. */
object BackupManifestParser {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    fun parse(text: String): BackupManifest {
        val raw = json.decodeFromString(RawBackupManifest.serializer(), text)
        val database = raw.database ?: throw IllegalArgumentException(
            "backup.json is missing \"database\".",
        )
        if (database != BackupInspector.DATABASE_NAME) {
            throw IllegalArgumentException(
                "backup.json names \"$database\" instead of \"${BackupInspector.DATABASE_NAME}\".",
            )
        }
        val sha = raw.databaseSha256 ?: throw IllegalArgumentException(
            "backup.json is missing \"database_sha256\".",
        )
        if (!sha.matches(SHA256_HEX)) {
            throw IllegalArgumentException("backup.json has an invalid database_sha256 value.")
        }
        val blobs = raw.blobs ?: throw IllegalArgumentException(
            "backup.json is missing \"blobs\".",
        )
        val avatars = raw.avatars ?: throw IllegalArgumentException(
            "backup.json is missing \"avatars\".",
        )
        if (blobs < 0 || avatars < 0) {
            throw IllegalArgumentException("backup.json file counts must not be negative.")
        }
        val tls = raw.tls ?: throw IllegalArgumentException(
            "backup.json is missing \"tls\".",
        )
        if (raw.createdAtMs != null && raw.createdAtMs < 0) {
            throw IllegalArgumentException("backup.json has an invalid created_at_ms value.")
        }
        return BackupManifest(
            database = database,
            databaseSha256 = sha.lowercase(),
            blobs = blobs,
            avatars = avatars,
            tls = tls,
            createdAtMs = raw.createdAtMs,
        )
    }

    private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")
}

/**
 * Result of reading and checking a backup folder without changing it.
 *
 * [problems] must be empty before a restore is allowed. [warnings] are
 * informational and do not block a restore.
 */
data class BackupInspection(
    val source: Path,
    val manifest: BackupManifest? = null,
    val databaseSha256: String? = null,
    val databaseBytes: Long? = null,
    val blobCount: Int = 0,
    val avatarCount: Int = 0,
    val tlsPresent: Boolean = false,
    val problems: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val verified: Boolean
        get() = problems.isEmpty()

    val databaseVerified: Boolean
        get() = manifest != null &&
            databaseSha256 != null &&
            databaseSha256.equals(manifest.databaseSha256, ignoreCase = true)
}

/**
 * Read-only verification of a backup folder: manifest, required files,
 * SHA-256, counts, and symlink safety. The source tree is never modified.
 */
object BackupInspector {
    const val MANIFEST_NAME = "backup.json"
    const val DATABASE_NAME = "syna.db"
    const val TLS_DIRECTORY = "tls"
    const val BLOB_DIRECTORY = "blobs"
    const val AVATAR_DIRECTORY = "avatars"
    const val TLS_KEY = "key.pem"
    const val TLS_CERT = "cert.pem"

    fun inspect(source: Path): BackupInspection {
        val root = source.toAbsolutePath().normalize()
        val problems = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (Files.isSymbolicLink(root)) {
            problems += "The selected backup folder is a symbolic link; choose its real folder."
        } else if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            problems += "The selected backup path is not a folder: $root"
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return BackupInspection(source = root, problems = problems)
        }

        val manifest = readManifest(root, problems)
        val database = root.resolve(DATABASE_NAME)
        var databaseSha256: String? = null
        var databaseBytes: Long? = null

        when {
            Files.isSymbolicLink(database) -> problems += "$DATABASE_NAME is a symbolic link; backups must contain a regular file."
            !Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS) ->
                problems += "$DATABASE_NAME is missing from the backup folder."
            else -> {
                databaseBytes = runCatching { Files.size(database) }.getOrNull()
                databaseSha256 = try {
                    sha256(database)
                } catch (error: Exception) {
                    problems += "Could not read $DATABASE_NAME: ${error.message ?: "I/O error"}"
                    null
                }
                if (manifest != null && databaseSha256 != null &&
                    !databaseSha256.equals(manifest.databaseSha256, ignoreCase = true)
                ) {
                    problems += "Database SHA-256 does not match backup.json. " +
                        "Expected ${manifest.databaseSha256}, computed $databaseSha256."
                }
            }
        }

        var tlsPresent = false
        if (manifest?.tls == true) {
            val tls = root.resolve(TLS_DIRECTORY)
            when {
                Files.isSymbolicLink(tls) -> problems += "$TLS_DIRECTORY is a symbolic link; backups must contain a real directory."
                !Files.isDirectory(tls, LinkOption.NOFOLLOW_LINKS) ->
                    problems += "backup.json says TLS is included, but $TLS_DIRECTORY/ is missing."
                else -> {
                    val key = tls.resolve(TLS_KEY)
                    val cert = tls.resolve(TLS_CERT)
                    val keyOk = when {
                        Files.isSymbolicLink(key) -> {
                            problems += "$TLS_DIRECTORY/$TLS_KEY is a symbolic link."
                            false
                        }
                        !Files.isRegularFile(key, LinkOption.NOFOLLOW_LINKS) -> {
                            problems += "$TLS_DIRECTORY/$TLS_KEY is missing."
                            false
                        }
                        else -> true
                    }
                    val certOk = when {
                        Files.isSymbolicLink(cert) -> {
                            problems += "$TLS_DIRECTORY/$TLS_CERT is a symbolic link."
                            false
                        }
                        !Files.isRegularFile(cert, LinkOption.NOFOLLOW_LINKS) -> {
                            problems += "$TLS_DIRECTORY/$TLS_CERT is missing."
                            false
                        }
                        else -> true
                    }
                    tlsPresent = keyOk && certOk
                    scanTree(tls, TLS_DIRECTORY, problems)
                }
            }
        } else if (manifest != null && Files.exists(root.resolve(TLS_DIRECTORY), LinkOption.NOFOLLOW_LINKS)) {
            warnings += "The folder contains $TLS_DIRECTORY/, but backup.json says TLS was not included; it will not be restored."
        }

        val blobCount = if (manifest == null) {
            0
        } else {
            scanTree(root.resolve(BLOB_DIRECTORY), BLOB_DIRECTORY, problems)
        }
        val avatarCount = if (manifest == null) {
            0
        } else {
            scanTree(root.resolve(AVATAR_DIRECTORY), AVATAR_DIRECTORY, problems)
        }

        if (manifest != null) {
            if (blobCount != manifest.blobs) {
                problems += "backup.json records ${manifest.blobs} blob files, but $blobCount were found."
            }
            if (avatarCount != manifest.avatars) {
                problems += "backup.json records ${manifest.avatars} avatar files, but $avatarCount were found."
            }
        }

        return BackupInspection(
            source = root,
            manifest = manifest,
            databaseSha256 = databaseSha256,
            databaseBytes = databaseBytes,
            blobCount = blobCount,
            avatarCount = avatarCount,
            tlsPresent = tlsPresent,
            problems = problems,
            warnings = warnings,
        )
    }

    fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun readManifest(root: Path, problems: MutableList<String>): BackupManifest? {
        val path = root.resolve(MANIFEST_NAME)
        return when {
            Files.isSymbolicLink(path) -> {
                problems += "$MANIFEST_NAME is a symbolic link; backups must contain a regular file."
                null
            }
            !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) -> {
                problems += "$MANIFEST_NAME is missing from the backup folder."
                null
            }
            else -> try {
                BackupManifestParser.parse(Files.readString(path))
            } catch (error: Exception) {
                problems += "$MANIFEST_NAME is invalid: ${error.message ?: error::class.simpleName.orEmpty()}"
                null
            }
        }
    }

    /**
     * Counts regular files and records symlinks or special files. Missing
     * directories are treated as empty, matching the Rust backup writer.
     */
    private fun scanTree(
        root: Path,
        label: String,
        problems: MutableList<String>,
    ): Int {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return 0
        if (Files.isSymbolicLink(root)) {
            problems += "$label is a symbolic link; backups must contain a real directory."
            return 0
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            problems += "$label is not a directory."
            return 0
        }

        var count = 0
        try {
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    directory: Path,
                    attributes: BasicFileAttributes,
                ): FileVisitResult {
                    if (attributes.isSymbolicLink) {
                        problems += "$label contains a symbolic link: ${root.relativize(directory)}"
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(
                    file: Path,
                    attributes: BasicFileAttributes,
                ): FileVisitResult {
                    when {
                        attributes.isSymbolicLink ->
                            problems += "$label contains a symbolic link: ${root.relativize(file)}"
                        attributes.isRegularFile -> count += 1
                        else -> problems += "$label contains an unsupported special file: ${root.relativize(file)}"
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
                    problems += "Could not inspect $label/${root.relativize(file)}: ${error.message ?: "I/O error"}"
                    return FileVisitResult.CONTINUE
                }
            })
        } catch (error: Exception) {
            problems += "Could not inspect $label: ${error.message ?: "I/O error"}"
        }
        return count
    }
}
