package dev.syna.servergui.core

import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupScheduleTest {
    private val now = Instant.parse("2026-12-01T12:00:00Z")

    @Test
    fun `interval hours are bounded and produce the next run`() {
        assertEquals(BackupSchedule.MIN_INTERVAL_HOURS, BackupSchedule.clampIntervalHours(0))
        assertEquals(BackupSchedule.MAX_INTERVAL_HOURS, BackupSchedule.clampIntervalHours(10_000))
        assertEquals(12, BackupSchedule.clampIntervalHours(12))
        assertEquals(BackupSchedule.MIN_RETENTION, BackupSchedule.clampRetention(-1))
        assertEquals(BackupSchedule.MAX_RETENTION, BackupSchedule.clampRetention(31))

        assertEquals(
            Instant.parse("2026-12-02T00:00:00Z"),
            BackupSchedule.nextRunAt(now, 12),
        )
        assertEquals(
            Instant.parse("2026-12-08T12:00:00Z"),
            BackupSchedule.nextRunAt(now, 168),
        )
    }

    @Test
    fun `due is false before the instant and true at or after it`() {
        val next = now.plusSeconds(60)
        assertFalse(BackupSchedule.isDue(next, now))
        assertFalse(BackupSchedule.isDue(next, now.plusSeconds(59)))
        assertTrue(BackupSchedule.isDue(next, now.plusSeconds(60)))
        assertTrue(BackupSchedule.isDue(next, now.plusSeconds(61)))
        assertFalse(BackupSchedule.isDue(null, now))
    }

    @Test
    fun `epoch sentinel and invalid values are absent`() {
        assertNull(BackupSchedule.instantOrNull(0))
        assertNull(BackupSchedule.instantOrNull(-1))
        assertEquals(now, BackupSchedule.instantOrNull(now.toEpochMilli()))
        assertNull(AppConfig().autoBackupLastRunAt())
        assertNull(AppConfig().autoBackupNextRunAt())
    }

    @Test
    fun `policy skips when disabled or no destination`() {
        val disabled = AppConfig(autoBackupEnabled = false)
        assertEquals(
            AutoBackupDecision.Skip(AutoBackupSkipReason.DISABLED),
            AutoBackupPolicy.decide(disabled, now, relayRunning = true, backupRunning = false),
        )

        val noDestination = AppConfig(
            autoBackupEnabled = true,
            autoBackupDestination = "",
            autoBackupNextRunEpochMs = now.toEpochMilli(),
        )
        assertEquals(
            AutoBackupDecision.Skip(AutoBackupSkipReason.NO_DESTINATION),
            AutoBackupPolicy.decide(noDestination, now, relayRunning = true, backupRunning = false),
        )
    }

    @Test
    fun `policy skips when the destination is a file`() {
        val file = Files.createTempFile("syna-auto-backup-file", ".txt")
        try {
            val config = AppConfig(
                autoBackupEnabled = true,
                autoBackupDestination = file.toString(),
                autoBackupNextRunEpochMs = now.toEpochMilli(),
            )
            assertEquals(
                AutoBackupDecision.Skip(AutoBackupSkipReason.INVALID_DESTINATION),
                AutoBackupPolicy.decide(config, now, relayRunning = true, backupRunning = false),
            )
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun `policy waits for a running relay and an in-flight backup`() {
        val destination = Files.createTempDirectory("syna-auto-backup-policy")
        try {
            val config = AppConfig(
                autoBackupEnabled = true,
                autoBackupDestination = destination.toString(),
                autoBackupNextRunEpochMs = now.minusSeconds(1).toEpochMilli(),
            )
            assertEquals(
                AutoBackupDecision.Skip(
                    AutoBackupSkipReason.SERVER_NOT_RUNNING,
                    now.minusSeconds(1),
                ),
                AutoBackupPolicy.decide(config, now, relayRunning = false, backupRunning = false),
            )
            assertEquals(
                AutoBackupDecision.Skip(
                    AutoBackupSkipReason.BACKUP_RUNNING,
                    now.minusSeconds(1),
                ),
                AutoBackupPolicy.decide(config, now, relayRunning = true, backupRunning = true),
            )
        } finally {
            destination.toFile().deleteRecursively()
        }
    }

    @Test
    fun `policy requests a schedule before running and is due only at the stored instant`() {
        val destination = Files.createTempDirectory("syna-auto-backup-policy-due")
        try {
            val unscheduled = AppConfig(
                autoBackupEnabled = true,
                autoBackupDestination = destination.toString(),
            )
            assertEquals(
                AutoBackupDecision.Skip(AutoBackupSkipReason.SCHEDULE_NEEDED),
                AutoBackupPolicy.decide(unscheduled, now, relayRunning = true, backupRunning = false),
            )

            val future = unscheduled.copy(
                autoBackupNextRunEpochMs = now.plusSeconds(30).toEpochMilli(),
            )
            assertEquals(
                AutoBackupDecision.Skip(AutoBackupSkipReason.NOT_DUE, now.plusSeconds(30)),
                AutoBackupPolicy.decide(future, now, relayRunning = true, backupRunning = false),
            )

            val due = unscheduled.copy(
                autoBackupNextRunEpochMs = now.toEpochMilli(),
            )
            assertEquals(
                AutoBackupDecision.Due(destination.toAbsolutePath(), now),
                AutoBackupPolicy.decide(due, now, relayRunning = true, backupRunning = false),
            )
        } finally {
            destination.toFile().deleteRecursively()
        }
    }
}
