package dev.syna.servergui.core

import java.nio.file.Path
import java.util.Locale

/** Per-user locations used by the GUI. Nothing here contains server secrets. */
object PlatformPaths {
    private val osName = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)

    val isWindows: Boolean = osName.contains("win")
    val isMac: Boolean = osName.contains("mac")

    val homeDirectory: Path =
        Path.of(System.getProperty("user.home")?.takeIf { it.isNotBlank() } ?: ".").toAbsolutePath()

    fun configDirectory(): Path {
        val override = System.getenv("SYNA_GUI_CONFIG_DIR")?.takeIf { it.isNotBlank() }
        if (override != null) return resolveUserPath(override)

        return when {
            isMac -> homeDirectory.resolve("Library").resolve("Application Support").resolve("Syna")
                .resolve("server-gui")
            isWindows -> windowsDataDirectory("APPDATA").resolve("Syna").resolve("server-gui")
            else -> xdgDirectory("XDG_CONFIG_HOME", ".config").resolve("syna").resolve("server-gui")
        }
    }

    fun dataDirectory(): Path {
        return when {
            isMac -> homeDirectory.resolve("Library").resolve("Application Support").resolve("Syna")
            isWindows -> windowsDataDirectory("LOCALAPPDATA").resolve("Syna")
            else -> xdgDirectory("XDG_DATA_HOME", ".local/share").resolve("syna")
        }
    }

    fun defaultDatabasePath(): Path = dataDirectory().resolve("syna.db")

    fun defaultTlsDirectory(): Path = dataDirectory().resolve("tls")

    fun defaultBlobDirectory(): Path = dataDirectory().resolve("blobs")

    fun defaultAvatarDirectory(): Path = dataDirectory().resolve("avatars")

    /**
     * Expands a leading `~` and makes the path absolute. Relative paths are
     * resolved against the GUI process working directory.
     */
    fun resolveUserPath(raw: String): Path {
        val input = raw.trim()
        require(input.isNotEmpty()) { "Path is empty." }
        val expanded = when {
            input == "~" -> homeDirectory.toString()
            input.startsWith("~/") || input.startsWith("~\\") -> homeDirectory.resolve(input.substring(2)).toString()
            else -> input
        }
        return Path.of(expanded).toAbsolutePath().normalize()
    }

    private fun windowsDataDirectory(variable: String): Path {
        val fromEnvironment = System.getenv(variable)?.takeIf { it.isNotBlank() }
        return fromEnvironment?.let(Path::of) ?: homeDirectory
    }

    private fun xdgDirectory(variable: String, fallback: String): Path {
        val fromEnvironment = System.getenv(variable)?.takeIf { it.isNotBlank() }
        return fromEnvironment?.let(Path::of) ?: homeDirectory.resolve(fallback)
    }
}
