package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Live status of the automatic backup loop. The durable fields (last run,
 * next run, last result) are also persisted in `AppConfig`; this status adds
 * the in-flight flag and transient warnings.
 */
data class AutoBackupStatus(
    val running: Boolean = false,
    val lastRunAt: Instant? = null,
    val lastSucceeded: Boolean? = null,
    val lastMessage: String? = null,
    val nextRunAt: Instant? = null,
    val retentionWarning: String? = null,
    val lastSkipReason: AutoBackupSkipReason? = null,
    val lastError: String? = null,
)

data class AutoBackupTick(
    val decision: AutoBackupDecision,
    val result: BackupResult? = null,
    val retention: RetentionResult? = null,
)

/**
 * Small supervised loop that runs automatic backups while the GUI is open.
 *
 * It only calls [runBackup] when [AutoBackupPolicy] says the relay is RUNNING,
 * no other backup is active, and the persisted next-run instant is due. A
 * failed backup is recorded and the next run is still scheduled; it never
 * stops the relay or escapes the loop. Retention cleanup runs only after a
 * successful backup.
 *
 * Tests drive [tick] directly with a fake clock, directory, and backup lambda.
 */
class AutoBackupScheduler(
    private val clock: Clock = Clock.systemUTC(),
    private val configProvider: () -> AppConfig,
    private val relayRunning: () -> Boolean,
    private val backupRunning: () -> Boolean = { false },
    private val runBackup: suspend (AppConfig, Path, BackupKind) -> BackupResult,
    private val onConfigChanged: (AppConfig) -> Unit = {},
    private val prune: (Path, Int) -> RetentionResult = { parent, keep ->
        BackupRetention.prune(parent, keep)
    },
    private val ensureDestination: (Path) -> Unit = { Files.createDirectories(it) },
    private val tickInterval: Duration = DEFAULT_TICK_INTERVAL,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tickGuard = AtomicBoolean(false)
    private var loop: Job? = null

    private val _status = MutableStateFlow(initialStatus(configProvider()))
    val status: StateFlow<AutoBackupStatus> = _status.asStateFlow()

    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                try {
                    tick()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _status.update {
                        it.copy(
                            running = false,
                            lastError = "Automatic backup scheduler error: " +
                                (error.message ?: error::class.simpleName.orEmpty()),
                        )
                    }
                }
                delay(tickInterval.toMillis().coerceAtLeast(1_000L))
            }
        }
    }

    fun stop() {
        loop?.cancel()
        loop = null
    }

    /** Releases the loop's coroutine scope when the GUI closes. */
    fun shutdown() {
        stop()
        scope.cancel()
    }

    /**
     * Re-reads persisted schedule fields after the operator saves settings, so
     * the next-run display updates before the next tick.
     */
    fun refreshFromConfig() {
        val config = configProvider()
        _status.update {
            it.copy(
                nextRunAt = if (config.autoBackupEnabled) config.autoBackupNextRunAt() else null,
            )
        }
    }

    suspend fun tick(): AutoBackupTick {
        if (!tickGuard.compareAndSet(false, true)) {
            return AutoBackupTick(
                AutoBackupDecision.Skip(AutoBackupSkipReason.BACKUP_RUNNING),
            )
        }
        return try {
            tickInternal()
        } finally {
            tickGuard.set(false)
        }
    }

    private suspend fun tickInternal(): AutoBackupTick {
        val config = configProvider()
        val now = clock.instant()
        val decision = AutoBackupPolicy.decide(
            config = config,
            now = now,
            relayRunning = relayRunning(),
            backupRunning = backupRunning(),
        )

        when (decision) {
            is AutoBackupDecision.Skip -> {
                if (decision.reason == AutoBackupSkipReason.SCHEDULE_NEEDED) {
                    val next = BackupSchedule.nextRunAt(now, config.autoBackupIntervalHours)
                    persistConfig(config.copy(autoBackupNextRunEpochMs = next.toEpochMilli()))
                    _status.update {
                        it.copy(
                            nextRunAt = next,
                            lastSkipReason = decision.reason,
                        )
                    }
                } else {
                    _status.update {
                        it.copy(
                            nextRunAt = decision.nextRunAt
                                ?: if (config.autoBackupEnabled) it.nextRunAt else null,
                            lastSkipReason = decision.reason,
                        )
                    }
                }
                return AutoBackupTick(decision)
            }

            is AutoBackupDecision.Due -> return runDue(config, decision)
        }
    }

    private suspend fun runDue(
        config: AppConfig,
        due: AutoBackupDecision.Due,
    ): AutoBackupTick {
        _status.update {
            it.copy(
                running = true,
                nextRunAt = due.dueAt,
                lastSkipReason = null,
                lastError = null,
            )
        }

        val result = try {
            runBackupSafely(config, due.destinationParent)
        } catch (error: CancellationException) {
            _status.update { it.copy(running = false) }
            throw error
        }

        var retention: RetentionResult? = null
        if (result.success) {
            val keep = configProvider().autoBackupRetention
            retention = try {
                prune(due.destinationParent, keep)
            } catch (error: CancellationException) {
                _status.update { it.copy(running = false) }
                throw error
            } catch (error: Exception) {
                RetentionResult(
                    failures = listOf(
                        "Retention cleanup failed: " +
                            (error.message ?: error::class.simpleName.orEmpty()),
                    ),
                )
            }
        }

        val finishedAt = clock.instant()
        val latest = configProvider()
        val next = if (latest.autoBackupEnabled) {
            BackupSchedule.nextRunAt(finishedAt, latest.autoBackupIntervalHours)
        } else {
            null
        }
        val warning = retention?.warning

        persistConfig(
            latest.copy(
                autoBackupLastRunEpochMs = finishedAt.toEpochMilli(),
                autoBackupNextRunEpochMs = next?.toEpochMilli() ?: 0L,
                autoBackupLastSucceeded = result.success,
                autoBackupLastResult = result.message.take(MAX_RESULT_CHARS),
            ),
        )

        _status.update {
            it.copy(
                running = false,
                lastRunAt = finishedAt,
                lastSucceeded = result.success,
                lastMessage = result.message,
                nextRunAt = next,
                retentionWarning = warning,
                lastSkipReason = null,
            )
        }

        return AutoBackupTick(decision = due, result = result, retention = retention)
    }

    private suspend fun runBackupSafely(config: AppConfig, parent: Path): BackupResult {
        return try {
            ensureDestination(parent)
            runBackup(config, parent, BackupKind.AUTOMATIC)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            BackupResult(
                success = false,
                message = "The automatic backup could not run: " +
                    (error.message ?: error::class.simpleName.orEmpty()),
            )
        }
    }

    private fun persistConfig(config: AppConfig) {
        try {
            onConfigChanged(config)
        } catch (error: Exception) {
            _status.update {
                it.copy(
                    lastError = "Could not persist the automatic backup schedule: " +
                        (error.message ?: error::class.simpleName.orEmpty()),
                )
            }
        }
    }

    private fun initialStatus(config: AppConfig): AutoBackupStatus {
        val lastRun = config.autoBackupLastRunAt()
        return AutoBackupStatus(
            lastRunAt = lastRun,
            lastSucceeded = if (lastRun != null) config.autoBackupLastSucceeded else null,
            lastMessage = config.autoBackupLastResult.takeIf { it.isNotBlank() },
            nextRunAt = if (config.autoBackupEnabled) config.autoBackupNextRunAt() else null,
        )
    }

    private companion object {
        val DEFAULT_TICK_INTERVAL: Duration = Duration.ofSeconds(20)
        const val MAX_RESULT_CHARS = 512
    }
}
