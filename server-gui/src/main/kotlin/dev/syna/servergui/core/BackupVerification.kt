package dev.syna.servergui.core

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class BackupFileEntry(
    val path: String,
    val sha256: String,
    val bytes: Long,
)

/** Parsed `backup.json` from a Syna backup folder. */
data class BackupManifest(
    val database: String,
    val databaseSha256: String?,
    val databasePresent: Boolean,
    val databaseValid: Boolean?,
    val blobs: Int,
    val avatars: Int,
    val tls: Boolean,
    val createdAtMs: Long?,
    val schema: Int? = null,
    val complete: Boolean? = null,
    val serverId: String? = null,
    val kind: String = KIND_MANUAL,
    val source: String = "",
    val treeSha256: Map<String, String> = emptyMap(),
    val files: List<BackupFileEntry> = emptyList(),
    /** True when the folder holds a sealed archive instead of a plaintext tree. */
    val sealed: Boolean = false,
    /** Name of the sealed archive, when [sealed]. */
    val archive: String? = null,
) {
    companion object {
        const val KIND_MANUAL = "manual"
        const val KIND_AUTOMATIC = "automatic"
        const val KIND_SAFETY = "safety"
        val KNOWN_KINDS = setOf(KIND_MANUAL, KIND_AUTOMATIC, KIND_SAFETY)
    }
}

@Serializable
private data class RawBackupFile(
    val path: String? = null,
    val sha256: String? = null,
    val bytes: Long? = null,
)

@Serializable
private data class RawBackupManifest(
    val schema: Int? = null,
    val complete: Boolean? = null,
    @SerialName("server_id") val serverId: String? = null,
    val database: String? = null,
    @SerialName("database_sha256") val databaseSha256: String? = null,
    @SerialName("database_present") val databasePresent: Boolean? = null,
    @SerialName("database_valid") val databaseValid: Boolean? = null,
    val blobs: Int? = null,
    val avatars: Int? = null,
    val tls: Boolean? = null,
    @SerialName("created_at_ms") val createdAtMs: Long? = null,
    val kind: String? = null,
    val source: String? = null,
    @SerialName("tree_sha256") val treeSha256: Map<String, String>? = null,
    val files: List<RawBackupFile>? = null,
    val sealed: Boolean? = null,
    val archive: String? = null,
)

