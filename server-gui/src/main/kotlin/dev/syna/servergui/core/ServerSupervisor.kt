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
import kotlinx.coroutines.delay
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
    private val startupTimeout: Duration = Duration.ofSeconds(20),
    private val bindProbe: (String) -> Boolean = ::probeRelayListening,
    private val getenv: () -> Map<String, String> = { System.getenv() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationMutex = Mutex()
    private val sequence = AtomicLong(0)
    private val sessionCounter = AtomicLong(0)
    private val backupRunner = BackupRunner(resolver, clock)
    private val restoreRunner = RestoreRunner(
        safetyBackup = SafetyBackup { config, parent ->
            SafetySnapshot.create(config, parent, clock).copy(kind = BackupKind.SAFETY)
        },
    )
    private val recoveryCoordinator = RecoveryCoordinator { config ->
        restoreRunner.recoverInterrupted(config)
    }
    val recoveryState: StateFlow<RecoveryState> = recoveryCoordinator.state
    internal val recoveryRunCount: Int
        get() = recoveryCoordinator.runCount

    private val dataLockGuard = Any()
    private val dataLocks = mutableMapOf<Path, DataDirectoryLock>()

    private val _snapshot = MutableStateFlow(ServerSnapshot())
    val snapshot: StateFlow<ServerSnapshot> = _snapshot.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    /** True while a manual or automatic backup process is in flight. */
    private val _backupRunning = MutableStateFlow(false)
    val backupRunning: StateFlow<Boolean> = _backupRunning.asStateFlow()

    /** True while a restore owns the live data paths. */
    private val _restoreRunning = MutableStateFlow(false)
    val restoreRunning: StateFlow<Boolean> = _restoreRunning.asStateFlow()

    /** True while any backup or restore operation is in flight. */
    private val _operationRunning = MutableStateFlow(false)
    val operationRunning: StateFlow<Boolean> = _operationRunning.asStateFlow()

    /** Serializes backups and restores; the safety backup runs inside this gate. */
    private val dataOperationGate = Mutex()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stopRequested: Boolean = false

    /** Set before the UI stops the relay, covering the pre-swap close window. */
    @Volatile
    private var restoreIntent: Boolean = false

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

    /** Starts recovery once, before path edits or the first operation. */
    fun beginRecovery(config: AppConfig) {
        scope.launch {
            val normalized = config.normalized()
            val ownershipProblem = ensureDataOwnership(normalized.databasePath)
            if (ownershipProblem != null) {
                recoveryCoordinator.markFailed(ownershipProblem)
                _snapshot.value = ServerSnapshot(
                    phase = ServerPhase.FAULT,
                    error = ownershipProblem,
                    databasePath = normalized.databasePath,
                    bindAddress = normalized.bindAddress,
                )
                appendLog(ownershipProblem, LogLevel.ERROR)
                return@launch
            }
            detectForeignRelay(normalized.databasePath, normalized.bindAddress)?.let { problem ->
                recoveryCoordinator.markFailed(problem)
                _snapshot.value = ServerSnapshot(
                    phase = ServerPhase.FAULT,
                    error = problem,
                    databasePath = normalized.databasePath,
                    bindAddress = normalized.bindAddress,
                )
                appendLog(problem, LogLevel.ERROR)
                return@launch
            }
            val recovery = recoveryCoordinator.await(normalized)
            recovery.message?.let { appendLog(it, if (recovery.problems.isEmpty()) LogLevel.WARN else LogLevel.ERROR) }
            recovery.problems.forEach { appendLog("Restore recovery: $it", LogLevel.ERROR) }
        }
    }

    /** Allows path edits after an unrecoverable journal was explicitly set aside. */
    fun abandonRecovery() {
        recoveryCoordinator.abandon()
        appendLog("Interrupted-restore recovery was explicitly abandoned for this session.", LogLevel.WARN)
    }

    /** Marks the pre-stop window so window close cannot interrupt a restore. */
    fun beginRestore() {
        restoreIntent = true
    }

    fun abandonRestore() {
        if (!_restoreRunning.value) restoreIntent = false
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /**
     * Acquires and keeps the per-data-directory lock. A second GUI process (or
     * a second supervisor in tests) gets a diagnostic instead of racing the
     * same journal and live trees.
     */
    private fun ensureDataOwnership(database: String): String? {
        val path = runCatching { PlatformPaths.resolveUserPath(database) }.getOrNull()
            ?: return "The database path is not valid: $database"
        val directory = path.parent ?: return "The live database path has no parent directory."
        synchronized(dataLockGuard) {
            if (dataLocks.containsKey(directory)) return null
            val lock = try {
                DataDirectoryLock.acquire(directory)
            } catch (error: Exception) {
                return "Could not lock the data directory $directory: " +
                    (error.message ?: "I/O error")
            }
            if (lock == null) {
                val pid = DataDirectoryLock.recordedOwnerPid(directory)
                return "Another Syna Server GUI process" +
                    (pid?.let { " (pid $it)" } ?: "") +
                    " is already using the data directory $directory."
            }
            dataLocks[directory] = lock
            return null
        }
    }

    /**
     * Detects a relay that is still running outside this supervisor, before a
     * restore would replace files under it.
     */
    private fun detectForeignRelay(database: String, bindAddress: String): String? {
        val directory = runCatching { PlatformPaths.resolveUserPath(database) }
            .getOrNull()?.parent ?: return null
        val ownProcess = process
        val relayPid = DataDirectoryLock.readRelayPid(directory)
        if (relayPid != null && foreignProcessAlive(relayPid) &&
            ownProcess?.pid() != relayPid
        ) {
            return "Another relay process (pid $relayPid) is still using $directory. " +
                "Stop it before restoring."
        }
        if (ownProcess?.isAlive != true && bindProbe(bindAddress)) {
            return "Another process is already listening on $bindAddress. " +
                "Stop the relay or change the bind address before restoring."
        }
        return null
    }

    private fun releaseDataOwnership() {
        synchronized(dataLockGuard) {
            dataLocks.values.forEach { runCatching { it.close() } }
            dataLocks.clear()
        }
    }

    /**
     * Creates a hot backup in a new timestamped child of [destinationParent].
     * This launches a separate short-lived server process, so it works while
     * the supervised relay is running. The blocking process run happens on
     * [Dispatchers.IO]; callers may invoke it from the UI coroutine scope.
     */
    suspend fun backup(
        config: AppConfig,
        destinationParent: Path,
        kind: BackupKind = BackupKind.MANUAL,
    ): BackupResult = withContext(Dispatchers.IO) {
        if (synchronized(lifecycleLock) { shuttingDown }) {
            return@withContext BackupResult(
                success = false,
                kind = kind,
                message = "The GUI is shutting down; the backup was not started.",
            )
        }
        val normalized = config.normalized()
        ensureDataOwnership(normalized.databasePath)?.let { problem ->
            return@withContext BackupResult(success = false, kind = kind, message = problem)
        }

        // Serialize manual, automatic, and restore safety backups. The safety
        // backup itself uses the runner directly while this gate is held.
        if (!dataOperationGate.tryLock()) {
            val message = if (_restoreRunning.value) {
                "A restore is already running. Wait for it to finish and try again."
            } else {
                "Another backup is already running. Wait for it to finish and try again."
            }
            return@withContext BackupResult(success = false, message = message)
        }
        _backupRunning.value = true
        _operationRunning.value = true
        try {
            val recovery = recoveryCoordinator.await(normalized)
            if (recovery.recovered && recovery.message != null) {
                appendLog(recovery.message, LogLevel.WARN)
            }
            if (recovery.problems.isNotEmpty()) {
                val result = BackupResult(
                    success = false,
                    kind = kind,
                    message = "A previous restore must be recovered before backing up. " +
                        recovery.problems.joinToString(" "),
                )
                recordBackup(result)
                return@withContext result
            }
            val result = backupRunner.backup(normalized, destinationParent, kind)
            // A zero exit status is not enough: an old binary or wrapper can
            // exit successfully without writing a restorable backup. Record
            // the GUI-owned kind/source and tree hashes, then verify with the
            // same inspector restores use.
            val verified = if (result.success && result.destination != null) {
                val inspection = runCatching {
                    BackupInspector.enrich(
                        result.destination,
                        kind.manifestValue,
                        kind.source,
                    )
                    BackupInspector.inspect(result.destination)
                }.getOrElse { error ->
                    val failed = result.copy(
                        success = false,
                        message = "The backup could not be verified: " +
                            (error.message ?: "I/O error"),
                    )
                    recordBackup(failed)
                    return@withContext failed
                }
                if (!inspection.verified) {
                    result.copy(
                        success = false,
                        message = "The backup command exited successfully but the backup " +
                            "failed verification: " +
                            inspection.problems.joinToString(" "),
                    )
                } else {
                    result
                }
            } else {
                result
            }
            verified.warnings.forEach { warning -> appendLog("Backup: $warning", LogLevel.WARN) }
            recordBackup(verified)
            verified
        } finally {
            _backupRunning.value = false
            _operationRunning.value = false
            dataOperationGate.unlock()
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
            if (!_snapshot.value.phase.isActive && process?.isAlive != true) {
                return@withContext true
            }
            withTimeoutOrNull(timeout.toMillis().coerceAtLeast(1)) {
                _snapshot.first { !it.phase.isActive }
                process?.isAlive != true
            } ?: false
        }

    /**
     * Restores a verified local backup after taking a safety backup. The
     * supervised server must be stopped; the UI stops it first and passes
     * [restartAfter] when it was running before the restore. A failure after
     * the relay was stopped still restarts it after the rollback.
     */
    suspend fun restore(
        config: AppConfig,
        backupDirectory: Path,
        safetyParent: Path,
        restartAfter: Boolean = false,
        onProgress: (RestoreProgress) -> Unit = {},
    ): RestoreResult = withContext(Dispatchers.IO) {
        restoreIntent = true
        try {
            restoreLocked(config, backupDirectory, safetyParent, restartAfter, onProgress)
        } finally {
            restoreIntent = false
        }
    }

    private suspend fun restoreLocked(
        config: AppConfig,
        backupDirectory: Path,
        safetyParent: Path,
        restartAfter: Boolean,
        onProgress: (RestoreProgress) -> Unit,
    ): RestoreResult = withContext(Dispatchers.IO) {
        if (synchronized(lifecycleLock) { shuttingDown }) {
            return@withContext RestoreResult(
                success = false,
                source = backupDirectory,
                message = "The GUI is shutting down; the restore was not started.",
            )
        }
        val normalized = config.normalized()
        ensureDataOwnership(normalized.databasePath)?.let { problem ->
            return@withContext RestoreResult(
                success = false,
                source = backupDirectory,
                message = problem,
            )
        }

        if (!dataOperationGate.tryLock()) {
            val message = if (_backupRunning.value) {
                "A backup is already running. Wait for it to finish and try again."
            } else {
                "Another restore is already running. Wait for it to finish and try again."
            }
            val rejected = RestoreResult(
                success = false,
                source = backupDirectory,
                message = message,
            )
            // The UI stops the relay before calling restore. If only a backup
            // blocked this attempt, restart the relay it stopped.
            return@withContext if (restartAfter &&
                !_restoreRunning.value &&
                !_snapshot.value.phase.isActive
            ) {
                restartAfterRestore(config, rejected, onProgress)
            } else {
                rejected
            }
        }

        _restoreRunning.value = true
        _operationRunning.value = true
        try {
            var shouldRestart = false
            val result = operationMutex.withLock {
                if (_snapshot.value.phase.isActive || process?.isAlive == true) {
                    return@withLock RestoreResult(
                        success = false,
                        source = backupDirectory,
                        message = "Stop the supervised server before restoring a backup.",
                    )
                }
                shouldRestart = restartAfter
                detectForeignRelay(normalized.databasePath, normalized.bindAddress)?.let { problem ->
                    return@withLock RestoreResult(
                        success = false,
                        source = backupDirectory,
                        message = problem,
                    )
                }

                val recovery = recoveryCoordinator.await(normalized)
                if (recovery.problems.isNotEmpty()) {
                    return@withLock RestoreResult(
                        success = false,
                        source = backupDirectory,
                        message = "An interrupted restore must be recovered first. " +
                            recovery.problems.joinToString(" "),
                    )
                }

                val restored = try {
                    restoreRunner.restore(
                        normalized,
                        backupDirectory,
                        safetyParent,
                        onProgress,
                        recovery,
                    )
                } catch (error: Exception) {
                    RestoreResult(
                        success = false,
                        source = backupDirectory,
                        message = "The restore failed unexpectedly: " +
                            (error.message ?: error::class.simpleName.orEmpty()),
                    )
                }
                recordRestore(restored)
                restored
            }

            if (!shouldRestart) {
                result
            } else {
                restartAfterRestore(config, result, onProgress)
            }
        } finally {
            _restoreRunning.value = false
            _operationRunning.value = false
            dataOperationGate.unlock()
        }
    }

    private suspend fun restartAfterRestore(
        config: AppConfig,
        result: RestoreResult,
        onProgress: (RestoreProgress) -> Unit,
    ): RestoreResult {
        onProgress(
            RestoreProgress(
                RestoreStage.RESTARTING,
                "Restarting the relay after the restore…",
            ),
        )
        startInternal(config)
        appendLog("Restart requested after restore.")
        // Observe the result instead of assuming that a request is a restart.
        val observed = withTimeoutOrNull(startupTimeout.toMillis().coerceAtLeast(1)) {
            _snapshot.first { it.phase != ServerPhase.STARTING }
        } ?: _snapshot.value
        val restartError = observed.error
        val restarted = when (observed.phase) {
            ServerPhase.RUNNING -> result.copy(serverWasRunning = true, serverRestarted = true)
            ServerPhase.STARTING -> result.copy(
                serverWasRunning = true,
                serverRestarted = observed.pid != null,
                warnings = result.warnings +
                    "The relay is still starting; check Overview before using it.",
            )
            else -> result.copy(
                serverWasRunning = true,
                serverRestarted = false,
                warnings = result.warnings +
                    ("The server did not restart" +
                        (restartError?.let { ": $it" } ?: " (exit code ${observed.exitCode ?: "unknown"}).")),
            )
        }
        if (restarted.serverRestarted) {
            appendLog("Relay restarted after restore (pid ${observed.pid}).")
        } else {
            appendLog("Relay did not restart after restore.", LogLevel.ERROR)
        }
        return restarted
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

    /**
     * The window must stay open while a restore is swapping live data; closing
     * it would interrupt the journaled rollback. A backup is still cancellable.
     */
    fun canClose(): Boolean {
        if (!_restoreRunning.value && !restoreIntent) return true
        appendLog(
            "Window close blocked while a restore is running. Wait for it to finish.",
            LogLevel.WARN,
        )
        return false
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
            if (!current.isAlive) {
                runCatching {
                    val directory = PlatformPaths.resolveUserPath(
                        _snapshot.value.databasePath.orEmpty(),
                    ).parent
                    if (directory != null) {
                        DataDirectoryLock.clearRelayPid(directory, current.pid())
                    }
                }
            }
        }
        releaseDataOwnership()
        scope.cancel()
    }

    private suspend fun startInternal(config: AppConfig) = operationMutex.withLock {
        if (_snapshot.value.phase.isActive) return@withLock
        if (synchronized(lifecycleLock) { shuttingDown }) return@withLock
        if (process?.isAlive == true) {
            val message = "A server process is still alive; stop it before starting another."
            _snapshot.update { it.copy(phase = ServerPhase.FAULT, error = message, pid = process?.pid()) }
            appendLog(message, LogLevel.ERROR)
            return@withLock
        }

        val normalized = config.normalized()
        try {
            startLocked(normalized)
        } catch (error: Exception) {
            // Unexpected failures (blank TLS dirs, unreadable paths, process
            // builder surprises) must surface as a fault instead of vanishing
            // inside the coroutine.
            val message = "The server could not be started: " +
                (error.message ?: error::class.simpleName.orEmpty())
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = normalized.databasePath,
                bindAddress = normalized.bindAddress,
            )
            appendLog(message, LogLevel.ERROR)
        }
    }

    private suspend fun startLocked(normalized: AppConfig) {
        val validationError = normalized.validate()
        if (validationError != null) {
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = validationError,
                databasePath = normalized.databasePath,
                bindAddress = normalized.bindAddress,
            )
            appendLog("Cannot start the server: $validationError", LogLevel.ERROR)
            return
        }

        ensureDataOwnership(normalized.databasePath)?.let { problem ->
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = problem,
                databasePath = normalized.databasePath,
                bindAddress = normalized.bindAddress,
            )
            appendLog(problem, LogLevel.ERROR)
            return
        }

        val recovery = recoveryCoordinator.await(normalized)
        if (recovery.recovered && recovery.message != null) {
            appendLog(recovery.message, LogLevel.WARN)
        }
        if (recovery.problems.isNotEmpty()) {
            val message = "An interrupted restore could not be recovered: " +
                recovery.problems.joinToString(" ")
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = normalized.databasePath,
                bindAddress = normalized.bindAddress,
            )
            appendLog(message, LogLevel.ERROR)
            return
        }

        val effectiveDatabasePath = PlatformPaths.resolveUserPath(normalized.databasePath)
        detectForeignRelay(normalized.databasePath, normalized.bindAddress)?.let { problem ->
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = problem,
                databasePath = effectiveDatabasePath.toString(),
                bindAddress = normalized.bindAddress,
            )
            appendLog(problem, LogLevel.ERROR)
            return
        }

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
            return
        }

        val effectiveLive = normalized.resolveLivePaths()
        if (!Files.exists(effectiveLive.database, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            val discovered = ExistingDataDiscovery.discover()
            if (discovered != null &&
                discovered.database.toAbsolutePath().normalize() !=
                effectiveLive.database.toAbsolutePath().normalize()
            ) {
                val message = "An existing Syna database was found at " +
                    "${discovered.database.toAbsolutePath().normalize()}, but the configured " +
                    "database ${effectiveLive.database.toAbsolutePath().normalize()} does not exist. " +
                    "Use the data migration in Settings or point the database path at the existing file."
                _snapshot.value = ServerSnapshot(
                    phase = ServerPhase.FAULT,
                    error = message,
                    databasePath = effectiveDatabasePath.toString(),
                    bindAddress = normalized.bindAddress,
                )
                appendLog(message, LogLevel.ERROR)
                return
            }
        }
        try {
            effectiveLive.database.parent?.let(Files::createDirectories)
            Files.createDirectories(effectiveLive.blobDirectory)
            Files.createDirectories(effectiveLive.avatarDirectory)
            effectiveLive.tlsDirectory?.let(Files::createDirectories)
        } catch (error: Exception) {
            val message = "Could not create a live data directory: ${error.message ?: "unknown error"}"
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = effectiveDatabasePath.toString(),
                bindAddress = normalized.bindAddress,
                blobDirectory = effectiveLive.blobDirectory.toString(),
                avatarDirectory = effectiveLive.avatarDirectory.toString(),
            )
            appendLog(message, LogLevel.ERROR)
            return
        }

        // Directories created just now can expose a symlinked overlap that did
        // not exist during validation.
        try {
            RestorePlanner.validateLiveLayout(normalized)
        } catch (error: Exception) {
            val message = "The live data layout is unsafe: " +
                (error.message ?: error::class.simpleName.orEmpty())
            _snapshot.value = ServerSnapshot(
                phase = ServerPhase.FAULT,
                error = message,
                databasePath = effectiveDatabasePath.toString(),
                bindAddress = normalized.bindAddress,
            )
            appendLog(message, LogLevel.ERROR)
            return
        }

        val effectiveTlsDirectory = effectiveLive.tlsDirectory?.toString()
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
            tlsDirectory = effectiveTlsDirectory,
            blobDirectory = effectiveLive.blobDirectory.toString(),
            avatarDirectory = effectiveLive.avatarDirectory.toString(),
        )
        appendLog("Starting ${binary.displayPath} (${binary.source.label}).")
        appendLog(
            "SYNA_DB=$effectiveDatabasePath  SYNA_BIND=${normalized.bindAddress}  " +
                "SYNA_TLS=${if (normalized.tlsEnabled) "1" else "0"}",
        )

        val overrides = linkedMapOf(
            "SYNA_DB" to effectiveDatabasePath.toString(),
            "SYNA_BIND" to normalized.bindAddress,
            "SYNA_BLOBS" to effectiveLive.blobDirectory.toString(),
            "SYNA_AVATARS" to effectiveLive.avatarDirectory.toString(),
            "SYNA_TLS" to if (normalized.tlsEnabled) "1" else "0",
        )
        normalized.storageRoot.takeIf { it.isNotBlank() }?.let { root ->
            overrides["SYNA_DATA_ROOT"] =
                runCatching { PlatformPaths.resolveUserPath(root).toString() }.getOrDefault(root)
        }
        if (normalized.tlsEnabled && effectiveTlsDirectory != null) {
            overrides["SYNA_TLS_DIR"] = effectiveTlsDirectory
        }
        val environment = ChildEnvironment.sanitize(getenv(), overrides)
        environment.ignoredOverrides.forEach {
            appendLog("Ignored inherited $it for the server process.", LogLevel.WARN)
        }

        val builder = ProcessBuilder(binary.path.toString())
            .redirectErrorStream(true)
        builder.environment().apply {
            clear()
            putAll(environment.values)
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
            return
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
            return
        }

        val dataDirectory = effectiveDatabasePath.parent
        if (dataDirectory != null) {
            DataDirectoryLock.writeRelayPid(dataDirectory, started.pid())
        }
        _snapshot.update { snapshot ->
            if (snapshot.sessionId == session) snapshot.copy(pid = started.pid()) else snapshot
        }
        appendLog("Server process started (pid ${started.pid()}).")

        val reader = scope.launch(Dispatchers.IO) { pumpOutput(started, session) }
        scope.launch(Dispatchers.IO) { awaitExit(started, session, reader) }
        scope.launch(Dispatchers.IO) {
            delay(startupTimeout.toMillis().coerceAtLeast(1))
            val current = _snapshot.value
            if (current.sessionId == session && current.phase == ServerPhase.STARTING) {
                val message = "The server did not finish starting within " +
                    "${startupTimeout.seconds} seconds."
                // Record the specific failure before killing the process; the
                // await-exit coroutine preserves an existing fault message.
                _snapshot.update { snapshot ->
                    if (snapshot.sessionId != session || snapshot.phase != ServerPhase.STARTING) {
                        snapshot
                    } else {
                        snapshot.copy(
                            phase = ServerPhase.FAULT,
                            pid = null,
                            startedAt = null,
                            stoppedAt = clock.instant(),
                            error = message,
                        )
                    }
                }
                appendLog(message, LogLevel.ERROR)
                runCatching { started.destroy() }
                if (!runCatching { started.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(false)) {
                    runCatching { started.destroyForcibly() }
                }
                dataDirectory?.let { DataDirectoryLock.clearRelayPid(it, started.pid()) }
            }
        }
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

        // A force-kill request is not proof of death. Keep the process
        // reference and fail closed if it is still alive.
        if (current.isAlive) {
            val message = "The server process (pid ${current.pid()}) is still alive after a forced stop."
            appendLog(message, LogLevel.ERROR)
            _snapshot.update { snapshot ->
                snapshot.copy(
                    phase = ServerPhase.FAULT,
                    pid = current.pid(),
                    error = message,
                )
            }
            return@withLock
        }

        val dataDirectory = runCatching {
            PlatformPaths.resolveUserPath(_snapshot.value.databasePath.orEmpty()).parent
        }.getOrNull()
        if (dataDirectory != null) {
            DataDirectoryLock.clearRelayPid(dataDirectory, current.pid())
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
                    error = if (wasRequested) {
                        null
                    } else {
                        // Keep a more specific failure (startup timeout) that
                        // was recorded before the killed process reaped.
                        snapshot.error ?: unexpectedExitMessage(exitCode, snapshot.startup)
                    },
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
