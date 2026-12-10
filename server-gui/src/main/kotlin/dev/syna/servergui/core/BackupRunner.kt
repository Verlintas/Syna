package dev.syna.servergui.core

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * Outcome of a "Backup now" run. [output] is the combined stdout/stderr of the
 * short-lived backup process, already stripped of ANSI escapes and redacted.
 */
data class BackupResult(
    val success: Boolean,
    val destination: Path? = null,
    val message: String,
    val output: String = "",
    val exitCode: Int? = null,
    val warnings: List<String> = emptyList(),
    val kind: BackupKind = BackupKind.MANUAL,
)

enum class BackupKind(val manifestValue: String, val source: String) {
    MANUAL(BackupManifest.KIND_MANUAL, "manual backup"),
    AUTOMATIC(BackupManifest.KIND_AUTOMATIC, "automatic backup"),
    SAFETY(BackupManifest.KIND_SAFETY, "pre-restore safety snapshot"),
}

/** A user-facing problem found while preparing a backup. */
class BackupException(message: String) : Exception(message)

data class BackupPlan(
    val destination: Path,
    val environment: Map<String, String>,
    val ignoredEnvironment: List<String> = emptyList(),
)

/**
 * Pure naming, destination, and environment logic for backups so the process
 * launch can stay small and the rules are testable without a running server.
 */
object BackupPlanner {
    private val nameFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    /** `syna-backup-yyyyMMdd-HHmmss` in [zone]. */
    fun directoryName(timestamp: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        "syna-backup-${nameFormat.format(timestamp.atZone(zone))}"

    /**
     * Resolves paths for this run and reserves nothing on disk. Throws
     * [BackupException] when the parent is unusable, the database has not been
     * created yet, or the timestamped child already exists.
     */
    fun plan(
        config: AppConfig,
        destinationParent: Path,
        timestamp: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        baseEnvironment: Map<String, String> = System.getenv(),
    ): BackupPlan {
        val normalized = config.normalized()
        val database = resolvePath(normalized.databasePath, "database")
        val parent = destinationParent.toAbsolutePath().normalize()
        if (!Files.isDirectory(parent)) {
            throw BackupException("The selected backup location is not a directory: $parent")
        }
        if (!Files.isRegularFile(database)) {
            throw BackupException(
                "The database file does not exist yet: $database. Start the server once, then try again.",
            )
        }

        val destination = parent.resolve(directoryName(timestamp, zone))
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw BackupException(
                "A backup folder already exists at $destination. Choose a different parent folder " +
                    "or try again after a moment.",
            )
        }

        val environment = environment(
            normalized,
            destination,
            baseEnvironment,
        )
        return BackupPlan(
            destination = destination,
            environment = environment.values,
            ignoredEnvironment = environment.ignoredOverrides,
        )
    }

    /**
     * Environment for the backup process: inherited variables minus every
     * `SYNA_*` mode override, plus the same path variables the supervised
     * server receives and the backup destination. `SYNA_TLS_DIR` is only
     * passed while TLS is enabled.
     *
     * The backup passphrase file **path** is passed when configured; the
     * passphrase value never is. The relay reads the owner-only file and seals
     * the archive itself, so the GUI never holds the secret.
     */
    fun environment(
        config: AppConfig,
        destination: Path,
        baseEnvironment: Map<String, String> = System.getenv(),
    ): SanitizedEnvironment {
        val normalized = config.normalized()
        val overrides = LinkedHashMap<String, String>()
        overrides["SYNA_BACKUP_DIR"] = destination.toAbsolutePath().normalize().toString()
        overrides["SYNA_DB"] = resolvePath(normalized.databasePath, "database").toString()
        overrides["SYNA_TLS"] = if (normalized.tlsEnabled) "1" else "0"
        if (normalized.tlsEnabled) {
            overrides["SYNA_TLS_DIR"] = resolvePath(normalized.tlsDirectory, "TLS").toString()
        }
        overrides["SYNA_BLOBS"] = resolvePath(normalized.blobDirectory, "blob").toString()
        overrides["SYNA_AVATARS"] = resolvePath(normalized.avatarDirectory, "avatar").toString()
        // Only the path travels to the child; the relay reads the file itself.
        // The passphrase is never put in the environment, a command line, or a
        // log line.
        if (normalized.backupPassphraseFile.isNotBlank()) {
            overrides["SYNA_BACKUP_PASSPHRASE_FILE"] = resolvePath(
                normalized.backupPassphraseFile,
                "backup passphrase file",
            ).toString()
        }
        return ChildEnvironment.sanitize(baseEnvironment, overrides)
    }

    private fun resolvePath(raw: String, label: String): Path =
        try {
            PlatformPaths.resolveUserPath(raw)
        } catch (error: Exception) {
            throw BackupException("The $label path is not valid: ${error.message ?: "invalid path"}")
        }
}

/**
 * Runs one hot backup with a separate, short-lived server process. The
 * supervised relay is never stopped or locked; SQLite creates a consistent
 * snapshot while it keeps running.
 *
 * [backup] blocks until the child exits or the timeout fires. Call it off the
 * UI thread; [ServerSupervisor.backup] wraps it in `Dispatchers.IO`.
 */