/** Strict reader for the small manifest written by `server/src/backup.rs`. */
object BackupManifestParser {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    fun parse(text: String): BackupManifest {
        val raw = json.decodeFromString(RawBackupManifest.serializer(), text)
        if (raw.schema != null && raw.schema > SUPPORTED_SCHEMA) {
            throw IllegalArgumentException(
                "backup.json schema ${raw.schema} is newer than this app supports " +
                    "(maximum $SUPPORTED_SCHEMA); update the Server GUI.",
            )
        }
        if (raw.schema != null && raw.schema < MIN_SUPPORTED_SCHEMA) {
            throw IllegalArgumentException(
                "backup.json schema ${raw.schema} is too old for this app " +
                    "(minimum $MIN_SUPPORTED_SCHEMA).",
            )
        }
        if (raw.complete == false) {
            throw IllegalArgumentException("backup.json is marked incomplete.")
        }
        val serverId = raw.serverId?.lowercase()
        if (serverId != null && !serverId.matches(SERVER_ID_HEX)) {
            throw IllegalArgumentException("backup.json has an invalid server_id value.")
        }
        val database = raw.database ?: throw IllegalArgumentException(
            "backup.json is missing \"database\".",
        )
        if (database != BackupInspector.DATABASE_NAME) {
            throw IllegalArgumentException(
                "backup.json names \"$database\" instead of \"${BackupInspector.DATABASE_NAME}\".",
            )
        }
        val present = raw.databasePresent ?: true
        val sha = raw.databaseSha256?.lowercase()
        if (present) {
            if (sha == null) {
                throw IllegalArgumentException("backup.json is missing \"database_sha256\".")
            }
            if (!sha.matches(SHA256_HEX)) {
                throw IllegalArgumentException("backup.json has an invalid database_sha256 value.")
            }
        } else if (sha != null && !sha.matches(SHA256_HEX)) {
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
        val sealed = raw.sealed == true
        val archive = raw.archive?.trim()?.takeIf { it.isNotEmpty() }
        if (sealed && !archive.isNullOrEmpty()) {
            if (archive.split('/').any { it == ".." || it.isEmpty() } ||
                Path.of(archive).isAbsolute
            ) {
                throw IllegalArgumentException("backup.json has an unsafe archive name.")
            }
        }
        val kind = raw.kind?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: BackupManifest.KIND_MANUAL
        if (kind !in BackupManifest.KNOWN_KINDS) {
            throw IllegalArgumentException("backup.json has an unknown backup kind \"$kind\".")
        }
        if (!present && kind != BackupManifest.KIND_SAFETY && !sealed) {
            throw IllegalArgumentException(
                "Only a safety backup or a sealed archive may omit the live database.",
            )
        }
        val treeHashes = raw.treeSha256.orEmpty().mapValues { (label, value) ->
            if (label !in BackupInspector.TREE_LABELS) {
                throw IllegalArgumentException("backup.json has an unknown tree_sha256 entry \"$label\".")
            }
            if (!value.matches(SHA256_HEX)) {
                throw IllegalArgumentException("backup.json has an invalid tree_sha256 value for $label.")
            }
            value.lowercase()
        }
        val fileEntries = raw.files.orEmpty()
        if (fileEntries.size > BackupInspector.MAX_TREE_ENTRIES * 3) {
            throw IllegalArgumentException("backup.json lists too many files.")
        }
        val files = fileEntries.map { entry ->
            val path = entry.path?.replace('\\', '/')?.trim().orEmpty()
            if (path.isEmpty() || Path.of(path).isAbsolute ||
                path.split('/').any { it == ".." || it == "." || it.isEmpty() }
            ) {
                throw IllegalArgumentException("backup.json has an unsafe file path \"$path\".")
            }
            val first = path.substringBefore('/')
            if (first !in BackupInspector.TREE_LABELS) {
                throw IllegalArgumentException("backup.json file \"$path\" is outside a backup tree.")
            }
            val sha = entry.sha256?.lowercase()
                ?: throw IllegalArgumentException("backup.json file \"$path\" is missing sha256.")
            if (!sha.matches(SHA256_HEX)) {
                throw IllegalArgumentException("backup.json file \"$path\" has an invalid SHA-256.")
            }
            val bytes = entry.bytes
                ?: throw IllegalArgumentException("backup.json file \"$path\" is missing bytes.")
            if (bytes < 0) {
                throw IllegalArgumentException("backup.json file \"$path\" has a negative size.")
            }
            BackupFileEntry(path, sha, bytes)
        }
        return BackupManifest(
            database = database,
            databaseSha256 = sha,
            databasePresent = present,
            databaseValid = raw.databaseValid,
            blobs = blobs,
            avatars = avatars,
            tls = tls,
            createdAtMs = raw.createdAtMs,
            schema = raw.schema,
            complete = raw.complete,
            serverId = serverId,
            kind = kind,
            source = raw.source.orEmpty().take(MAX_SOURCE_CHARS),
            treeSha256 = treeHashes,
            files = files,
            sealed = sealed,
            archive = archive,
        )
    }

    private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")
    private val SERVER_ID_HEX = Regex("[0-9a-fA-F]{32}")
    private const val SUPPORTED_SCHEMA = 2
    private const val MIN_SUPPORTED_SCHEMA = 1
    private const val MAX_SOURCE_CHARS = 200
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
    val databaseHeaderValid: Boolean = false,
    val blobCount: Int = 0,
    val avatarCount: Int = 0,
    val tlsPresent: Boolean = false,
    val treeSha256: Map<String, String> = emptyMap(),
    val problems: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    val verified: Boolean
        get() = problems.isEmpty()

