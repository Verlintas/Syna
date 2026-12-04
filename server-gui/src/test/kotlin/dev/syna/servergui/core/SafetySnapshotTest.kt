package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SafetySnapshotTest {
    private val directory = Files.createTempDirectory("syna-gui-safety-snapshot")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `copies trees when the database is missing and TLS is disabled`() {
        val live = directory.resolve("live").also(Files::createDirectories)
        Files.createDirectories(live.resolve("blobs"))
        Files.writeString(live.resolve("blobs/data.bin"), "blob")
        Files.createDirectories(live.resolve("avatars"))
        Files.writeString(live.resolve("avatars/avatar.png"), "avatar")
        // A stale TLS directory is copied even though the TLS switch is off.
        Files.createDirectories(live.resolve("tls"))
        Files.writeString(live.resolve("tls/key.pem"), TEST_TLS_KEY)
        Files.writeString(live.resolve("tls/cert.pem"), TEST_TLS_CERT)
        val config = restoreTestConfig(live).copy(tlsEnabled = false)

        val result = SafetySnapshot.create(config, directory.resolve("safety"))

        assertTrue(result.success, result.message)
        val destination = assertNotNull(result.destination)
        val manifest = BackupManifestParser.parse(
            Files.readString(destination.resolve("backup.json")),
        )
        assertEquals(BackupManifest.KIND_SAFETY, manifest.kind)
        assertFalse(manifest.databasePresent)
        assertTrue(manifest.tls)
        assertTrue(Files.isRegularFile(destination.resolve("blobs/data.bin")))
        assertTrue(Files.isRegularFile(destination.resolve("avatars/avatar.png")))
        assertTrue(Files.isRegularFile(destination.resolve("tls/key.pem")))
        val inspection = BackupInspector.inspect(destination)
        assertTrue(inspection.verified, inspection.problems.joinToString())
    }

    @Test
    fun `copies a corrupt database without requiring a readable SQLite file`() {
        val live = directory.resolve("live").also(::writeLiveData)
        Files.writeString(live.resolve("syna.db"), "not a sqlite database")
        val config = restoreTestConfig(live).copy(tlsEnabled = false, tlsDirectory = "")

        val result = SafetySnapshot.create(config, directory.resolve("safety"))

        assertTrue(result.success, result.message)
        val destination = assertNotNull(result.destination)
        assertEquals(
            "not a sqlite database",
            Files.readString(destination.resolve("syna.db")),
        )
        val inspection = BackupInspector.inspect(destination)
        assertTrue(inspection.verified, inspection.problems.joinToString())
        assertFalse(inspection.databaseHeaderValid)
        assertTrue(
            inspection.warnings.any { it.contains("SQLite header") },
            inspection.warnings.joinToString(),
        )
    }

    @Test
    fun `restore aborts when an exit-zero safety backup fails verification`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live").also(::writeLiveData)
        val before = snapshotTree(live)
        val invalid = directory.resolve("invalid-safety").also(Files::createDirectories)
        Files.writeString(invalid.resolve("not-a-backup.txt"), "missing manifest and database")
        var safetyDestination: Path? = null

        val runner = RestoreRunner(
            SafetyBackup { _, _ ->
                safetyDestination = invalid
                BackupResult(
                    success = true,
                    destination = invalid,
                    message = "exit 0",
                    exitCode = 0,
                )
            },
        )

        val result = runner.restore(restoreTestConfig(live), backup, directory.resolve("safety"))

        assertFalse(result.success)
        assertTrue(result.message.contains("safety backup failed"), result.message)
        assertTrue(result.message.contains("backup.json is missing"), result.message)
        assertEquals(invalid, safetyDestination)
        assertEquals(before, snapshotTree(live))
    }

    @Test
    fun `hasLiveComponents sees TLS even when the switch is disabled`() {
        val live = directory.resolve("live").also(Files::createDirectories)
        Files.createDirectories(live.resolve("tls"))
        val config = restoreTestConfig(live).copy(tlsEnabled = false)

        assertTrue(SafetySnapshot.hasLiveComponents(config))
    }
}
