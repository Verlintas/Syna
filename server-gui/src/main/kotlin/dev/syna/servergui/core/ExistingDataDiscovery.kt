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
        val explicitDb = environment["SYNA_DB"]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { PlatformPaths.resolveUserPath(it) }.getOrNull() }
        val candidates = buildList {
            explicitDb?.let(::add)
            add(defaultDataDirectory.resolve("syna.db"))
            add(workingDirectory.resolve("syna.db"))
            add(workingDirectory.resolve("data").resolve("syna.db"))
        }.distinct()

        val database = candidates.firstOrNull(::looksLikeSynaDatabase) ?: return null
        val parent = database.parent ?: defaultDataDirectory
        val environmentPath = { name: String ->
            environment[name]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { runCatching { PlatformPaths.resolveUserPath(it) }.getOrNull() }
        }
        val sibling = { name: String, fallback: Path ->
            val candidate = parent.resolve(name)
            if (Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) candidate else fallback
        }
        val config = AppConfig(
            databasePath = database.toString(),
            tlsDirectory = (
                environmentPath("SYNA_TLS_DIR")
                    ?: sibling("tls", defaultDataDirectory.resolve("tls"))
                ).toString(),
            blobDirectory = (
                environmentPath("SYNA_BLOBS")
                    ?: sibling("blobs", defaultDataDirectory.resolve("blobs"))
                ).toString(),
            avatarDirectory = (
                environmentPath("SYNA_AVATARS")
                    ?: sibling("avatars", defaultDataDirectory.resolve("avatars"))
                ).toString(),
            wizardCompleted = false,
        )
        return Result(config, database)
    }

    /**
     * A cheap, non-SQLite check: SQLite header plus the server's schema marker
     * near the beginning of page 1. This avoids selecting an unrelated SQLite
     * file that happened to be named syna.db.
     */
    private fun looksLikeSynaDatabase(path: Path): Boolean {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false
        val header = ByteArray(16)
        val schema = ByteArray(64 * 1024)
        return runCatching {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                var headerRead = 0
                while (headerRead < header.size) {
                    val read = input.read(header, headerRead, header.size - headerRead)
                    if (read <= 0) break
                    headerRead += read
                }
                if (headerRead != header.size ||
                    !header.contentEquals(SQLITE_HEADER)
                ) {
                    return@use false
                }
                var schemaRead = 0
                while (schemaRead < schema.size) {
                    val read = input.read(schema, schemaRead, schema.size - schemaRead)
                    if (read <= 0) break
                    schemaRead += read
                }
                val text = String(schema, 0, schemaRead, Charsets.ISO_8859_1)
                text.contains("server_meta") || text.contains("mailboxes")
            }
        }.getOrDefault(false)
    }

    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1)
}