    val databaseVerified: Boolean
        get() = manifest != null &&
            manifest.databasePresent &&
            databaseSha256 != null &&
            databaseSha256.equals(manifest.databaseSha256, ignoreCase = true)
}

/**
 * Read-only verification of a backup folder: manifest, required files,
 * database SHA-256/header, per-tree aggregate hashes, TLS parseability, counts,
 * and symlink safety. The source tree is never modified.
 */
object BackupInspector {
    const val MANIFEST_NAME = "backup.json"
    const val DATABASE_NAME = "syna.db"
    const val TLS_DIRECTORY = "tls"
    const val BLOB_DIRECTORY = "blobs"
    const val AVATAR_DIRECTORY = "avatars"
    const val TLS_KEY = "key.pem"
    const val TLS_CERT = "cert.pem"
    const val MAX_MANIFEST_BYTES = 4L * 1024L * 1024L
    const val MAX_TREE_ENTRIES = 100_000
    const val SEALED_ARCHIVE_NAME = "backup.syna-backup"
    /** Magic bytes at the start of every sealed archive (`SYNABKP\0`). */
    val SEALED_MAGIC = byteArrayOf(0x53, 0x59, 0x4E, 0x41, 0x42, 0x4B, 0x50, 0x00)
    /** Header + header tag + one empty end frame: the smallest possible archive. */
    const val SEALED_HEADER_BYTES = 8 + 2 + 4 + 4 + 4 + 16 + 12 + 16
    val TREE_LABELS = listOf(TLS_DIRECTORY, BLOB_DIRECTORY, AVATAR_DIRECTORY)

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
        if (manifest?.sealed == true) {
            return inspectSealed(root, manifest, problems)
        }
        val database = root.resolve(DATABASE_NAME)
        var databaseSha256: String? = null
        var databaseBytes: Long? = null
        var databaseHeaderValid = false
        val databaseExpected = manifest?.databasePresent ?: true

        when {
            !databaseExpected -> {
                if (Files.exists(database, LinkOption.NOFOLLOW_LINKS)) {
                    warnings += "$DATABASE_NAME exists even though the safety manifest records no live database."
                }
            }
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
                databaseHeaderValid = hasSqliteHeader(database)
                if (manifest != null && databaseSha256 != null &&
                    !databaseSha256.equals(manifest.databaseSha256, ignoreCase = true)
                ) {
                    problems += "Database SHA-256 does not match backup.json. " +
                        "Expected ${manifest.databaseSha256}, computed $databaseSha256."
                }
                when {
                    manifest?.databaseValid == true && !databaseHeaderValid ->
                        problems += "$DATABASE_NAME does not begin with a SQLite header."
                    !databaseHeaderValid && manifest?.kind == BackupManifest.KIND_SAFETY ->
                        warnings += "$DATABASE_NAME did not have a SQLite header when the safety copy was made."
                    !databaseHeaderValid ->
                        problems += "$DATABASE_NAME does not begin with a SQLite header."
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
                    val keyOk = tlsFileCheck(key, TLS_DIRECTORY + "/" + TLS_KEY, key = true, problems)
                    val certOk = tlsFileCheck(cert, TLS_DIRECTORY + "/" + TLS_CERT, key = false, problems)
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
            if (manifest.treeSha256.isEmpty()) {
                warnings += "backup.json has no per-tree SHA-256 values; only file counts were checked."
            }
        }

        if (manifest != null && manifest.files.isNotEmpty()) {
            manifest.files.forEach { entry ->
                val file = root.resolve(entry.path)
                when {
                    Files.isSymbolicLink(file) ->
                        problems += "backup.json file ${entry.path} is a symbolic link."
                    !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) ->
                        problems += "backup.json file ${entry.path} is missing."
                    else -> {
                        val size = runCatching { Files.size(file) }.getOrNull()
                        if (size != entry.bytes) {
                            problems += "backup.json file ${entry.path} has size $size, " +
                                "expected ${entry.bytes}."
                        } else {
                            val actual = runCatching { sha256(file) }.getOrNull()
                            if (actual == null || !actual.equals(entry.sha256, ignoreCase = true)) {
                                problems += "backup.json file ${entry.path} SHA-256 does not match."
                            }
                        }
                    }
                }
            }
        }

