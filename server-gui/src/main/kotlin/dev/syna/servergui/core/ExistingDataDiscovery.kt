package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Finds an existing relay data directory when the GUI config file is absent.
 *
 * This is an upgrade/first-launch aid, not a migration: it only points the
 * wizard at a real Syna database and its likely sibling TLS/blob/avatar
 * directories. The user still reviews the paths before the relay starts. An
 * existing config file is always authoritative and is never replaced by this
 * discovery.
 */
object ExistingDataDiscovery {
    data class Result(
        val config: AppConfig,
        val database: Path,
    )

    fun discover(
        defaultDataDirectory: Path = PlatformPaths.dataDirectory(),
        workingDirectory: Path = Path.of("").toAbsolutePath(),
        environment: Map<String, String> = System.getenv(),
    ): Result? {
        val environmentPath = { name: String ->
            environment[name]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { runCatching { PlatformPaths.resolveUserPath(it) }.getOrNull() }
        }
        val explicitDb = environmentPath("SYNA_DB")
        val explicitRoot = environmentPath("SYNA_DATA_ROOT")
        val candidates = buildList {
            explicitDb?.let(::add)
            explicitRoot?.let { add(it.resolve(DataRootLayout.DATABASE_NAME)) }
            add(defaultDataDirectory.resolve(DataRootLayout.DATABASE_NAME))
            add(workingDirectory.resolve(DataRootLayout.DATABASE_NAME))
            add(workingDirectory.resolve("data").resolve(DataRootLayout.DATABASE_NAME))
        }.distinct()

        val database = candidates.firstOrNull(::looksLikeSynaDatabase) ?: return null
        val parent = database.parent ?: defaultDataDirectory
        val sibling = { name: String, fallback: Path ->
            val candidate = parent.resolve(name)
            if (Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) candidate else fallback
        }
        val base = AppConfig(
            databasePath = database.toString(),
            tlsDirectory = (
                environmentPath("SYNA_TLS_DIR")
                    ?: sibling(DataRootLayout.TLS_DIRECTORY, defaultDataDirectory.resolve("tls"))
                ).toString(),
            blobDirectory = (
                environmentPath("SYNA_BLOBS")
                    ?: sibling(DataRootLayout.BLOB_DIRECTORY, defaultDataDirectory.resolve("blobs"))
                ).toString(),
            avatarDirectory = (
                environmentPath("SYNA_AVATARS")
                    ?: sibling(DataRootLayout.AVATAR_DIRECTORY, defaultDataDirectory.resolve("avatars"))
                ).toString(),
            wizardCompleted = false,
        )
        // When the detected components really are one root's layout, persist
        // the root too so later edits keep the four paths together.
        val layout = runCatching { DataRootLayout.forRoot(parent) }.getOrNull()
        val config = if (layout != null && DataRootLayout.matches(base, layout)) {
            base.copy(storageRoot = layout.root.toString())
        } else {
            base
        }
        return Result(config, database)
    }

    /**
     * A cheap, non-SQLite check: SQLite header plus the server's schema marker
     * in page 1 or in an uncheckpointed WAL. The relay can be killed before a
     * checkpoint, so looking only at `syna.db` would miss a real database whose
     * schema still lives in `syna.db-wal`.
     */
    internal fun looksLikeSynaDatabase(path: Path): Boolean {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false
        val header = ByteArray(16)
        val headerRead = runCatching {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                input.readNBytes(header, 0, header.size)
            }
        }.getOrDefault(0)
        if (headerRead != header.size || !header.contentEquals(SQLITE_HEADER)) return false
        if (fileHasMarker(path, MAIN_SCHEMA_SCAN_BYTES)) return true
        val wal = Path.of("$path-wal")
        return fileHasMarker(wal, WAL_SCHEMA_SCAN_BYTES)
    }

    private fun fileHasMarker(path: Path, maxBytes: Long): Boolean {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false
        return runCatching {
            val size = Files.size(path)
            val bytes = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                input.readNBytes(minOf(size, maxBytes).toInt())
            }
            val text = String(bytes, Charsets.ISO_8859_1)
            SCHEMA_MARKERS.any(text::contains)
        }.getOrDefault(false)
    }

    private const val MAIN_SCHEMA_SCAN_BYTES = 64L * 1024L
    private const val WAL_SCHEMA_SCAN_BYTES = 16L * 1024L * 1024L
    private val SCHEMA_MARKERS = listOf("server_meta", "mailboxes")

    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1)
}
