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

class ServerSupervisorTest {
    @Test
    fun `supervises a process parses startup output and redacts codes`() = runBlocking {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val directory = Files.createTempDirectory("syna-gui-supervisor-test")
        val binary = directory.resolve("fake-syna-server")
        val database = directory.resolve("syna.db")
        val setupCode = "r6rq105hzm"
        val inviteCode = "a1b2c3d4e5"
        val tlsFingerprint = "b".repeat(64)
        val tlsDirectory = directory.resolve("tls")
        val avatarDirectory = directory.resolve("avatars")

        Files.writeString(
            binary,
            """
            #!/bin/sh
            echo "Syna server database: ${'$'}SYNA_DB"
            echo "Server ID: f270d4cc23c61803e653237e09c4c32c"
            echo "TLS certificate: ${'$'}SYNA_TLS_DIR/cert.pem"
            echo "TLS fingerprint: $tlsFingerprint"
            echo "Avatar storage: ${'$'}SYNA_AVATARS"
            echo "Setup code: $setupCode"
            echo "2026-11-29T19:46:56.939904Z  INFO syna_server: Syna server listening bind=127.0.0.1:8443"
            exec sleep 30
            """.trimIndent() + "\n",
        )
        assertTrue(binary.toFile().setExecutable(true))

        val config = AppConfig(
            databasePath = database.toString(),
            bindAddress = "127.0.0.1:8443",
            tlsEnabled = true,
            tlsDirectory = tlsDirectory.toString(),
            avatarDirectory = avatarDirectory.toString(),
            serverBinaryPath = binary.toString(),
        )
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )

        try {
            supervisor.start(config)

            val running = withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.RUNNING }
            }
            assertEquals("f270d4cc23c61803e653237e09c4c32c", running.startup.serverId)
            assertEquals(setupCode, running.startup.setupCode)
            assertEquals(database.toString(), running.databasePath)
            assertEquals(avatarDirectory.toString(), running.avatarDirectory)
            assertEquals(tlsFingerprint, running.startup.tlsFingerprint)
            assertEquals(
                tlsDirectory.toString() + "/cert.pem",
                running.startup.tlsCertificate,
            )
            assertTrue(running.tlsEnabled)
            assertNotNull(running.pid)

            val logsWhileRunning = supervisor.logs.value.map { it.message }
            assertTrue(logsWhileRunning.any { it.contains("<hidden; see Pairing>") })
            assertFalse(logsWhileRunning.any { it.contains(setupCode) })
            assertFalse(logsWhileRunning.any { it.contains(inviteCode) })
            assertTrue(logsWhileRunning.any { it.contains("SYNA_TLS=1") })

            supervisor.stop()
            val stopped = withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.STOPPED }
            }
            assertEquals(null, stopped.startup.setupCode)
            assertEquals(null, stopped.pid)
        } finally {
            supervisor.shutdownNow()
            directory.toFile().deleteRecursively()
        }
    }
}