        val treeHashes = mutableMapOf<String, String>()
        if (manifest != null) {
            TREE_LABELS.forEach { label ->
                val directory = root.resolve(label)
                val expected = manifest.treeSha256[label]
                if (expected == null && label != TLS_DIRECTORY) {
                    // Counts still apply; legacy manifests simply carry no hash.
                }
                val actual = try {
                    if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                        treeSha256(directory)
                    } else {
                        treeSha256(emptyList())
                    }
                } catch (error: Exception) {
                    problems += "Could not hash the $label tree: ${error.message ?: "I/O error"}"
                    null
                }
                if (actual != null) {
                    treeHashes[label] = actual
                    if (expected != null && !actual.equals(expected, ignoreCase = true)) {
                        problems += "The $label tree SHA-256 does not match backup.json. " +
                            "Expected $expected, computed $actual."
                    }
                }
            }
        }

        return BackupInspection(
            source = root,
            manifest = manifest,
            databaseSha256 = databaseSha256,
            databaseBytes = databaseBytes,
            databaseHeaderValid = databaseHeaderValid,
            blobCount = blobCount,
            avatarCount = avatarCount,
            tlsPresent = tlsPresent,
            treeSha256 = treeHashes,
            problems = problems,
            warnings = warnings,
        )
    }

    /**
     * Verifies a sealed folder: the archive must exist as a regular file, and
     * the clear manifest must name it. The archive itself is authenticated by
     * the relay at restore with the passphrase, so this check cannot verify its
     * contents and says so instead of pretending the file hashes were checked.
     */
    private fun inspectSealed(
        root: Path,
        manifest: BackupManifest,
        problems: MutableList<String>,
    ): BackupInspection {
        val warnings = mutableListOf<String>()
        val name = manifest.archive
        if (name.isNullOrBlank()) {
            problems += "backup.json says the backup is sealed but names no archive."
            return BackupInspection(source = root, manifest = manifest, problems = problems)
        }
        val archive = root.resolve(name).normalize()
        if (!archive.startsWith(root)) {
            problems += "backup.json names an archive outside the backup folder."
            return BackupInspection(source = root, manifest = manifest, problems = problems)
        }
        when {
            Files.isSymbolicLink(archive) ->
                problems += "$name is a symbolic link; backups must contain a regular file."
            !Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS) ->
                problems += "$name is missing from the backup folder."
            else -> {
                val size = runCatching { Files.size(archive) }.getOrNull() ?: 0L
                if (size < SEALED_HEADER_BYTES) {
                    problems += "$name is too small to be a sealed archive."
                }
                val header = runCatching {
                    Files.newInputStream(archive, LinkOption.NOFOLLOW_LINKS).use { input ->
                        val buffer = ByteArray(8)
                        val read = input.read(buffer)
                        if (read < 8) null else buffer
                    }
                }.getOrNull()
                if (header == null || !header.contentEquals(SEALED_MAGIC)) {
                    problems += "$name is not a sealed Syna backup archive."
                }
            }
        }
        if (Files.exists(root.resolve(DATABASE_NAME), LinkOption.NOFOLLOW_LINKS)) {
            problems += "The folder contains a plaintext $DATABASE_NAME beside the sealed archive; " +
                "delete it before copying the folder anywhere."
        }
        if (Files.exists(root.resolve(TLS_DIRECTORY), LinkOption.NOFOLLOW_LINKS)) {
            problems += "The folder contains a plaintext $TLS_DIRECTORY/ beside the sealed archive; " +
                "delete it before copying the folder anywhere."
        }
        warnings += "This folder is sealed. Decryption, manifest authentication, file hashes, " +
            "TLS pairing, and the server ID are verified by the relay when you restore; " +
            "the Server GUI cannot read them without the passphrase."
        return BackupInspection(
            source = root,
            manifest = manifest,
            databaseSha256 = manifest.databaseSha256,
            blobCount = manifest.blobs.toInt(),
            avatarCount = manifest.avatars.toInt(),
            tlsPresent = manifest.tls,
            warnings = warnings,
            problems = problems,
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

    /**
     * Aggregate hash over sorted relative names, file sizes, and file hashes.
     * Two trees with the same shape and bytes produce the same value.
     */
    fun treeSha256(root: Path): String {
        val entries = mutableListOf<Pair<String, Long>>()
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return treeSha256(emptyList())
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(
                file: Path,
                attributes: BasicFileAttributes,
            ): FileVisitResult {
                if (attributes.isSymbolicLink) {
                    throw IOException("symbolic link in tree: ${root.relativize(file)}")
                }
                if (!attributes.isRegularFile) {
                    throw IOException("special file in tree: ${root.relativize(file)}")
                }
                entries += root.relativize(file).toString().replace('\\', '/') to attributes.size()
                if (entries.size > MAX_TREE_ENTRIES) {
                    throw IOException("tree has more than $MAX_TREE_ENTRIES files")
                }
                return FileVisitResult.CONTINUE
            }
        })
        return treeSha256(entries.map { (relative, size) ->
            Triple(relative, size, sha256(root.resolve(relative)))
        })
    }

    private fun treeSha256(entries: List<Triple<String, Long, String>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        entries.sortedBy { it.first }.forEach { (relative, size, hash) ->
            digest.update("f\u0000$relative\u0000$size\u0000$hash\n".toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    fun hasSqliteHeader(path: Path): Boolean {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false
        val expected = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        val actual = runCatching {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(expected.size)
                var read = 0
                while (read < buffer.size) {
                    val count = input.read(buffer, read, buffer.size - read)
                    if (count < 0) break
                    read += count
                }
                buffer.copyOf(read)
            }
        }.getOrNull() ?: return false
        return actual.contentEquals(expected)
    }

    /**
     * Adds GUI-owned metadata (`kind`, `source`, raw component hashes) to a
     * server-written manifest after a successful backup. The server ignores the
     * extra keys; the GUI uses them for retention and deeper verification.
     */
    fun enrich(root: Path, kind: String, source: String) {
        if (kind !in BackupManifest.KNOWN_KINDS) {
            throw IllegalArgumentException("Unknown backup kind: $kind")
        }
        val manifestPath = root.resolve(MANIFEST_NAME)
        if (Files.isSymbolicLink(manifestPath) ||
            !Files.isRegularFile(manifestPath, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("Backup manifest is missing or not a regular file: $manifestPath")
        }
        val existing = Json { ignoreUnknownKeys = true }
            .parseToJsonElement(Files.readString(manifestPath))
            .jsonObject
        if (existing["sealed"]?.jsonPrimitive?.contentOrNull == "true") {
            // A sealed folder has no plaintext tree to hash, and rewriting the
            // server's hashes would break the archive's authenticated manifest.
            // Only the GUI-owned labels are added.
            val merged = buildJsonObject {
                existing.forEach { (key, value) -> put(key, value) }
                put("kind", kind)
                put("source", source.take(200))
            }
            writeJsonAtomically(manifestPath, merged)
            return
        }
        val database = root.resolve(DATABASE_NAME)
        val databasePresent = Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)
        val databaseSha = if (databasePresent) sha256(database) else null
        val databaseValid = if (databasePresent) hasSqliteHeader(database) else null
        val blobCount = countRegularFiles(root.resolve(BLOB_DIRECTORY))
        val avatarCount = countRegularFiles(root.resolve(AVATAR_DIRECTORY))
        val tls = Files.isDirectory(root.resolve(TLS_DIRECTORY), LinkOption.NOFOLLOW_LINKS)
        val treeHashes = buildMap {
            TREE_LABELS.forEach { label ->
                val directory = root.resolve(label)
                if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    put(label, treeSha256(directory))
                }
            }
        }
        fun existingString(key: String): String? =
            (existing[key] as? JsonPrimitive)?.contentOrNull
        fun existingBoolean(key: String): Boolean? =
            existingString(key)?.toBooleanStrictOrNull()
        val merged = buildJsonObject {
            existing.forEach { (key, value) -> put(key, value) }
            put("database", DATABASE_NAME)
            // Preserve server-written values so verification still catches a
            // wrong hash or count instead of silently replacing it.
            databaseSha?.let { put("database_sha256", existingString("database_sha256") ?: it) }
            put("database_present", existingBoolean("database_present") ?: databasePresent)
            databaseValid?.let { put("database_valid", existingBoolean("database_valid") ?: it) }
            put("blobs", existingString("blobs")?.toIntOrNull() ?: blobCount)
            put("avatars", existingString("avatars")?.toIntOrNull() ?: avatarCount)
            put("tls", existingBoolean("tls") ?: tls)
            put("kind", kind)
            put("source", source.take(200))
            put("tree_sha256", buildJsonObject {
                treeHashes.forEach { (label, hash) -> put(label, hash) }
            })
        }
        writeJsonAtomically(manifestPath, merged)
    }

    private fun countRegularFiles(root: Path): Int {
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

    private fun writeJsonAtomically(path: Path, value: JsonObject) {
        val parent = path.parent ?: throw IOException("Manifest path has no parent: $path")
        val temporary = Files.createTempFile(parent, ".backup-json-", ".tmp")
        try {
            Files.writeString(
                temporary,
                Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), value),
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            Durability.fsyncFile(temporary, "backup-manifest")
            try {
                Files.move(
                    temporary,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
            }
            Durability.fsyncParent(path)
        } finally {
            Files.deleteIfExists(temporary)
        }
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
                val size = Files.size(path)
                if (size > MAX_MANIFEST_BYTES) {
                    problems += "$MANIFEST_NAME is larger than ${MAX_MANIFEST_BYTES} bytes."
                    null
                } else {
                    BackupManifestParser.parse(Files.readString(path))
                }
            } catch (error: Exception) {
                problems += "$MANIFEST_NAME is invalid: ${error.message ?: error::class.simpleName.orEmpty()}"
                null
            }
        }
    }

    private fun tlsFileCheck(
        path: Path,
        label: String,
        key: Boolean,
        problems: MutableList<String>,
    ): Boolean {
        if (Files.isSymbolicLink(path)) {
            problems += "$label is a symbolic link."
            return false
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            problems += "$label is missing."
            return false
        }
        return try {
            val bytes = Files.readAllBytes(path)
            if (bytes.isEmpty()) {
                problems += "$label is empty."
                return false
            }
            val text = bytes.toString(Charsets.US_ASCII)
            if (key) {
                if (!text.contains("-----BEGIN") || !text.contains("PRIVATE KEY-----") ||
                    !text.contains("-----END")
                ) {
                    problems += "$label is not a PEM private key."
                    return false
                }
                val body = pemBody(text)
                if (body == null || java.util.Base64.getMimeDecoder().decode(body).isEmpty()) {
                    problems += "$label has an empty PEM private-key body."
                    return false
                }
            } else {
                if (!text.contains("-----BEGIN CERTIFICATE-----") ||
                    !text.contains("-----END CERTIFICATE-----")
                ) {
                    problems += "$label is not a PEM certificate."
                    return false
                }
                CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream())
            }
            true
        } catch (error: Exception) {
            problems += "$label could not be parsed: ${error.message ?: error::class.simpleName.orEmpty()}"
            false
        }
    }

    private fun pemBody(text: String): String? {
        val begin = text.indexOf("-----BEGIN")
        val headerEnd = text.indexOf("-----", begin + 10)
        val end = text.indexOf("-----END", headerEnd + 5)
        if (begin < 0 || headerEnd < 0 || end < 0) return null
        return text.substring(headerEnd + 5, end).trim().takeIf { it.isNotEmpty() }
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
