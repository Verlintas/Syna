package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class BackupRunnerTest {
    private val directory = Files.createTempDirectory("syna-gui-backup-test")
    private val fixedInstant = Instant.parse("2026-12-01T15:30:45Z")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `builds a timestamped backup directory name`() {
        assertEquals(
            "syna-backup-20261201-153045",
            BackupPlanner.directoryName(fixedInstant, ZoneOffset.UTC),
        )
        assertEquals(
            "syna-backup-20261202-003045",
            BackupPlanner.directoryName(fixedInstant, ZoneId.of("Asia/Tokyo")),
        )
    }

    @Test
    fun `builds backup environment with TLS enabled`() {
        val destination = backupParent().resolve("syna-backup-20261201-153045")
        val config = backupConfig(tlsEnabled = true)

        val environment = BackupPlanner.environment(
            config = config,
            destination = destination,
            baseEnvironment = mapOf(
                "PATH" to "/usr/bin",
                "SYNA_TLS" to "stale",
                "SYNA_BACKUP_DIR" to "stale",
                "SYNA_ALLOW_INSECURE_BIND" to "1",
            ),
        ).values

        assertEquals("/usr/bin", environment["PATH"])
        assertEquals(destination.toString(), environment["SYNA_BACKUP_DIR"])
        assertEquals(directory.resolve("syna.db").toString(), environment["SYNA_DB"])
        assertEquals("1", environment["SYNA_TLS"])
        assertEquals(directory.resolve("tls").toString(), environment["SYNA_TLS_DIR"])
        assertEquals(directory.resolve("blobs").toString(), environment["SYNA_BLOBS"])
        assertEquals(directory.resolve("avatars").toString(), environment["SYNA_AVATARS"])
        assertEquals(null, environment["SYNA_ALLOW_INSECURE_BIND"])
    }

    @Test
    fun `builds backup environment with TLS disabled`() {
        val destination = backupParent().resolve("syna-backup-20261201-153045")
        val config = backupConfig(tlsEnabled = false)

        val environment = BackupPlanner.environment(
            config = config,
            destination = destination,
            baseEnvironment = mapOf(
                "SYNA_TLS" to "1",
                "SYNA_TLS_DIR" to "/stale/tls",
                "SYNA_ADVERTISE_URL" to "http://stale.example",
            ),
        ).values

        assertEquals("0", environment["SYNA_TLS"])
        assertEquals(null, environment["SYNA_TLS_DIR"])
        assertEquals(null, environment["SYNA_ADVERTISE_URL"])
    }

    @Test
    fun `rejects an existing destination child before launching the binary`() {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val parent = backupParent()
        val existing = parent.resolve("syna-backup-20261201-153045")
        Files.createDirectory(existing)
        val marker = directory.resolve("launch-marker")
        val binary = fakeBinary(
            "should-not-run.sh",
            """
            #!/bin/sh
            echo launched > "${marker}"
            exit 0
            """,
        )

        val result = runner().backup(backupConfig(serverBinaryPath = binary.toString()), parent)

        assertFalse(result.success)
        assertTrue(result.message.contains("already exists"), result.message)
        assertFalse(Files.exists(marker))
    }

    @Test
    fun `surfaces stderr and redacts pairing codes when the backup command fails`() {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val parent = backupParent()
        val binary = fakeBinary(
            "failing.sh",
            """
            #!/bin/sh
            echo "Setup code: abcdefghij" >&2
            echo "backup failed: disk is full" >&2
            exit 7
            """,
        )

        val result = runner().backup(backupConfig(serverBinaryPath = binary.toString()), parent)

        assertFalse(result.success)
        assertEquals(7, result.exitCode)
        assertTrue(result.message.contains("exit code 7"), result.message)
        assertTrue(result.output.contains("disk is full"), result.output)
        assertTrue(result.output.contains("<hidden; see Pairing>"), result.output)
        assertFalse(result.output.contains("abcdefghij"), result.output)
    }

    @Test
    fun `runs the configured binary with the backup environment and creates the destination`() {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val parent = backupParent()
        val destination = parent.resolve("syna-backup-20261201-153045")
        val binary = fakeBinary(
            "success.sh",
            """
            #!/bin/sh
            test -d "${'$'}SYNA_BACKUP_DIR" || { echo "missing destination" >&2; exit 9; }
            test "${'$'}SYNA_TLS" = "0" || { echo "wrong tls flag: ${'$'}SYNA_TLS" >&2; exit 8; }
            echo "Backup written to ${'$'}SYNA_BACKUP_DIR"
            echo "Copied 0 blob files and 0 avatar files; TLS included: false."
            echo "manifest" > "${'$'}SYNA_BACKUP_DIR/backup.json"
            exit 0
            """,
        )

        val result = runner().backup(backupConfig(serverBinaryPath = binary.toString()), parent)

        assertTrue(result.success, "${result.message}\n${result.output}")
        assertEquals(destination, result.destination)
        assertTrue(Files.isRegularFile(destination.resolve("backup.json")))
        assertTrue(result.output.contains("Copied 0 blob files"), result.output)
    }

    @Test
    fun `stops a backup that exceeds the timeout`() {
        assumeFalse("POSIX fake binary test", PlatformPaths.isWindows)

        val parent = backupParent()
        val binary = fakeBinary(
            "slow.sh",
            """
            #!/bin/sh
            exec sleep 30
            """,
        )

        val started = System.nanoTime()
        val result = runner(timeout = Duration.ofMillis(500))
            .backup(backupConfig(serverBinaryPath = binary.toString()), parent)
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000

        assertFalse(result.success)
        assertTrue(result.message.contains("did not finish within 500 ms"), result.message)
        assertTrue(elapsedMillis < 10_000, "timeout took ${elapsedMillis}ms")
    }

    private fun runner(timeout: Duration = Duration.ofSeconds(10)) = BackupRunner(
        resolver = ServerBinaryResolver(repoRoot = null, getenv = { null }),
        clock = Clock.fixed(fixedInstant, ZoneOffset.UTC),
        zone = ZoneOffset.UTC,
        timeout = timeout,
    )

    private fun backupParent(): Path =
        directory.resolve("backups").also(Files::createDirectories)

    private fun backupConfig(
        tlsEnabled: Boolean = false,
        serverBinaryPath: String = "",
    ): AppConfig {
        val database = directory.resolve("syna.db")
        Files.writeString(database, "fake database for planning")
        return AppConfig(
            databasePath = database.toString(),
            tlsEnabled = tlsEnabled,
            tlsDirectory = directory.resolve("tls").toString(),
            blobDirectory = directory.resolve("blobs").toString(),
            avatarDirectory = directory.resolve("avatars").toString(),
            serverBinaryPath = serverBinaryPath,
        )
    }

    private fun fakeBinary(name: String, script: String): Path {
        val path = directory.resolve(name)
        Files.writeString(path, script.trimIndent() + "\n")
        assertTrue(path.toFile().setExecutable(true))
        return path
    }
}
