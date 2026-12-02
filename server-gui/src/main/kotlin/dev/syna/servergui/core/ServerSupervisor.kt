package dev.syna.servergui.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class ServerPhase {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    FAULT;

    val isActive: Boolean
        get() = this == STARTING || this == RUNNING || this == STOPPING
}

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(
    val sequence: Long,
    val timestamp: Instant,
    val level: LogLevel,
    val message: String,
)

data class ServerSnapshot(
    val phase: ServerPhase = ServerPhase.STOPPED,
    val sessionId: Long = 0,
    val pid: Long? = null,
    val startedAt: Instant? = null,
    val stoppedAt: Instant? = null,
    val exitCode: Int? = null,
    val error: String? = null,
    val startup: StartupInfo = StartupInfo(),
    val binaryPath: Path? = null,
    val binarySource: BinarySource? = null,
    val databasePath: String? = null,
    val bindAddress: String? = null,
    val tlsEnabled: Boolean = false,
    val tlsDirectory: String? = null,
    val blobDirectory: String? = null,
    val avatarDirectory: String? = null,
)

/**
 * Supervises the Rust server as a child process. The GUI only reads stdout,
 * writes two environment variables, and controls the process lifecycle.
 */
class ServerSupervisor(
    private val resolver: ServerBinaryResolver = ServerBinaryResolver(),
    private val clock: Clock = Clock.systemUTC(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationMutex = Mutex()
    private val sequence = AtomicLong(0)
    private val sessionCounter = AtomicLong(0)
    private val backupRunner = BackupRunner(resolver, clock)
    private val restoreRunner = RestoreRunner(
        safetyBackup = SafetyBackup { config, parent -> backupRunner.backup(config, parent) },
    )

    private val _snapshot = MutableStateFlow(ServerSnapshot())
    val snapshot: StateFlow<ServerSnapshot> = _snapshot.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    /** True while a manual or automatic backup process is in flight. */
    private val _backupRunning = MutableStateFlow(false)
    val backupRunning: StateFlow<Boolean> = _backupRunning.asStateFlow()

    private val backupGate = Mutex()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stopRequested: Boolean = false

    /** Guards process assignment against a window closing mid-start. */
    private val lifecycleLock = Any()
    private var shuttingDown = false

    fun start(config: AppConfig) {
        scope.launch { startInternal(config) }
    }

    fun stop() {
        scope.launch { stopInternal() }
    }

    fun restart(config: AppConfig) {
        scope.launch {
            stopInternal()
            startInternal(config)
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /**
     * Creates a hot backup in a new timestamped child of [destinationParent].
     * This launches a separate short-lived server process, so it works while
     * the supervised relay is running. The blocking process run happens on
     * [Dispatchers.IO]; callers may invoke it from the UI coroutine scope.
     */
    suspend fun backup(config: AppConfig, destinationParent: Path): BackupResult = withContext(Dispatchers.IO) {
        if (synchronized(lifecycleLock) { shuttingDown }) {
            return@withContext BackupResult(
                success = false,
                message = "The GUI is shutting down; the backup was not started.",
            )
        }

        // The automatic scheduler checks this flag before it starts, and this
        // gate closes the race between a manual action and a due automatic run.
        if (!backupGate.tryLock()) {
            return@withContext BackupResult(
                success = false,
                message = "Another backup is already running. Wait for it to finish and try again.",
            )
        }
        _backupRunning.value = true
        try {
            val result = backupRunner.backup(config, destinationParent)
            recordBackup(result)
            result
        } finally {
            _backupRunning.value = false
            backupGate.unlock()
        }
    }

    private fun recordBackup(result: BackupResult) {
        if (result.success) {
            appendLog("Backup completed: ${result.destination}")
        } else {
            appendLog(
                "Backup failed: ${SecretRedaction.redactPairingCodes(result.message)}",
                LogLevel.ERROR,
            )
        }

        var logged = 0
        for (line in result.output.lineSequence()) {
            if (line.isBlank()) continue
            if (logged >= MAX_BACKUP_LOG_LINES) {
                appendLog("Backup output truncated; see Overview for the full result.")
                break
            }
            appendLog("Backup: ${SecretRedaction.redactPairingCodes(line)}")
            logged += 1
        }
    }

    /**
     * Stops the supervised process and waits until it is no longer active.
     * Safe to call from a UI coroutine; the blocking process wait runs on IO.
     */
    suspend fun stopAndAwait(timeout: Duration = Duration.ofSeconds(15)): Boolean =
        withContext(Dispatchers.IO) {
            stopInternal()
            if (!_snapshot.value.phase.isActive) return@withContext true
            withTimeoutOrNull(timeout.toMillis().coerceAtLeast(1)) {
                _snapshot.first { !it.phase.isActive }
                true
            } ?: false
        }

    /**
     * Restores a verified local backup after taking a safety backup. The
     * supervised server must be stopped; the UI stops it first and passes
     * [restartAfter] when it was running before the restore.
     */
    suspend fun restore(
        config: AppConfig,
        backupDirectory: Path,
        safetyParent: Path,
        restartAfter: Boolean = false,
        onProgress: (RestoreProgress) -> Unit = {},
    ): RestoreResult = withContext(Dispatchers.IO) {
        if (synchronized(lifecycleLock) { shuttingDown }) {
            return@withContext RestoreResult(
                success = false,
                source = backupDirectory,
                message = "The GUI is shutting down; the restore was not started.",
            )
        }

        val result = operationMutex.withLock {
            if (_snapshot.value.phase.isActive) {
                return@withLock RestoreResult(
                    success = false,
                    source = backupDirectory,
                    message = "Stop the supervised server before restoring a backup.",
                )
            }

            val restored = restoreRunner.restore(config, backupDirectory, safetyParent, onProgress)
            recordRestore(restored)
            restored
        }

        if (!result.success || !restartAfter) {
            result
        } else {
            onProgress(RestoreProgress(RestoreStage.RESTARTING, "Restarting the relay with the restored data…"))
            startInternal(config)
            appendLog("Restart requested after restore.")
            val restartError = _snapshot.value.error
            if (_snapshot.value.phase == ServerPhase.FAULT && restartError != null) {
                result.copy(
                    serverWasRunning = true,
                    serverRestarted = true,
                    warnings = result.warnings + "The server did not restart: $restartError",
                )
            } else {
                result.copy(serverWasRunning = true, serverRestarted = true)
            }
        }
    }

    private fun recordRestore(result: RestoreResult) {
        if (result.success) {
            appendLog("Restore completed: ${result.source} -> ${result.restoredDatabase}")
        } else {
            appendLog(
                "Restore failed: ${SecretRedaction.redactPairingCodes(result.message)}",
                LogLevel.ERROR,
            )
        }
        result.safetyBackup?.destination?.let { destination ->
            appendLog(
                if (result.safetyBackup.success) {
                    "Pre-restore safety backup written to $destination"
                } else {
                    "Pre-restore safety backup failed: $destination"
                },
                if (result.safetyBackup.success) LogLevel.INFO else LogLevel.ERROR,
            )
        }
        result.warnings.forEach { warning ->
            appendLog("Restore: ${SecretRedaction.redactPairingCodes(warning)}", LogLevel.WARN)
        }
    }

    /** Best-effort synchronous shutdown used when the window closes. */
    fun shutdownNow() {
        stopRequested = true
        backupRunner.cancelActive()
        val current = synchronized(lifecycleLock) {
            shuttingDown = true
            val running = process
            process = null
            running
        }
        if (current != null) {
            runCatching {
                if (current.isAlive) {
                    current.destroy()
                    if (!current.waitFor(2, TimeUnit.SECONDS)) {
                        current.destroyForcibly()
                        current.waitFor(1, TimeUnit.SECONDS)
                    }
                }
            }
        }
        scope.cancel()
    }

    private suspend fun startInternal(config: AppConfig) = operationMutex.withLock {
        if (_snapshot.value.phase.isActive) return@withLock
        if (synchronized(lifecycleLock) { shuttingDown }) return@withLock

        val normalized = config.normalized()
        val validationError = normalized.validate()
        if (validationError != null) {
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = validationError,
                databasePath = normalized.databasePath,
                bindAddress = normalized.bindAddress,
            )
            appendLog("Cannot start the server: $validationError", LogLevel.ERROR)
            return@withLock
        }

        val effectiveDatabasePath = PlatformPaths.resolveUserPath(normalized.databasePath)
        val resolution = resolver.resolve(normalized.serverBinaryPath)
        val binary = resolution.found
        if (binary?.path == null) {
            val message = "Server binary not found. Set a configured path or SYNA_SERVER_BIN, " +
                "reinstall the packaged app, or build target/debug/syna-server."
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = effectiveDatabasePath.toString(),
                bindAddress = normalized.bindAddress,
            )
            appendLog(message, LogLevel.ERROR)
            resolution.candidates.forEach { candidate ->
                appendLog("Looked for ${candidate.source.label}: ${candidate.displayPath} (${candidate.status.label})")
            }
            return@withLock
        }

        try {
            effectiveDatabasePath.parent?.let(Files::createDirectories)
        } catch (error: Exception) {
            val message = "Could not create the database directory: ${error.message ?: "unknown error"}"
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = effectiveDatabasePath.toString(),
                bindAddress = normalized.bindAddress,
            )
            appendLog(message, LogLevel.ERROR)
            return@withLock
        }

        val effectiveBlobDirectory = PlatformPaths.resolveUserPath(normalized.blobDirectory)
        try {
            Files.createDirectories(effectiveBlobDirectory)
        } catch (error: Exception) {
            val message = "Could not create the blob directory: ${error.message ?: "unknown error"}"
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = effectiveDatabasePath.toString(),
                bindAddress = normalized.bindAddress,
                blobDirectory = effectiveBlobDirectory.toString(),
            )
            appendLog(message, LogLevel.ERROR)
            return@withLock
        }

        val effectiveAvatarDirectory = PlatformPaths.resolveUserPath(normalized.avatarDirectory)
        try {
            Files.createDirectories(effectiveAvatarDirectory)
        } catch (error: Exception) {
            val message = "Could not create the avatar directory: ${error.message ?: "unknown error"}"
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = effectiveDatabasePath.toString(),
                bindAddress = normalized.bindAddress,
                blobDirectory = effectiveBlobDirectory.toString(),
                avatarDirectory = effectiveAvatarDirectory.toString(),
            )
            appendLog(message, LogLevel.ERROR)
            return@withLock
        }

        val effectiveTlsDirectory = PlatformPaths.resolveUserPath(normalized.tlsDirectory)
        if (normalized.tlsEnabled) {
            try {
                Files.createDirectories(effectiveTlsDirectory)
            } catch (error: Exception) {
                val message = "Could not create the TLS directory: ${error.message ?: "unknown error"}"
                _snapshot.value = ServerSnapshot(
                    phase = ServerPhase.FAULT,
                    error = message,
                    databasePath = effectiveDatabasePath.toString(),
                    bindAddress = normalized.bindAddress,
                    tlsEnabled = true,
                    tlsDirectory = effectiveTlsDirectory.toString(),
                )
                appendLog(message, LogLevel.ERROR)
                return@withLock
            }
        }

        val session = sessionCounter.incrementAndGet()
        stopRequested = false
        _snapshot.value = ServerSnapshot(
            phase = ServerPhase.STARTING,
            sessionId = session,
            startedAt = clock.instant(),
            binaryPath = binary.path,
            binarySource = binary.source,
            databasePath = effectiveDatabasePath.toString(),
            bindAddress = normalized.bindAddress,
            tlsEnabled = normalized.tlsEnabled,
            tlsDirectory = effectiveTlsDirectory.toString(),
            blobDirectory = effectiveBlobDirectory.toString(),
            avatarDirectory = effectiveAvatarDirectory.toString(),
        )
        appendLog("Starting ${binary.displayPath} (${binary.source.label}).")
        appendLog(
            "SYNA_DB=$effectiveDatabasePath  SYNA_BIND=${normalized.bindAddress}  " +
                "SYNA_TLS=${if (normalized.tlsEnabled) "1" else "0"}",
        )

        val builder = ProcessBuilder(binary.path.toString())
            .redirectErrorStream(true)
        builder.environment()["SYNA_DB"] = effectiveDatabasePath.toString()
        builder.environment()["SYNA_BIND"] = normalized.bindAddress
        builder.environment()["SYNA_BLOBS"] = effectiveBlobDirectory.toString()
        builder.environment()["SYNA_AVATARS"] = effectiveAvatarDirectory.toString()
        builder.environment()["SYNA_TLS"] = if (normalized.tlsEnabled) "1" else "0"
        if (normalized.tlsEnabled) {
            builder.environment()["SYNA_TLS_DIR"] = effectiveTlsDirectory.toString()
        }

        val started = try {
            builder.start()
        } catch (error: Exception) {
            val message = "Could not start the server: ${error.message ?: "unknown error"}"
            _snapshot.update { snapshot ->
                if (snapshot.sessionId != session) snapshot
                else snapshot.copy(
                    phase = ServerPhase.FAULT,
                    startedAt = null,
                    stoppedAt = clock.instant(),
                    error = message,
                )
            }
            appendLog(message, LogLevel.ERROR)
            return@withLock
        }

        val accepted = synchronized(lifecycleLock) {
            if (shuttingDown) {
                false
            } else {
                process = started
                true
            }
        }
        if (!accepted) {
            runCatching { started.destroyForcibly() }
            return@withLock
        }

        _snapshot.update { snapshot ->
            if (snapshot.sessionId == session) snapshot.copy(pid = started.pid()) else snapshot
        }
        appendLog("Server process started (pid ${started.pid()}).")

        val reader = scope.launch(Dispatchers.IO) { pumpOutput(started, session) }
        scope.launch(Dispatchers.IO) { awaitExit(started, session, reader) }
    }

    private suspend fun stopInternal() = operationMutex.withLock {
        val current = process ?: return@withLock
        if (_snapshot.value.phase == ServerPhase.STOPPING) return@withLock

        stopRequested = true
        _snapshot.update { it.copy(phase = ServerPhase.STOPPING, error = null) }
        appendLog("Stopping server (pid ${current.pid()})...")

        try {
            current.destroy()
            if (!current.waitFor(5, TimeUnit.SECONDS)) {
                appendLog("The server did not exit within 5 seconds; forcing termination.", LogLevel.WARN)
                current.destroyForcibly()
                current.waitFor(2, TimeUnit.SECONDS)
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            appendLog("Interrupted while stopping the server.", LogLevel.WARN)
        }

        synchronized(lifecycleLock) { process = null }
        _snapshot.update { snapshot ->
            if (snapshot.phase != ServerPhase.STOPPING) {
                snapshot
            } else {
                snapshot.copy(
                    phase = ServerPhase.STOPPED,
                    pid = null,
                    startedAt = null,
                    stoppedAt = clock.instant(),
                    exitCode = current.exitValueOrNull(),
                    startup = snapshot.startup.withoutSecrets(),
                )
            }
        }
    }

    private fun pumpOutput(started: Process, session: Long) {
        val parser = StartupOutputParser()
        try {
            started.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (rawLine in lines) {
                    val clean = Ansi.strip(rawLine).trimEnd()
                    if (clean.isBlank()) continue

                    val previous = parser.snapshot()
                    val parsed = parser.feed(clean)
                    if (parsed != previous) {
                        _snapshot.update { snapshot ->
                            if (snapshot.sessionId != session) {
                                snapshot
                            } else {
                                snapshot.copy(
                                    startup = parsed,
                                    phase = if (parsed.listening && snapshot.phase == ServerPhase.STARTING) {
                                        ServerPhase.RUNNING
                                    } else {
                                        snapshot.phase
                                    },
                                )
                            }
                        }
                    }

                    appendLog(SecretRedaction.redactPairingCodes(clean), levelFor(clean))
                }
            }
        } catch (error: IOException) {
            if (!stopRequested) {
                appendLog("Reading server output failed: ${error.message ?: "I/O error"}", LogLevel.ERROR)
            }
        }
    }

    private suspend fun awaitExit(started: Process, session: Long, reader: Job) {
        val exitCode = try {
            started.waitFor()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return
        }
        val wasRequested = stopRequested
        reader.join()

        synchronized(lifecycleLock) {
            if (process === started) process = null
        }
        val stoppedAt = clock.instant()
        _snapshot.update { snapshot ->
            if (snapshot.sessionId != session) {
                snapshot
            } else {
                snapshot.copy(
                    phase = if (wasRequested) ServerPhase.STOPPED else ServerPhase.FAULT,
                    pid = null,
                    startedAt = null,
                    stoppedAt = stoppedAt,
                    exitCode = exitCode,
                    error = if (wasRequested) null else unexpectedExitMessage(exitCode, snapshot.startup),
                    startup = snapshot.startup.withoutSecrets(),
                )
            }
        }

        if (wasRequested) {
            appendLog("Server stopped (exit code $exitCode).")
        } else {
            appendLog("Server exited unexpectedly (exit code $exitCode).", LogLevel.ERROR)
        }
    }

    private fun unexpectedExitMessage(exitCode: Int, startup: StartupInfo): String {
        return if (startup.listening) {
            "The server exited unexpectedly (exit code $exitCode). See Logs for details."
        } else {
            "The server exited before it finished starting (exit code $exitCode). See Logs for details."
        }
    }

    private fun appendLog(message: String, level: LogLevel = LogLevel.INFO) {
        val entry = LogEntry(
            sequence = sequence.incrementAndGet(),
            timestamp = clock.instant(),
            level = level,
            message = message,
        )
        _logs.update { current -> (current + entry).takeLast(MAX_LOG_LINES) }
    }

    private fun levelFor(line: String): LogLevel = when {
        line.contains("ERROR", ignoreCase = true) || line.contains("panicked at", ignoreCase = true) ->
            LogLevel.ERROR
        line.contains("WARN", ignoreCase = true) -> LogLevel.WARN
        else -> LogLevel.INFO
    }

    private fun Process.exitValueOrNull(): Int? = runCatching { exitValue() }.getOrNull()

    private companion object {
        const val MAX_LOG_LINES = 3_000
        const val MAX_BACKUP_LOG_LINES = 100
    }
}
