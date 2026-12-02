package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/**
 * Pure timing and bounds rules for automatic local backups. `AppConfig` stores
 * the schedule so a due backup survives a GUI restart; nothing here touches a
 * process or the disk.
 */
object BackupSchedule {
    const val MIN_INTERVAL_HOURS: Int = 1
    const val MAX_INTERVAL_HOURS: Int = 24 * 7
    const val DEFAULT_INTERVAL_HOURS: Int = 24

    const val MIN_RETENTION: Int = 1
    const val MAX_RETENTION: Int = 30
    const val DEFAULT_RETENTION: Int = 7

    fun clampIntervalHours(hours: Int): Int =
        hours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)

    fun clampRetention(count: Int): Int =
        count.coerceIn(MIN_RETENTION, MAX_RETENTION)

    fun interval(hours: Int): Duration =
        Duration.ofHours(clampIntervalHours(hours).toLong())

    fun nextRunAt(from: Instant, intervalHours: Int): Instant =
        from.plus(interval(intervalHours))

    fun isDue(nextRunAt: Instant?, now: Instant): Boolean =
        nextRunAt != null && !now.isBefore(nextRunAt)

    /** `0` (the persisted "never" sentinel) or a non-positive value means absent. */
    fun instantOrNull(epochMillis: Long): Instant? =
        if (epochMillis <= 0L) null else Instant.ofEpochMilli(epochMillis)

    fun intervalLabel(hours: Int): String = when (clampIntervalHours(hours)) {
        1 -> "Every hour"
        12 -> "Every 12 hours"
        24 -> "Daily"
        168 -> "Weekly"
        else -> "Every ${clampIntervalHours(hours)} hours"
    }
}

fun AppConfig.autoBackupLastRunAt(): Instant? =
    BackupSchedule.instantOrNull(autoBackupLastRunEpochMs)

fun AppConfig.autoBackupNextRunAt(): Instant? =
    BackupSchedule.instantOrNull(autoBackupNextRunEpochMs)

/** Why the automatic backup loop did or did not start a backup on this tick. */
enum class AutoBackupSkipReason {
    DISABLED,
    NO_DESTINATION,
    INVALID_DESTINATION,
    SCHEDULE_NEEDED,
    SERVER_NOT_RUNNING,
    BACKUP_RUNNING,
    NOT_DUE,
}

sealed interface AutoBackupDecision {
    data class Due(
        val destinationParent: Path,
        val dueAt: Instant,
    ) : AutoBackupDecision

    data class Skip(
        val reason: AutoBackupSkipReason,
        val nextRunAt: Instant? = null,
    ) : AutoBackupDecision
}

/**
 * Decides one tick. The relay must be RUNNING, no manual or automatic backup
 * may be in flight, and the persisted next-run instant must be due. When no
 * schedule exists yet, the scheduler records one full interval (or the bounded
 * configured interval) from now instead of surprising the operator with an
 * immediate backup.
 */
object AutoBackupPolicy {
    fun decide(
        config: AppConfig,
        now: Instant,
        relayRunning: Boolean,
        backupRunning: Boolean,
    ): AutoBackupDecision {
        if (!config.autoBackupEnabled) {
            return AutoBackupDecision.Skip(AutoBackupSkipReason.DISABLED)
        }

        if (config.autoBackupDestination.isBlank()) {
            return AutoBackupDecision.Skip(AutoBackupSkipReason.NO_DESTINATION)
        }

        val destination = runCatching {
            PlatformPaths.resolveUserPath(config.autoBackupDestination)
        }.getOrElse {
            return AutoBackupDecision.Skip(AutoBackupSkipReason.INVALID_DESTINATION)
        }
        if (Files.exists(destination) && !Files.isDirectory(destination)) {
            return AutoBackupDecision.Skip(AutoBackupSkipReason.INVALID_DESTINATION)
        }

        val nextRun = config.autoBackupNextRunAt()
            ?: return AutoBackupDecision.Skip(AutoBackupSkipReason.SCHEDULE_NEEDED)

        if (!relayRunning) {
            return AutoBackupDecision.Skip(AutoBackupSkipReason.SERVER_NOT_RUNNING, nextRun)
        }
        if (backupRunning) {
            return AutoBackupDecision.Skip(AutoBackupSkipReason.BACKUP_RUNNING, nextRun)
        }
        if (!BackupSchedule.isDue(nextRun, now)) {
            return AutoBackupDecision.Skip(AutoBackupSkipReason.NOT_DUE, nextRun)
        }

        return AutoBackupDecision.Due(destinationParent = destination, dueAt = nextRun)
    }
}
