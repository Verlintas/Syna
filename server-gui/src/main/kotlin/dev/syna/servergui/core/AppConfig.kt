package dev.syna.servergui.core

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.net.InetAddress
import java.net.URI
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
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
    /**
     * Optional single folder for all live components. When set, [databasePath],
     * [tlsDirectory], [blobDirectory], and [avatarDirectory] are derived from
     * `syna.db`, `tls/`, `blobs/`, and `avatars/` under this root. Empty keeps
     * the older per-component layout.
     */
    val storageRoot: String = "",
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
    /**
     * Path to the owner-only file whose first line is the backup passphrase.
     *
     * Only the **path** is stored here. The passphrase itself never enters this
     * config, a log line, or the GUI process: the relay reads the file and
     * seals the archive itself. Empty means a backup will fail closed, and the
     * Backup card says so.
     */
    val backupPassphraseFile: String = "",
) {
    fun normalized(): AppConfig {
        val root = normalizePathField(storageRoot)
        val layout = root.takeIf { it.isNotEmpty() }?.let { value ->
            runCatching {
                DataRootLayout.forRoot(PlatformPaths.resolveUserPath(value))
            }.getOrNull()
        }
        return copy(
            // A root that cannot be resolved must not linger beside unrelated
            // per-component paths in the same config.
            storageRoot = if (layout != null) root else "",
            databasePath = layout?.database?.toString() ?: normalizePathField(databasePath),
            bindAddress = bindAddress.trim(),
            tlsDirectory = layout?.tlsDirectory?.toString() ?: normalizePathField(tlsDirectory),
            blobDirectory = layout?.blobDirectory?.toString() ?: normalizePathField(blobDirectory),
            avatarDirectory = layout?.avatarDirectory?.toString() ?: normalizePathField(avatarDirectory),
            advertisedUrl = advertisedUrl.trim().trimEnd('/'),
            serverBinaryPath = normalizePathField(serverBinaryPath),
            autoBackupDestination = normalizePathField(autoBackupDestination),
            backupPassphraseFile = normalizePathField(backupPassphraseFile),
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
    }

    /**
     * Applies a data-root edit from the UI. The four derived paths update in
     * the same draft so a save never leaves `storageRoot` and the paths out of
     * sync. Clearing the root keeps the current paths as separate overrides.
     */
    fun withStorageRoot(raw: String): AppConfig {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return copy(storageRoot = "")
        val layout = DataRootLayout.forRawRoot(trimmed) ?: return copy(storageRoot = raw)
        return copy(
            storageRoot = raw,
            databasePath = layout.database.toString(),
            tlsDirectory = layout.tlsDirectory.toString(),
            blobDirectory = layout.blobDirectory.toString(),
            avatarDirectory = layout.avatarDirectory.toString(),
        )
    }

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
        if (autoBackupEnabled) {
            // Only the path is checked, and only when one is set: a missing
            // path makes the relay fail closed at run time with its own error,
            // which the Backup card shows.
            backupPassphraseProblem()?.let { return it }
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

    /**
     * Checks the backup passphrase file *path*: when set, it must name a real
     * regular file (not a symlink). The GUI never opens or reads it.
     */
    fun backupPassphraseProblem(): String? {
        if (backupPassphraseFile.isBlank()) return null
        val path = runCatching { PlatformPaths.resolveUserPath(backupPassphraseFile) }.getOrElse {
            return "The backup passphrase file path is not valid: ${it.message ?: "invalid path"}"
        }
        if (Files.isSymbolicLink(path) ||
            !Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        ) {
            return "The backup passphrase file is not a regular file: $path"
        }
        return null
    }

    /** A plain-language validation error, or null when the values look usable. */
    fun validate(): String? {
        if (storageRoot.isNotBlank()) {
            val root = runCatching { PlatformPaths.resolveUserPath(storageRoot) }.getOrElse {
                return "The data root is not valid: ${it.message ?: "invalid path"}"
            }
            if (Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            ) {
                return "The data root is not a directory."
            }
        }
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

        // A disabled TLS switch makes the field irrelevant. Do not resolve,
        // create, or require a stale/blank directory in start, backup, restore.
        var tls: Path? = null
        if (tlsEnabled) {
            if (tlsDirectory.isBlank()) {
                return "Choose a TLS certificate directory."
            }
            tls = runCatching { PlatformPaths.resolveUserPath(tlsDirectory) }.getOrElse {
                return "The TLS directory is not valid: ${it.message ?: "invalid path"}"
            }
            if (Files.exists(tls) && !Files.isDirectory(tls)) {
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
        livePaths.forEach { (label, path) ->
            pathSymlinkProblem(path, label)?.let { return it }
        }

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
            if (uri.rawUserInfo != null) {
                return "The advertised URL must not contain a username or password."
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

    /**
     * Applies only operator-editable fields from [draft] onto this (freshly
     * loaded) config. Runtime backup status and any future internal fields stay
     * with the current file so a stale Settings draft cannot erase a newer
     * scheduler result.
     */
    fun withEditableFrom(draft: AppConfig): AppConfig = copy(
        storageRoot = draft.storageRoot,
        databasePath = draft.databasePath,
        bindAddress = draft.bindAddress,
        tlsEnabled = draft.tlsEnabled,
        tlsDirectory = draft.tlsDirectory,
        blobDirectory = draft.blobDirectory,
        avatarDirectory = draft.avatarDirectory,
        advertisedUrl = draft.advertisedUrl,
        serverBinaryPath = draft.serverBinaryPath,
        wizardCompleted = draft.wizardCompleted,
        language = draft.language,
        autoBackupEnabled = draft.autoBackupEnabled,
        autoBackupDestination = draft.autoBackupDestination,
        autoBackupIntervalHours = draft.autoBackupIntervalHours,
        autoBackupRetention = draft.autoBackupRetention,
        backupPassphraseFile = draft.backupPassphraseFile,
    )

    /** True when only runtime status differs; useful for UI dirty checks. */
    fun editableEquals(other: AppConfig): Boolean =
        storageRoot == other.storageRoot &&
            databasePath == other.databasePath &&
            bindAddress == other.bindAddress &&
            tlsEnabled == other.tlsEnabled &&
            tlsDirectory == other.tlsDirectory &&
            blobDirectory == other.blobDirectory &&
            avatarDirectory == other.avatarDirectory &&
            advertisedUrl == other.advertisedUrl &&
            serverBinaryPath == other.serverBinaryPath &&
            wizardCompleted == other.wizardCompleted &&
            language == other.language &&
            autoBackupEnabled == other.autoBackupEnabled &&
            autoBackupDestination == other.autoBackupDestination &&
            autoBackupIntervalHours == other.autoBackupIntervalHours &&
            autoBackupRetention == other.autoBackupRetention &&
            backupPassphraseFile == other.backupPassphraseFile

    companion object {
        const val SCHEMA_VERSION: Int = 5
        const val DEFAULT_BIND: String = "127.0.0.1:8443"
        const val MAX_BACKUP_RESULT_CHARS: Int = 512
    }
}

/** Absolute live paths the GUI is allowed to read or replace. */
data class LiveDataPaths(
    val database: Path,
    val tlsDirectory: Path?,
    val blobDirectory: Path,
    val avatarDirectory: Path,
) {
    fun components(includeTls: Boolean = true): List<Pair<String, Path>> = buildList {
        add("database path" to database)
        if (includeTls) tlsDirectory?.let { add("TLS directory" to it) }
        add("blob directory" to blobDirectory)
        add("avatar directory" to avatarDirectory)
    }
}

/**
 * Resolves configured live paths. TLS is only resolved when enabled unless
 * [includeDisabledTls] is set for a read-only safety snapshot of an existing
 * TLS directory.
 */
fun AppConfig.resolveLivePaths(includeDisabledTls: Boolean = false): LiveDataPaths =
    LiveDataPaths(
        database = PlatformPaths.resolveUserPath(databasePath),
        tlsDirectory = if (tlsEnabled || includeDisabledTls) {
            tlsDirectory.takeIf { it.isNotBlank() }?.let(PlatformPaths::resolveUserPath)
        } else {
            null
        },
        blobDirectory = PlatformPaths.resolveUserPath(blobDirectory),
        avatarDirectory = PlatformPaths.resolveUserPath(avatarDirectory),
    )

private fun normalizePathField(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching { PlatformPaths.resolveUserPath(trimmed).toString() }.getOrDefault(trimmed)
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

    @Synchronized
    fun load(): ConfigLoad {
        if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            ExistingDataDiscovery.discover()?.let { found ->
                return ConfigLoad(
                    found.config,
                    "Detected an existing Syna database at ${found.database.toDisplayString()}. " +
                        "The wizard has pre-filled the data paths; review them before starting.",
                )
            }
            return ConfigLoad(AppConfig())
        }

        loadSecurityProblem()?.let { problem ->
            return ConfigLoad(
                AppConfig(),
                "$problem Using defaults instead of ${file.toDisplayString()}.",
            )
        }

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
    fun save(config: AppConfig): Result<Unit> = saveLocked(config).map { }

    /**
     * Serializes the whole read-merge-write cycle. Callers pass a transform,
     * not a stale snapshot, so runtime status written by the scheduler and
     * editable fields written by the UI merge instead of overwriting each
     * other.
     */
    @Synchronized
    fun update(transform: (AppConfig) -> AppConfig): Result<AppConfig> = runCatching {
        val current = load().config
        val updated = transform(current).normalized()
        saveLocked(updated).getOrThrow()
        updated
    }

    private fun saveLocked(config: AppConfig): Result<Unit> = runCatching {
        val directoryExisted = Files.exists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        Files.createDirectories(directory)
        if (!directoryExisted) restrictToOwner(directory, directory = true)

        val temporary = Files.createTempFile(directory, ".server-gui-", ".json.tmp")
        try {
            Files.writeString(
                temporary,
                json.encodeToString(AppConfig.serializer(), config.normalized()),
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            restrictToOwner(temporary, directory = false)
            Durability.fsyncFile(temporary, "config")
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
            Durability.fsyncParent(file)
            restrictToOwner(file, directory = false)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun loadSecurityProblem(): String? {
        if (Files.isSymbolicLink(file)) {
            return "The config file is a symbolic link."
        }
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return "The config path is not a regular file."
        }
        if (!isOwnedByCurrentUser(file)) {
            return "The config file is not owned by the current user."
        }
        if (!PlatformPaths.isWindows) {
            val permissions = runCatching {
                Files.getFileAttributeView(file, PosixFileAttributeView::class.java)
                    ?.readAttributes()
                    ?.permissions()
            }.getOrNull()
            if (permissions != null &&
                permissions.any {
                    it == PosixFilePermission.GROUP_WRITE || it == PosixFilePermission.OTHERS_WRITE
                }
            ) {
                return "The config file is writable by other local accounts."
            }
        }
        return null
    }

    private fun restrictToOwner(path: Path, directory: Boolean) {
        if (PlatformPaths.isWindows) {
            restrictWindowsAcl(path, directory)
            return
        }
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

    /**
     * Best-effort Windows ACL: grant the current owner full control and drop
     * inheritance/other entries. Falls back silently when ACLs are unavailable
     * (for example on a FAT volume), matching the previous no-op behavior.
     */
    private fun restrictWindowsAcl(path: Path, directory: Boolean) {
        runCatching {
            val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
                ?: return@runCatching
            val owner = view.owner ?: return@runCatching
            val permissions = buildSet {
                add(AclEntryPermission.READ_DATA)
                add(AclEntryPermission.WRITE_DATA)
                add(AclEntryPermission.APPEND_DATA)
                add(AclEntryPermission.READ_ATTRIBUTES)
                add(AclEntryPermission.WRITE_ATTRIBUTES)
                add(AclEntryPermission.READ_NAMED_ATTRS)
                add(AclEntryPermission.WRITE_NAMED_ATTRS)
                add(AclEntryPermission.EXECUTE)
                add(AclEntryPermission.DELETE_CHILD)
                add(AclEntryPermission.DELETE)
                add(AclEntryPermission.READ_ACL)
                add(AclEntryPermission.WRITE_ACL)
                add(AclEntryPermission.SYNCHRONIZE)
                if (directory) add(AclEntryPermission.LIST_DIRECTORY)
                if (directory) add(AclEntryPermission.ADD_FILE)
                if (directory) add(AclEntryPermission.ADD_SUBDIRECTORY)
            }
            val entry = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(permissions)
                .build()
            view.acl = listOf(entry)
        }
    }
}

private fun Path.toDisplayString(): String = toAbsolutePath().normalize().toString()
