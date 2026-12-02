package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

enum class BinarySource(val label: String) {
    CONFIGURED("Configured path"),
    ENVIRONMENT("SYNA_SERVER_BIN"),
    BUNDLED("Bundled app"),
    DEBUG_BUILD("Debug build"),
    RELEASE_BUILD("Release build"),
}

enum class BinaryStatus(val label: String) {
    FOUND("Found"),
    MISSING("Not found"),
    NOT_A_FILE("Not a file"),
    NOT_EXECUTABLE("Not executable"),
    INVALID_PATH("Invalid path"),
    REPOSITORY_NOT_FOUND("Repository not found"),
}

data class BinaryCandidate(
    val source: BinarySource,
    val path: Path?,
    val displayPath: String,
    val status: BinaryStatus,
)

data class BinaryResolution(
    val found: BinaryCandidate?,
    val candidates: List<BinaryCandidate>,
    val repoRoot: Path?,
) {
    val isFound: Boolean get() = found != null
}

/**
 * Finds `syna-server` in this order:
 * 1. the configured path (if any);
 * 2. `SYNA_SERVER_BIN`;
 * 3. the bundled app resources (`compose.application.resources.dir`);
 * 4. `<repo>/target/debug/syna-server`;
 * 5. `<repo>/target/release/syna-server`.
 *
 * Missing candidates fall through to the next source so a stale configured
 * path does not hide an available local build or the packaged binary.
 */
class ServerBinaryResolver(
    private val repoRoot: Path? = discoverRepositoryRoot(),
    private val getenv: (String) -> String? = { System.getenv(it) },
    private val bundledResourcesDir: Path? = discoverBundledResourcesDirectory(),
) {
    fun resolve(configuredPath: String?): BinaryResolution {
        val candidates = buildList {
            candidate(configuredPath, BinarySource.CONFIGURED)?.let(::add)
            candidate(getenv("SYNA_SERVER_BIN"), BinarySource.ENVIRONMENT)?.let(::add)
            add(bundledBinary())

            val debug = repositoryBinary("debug")
            val release = repositoryBinary("release")
            add(debug)
            add(release)
        }

        return BinaryResolution(
            found = candidates.firstOrNull { it.status == BinaryStatus.FOUND },
            candidates = candidates,
            repoRoot = repoRoot,
        )
    }

    private fun candidate(rawPath: String?, source: BinarySource): BinaryCandidate? {
        val raw = rawPath?.trim().orEmpty()
        if (raw.isEmpty()) return null

        val path = try {
            PlatformPaths.resolveUserPath(raw)
        } catch (error: InvalidPathException) {
            return BinaryCandidate(source, null, raw, BinaryStatus.INVALID_PATH)
        }

        return BinaryCandidate(source, path, path.toString(), inspect(path))
    }

    private fun bundledBinary(): BinaryCandidate {
        val name = if (PlatformPaths.isWindows) "syna-server.exe" else "syna-server"
        if (bundledResourcesDir == null) {
            return BinaryCandidate(
                source = BinarySource.BUNDLED,
                path = null,
                displayPath = "Application resources",
                status = BinaryStatus.REPOSITORY_NOT_FOUND,
            )
        }

        val path = bundledResourcesDir.resolve(name)
        return BinaryCandidate(
            source = BinarySource.BUNDLED,
            path = path,
            displayPath = path.toString(),
            status = inspect(path),
        )
    }

    private fun repositoryBinary(profile: String): BinaryCandidate {
        val name = if (PlatformPaths.isWindows) "syna-server.exe" else "syna-server"
        val relative = Path.of("target").resolve(profile).resolve(name)

        if (repoRoot == null) {
            return BinaryCandidate(
                source = if (profile == "debug") BinarySource.DEBUG_BUILD else BinarySource.RELEASE_BUILD,
                path = null,
                displayPath = relative.toString(),
                status = BinaryStatus.REPOSITORY_NOT_FOUND,
            )
        }

        val path = repoRoot.resolve(relative)
        return BinaryCandidate(
            source = if (profile == "debug") BinarySource.DEBUG_BUILD else BinarySource.RELEASE_BUILD,
            path = path,
            displayPath = path.toString(),
            status = inspect(path),
        )
    }

    private fun inspect(path: Path): BinaryStatus = when {
        !Files.exists(path) -> BinaryStatus.MISSING
        !Files.isRegularFile(path) -> BinaryStatus.NOT_A_FILE
        !PlatformPaths.isWindows && !Files.isExecutable(path) -> BinaryStatus.NOT_EXECUTABLE
        else -> BinaryStatus.FOUND
    }

    companion object {
        fun discoverRepositoryRoot(): Path? {
            val starts = buildList {
                add(Path.of(System.getProperty("user.dir") ?: ".").toAbsolutePath().normalize())
                codeSourceDirectory()?.let(::add)
            }

            for (start in starts) {
                var directory: Path? = start
                while (directory != null) {
                    if (isRepositoryRoot(directory)) return directory
                    directory = directory.parent
                }
            }
            return null
        }

        /**
         * Locates the Compose Desktop app resources directory. Packaged builds
         * set `compose.application.resources.dir`; the other fallbacks keep the
         * bundled binary discoverable when the app image is started directly.
         */
        fun discoverBundledResourcesDirectory(): Path? {
            val candidates = LinkedHashSet<Path>()
            fun add(path: Path?) {
                if (path != null) candidates.add(path.toAbsolutePath().normalize())
            }

            runCatching {
                System.getProperty("compose.application.resources.dir")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { add(Path.of(it)) }
            }

            codeSourceDirectory()?.let { code ->
                // macOS: <app>.app/Contents/app/resources
                // Linux/Windows: <app>/lib/app/resources
                add(code.resolve("resources"))
                code.parent?.let { parent -> add(parent.resolve("resources")) }
            }

            runCatching {
                System.getProperty("jpackage.app-path")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { raw ->
                        val launcher = Path.of(raw).toAbsolutePath().normalize()
                        val appRoot = if (launcher.parent?.fileName?.toString() == "MacOS") {
                            launcher.parent?.parent
                        } else {
                            launcher.parent
                        }
                        appRoot?.let {
                            add(it.resolve("app").resolve("resources"))
                            add(it.resolve("lib").resolve("app").resolve("resources"))
                        }
                    }
            }

            return candidates.firstOrNull { Files.isDirectory(it) } ?: candidates.firstOrNull()
        }

        private fun isRepositoryRoot(directory: Path): Boolean =
            Files.isRegularFile(directory.resolve("Cargo.toml")) &&
                Files.isRegularFile(directory.resolve("server").resolve("Cargo.toml"))

        private fun codeSourceDirectory(): Path? = runCatching {
            val location = ServerBinaryResolver::class.java.protectionDomain
                ?.codeSource
                ?.location
                ?: return null
            val path = Path.of(location.toURI())
            if (Files.isDirectory(path)) path else path.parent
        }.getOrNull()
    }
}
