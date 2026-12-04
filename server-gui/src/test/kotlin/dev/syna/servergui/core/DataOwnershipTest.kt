package dev.syna.servergui.core

import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse

class DataOwnershipTest {
    private val directory = Files.createTempDirectory("syna-gui-ownership")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    private fun config(bind: String = "127.0.0.1:8443"): AppConfig {
        val live = directory.resolve("live").also(Files::createDirectories)
        return AppConfig(
            databasePath = live.resolve("syna.db").toString(),
            bindAddress = bind,
            tlsEnabled = false,
            tlsDirectory = "",
            blobDirectory = live.resolve("blobs").toString(),
            avatarDirectory = live.resolve("avatars").toString(),
        )
    }

    @Test
    fun `only one process can hold the data directory lock`() {
        val live = directory.resolve("live").also(Files::createDirectories)
        val first = DataDirectoryLock.acquire(live)
        assertTrue(first != null)
        try {
            assertEquals(ProcessHandle.current().pid(), DataDirectoryLock.recordedOwnerPid(live))
            assertNull(DataDirectoryLock.acquire(live))
        } finally {
            first?.close()
        }
        // Releasing the lock lets the next GUI acquire it.
        DataDirectoryLock.acquire(live)?.close()
    }

    @Test
    fun `start refuses when another GUI owns the data directory`() = runBlocking {
        val config = config()
        val live = java.nio.file.Path.of(config.databasePath).parent
        val held = DataDirectoryLock.acquire(live)
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            supervisor.start(config)
            val fault = withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.FAULT }
            }
            assertTrue(fault.error.orEmpty().contains("already using"), fault.error)
            assertFalse(Files.exists(java.nio.file.Path.of(config.tlsDirectory.ifBlank { live.resolve("tls").toString() })))
        } finally {
            supervisor.shutdownNow()
            held?.close()
        }
    }

    @Test
    fun `restore refuses when another GUI owns the data directory`() = runBlocking {
        val config = config()
        val live = java.nio.file.Path.of(config.databasePath).parent
        val held = DataDirectoryLock.acquire(live)
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            val result = supervisor.restore(
                config = config,
                backupDirectory = directory.resolve("backup"),
                safetyParent = directory,
            )
            assertFalse(result.success)
            assertTrue(result.message.contains("already using"), result.message)
        } finally {
            supervisor.shutdownNow()
            held?.close()
        }
    }

    @Test
    fun `start refuses when a recorded relay process is still alive`() = runBlocking {
        assumeFalse("POSIX fake process test", PlatformPaths.isWindows)
        val config = config()
        val live = java.nio.file.Path.of(config.databasePath).parent
        val relay = ProcessBuilder("/bin/sh", "-c", "exec sleep 30").start()
        DataDirectoryLock.writeRelayPid(live, relay.pid())
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            supervisor.start(config)
            val fault = withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.FAULT }
            }
            assertTrue(fault.error.orEmpty().contains("Another relay process"), fault.error)
        } finally {
            supervisor.shutdownNow()
            relay.destroyForcibly()
            DataDirectoryLock.clearRelayPid(live)
        }
    }

    @Test
    fun `start refuses when another process is already listening`() = runBlocking {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val config = config(bind = "127.0.0.1:${socket.localPort}")
        val supervisor = ServerSupervisor(
            resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        )
        try {
            supervisor.start(config)
            val fault = withTimeout(10_000) {
                supervisor.snapshot.first { it.phase == ServerPhase.FAULT }
            }
            assertTrue(fault.error.orEmpty().contains("already listening"), fault.error)
        } finally {
            supervisor.shutdownNow()
            socket.close()
        }
    }
}
