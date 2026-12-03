package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse

class ServerSupervisorRestoreTest {
    @Test
    fun `restore refuses while the supervised server is running`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val directory = Files.createTempDirectory("syna-gui-supervisor-restore-test")
        val binary = directory.resolve("fake-syna-server")
        val database = directory.resolve("syna.db")
        Files.writeString(database, "fake database")
        Files.writeString(
            binary,
            """
            #!/bin/sh
            echo "2026-11-29T19:46:56.939904Z  INFO syna_server: Syna server listening bind=127.0.0.1:8443"
            exec sleep 30
            """.trimIndent() + "\n",
        )
        assertTrue(binary.toFile().setExecutable(true))

        val config = AppConfig(
            databasePath = database.toString(),
            bindAddress = "127.0.0.1:8443",
            tlsEnabled = false,
            tlsDirectory = directory.resolve("tls").toString(),
            blobDirectory = directory.resolve("blobs").toString(),
            avatarDirectory = directory.resolve("avatars").toString(),
            serverBinaryPath = binary.toString(),
        )
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )

        try {
            supervisor.start(config)
            withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.RUNNING }
            }

            val result = supervisor.restore(
                config = config,
                backupDirectory = directory.resolve("not-a-backup"),
                safetyParent = directory,
            )

            assertFalse(result.success)
            assertTrue(result.message.contains("Stop the supervised server"), result.message)
            assertTrue(supervisor.snapshot.value.phase == ServerPhase.RUNNING)
        } finally {
            supervisor.shutdownNow()
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `failed restore restarts a relay that was running`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val directory = Files.createTempDirectory("syna-gui-supervisor-restore-restart-test")
        val binary = directory.resolve("fake-syna-server")
        val database = directory.resolve("syna.db")
        Files.writeString(database, "fake database")
        Files.writeString(
            binary,
            """
            #!/bin/sh
            echo "2026-11-29T19:46:56.939904Z  INFO syna_server: Syna server listening bind=127.0.0.1:8443"
            exec sleep 30
            """.trimIndent() + "\n",
        )
        assertTrue(binary.toFile().setExecutable(true))

        val config = AppConfig(
            databasePath = database.toString(),
            bindAddress = "127.0.0.1:8443",
            tlsEnabled = false,
            tlsDirectory = directory.resolve("tls").toString(),
            blobDirectory = directory.resolve("blobs").toString(),
            avatarDirectory = directory.resolve("avatars").toString(),
            serverBinaryPath = binary.toString(),
        )
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )

        try {
            supervisor.start(config)
            withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.RUNNING }
            }
            assertTrue(supervisor.stopAndAwait())

            val result = supervisor.restore(
                config = config,
                backupDirectory = directory.resolve("missing-backup"),
                safetyParent = directory,
                restartAfter = true,
            )

            assertFalse(result.success)
            assertTrue(result.serverWasRunning, "the relay was running before the restore")
            assertTrue(result.serverRestarted, result.message)
            withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.RUNNING }
            }
            assertTrue(
                supervisor.logs.value.any { it.message.contains("Restart requested after restore") },
            )
        } finally {
            supervisor.shutdownNow()
            directory.toFile().deleteRecursively()
        }
    }
}
