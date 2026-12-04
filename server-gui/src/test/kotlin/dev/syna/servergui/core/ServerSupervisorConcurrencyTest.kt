package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse

class ServerSupervisorConcurrencyTest {
    @Test
    fun `backup and restore cannot run at the same time`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val directory = Files.createTempDirectory("syna-gui-supervisor-concurrency-test")
        val backupSource = writeBackupFolder(directory.resolve("backup-source"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val log = directory.resolve("operations.log")
        val busy = directory.resolve("busy.lock")
        val binary = directory.resolve("fake-syna-server")
        val validBackup = writeBackupFolder(directory.resolve("valid-backup"))
        Files.writeString(
            binary,
            """
            #!/bin/sh
            if [ -n "${'$'}SYNA_BACKUP_DIR" ]; then
              if ! mkdir "$busy" 2>/dev/null; then
                echo "overlap" >> "$log"
                exit 9
              fi
              echo "backup-start" >> "$log"
              sleep 1
              cp -R "$validBackup/." "${'$'}SYNA_BACKUP_DIR/"
              echo "backup-end" >> "$log"
              rmdir "$busy"
              exit 0
            fi
            echo "2026-11-29T19:46:56.939904Z  INFO syna_server: Syna server listening bind=127.0.0.1:8443"
            exec sleep 30
            """.trimIndent() + "\n",
        )
        assertTrue(binary.toFile().setExecutable(true))

        val config = AppConfig(
            databasePath = live.resolve("syna.db").toString(),
            bindAddress = "127.0.0.1:8443",
            tlsEnabled = true,
            tlsDirectory = live.resolve("tls").toString(),
            blobDirectory = live.resolve("blobs").toString(),
            avatarDirectory = live.resolve("avatars").toString(),
            serverBinaryPath = binary.toString(),
        )
        val backupParent = directory.resolve("backups").also(Files::createDirectories)
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )

        try {
            val backup = async { supervisor.backup(config, backupParent) }
            waitFor(busy)
            val rejectedRestore = supervisor.restore(
                config = config,
                backupDirectory = backupSource,
                safetyParent = directory.resolve("safety"),
            )
            assertFalse(rejectedRestore.success)
            assertTrue(rejectedRestore.message.contains("backup", ignoreCase = true), rejectedRestore.message)
            assertEquals(null, rejectedRestore.safetyBackup)
            assertFalse(Files.exists(directory.resolve("safety")))

            val backupResult = backup.await()
            assertTrue(
                backupResult.success,
                "${backupResult.message}\n${backupResult.output}",
            )
            val destination = assertNotNull(backupResult.destination)
            assertTrue(Files.isRegularFile(destination.resolve("backup.json")))
            assertEquals(1L, countEntries(backupParent))

            Files.deleteIfExists(log)
            val restoreStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val restore = async {
                supervisor.restore(
                    config = config,
                    backupDirectory = backupSource,
                    safetyParent = directory.resolve("safety"),
                    onProgress = { progress ->
                        if (progress.stage == RestoreStage.SAFETY_BACKUP ||
                            progress.stage == RestoreStage.COPYING_DATABASE
                        ) {
                            restoreStarted.complete(Unit)
                        }
                    },
                )
            }
            restoreStarted.await()
            val rejectedBackup = supervisor.backup(config, backupParent)
            assertFalse(rejectedBackup.success)
            assertTrue(rejectedBackup.message.contains("restore", ignoreCase = true), rejectedBackup.message)
            assertEquals(null, rejectedBackup.destination)

            val restoreResult = restore.await()
            assertTrue(restoreResult.success, "${restoreResult.message}\n${restoreResult.warnings.joinToString()}")
            assertEquals(1L, countEntries(backupParent))
            assertFalse(Files.exists(busy))

            val operations = if (Files.exists(log)) Files.readString(log) else ""
            assertFalse(operations.contains("overlap"), operations)
            assertEquals(
                operations.lineSequence().count { it == "backup-start" },
                operations.lineSequence().count { it == "backup-end" },
                operations,
            )
        } finally {
            supervisor.shutdownNow()
            directory.toFile().deleteRecursively()
        }
    }

    private suspend fun waitFor(path: Path) {
        withTimeout(10_000) {
            while (!Files.exists(path)) {
                delay(10)
            }
        }
    }

    private fun countEntries(directory: Path): Long =
        Files.list(directory).use { entries -> entries.count() }
}