class BackupRunner(
    private val resolver: ServerBinaryResolver = ServerBinaryResolver(),
    private val clock: Clock = Clock.systemUTC(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val timeout: Duration = DEFAULT_TIMEOUT,
) {
    @Volatile
    private var activeProcess: Process? = null

    /** Best-effort termination of an in-flight backup, used when the GUI closes. */
    fun cancelActive() {
        activeProcess?.let { process -> runCatching { process.destroy() } }
    }

    fun backup(
        config: AppConfig,
        destinationParent: Path,
        kind: BackupKind = BackupKind.MANUAL,
    ): BackupResult {
        val plan = try {
            BackupPlanner.plan(config, destinationParent, clock.instant(), zone)
        } catch (error: BackupException) {
            return BackupResult(success = false, message = error.message ?: "The backup could not start.")
        } catch (error: Exception) {
            return BackupResult(
                success = false,
                message = "The backup could not start: " +
                    (error.message ?: error::class.simpleName.orEmpty()),
            )
        }

        val resolution = runCatching {
            resolver.resolve(config.normalized().serverBinaryPath)
        }.getOrElse { error ->
            return BackupResult(
                success = false,
                destination = plan.destination,
                message = "Could not inspect the server binary: " +
                    (error.message ?: error::class.simpleName.orEmpty()),
            )
        }

        val binary = resolution.found
            ?: return BackupResult(
                success = false,
                destination = plan.destination,
                message = "Server binary not found. Set a configured path or SYNA_SERVER_BIN, " +
                    "reinstall the packaged app, or build target/debug/syna-server.",
            )
        val binaryPath = binary.path
            ?: return BackupResult(
                success = false,
                destination = plan.destination,
                message = "The configured server binary path is not usable.",
            )

        // Reserve the timestamped child atomically. The Rust server accepts an
        // existing empty destination, so this also closes the race between two
        // backups starting in the same second.
        try {
            Files.createDirectory(plan.destination)
        } catch (_: FileAlreadyExistsException) {
            return BackupResult(
                success = false,
                destination = plan.destination,
                message = "A backup folder already exists at ${plan.destination}. Choose a different " +
                    "parent folder or try again after a moment.",
            )
        } catch (error: Exception) {
            return BackupResult(
                success = false,
                destination = plan.destination,
                message = "Could not create the backup folder ${plan.destination}: " +
                    (error.message ?: "unknown error"),
            )
        }

        val result = try {
            runProcess(binaryPath, plan)
        } catch (error: Exception) {
            BackupResult(
                success = false,
                destination = plan.destination,
                message = "The backup failed unexpectedly: " +
                    (error.message ?: error::class.simpleName.orEmpty()),
            )
        } finally {
            activeProcess = null
        }
        if (!result.success) removeEmptyDestination(plan.destination)
        val ignoredWarnings = plan.ignoredEnvironment.map {
            "Ignored inherited $it for the backup process."
        }
        return result.copy(
            warnings = result.warnings + ignoredWarnings,
            kind = kind,
        )
    }

    private fun runProcess(binary: Path, plan: BackupPlan): BackupResult {
        val builder = ProcessBuilder(binary.toString()).redirectErrorStream(true)
        builder.environment().apply {
            clear()
            putAll(plan.environment)
        }

        val process = try {
            builder.start()
        } catch (error: Exception) {
            return BackupResult(
                success = false,
                destination = plan.destination,
                message = "Could not start the backup process: " +
                    (error.message ?: "unknown error"),
            )
        }
        activeProcess = process

        val output = StringBuilder()
        val outputLock = Any()
        val reader = Thread({
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (raw in lines) {
                        val clean = SecretRedaction.redact(raw).trimEnd()
                        if (clean.isBlank()) continue
                        synchronized(outputLock) {
                            if (output.length < MAX_OUTPUT_CHARS) {
                                output.append(clean.take(MAX_OUTPUT_CHARS - output.length)).append('\n')
                            }
                        }
                    }
                }
            } catch (_: IOException) {
                // The process exited or the stream closed; waitFor decides the outcome.
            }
        }, "syna-backup-output")
        reader.isDaemon = true
        reader.start()

        val finished = try {
            process.waitFor(timeout.toMillis().coerceAtLeast(1), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            process.destroyForcibly()
            runCatching { reader.join(1_000) }
            return BackupResult(
                success = false,
                destination = plan.destination,
                message = "The backup was interrupted.",
                output = snapshot(output, outputLock),
            )
        }

        if (!finished) {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
            }
            runCatching { reader.join(2_000) }
            return BackupResult(
                success = false,
                destination = plan.destination,
                message = "The backup did not finish within ${timeoutDescription()} and was stopped.",
                output = snapshot(output, outputLock),
            )
        }

        runCatching { reader.join(5_000) }
        val exitCode = runCatching { process.exitValue() }.getOrNull()
        val text = snapshot(output, outputLock)
        return if (exitCode == 0) {
            BackupResult(
                success = true,
                destination = plan.destination,
                message = "Backup written to ${plan.destination}.",
                output = text,
                exitCode = 0,
            )
        } else {
            BackupResult(
                success = false,
                destination = plan.destination,
                message = "The backup command failed (exit code ${exitCode ?: "unknown"}).",
                output = text,
                exitCode = exitCode,
            )
        }
    }

    private fun removeEmptyDestination(destination: Path) {
        runCatching {
            Files.list(destination).use { entries ->
                if (!entries.findAny().isPresent) Files.deleteIfExists(destination)
            }
        }
    }

    private fun timeoutDescription(): String =
        if (timeout.toMillis() < 1_000) {
            "${timeout.toMillis()} ms"
        } else {
            "${timeout.seconds} seconds"
        }

    private fun snapshot(output: StringBuilder, lock: Any): String =
        synchronized(lock) { output.toString().trimEnd() }

    private companion object {
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(120)
        const val MAX_OUTPUT_CHARS = 16_384
    }
}
