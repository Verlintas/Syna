package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse

class ServerSupervisorBackupTest {
    @Test
    fun `an exit-zero backup that fails verification is not reported as success`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val directory = Files.createTempDirectory("syna-gui-supervisor-invalid-backup")
        val binary = directory.resolve("fake-syna-server")
        val database = directory.resolve("syna.db")
        Files.writeString(database, "fake database for backup planning")
        Files.writeString(
            binary,
            """
            #!/bin/sh
            echo "{}" > "${'$'}SYNA_BACKUP_DIR/backup.json"
            exit 0
            """.trimIndent() + "\n",
        )
        assertTrue(binary.toFile().setExecutable(true))

        val config = AppConfig(
            databasePath = database.toString(),
            bindAddress = "127.0.0.1:8443",
            tlsEnabled = false,
            tlsDirectory = "",
            blobDirectory = directory.resolve("blobs").toString(),
            avatarDirectory = directory.resolve("avatars").toString(),
            serverBinaryPath = binary.toString(),
        )
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            val parent = directory.resolve("backups").also(Files::createDirectories)
            val result = supervisor.backup(config, parent)
            assertFalse(result.success, result.message)
            assertTrue(result.message.contains("verif"), result.message)
        } finally {
            supervisor.shutdownNow()
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `backup runs while the supervised server is running`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val directory = Files.createTempDirectory("syna-gui-supervisor-backup-test")
        val binary = directory.resolve("fake-syna-server")
        val database = directory.resolve("syna.db")
        Files.writeString(database, "fake database for backup planning")
        val validBackup = writeBackupFolder(directory.resolve("valid-backup"))
        Files.writeString(
            binary,
            """
            #!/bin/sh
            if [ -n "${'$'}SYNA_BACKUP_DIR" ]; then
              cp -R "$validBackup/." "${'$'}SYNA_BACKUP_DIR/"
              echo "Backup written to ${'$'}SYNA_BACKUP_DIR"
              exit 0
            fi
            echo "Setup code: abcdefghij"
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

            val parent = directory.resolve("backups").also(Files::createDirectories)
            val result = supervisor.backup(config, parent)

            assertTrue(result.success, "${result.message}\n${result.output}")
            val destination = assertNotNull(result.destination)
            assertTrue(Files.isRegularFile(destination.resolve("backup.json")))
            assertEquals(ServerPhase.RUNNING, supervisor.snapshot.value.phase)
            assertTrue(supervisor.logs.value.any { it.message.contains("Backup completed") })
        } finally {
            supervisor.shutdownNow()
            directory.toFile().deleteRecursively()
        }
    }
}
