package dev.syna.servergui.core

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.net.InetAddress
import java.net.URI
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Non-secret GUI preferences. Pairing codes, tokens, and keys never belong
 * here.
 */
@Serializable
data class AppConfig(
    val schemaVersion: Int = SCHEMA_VERSION,
    val databasePath: String = PlatformPaths.defaultDatabasePath().toString(),
    val bindAddress: String = DEFAULT_BIND,
    val tlsEnabled: Boolean = true,
    val tlsDirectory: String = PlatformPaths.defaultTlsDirectory().toString(),
    val blobDirectory: String = PlatformPaths.defaultBlobDirectory().toString(),
    val avatarDirectory: String = PlatformPaths.defaultAvatarDirectory().toString(),
    val advertisedUrl: String = "",
    val serverBinaryPath: String = "",
    val wizardCompleted: Boolean = false,
    val language: LanguagePreference = LanguagePreference.SYSTEM,
    val autoBackupEnabled: Boolean = false,
    val autoBackupDestination: String = "",
    val autoBackupIntervalHours: Int = BackupSchedule.DEFAULT_INTERVAL_HOURS,
    val autoBackupRetention: Int = BackupSchedule.DEFAULT_RETENTION,
    /** Epoch milliseconds; `0` means no automatic backup has run yet. */
    val autoBackupLastRunEpochMs: Long = 0L,
    /** Epoch milliseconds; `0` means the scheduler must choose one. */
    val autoBackupNextRunEpochMs: Long = 0L,
    val autoBackupLastSucceeded: Boolean = false,
    val autoBackupLastResult: String = "",
) {
    fun normalized(): AppConfig = copy(
        databasePath = databasePath.trim(),
        bindAddress = bindAddress.trim(),
        tlsDirectory = tlsDirectory.trim(),
        blobDirectory = blobDirectory.trim(),
        avatarDirectory = avatarDirectory.trim(),
        advertisedUrl = advertisedUrl.trim().trimEnd('/'),
        serverBinaryPath = serverBinaryPath.trim(),
        autoBackupDestination = autoBackupDestination.trim(),
        autoBackupIntervalHours = BackupSchedule.clampIntervalHours(autoBackupIntervalHours),
        autoBackupRetention = BackupSchedule.clampRetention(autoBackupRetention),
        autoBackupLastRunEpochMs = autoBackupLastRunEpochMs.coerceAtLeast(0L),
        autoBackupNextRunEpochMs = if (autoBackupEnabled) {
            autoBackupNextRunEpochMs.coerceAtLeast(0L)
        } else {
            0L
        },
        autoBackupLastResult = autoBackupLastResult.trim().take(MAX_BACKUP_RESULT_CHARS),
    )

    /**
     * Validates only the automatic-backup schedule so the Backup card can
     * save it while the relay is running. Server start uses [validate], which
     * deliberately ignores scheduling preferences.
     */
    fun validateAutoBackup(): String? {
        if (autoBackupIntervalHours !in
            BackupSchedule.MIN_INTERVAL_HOURS..BackupSchedule.MAX_INTERVAL_HOURS
        ) {
            return "The automatic backup interval must be between " +
                "${BackupSchedule.MIN_INTERVAL_HOURS} and ${BackupSchedule.MAX_INTERVAL_HOURS} hours."
        }
        if (autoBackupRetention !in
            BackupSchedule.MIN_RETENTION..BackupSchedule.MAX_RETENTION
        ) {
            return "Keep between ${BackupSchedule.MIN_RETENTION} and " +
                "${BackupSchedule.MAX_RETENTION} automatic backups."
        }
        if (!autoBackupEnabled) return null

        if (autoBackupDestination.isBlank()) {
            return "Choose a destination folder for automatic backups."
        }
        val destination = runCatching {
            PlatformPaths.resolveUserPath(autoBackupDestination)
        }.getOrElse {
            return "The automatic backup destination is not valid: " +
                (it.message ?: "invalid path")
        }
        if (Files.exists(destination) && !Files.isDirectory(destination)) {
            return "The automatic backup destination is not a directory."
        }
        return null
    }

    /** A plain-language validation error, or null when the values look usable. */
    fun validate(): String? {
        if (databasePath.isBlank()) return "Choose a database file path."

        val database = runCatching { PlatformPaths.resolveUserPath(databasePath) }.getOrElse {
            return "The database path is not valid: ${it.message ?: "invalid path"}"
        }
        val parent = database.parent
        if (parent != null && Files.exists(parent) && !Files.isDirectory(parent)) {
            return "The database path's parent is not a directory."
        }

        if (blobDirectory.isBlank()) return "Choose a blob storage directory."
        val blobs = runCatching { PlatformPaths.resolveUserPath(blobDirectory) }.getOrElse {
            return "The blob directory is not valid: ${it.message ?: "invalid path"}"
        }
        if (Files.exists(blobs) && !Files.isDirectory(blobs)) {
            return "The blob path is not a directory."
        }

        if (avatarDirectory.isBlank()) return "Choose an avatar storage directory."
        val avatars = runCatching { PlatformPaths.resolveUserPath(avatarDirectory) }.getOrElse {
            return "The avatar directory is not valid: ${it.message ?: "invalid path"}"
        }
        if (Files.exists(avatars) && !Files.isDirectory(avatars)) {
            return "The avatar path is not a directory."
        }

        var tls: Path? = null
        if (tlsEnabled && tlsDirectory.isBlank()) {
            return "Choose a TLS certificate directory."
        }
        if (tlsDirectory.isNotBlank()) {
            tls = runCatching { PlatformPaths.resolveUserPath(tlsDirectory) }.getOrElse {
                return "The TLS directory is not valid: ${it.message ?: "invalid path"}"
            }
            if (tlsEnabled && Files.exists(tls) && !Files.isDirectory(tls)) {
                return "The TLS path is not a directory."
            }
        }

        val livePaths = buildList {
            add("database path" to database)
            tls?.let { add("TLS directory" to it) }
            add("blob directory" to blobs)
            add("avatar directory" to avatars)
        }
        livePathOverlap(livePaths)?.let { return it }

        if (advertisedUrl.isNotBlank()) {
            if (advertisedUrl.any { it.isWhitespace() }) {
                return "The advertised URL must not contain spaces."
            }
            val uri = runCatching { URI(advertisedUrl) }.getOrNull()
                ?: return "The advertised URL is not valid."
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                return "The advertised URL must start with http:// or https://."
            }
            if (uri.host.isNullOrBlank()) return "The advertised URL needs a host."
            val path = uri.rawPath.orEmpty()
            if (path.isNotEmpty() && path != "/") {
                return "The advertised URL must not contain a path."
            }
            if (uri.rawQuery != null || uri.rawFragment != null) {
                return "The advertised URL must not contain a query or fragment."
            }
            if (tlsEnabled && scheme != "https") {
                return "With TLS enabled, the advertised URL must use https://. Android rejects a TLS fingerprint on an http:// URL."
            }
            if (!tlsEnabled && scheme != "http") {
                return "With TLS disabled, the advertised URL must use http://."
            }
        }

        if (bindAddress.isBlank()) return "Choose a bind address in host:port form."
        if (bindAddress.any { it.isWhitespace() }) return "The bind address must not contain spaces."

        val portSeparator = bindAddress.lastIndexOf(':')
        if (portSeparator <= 0 || portSeparator == bindAddress.lastIndex) {
            return "Use a bind address in host:port form, for example 127.0.0.1:8443."
        }
        val hostPart = bindAddress.substring(0, portSeparator).trim()
        if (hostPart.contains(':') && !hostPart.startsWith("[")) {
            return "Wrap IPv6 bind addresses in brackets, for example [::]:8443."
        }
        val host = hostPart.removePrefix("[").removeSuffix("]")
        if (host.isEmpty()) return "The bind address needs a host."
        if (!isIpLiteral(host)) {
            return "The bind host must be an IP literal, for example 127.0.0.1, 0.0.0.0, or [::]."
        }

        val port = bindAddress.substring(portSeparator + 1).toIntOrNull()
        if (port == null || port !in 1..65535) return "The bind port must be between 1 and 65535."

        return null
    }

    companion object {
        const val SCHEMA_VERSION: Int = 4
        const val DEFAULT_BIND: String = "127.0.0.1:8443"
        const val MAX_BACKUP_RESULT_CHARS: Int = 512
    }
}

