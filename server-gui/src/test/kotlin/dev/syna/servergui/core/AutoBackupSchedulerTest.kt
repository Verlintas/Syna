package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class AutoBackupSchedulerTest {
    private val directory = Files.createTempDirectory("syna-auto-backup-scheduler-test")
    private val now = Instant.parse("2026-12-01T12:00:00Z")
    private val parent = directory.resolve("backups").also(Files::createDirectories)

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `runs a due backup while the relay is running and schedules the next interval`() = runBlocking {
        var config = config(
            enabled = true,
            nextRun = now.minusSeconds(1),
            intervalHours = 12,
            retention = 2,
        )
        val calls = mutableListOf<Pair<AppConfig, Path>>()
        val retentionCalls = mutableListOf<Pair<Path, Int>>()
        val scheduler = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            runBackup = { candidate, destination, kind ->
                assertTrue(kind == BackupKind.AUTOMATIC)
                calls += candidate to destination
                BackupResult(
                    success = true,
                    destination = destination.resolve("syna-backup-20261201-120000"),
                    message = "Backup written.",
                )
            },
            prune = { destination, keep ->
                retentionCalls += destination to keep
                RetentionResult()
            },
        )

        val tick = scheduler.tick()

        assertTrue(tick.decision is AutoBackupDecision.Due, "${tick.decision}")
        assertTrue(tick.result?.success == true)
        assertEquals(1, calls.size)
        assertEquals(parent, calls.single().second)
        assertEquals(parent to 2, retentionCalls.single())
        assertEquals(now, scheduler.status.value.lastRunAt)
        assertEquals(true, scheduler.status.value.lastSucceeded)
        assertEquals(now.plusSeconds(12 * 3_600), scheduler.status.value.nextRunAt)
        assertEquals(now.toEpochMilli(), config.autoBackupLastRunEpochMs)
        assertEquals(now.plusSeconds(12 * 3_600).toEpochMilli(), config.autoBackupNextRunEpochMs)
        assertEquals(true, config.autoBackupLastSucceeded)
        assertEquals("Backup written.", config.autoBackupLastResult)
        assertFalse(scheduler.status.value.running)
    }

    @Test
    fun `disabled schedule never invokes a backup`() = runBlocking {
        var config = config(enabled = false, nextRun = now.minusSeconds(1))
        var calls = 0
        val scheduler = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            runBackup = { _, _, _ ->
                calls += 1
                BackupResult(success = true, message = "unexpected")
            },
        )

        val tick = scheduler.tick()

        assertEquals(
            AutoBackupDecision.Skip(AutoBackupSkipReason.DISABLED),
            tick.decision,
        )
        assertEquals(0, calls)
        assertNull(tick.result)
    }

    @Test
    fun `skips a due run when another backup is already running`() = runBlocking {
        var config = config(enabled = true, nextRun = now.minusSeconds(1))
        var calls = 0
        val scheduler = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            backupRunning = { true },
            runBackup = { _, _, _ ->
                calls += 1
                BackupResult(success = true, message = "unexpected")
            },
        )

        val tick = scheduler.tick()

        assertEquals(
            AutoBackupDecision.Skip(
                AutoBackupSkipReason.BACKUP_RUNNING,
                now.minusSeconds(1),
            ),
            tick.decision,
        )
        assertEquals(0, calls)
        assertEquals(
            AutoBackupSkipReason.BACKUP_RUNNING,
            scheduler.status.value.lastSkipReason,
        )
    }

    @Test
    fun `skips when the relay is not running and when the next run is in the future`() = runBlocking {
        var calls = 0
        var config = config(enabled = true, nextRun = now.minusSeconds(1))
        val stopped = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            relayRunning = { false },
            runBackup = { _, _, _ ->
                calls += 1
                BackupResult(success = true, message = "unexpected")
            },
        )

        assertEquals(
            AutoBackupDecision.Skip(
                AutoBackupSkipReason.SERVER_NOT_RUNNING,
                now.minusSeconds(1),
            ),
            stopped.tick().decision,
        )

        config = config(
            enabled = true,
            nextRun = now.plusSeconds(60),
        )
        val waiting = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            runBackup = { _, _, _ ->
                calls += 1
                BackupResult(success = true, message = "unexpected")
            },
        )

        assertEquals(
            AutoBackupDecision.Skip(AutoBackupSkipReason.NOT_DUE, now.plusSeconds(60)),
            waiting.tick().decision,
        )
        assertEquals(0, calls)
    }

    @Test
    fun `an unscheduled enabled backup is delayed by one full interval`() = runBlocking {
        var config = config(enabled = true, nextRun = null, intervalHours = 24)
        var calls = 0
        val scheduler = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            runBackup = { _, _, _ ->
                calls += 1
                BackupResult(success = true, message = "unexpected")
            },
        )

        val tick = scheduler.tick()

        assertEquals(
            AutoBackupDecision.Skip(AutoBackupSkipReason.SCHEDULE_NEEDED),
            tick.decision,
        )
        assertEquals(0, calls)
        assertEquals(now.plusSeconds(24 * 3_600).toEpochMilli(), config.autoBackupNextRunEpochMs)
        assertEquals(now.plusSeconds(24 * 3_600), scheduler.status.value.nextRunAt)
    }

    @Test
    fun `a second tick while an automatic backup is in flight is skipped`() = runBlocking {
        var config = config(enabled = true, nextRun = now.minusSeconds(1))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val scheduler = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            runBackup = { _, _, _ ->
                started.complete(Unit)
                release.await()
                BackupResult(success = true, message = "Backup written.")
            },
        )

        val first = async { scheduler.tick() }
        started.await()
        val second = scheduler.tick()

        assertEquals(
            AutoBackupDecision.Skip(AutoBackupSkipReason.BACKUP_RUNNING),
            second.decision,
        )

        release.complete(Unit)
        assertTrue(first.await().result?.success == true)
    }

    @Test
    fun `a failed backup surfaces status and leaves existing backups untouched`() = runBlocking {
        val existing = createManagedBackup("syna-backup-20261101-120000")
        val other = createManagedBackup("syna-backup-20261102-120000")
        var config = config(
            enabled = true,
            nextRun = now.minusSeconds(1),
            retention = 1,
        )
        var pruned = false
        val scheduler = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            runBackup = { _, _, _ ->
                BackupResult(success = false, message = "The backup command failed (exit code 7).")
            },
            prune = { _, _ ->
                pruned = true
                RetentionResult()
            },
        )

        val tick = scheduler.tick()

        assertTrue(tick.decision is AutoBackupDecision.Due)
        assertEquals(false, tick.result?.success)
        assertNull(tick.retention)
        assertFalse(pruned)
        assertTrue(Files.isDirectory(existing))
        assertTrue(Files.isDirectory(other))
        assertEquals(false, config.autoBackupLastSucceeded)
        assertTrue(config.autoBackupLastResult.contains("exit code 7"))
        assertEquals(false, scheduler.status.value.lastSucceeded)
        assertTrue(scheduler.status.value.lastMessage.orEmpty().contains("exit code 7"))
        assertEquals(now.plusSeconds(24 * 3_600), scheduler.status.value.nextRunAt)
    }

    @Test
    fun `retention runs only after success and keeps the newest count`() = runBlocking {
        val old = createManagedBackup("syna-backup-20261101-120000")
        val middle = createManagedBackup("syna-backup-20261102-120000")
        val newest = createManagedBackup("syna-backup-20261103-120000")
        createManagedBackup("syna-backup-20261104-120000")
        var config = config(
            enabled = true,
            nextRun = now.minusSeconds(1),
            retention = 2,
        )
        var calls = 0
        val scheduler = scheduler(
            configProvider = { config },
            onConfigChanged = { config = it },
            runBackup = { _, _, _ ->
                calls += 1
                BackupResult(success = true, message = "Backup written.")
            },
        )

        val tick = scheduler.tick()

        assertEquals(1, calls)
        assertTrue(tick.result?.success == true)
        assertEquals(2, tick.retention?.kept?.size)
        assertEquals(2, tick.retention?.deleted?.size)
        assertFalse(Files.exists(old))
        assertFalse(Files.exists(middle))
        assertTrue(Files.isDirectory(newest))
        assertTrue(
            Files.isDirectory(parent.resolve("syna-backup-20261104-120000")),
        )
        assertNull(scheduler.status.value.retentionWarning)
    }

    private fun scheduler(
        configProvider: () -> AppConfig,
        onConfigChanged: (AppConfig) -> Unit,
        runBackup: suspend (AppConfig, Path, BackupKind) -> BackupResult,
        relayRunning: () -> Boolean = { true },
        backupRunning: () -> Boolean = { false },
        prune: (Path, Int) -> RetentionResult = { destination, keep ->
            BackupRetention.prune(destination, keep)
        },
    ): AutoBackupScheduler = AutoBackupScheduler(
        clock = Clock.fixed(now, ZoneOffset.UTC),
        configProvider = configProvider,
        relayRunning = relayRunning,
        backupRunning = backupRunning,
        runBackup = runBackup,
        onConfigChanged = onConfigChanged,
        prune = prune,
    )

    private fun config(
        enabled: Boolean,
        nextRun: Instant?,
        intervalHours: Int = 24,
        retention: Int = 7,
    ): AppConfig = AppConfig(
        autoBackupEnabled = enabled,
        autoBackupDestination = parent.toString(),
        autoBackupIntervalHours = intervalHours,
        autoBackupRetention = retention,
        autoBackupNextRunEpochMs = nextRun?.toEpochMilli() ?: 0L,
    )

    private fun createManagedBackup(name: String): Path {
        val backup = parent.resolve(name)
        Files.createDirectories(backup)
        Files.writeString(
            backup.resolve("backup.json"),
            """
            {
              "database": "syna.db",
              "database_sha256": "${"0".repeat(64)}",
              "blobs": 0,
              "avatars": 0,
              "tls": false,
              "kind": "automatic"
            }
            """.trimIndent() + "\n",
        )
        return backup
    }
}
