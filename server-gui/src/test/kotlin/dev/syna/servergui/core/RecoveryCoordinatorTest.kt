package dev.syna.servergui.core

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse

class RecoveryCoordinatorTest {
    private val directory = Files.createTempDirectory("syna-gui-recovery-coordinator")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `concurrent callers share one recovery pass`() = runBlocking {
        val calls = AtomicInteger(0)
        val coordinator = RecoveryCoordinator { config ->
            calls.incrementAndGet()
            Thread.sleep(50)
            RestoreRecoveryResult(recovered = false, message = config.databasePath)
        }
        val config = AppConfig(databasePath = directory.resolve("syna.db").toString())

        val results = (1..20).map {
            async(Dispatchers.Default) { coordinator.await(config) }
        }.awaitAll()

        assertEquals(1, calls.get())
        assertTrue(results.all { it.message == config.databasePath })
        assertEquals(1, coordinator.runCount)
        assertEquals(false, coordinator.state.value.pending)
        assertEquals(true, coordinator.state.value.attempted)
    }

    @Test
    fun `recovery can be explicitly abandoned for path editing`() {
        val coordinator = RecoveryCoordinator {
            RestoreRecoveryResult(problems = listOf("unrecoverable journal"))
        }
        runBlocking { coordinator.await(AppConfig(databasePath = directory.resolve("syna.db").toString())) }

        assertTrue(coordinator.state.value.blocksPathEdits)
        coordinator.abandon()
        assertEquals(false, coordinator.state.value.blocksPathEdits)
        assertTrue(coordinator.state.value.failed)
    }

    @Test
    fun `start backup and app-start recovery use the same coordinator`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)
        val live = directory.resolve("live").also(::writeLiveData)
        val validBackup = writeBackupFolder(directory.resolve("valid-backup"))
        val binary = directory.resolve("fake-server")
        Files.writeString(
            binary,
            """
            #!/bin/sh
            if [ -n "${'$'}SYNA_BACKUP_DIR" ]; then
              cp -R "$validBackup/." "${'$'}SYNA_BACKUP_DIR/"
              exit 0
            fi
            echo "Syna server listening bind=127.0.0.1:8443"
            exec sleep 30
            """.trimIndent() + "\n",
        )
        assertTrue(binary.toFile().setExecutable(true))
        val config = restoreTestConfig(live).copy(
            serverBinaryPath = binary.toString(),
            bindAddress = "127.0.0.1:8443",
        )
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            supervisor.beginRecovery(config)
            supervisor.start(config)
            val backup = async {
                supervisor.backup(config, directory.resolve("backups").also(Files::createDirectories))
            }
            withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.RUNNING }
            }
            val result = backup.await()
            assertTrue(result.success, "${result.message}\n${result.output}")
            assertEquals(1, supervisor.recoveryRunCount)
        } finally {
            supervisor.shutdownNow()
        }
    }
}