private fun isIpLiteral(host: String): Boolean {
    if (host.contains(':')) {
        if (!host.matches(Regex("[0-9a-fA-F:.]+"))) return false
        return runCatching { InetAddress.getByName(host) }.isSuccess
    }
    val parts = host.split('.')
    if (parts.size != 4) return false
    return parts.all { part ->
        val value = part.toIntOrNull()
        value != null && value in 0..255 && part.isNotEmpty()
    }
}

data class ConfigLoad(
    val config: AppConfig,
    val warning: String? = null,
)

/**
 * Small JSON file in the per-user config directory. Writes are atomic and the
 * file is restricted to the current user on POSIX filesystems.
 */
class AppConfigStore(
    val directory: Path = PlatformPaths.configDirectory(),
) {
    val file: Path = directory.resolve("server-gui.json")

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        // A future language value must not discard the rest of the config.
        coerceInputValues = true
    }

    fun load(): ConfigLoad {
        if (!Files.exists(file)) return ConfigLoad(AppConfig())

        return try {
            val config = json.decodeFromString<AppConfig>(Files.readString(file)).normalized()
            val warning = if (config.schemaVersion > AppConfig.SCHEMA_VERSION) {
                "The config file uses a newer schema version (${config.schemaVersion}). " +
                    "Some fields may be ignored."
            } else {
                null
            }
            ConfigLoad(config, warning)
        } catch (error: Exception) {
            ConfigLoad(
                AppConfig(),
                "Could not read ${file.toDisplayString()}. Using defaults. " +
                    (error.message ?: error::class.simpleName.orEmpty()),
            )
        }
    }

    @Synchronized
    fun save(config: AppConfig): Result<Unit> = runCatching {
        Files.createDirectories(directory)
        restrictToOwner(directory, directory = true)

        val temporary = Files.createTempFile(directory, ".server-gui-", ".json.tmp")
        try {
            Files.writeString(
                temporary,
                json.encodeToString(AppConfig.serializer(), config.normalized()),
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            restrictToOwner(temporary, directory = false)
            try {
                Files.move(
                    temporary,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
            }
            restrictToOwner(file, directory = false)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun restrictToOwner(path: Path, directory: Boolean) {
        if (PlatformPaths.isWindows) return
        runCatching {
            val view = Files.getFileAttributeView(path, PosixFileAttributeView::class.java)
                ?: return@runCatching
            val permissions = if (directory) {
                PosixFilePermissions.fromString("rwx------")
            } else {
                PosixFilePermissions.fromString("rw-------")
            }
            view.setPermissions(permissions)
        }
    }
}

private fun Path.toDisplayString(): String = toAbsolutePath().normalize().toString()
