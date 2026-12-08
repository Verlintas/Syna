package dev.syna.servergui.core

import java.nio.file.Path

/**
 * The four live components stored under one data root.
 *
 * The relay itself calls this `SYNA_DATA_ROOT`; the GUI persists it as
 * `storageRoot` and always writes the derived paths too, so older tools and
 * backups that read `databasePath`, `tlsDirectory`, `blobDirectory`, and
 * `avatarDirectory` keep working.
 */
data class DataRootLayout(
    val root: Path,
    val database: Path,
    val tlsDirectory: Path,
    val blobDirectory: Path,
    val avatarDirectory: Path,
) {
    companion object {
        const val DATABASE_NAME: String = "syna.db"
        const val TLS_DIRECTORY: String = "tls"
        const val BLOB_DIRECTORY: String = "blobs"
        const val AVATAR_DIRECTORY: String = "avatars"

        private val WINDOWS_DRIVE_ROOT = Regex("^[A-Za-z]:$")

        /** Derives the four paths from an already resolved root. */
        fun forRoot(root: Path): DataRootLayout {
            val normalized = root.toAbsolutePath().normalize()
            return layout(normalized)
        }

        /**
         * Derives paths for a text field without making the value absolute.
         * This keeps a half-typed relative or `~` path readable while the
         * operator edits it; [AppConfig.normalized] resolves it on save.
         */
        fun forRawRoot(raw: String): DataRootLayout? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val base = runCatching {
                if (PlatformPaths.isWindows && WINDOWS_DRIVE_ROOT.matches(trimmed)) {
                    Path.of("$trimmed\\")
                } else {
                    Path.of(trimmed)
                }
            }.getOrNull() ?: return null
            return layout(base)
        }

        /** True when [config]'s four paths are exactly this root's layout. */
        fun matches(config: AppConfig): Boolean {
            val root = runCatching {
                PlatformPaths.resolveUserPath(config.storageRoot)
            }.getOrNull() ?: return false
            return matches(config, forRoot(root))
        }

        /** True when [config]'s four paths are exactly [layout]. */
        fun matches(config: AppConfig, layout: DataRootLayout): Boolean = runCatching {
            PlatformPaths.resolveUserPath(config.databasePath) == layout.database &&
                PlatformPaths.resolveUserPath(config.tlsDirectory) == layout.tlsDirectory &&
                PlatformPaths.resolveUserPath(config.blobDirectory) == layout.blobDirectory &&
                PlatformPaths.resolveUserPath(config.avatarDirectory) == layout.avatarDirectory
        }.getOrDefault(false)

        private fun layout(root: Path): DataRootLayout = DataRootLayout(
            root = root,
            database = root.resolve(DATABASE_NAME),
            tlsDirectory = root.resolve(TLS_DIRECTORY),
            blobDirectory = root.resolve(BLOB_DIRECTORY),
            avatarDirectory = root.resolve(AVATAR_DIRECTORY),
        )
    }
}
