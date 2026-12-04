package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse

class ServerSupervisorSecurityTest {
    private val directory = Files.createTempDirectory("syna-gui-supervisor-security")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun fakeBinary(name: String, script: String): Path {
        val path = directory.resolve(name)
        Files.writeString(path, script.trimIndent() + "\n")
        assertTrue(path.toFile().setExecutable(true))
        return path
    }

    private fun config(binary: Path, tlsEnabled: Boolean = false): AppConfig {
        val live = directory.resolve("live").also(Files::createDirectories)
        return AppConfig(
            databasePath = live.resolve("syna.db").toString(),
            bindAddress = "127.0.0.1:8443",
            tlsEnabled = tlsEnabled,
            tlsDirectory = if (tlsEnabled) live.resolve("tls").toString() else "",
            blobDirectory = live.resolve("blobs").toString(),
            avatarDirectory = live.resolve("avatars").toString(),
            serverBinaryPath = binary.toString(),
        )
    }

    @Test
    fun `starts with TLS disabled and a blank TLS directory`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)
        val binary = fakeBinary(
            "server.sh",
            """
            #!/bin/sh
            echo "Syna server listening bind=127.0.0.1:8443"
            exec sleep 30
            """,
        )
        val config = config(binary, tlsEnabled = false)
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            supervisor.start(config)
            val running = withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.RUNNING }
            }
            assertFalse(running.tlsEnabled)
            assertNull(running.tlsDirectory)
            assertFalse(Files.exists(java.nio.file.Path.of(config.databasePath).parent.resolve("tls")))
            assertTrue(supervisor.logs.value.any { it.message.contains("SYNA_TLS=0") })
        } finally {
            supervisor.shutdownNow()
        }
    }

    @Test
    fun `sanitizes inherited mode-changing environment for the child`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)
        val marker = directory.resolve("child-environment.txt")
        val binary = fakeBinary(
            "env-server.sh",
            """
            #!/bin/sh
            printf '%s|%s|%s|%s' \
              "${'$'}{SYNA_ALLOW_INSECURE_BIND-unset}" \
              "${'$'}{SYNA_ADVERTISE_URL-unset}" \
              "${'$'}{SYNA_BACKUP_DIR-unset}" \
              "${'$'}{SYNA_TLS_DIR-unset}" > "$marker"
            echo "Syna server listening bind=127.0.0.1:8443"
            exec sleep 30
            """,
        )
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
            getenv = {
                mapOf(
                    "PATH" to System.getenv("PATH").orEmpty(),
                    "SYNA_ALLOW_INSECURE_BIND" to "1",
                    "SYNA_ADVERTISE_URL" to "http://attacker.example",
                    "SYNA_BACKUP_DIR" to "/tmp/attacker-backup",
                    "SYNA_TLS_DIR" to "/tmp/attacker-tls",
                )
            },
        )
        try {
            supervisor.start(config(binary))
            withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.RUNNING }
            }
            withTimeout(10_000) {
                while (!Files.exists(marker)) kotlinx.coroutines.delay(10)
            }
            val observed = Files.readString(marker)
            assertTrue(observed.startsWith("unset|unset|unset|unset"), observed)
            assertTrue(
                supervisor.logs.value.any {
                    it.message.contains("Ignored inherited SYNA_ALLOW_INSECURE_BIND")
                },
                supervisor.logs.value.joinToString { it.message },
            )
        } finally {
            supervisor.shutdownNow()
        }
    }

    @Test
    fun `a server that never reports listening faults after the startup timeout`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)
        val binary = fakeBinary(
            "silent-server.sh",
            """
            #!/bin/sh
            exec sleep 30
            """,
        )
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
            startupTimeout = Duration.ofMillis(300),
        )
        try {
            supervisor.start(config(binary))
            val fault = withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.FAULT }
            }
            assertTrue(
                fault.error.orEmpty().contains("did not finish starting"),
                fault.error,
            )
            assertNull(fault.pid)
        } finally {
            supervisor.shutdownNow()
        }
    }

    @Test
    fun `restart after restore reports an immediate exit instead of success`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live").also(::writeLiveData)
        val binary = fakeBinary(
            "exiting-server.sh",
            """
            #!/bin/sh
            echo "startup failed" >&2
            exit 7
            """,
        )
        val config = restoreTestConfig(live).copy(serverBinaryPath = binary.toString())
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            val result = supervisor.restore(
                config = config,
                backupDirectory = backup,
                safetyParent = directory.resolve("safety"),
                restartAfter = true,
            )
            assertTrue(result.success, "${result.message}\n${result.warnings.joinToString()}")
            assertFalse(result.serverRestarted, result.message)
            assertTrue(
                result.warnings.any { it.contains("did not restart") },
                result.warnings.joinToString(),
            )
            assertTrue(supervisor.snapshot.value.phase == ServerPhase.FAULT)
        } finally {
            supervisor.shutdownNow()
        }
    }
}
