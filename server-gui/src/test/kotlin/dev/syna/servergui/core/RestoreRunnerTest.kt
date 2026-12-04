package dev.syna.servergui.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class RestoreRunnerTest {
    private val directory = Files.createTempDirectory("syna-gui-restore-test")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `restores the database and all four trees without changing the backup`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        Files.writeString(live.resolve("syna.db-wal"), "stale WAL")
        Files.writeString(live.resolve("syna.db-shm"), "stale shared memory")
        val safetyParentSeen = arrayOfNulls<Path>(1)

        val runner = RestoreRunner(SafetyBackup { _, parent ->
            safetyParentSeen[0] = parent
            val safety = writeSafetyBackup(parent, "syna-backup-20261201-000000", "safety backup")
            BackupResult(success = true, destination = safety, message = "Safety backup written.")
        })
        val sourceBefore = snapshotTree(backup)

        val result = runner.restore(restoreTestConfig(live), backup, live)

        assertTrue(result.success, "${result.message}\n${result.warnings.joinToString()}")
        assertEquals(backup, result.source)
        assertEquals(live.resolve("syna.db"), result.restoredDatabase)
        assertEquals(setOf("tls", "blobs", "avatars"), result.restoredTrees.toSet())
        assertEquals(live, safetyParentSeen[0])

        assertEquals("restored database", readTestDatabaseContent(live.resolve("syna.db")))
        assertEquals(TEST_TLS_KEY, Files.readString(live.resolve("tls/key.pem")))
        assertEquals(TEST_TLS_CERT, Files.readString(live.resolve("tls/cert.pem")))
        assertEquals("blob one", Files.readString(live.resolve("blobs/nested/blob-1.bin")))
        assertEquals("avatar one", Files.readString(live.resolve("avatars/nested/avatar-1.png")))
        assertFalse(Files.exists(live.resolve("blobs/stale.bin")))
        assertFalse(Files.exists(live.resolve("avatars/stale.png")))
        assertFalse(Files.exists(live.resolve("syna.db-wal")))
        assertFalse(Files.exists(live.resolve("syna.db-shm")))

        val safetyDestination = assertNotNull(result.safetyBackup?.destination)
        assertTrue(Files.isDirectory(safetyDestination))
        assertEquals(sourceBefore, snapshotTree(backup))

        Files.list(live).use { entries ->
            assertFalse(
                entries.anyMatch { it.fileName.toString().startsWith(".syna-restore-") },
                "restore staging folders should be removed",
            )
        }

        if (!PlatformPaths.isWindows) {
            assertEquals(
                "rw-------",
                java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(live.resolve("syna.db")),
                ),
            )
            assertEquals(
                "rwx------",
                java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(live.resolve("blobs/nested")),
                ),
            )
            assertEquals(
                "rw-------",
                java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(live.resolve("blobs/nested/blob-1.bin")),
                ),
            )
            assertEquals(
                "rw-------",
                java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(live.resolve("tls/key.pem")),
                ),
            )
            assertEquals(
                "rwx------",
                java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(live.resolve("tls")),
                ),
            )
        }
    }

    @Test
    fun `uses a new path when an older safety backup already exists`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val older = live.resolve("syna-backup-20260101-000000")
        Files.createDirectories(older)
        Files.writeString(older.resolve("marker"), "older safety backup")

        val runner = RestoreRunner(SafetyBackup { _, parent ->
            val safety = writeSafetyBackup(parent, "syna-backup-20261201-120000", "new safety backup")
            BackupResult(success = true, destination = safety, message = "Safety backup written.")
        })

        val result = runner.restore(restoreTestConfig(live), backup, live)

        assertTrue(result.success, result.message)
        assertEquals("older safety backup", Files.readString(older.resolve("marker")))
        assertEquals(
            "new safety backup",
            Files.readString(assertNotNull(result.safetyBackup?.destination).resolve("marker")),
        )
        assertEquals("restored database", readTestDatabaseContent(live.resolve("syna.db")))
    }

    @Test
    fun `safety snapshot copies every live component without a server binary`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        Files.writeString(live.resolve("tls/key.pem"), TEST_TLS_KEY)
        Files.writeString(live.resolve("tls/cert.pem"), TEST_TLS_CERT)
        val missingBinary = directory.resolve("does-not-exist")
        val config = restoreTestConfig(live).copy(serverBinaryPath = missingBinary.toString())

        val result = RestoreRunner().restore(config, backup, live)

        assertTrue(result.success, "${result.message}\n${result.safetyBackup?.message}")
        val safety = assertNotNull(result.safetyBackup)
        assertTrue(safety.success, safety.message)
        val destination = assertNotNull(safety.destination)
        assertTrue(Files.isRegularFile(destination.resolve("syna.db")))
        assertTrue(Files.isRegularFile(destination.resolve("blobs/stale.bin")))
        assertTrue(Files.isRegularFile(destination.resolve("avatars/stale.png")))
        assertTrue(Files.isRegularFile(destination.resolve("tls/key.pem")))
        val manifest = BackupManifestParser.parse(
            Files.readString(destination.resolve("backup.json")),
        )
        assertEquals(BackupManifest.KIND_SAFETY, manifest.kind)
        assertTrue(manifest.databasePresent)
    }

    @Test
    fun `does not restore a tls folder that the manifest says is absent`() {
        val backup = writeBackupFolder(
            directory.resolve("backup"),
            tls = false,
            manifestTls = false,
        )
        val strayTls = backup.resolve("tls")
        Files.createDirectories(strayTls)
        Files.writeString(strayTls.resolve("key.pem"), "stray key")
        Files.writeString(strayTls.resolve("cert.pem"), "stray cert")
        val live = directory.resolve("live")
        writeLiveData(live)

        val runner = RestoreRunner(SafetyBackup { _, parent ->
            val safety = writeSafetyBackup(parent, "syna-backup-20261201-000001", "safety")
            BackupResult(success = true, destination = safety, message = "Safety backup written.")
        })

        val result = runner.restore(restoreTestConfig(live), backup, live)

        assertTrue(result.success, result.message)
        assertEquals(TEST_TLS_KEY, Files.readString(live.resolve("tls/key.pem")))
        assertTrue(
            result.warnings.any { it.contains("does not include TLS") },
            result.warnings.joinToString(),
        )
    }

    @Test
    fun `aborts before replacing live data when the safety backup fails`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val sourceBefore = snapshotTree(backup)

        val runner = RestoreRunner(
            SafetyBackup { _, _ ->
                BackupResult(success = false, message = "disk is full")
            },
        )

        val result = runner.restore(restoreTestConfig(live), backup, live)

        assertFalse(result.success)
        assertTrue(result.message.contains("safety backup failed"), result.message)
        assertTrue(result.message.contains("disk is full"), result.message)
        assertEquals("old database", Files.readString(live.resolve("syna.db")))
        assertEquals(TEST_TLS_KEY, Files.readString(live.resolve("tls/key.pem")))
        assertEquals("stale blob", Files.readString(live.resolve("blobs/stale.bin")))
        assertEquals(sourceBefore, snapshotTree(backup))
    }

    @Test
    fun `TLS disabled with a blank directory leaves the live TLS tree alone`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val config = restoreTestConfig(live).copy(tlsEnabled = false, tlsDirectory = "")

        val result = RestoreRunner().restore(config, backup, live)

        assertTrue(result.success, result.message)
        assertEquals(TEST_TLS_KEY, Files.readString(live.resolve("tls/key.pem")))
        assertTrue(
            result.warnings.any { it.contains("TLS is disabled") },
            result.warnings.joinToString(),
        )
    }

    @Test
    fun `restores into an empty data directory without a safety backup`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        Files.createDirectories(live)

        val runner = RestoreRunner(SafetyBackup { _, _ ->
            error("a safety backup should not run when there is no live database")
        })

        val result = runner.restore(restoreTestConfig(live), backup, live)

        assertTrue(result.success, result.message)
        assertNull(result.safetyBackup)
        assertTrue(result.warnings.any { it.contains("No live data") }, result.warnings.joinToString())
        assertEquals("restored database", readTestDatabaseContent(live.resolve("syna.db")))
        assertTrue(Files.isDirectory(live.resolve("tls")))
        assertTrue(Files.isDirectory(live.resolve("blobs")))
        assertTrue(Files.isDirectory(live.resolve("avatars")))
    }

    @Test
    fun `rejects a backup inside a live tree`() {
        val live = directory.resolve("live")
        writeLiveData(live)
        val backup = writeBackupFolder(live.resolve("tls/backup"))
        val config = restoreTestConfig(live)

        val error = assertFailsWith<RestoreException> {
            RestorePlanner.plan(config, backup, live)
        }

        assertTrue(error.message.orEmpty().contains("overlaps the live TLS directory"), error.message)
    }

    @Test
    fun `rejects a live tree and database inside the backup`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)

        val config = restoreTestConfig(live).copy(
            databasePath = backup.resolve("syna.db").toString(),
        )
        val databaseError = assertFailsWith<RestoreException> {
            RestorePlanner.plan(config, backup, live)
        }
        assertTrue(databaseError.message.orEmpty().contains("overlaps the live database"), databaseError.message)

        val tlsConfig = restoreTestConfig(live).copy(
            tlsDirectory = backup.resolve("live-tls").toString(),
        )
        val tlsError = assertFailsWith<RestoreException> {
            RestorePlanner.plan(tlsConfig, backup, live)
        }
        assertTrue(tlsError.message.orEmpty().contains("overlaps the live TLS directory"), tlsError.message)
    }

    @Test
    fun `rejects a safety backup folder inside the backup`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)

        val error = assertFailsWith<RestoreException> {
            RestorePlanner.plan(restoreTestConfig(live), backup, backup.resolve("safety"))
        }

        assertTrue(
            error.message.orEmpty().contains("must not be inside the backup"),
            error.message,
        )
    }

    @Test
    fun `rejects an invalid manifest before planning a restore`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        Files.writeString(backup.resolve("syna.db"), "tampered")
        val live = directory.resolve("live")
        writeLiveData(live)

        val error = assertFailsWith<RestoreException> {
            RestorePlanner.plan(restoreTestConfig(live), backup, live)
        }

        assertTrue(error.message.orEmpty().contains("failed verification"), error.message)
        assertTrue(error.message.orEmpty().contains("SHA-256"), error.message)
    }

    @Test
    fun `rejects overlapping live paths before touching any live file`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val before = snapshotTree(live)
        var safetyBackupCalled = false

        val runner = RestoreRunner(
            SafetyBackup { _, _ ->
                safetyBackupCalled = true
                BackupResult(success = false, message = "should not run")
            },
        )
        val base = restoreTestConfig(live)
        val cases = listOf(
            "database inside blobs" to base.copy(
                databasePath = live.resolve("blobs/syna.db").toString(),
            ),
            "database inside TLS" to base.copy(
                databasePath = live.resolve("tls/syna.db").toString(),
            ),
            "database inside avatars" to base.copy(
                databasePath = live.resolve("avatars/syna.db").toString(),
            ),
            "TLS inside blobs" to base.copy(
                tlsDirectory = live.resolve("blobs/tls").toString(),
            ),
            "blobs inside TLS" to base.copy(
                blobDirectory = live.resolve("tls/blobs").toString(),
            ),
            "equal TLS and blob paths" to base.copy(
                tlsDirectory = live.resolve("shared").toString(),
                blobDirectory = live.resolve("shared").toString(),
            ),
            "equal database and blob paths" to base.copy(
                databasePath = live.resolve("shared").toString(),
                blobDirectory = live.resolve("shared").toString(),
            ),
        )

        cases.forEach { (label, config) ->
            val error = assertFailsWith<RestoreException>(label) {
                RestorePlanner.plan(config, backup, live)
            }
            assertTrue(error.message.orEmpty().contains("must not overlap"), "$label: ${error.message}")

            val result = runner.restore(config, backup, live)
            assertFalse(result.success, label)
            assertTrue(result.message.contains("must not overlap"), "$label: ${result.message}")
            assertEquals(before, snapshotTree(live), "$label touched live files")
        }
        assertFalse(safetyBackupCalled, "a rejected layout must not start a safety backup")
    }

    @Test
    fun `a mid restore failure rolls back every replaced component`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val safetyParent = directory.resolve("safety").also(Files::createDirectories)
        var safetyCreated = false

        val runner = RestoreRunner(
            safetyBackup = SafetyBackup { _, parent ->
                safetyCreated = true
                val safety = writeSafetyBackup(parent, "syna-backup-20261201-010101", "safety backup")
                BackupResult(success = true, destination = safety, message = "Safety backup written.")
            },
            beforeCommit = { label ->
                if (label == "blobs") throw IOException("injected blob replacement failure")
            },
        )

        val result = runner.restore(restoreTestConfig(live), backup, safetyParent)

        assertFalse(result.success)
        assertTrue(safetyCreated, "a live database means the safety backup must run")
        assertTrue(result.message.contains("The blob directory could not be replaced"), result.message)
        assertTrue(result.message.contains("rolled back"), result.message)
        assertEquals("old database", Files.readString(live.resolve("syna.db")))
        assertEquals(TEST_TLS_KEY, Files.readString(live.resolve("tls/key.pem")))
        assertEquals(TEST_TLS_CERT, Files.readString(live.resolve("tls/cert.pem")))
        assertEquals("stale blob", Files.readString(live.resolve("blobs/stale.bin")))
        assertEquals("stale avatar", Files.readString(live.resolve("avatars/stale.png")))
        assertFalse(Files.exists(live.resolve("blobs/nested/blob-1.bin")))
        assertFalse(Files.exists(live.resolve("syna.db-wal")))
        assertNoRestoreArtifacts(live)
    }

    @Test
    fun `startup recovery finishes the swap after a crash between moving old and staging in`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val safetyParent = directory.resolve("safety").also(Files::createDirectories)

        val runner = RestoreRunner(
            safetyBackup = SafetyBackup { _, parent ->
                val safety = writeSafetyBackup(parent, "syna-backup-20261201-020202", "safety backup")
                BackupResult(success = true, destination = safety, message = "Safety backup written.")
            },
            afterPreviousMoved = { label ->
                if (label == "tls") throw SimulatedCrash()
            },
        )

        assertFailsWith<SimulatedCrash> {
            runner.restore(restoreTestConfig(live), backup, safetyParent)
        }

        assertTrue(Files.isRegularFile(live.resolve(".syna-restore-journal.json")))
        assertFalse(Files.exists(live.resolve("tls")), "the TLS tree is missing in the crash window")
        assertTrue(Files.isRegularFile(live.resolve("syna.db")))

        val recovery = runner.recoverInterrupted(restoreTestConfig(live))

        assertTrue(recovery.recovered, recovery.problems.joinToString())
        assertEquals("old database", Files.readString(live.resolve("syna.db")))
        assertEquals(TEST_TLS_KEY, Files.readString(live.resolve("tls/key.pem")))
        assertEquals(TEST_TLS_CERT, Files.readString(live.resolve("tls/cert.pem")))
        assertEquals("stale blob", Files.readString(live.resolve("blobs/stale.bin")))
        assertEquals("stale avatar", Files.readString(live.resolve("avatars/stale.png")))
        assertNoRestoreArtifacts(live)
    }

    @Test
    fun `startup recovery never adopts an old swap directory without a journal`() {
        val live = directory.resolve("live")
        writeLiveData(live)
        val old = live.resolve(".syna-restore-old-blobs-11111111-1111-1111-1111-111111111111")
        Files.move(live.resolve("blobs"), old)
        Files.createDirectories(live.resolve("blobs"))
        Files.writeString(live.resolve("blobs/new-partial.bin"), "new but incomplete")
        val staging = live.resolve(".syna-restore-staging-blobs-22222222-2222-2222-2222-222222222222")
        Files.createDirectories(staging)
        Files.writeString(staging.resolve("partial"), "incomplete")

        val recovery = RestoreRecovery.recover(restoreTestConfig(live))

        assertFalse(recovery.recovered)
        assertTrue(
            recovery.problems.any { it.contains("left unchanged") },
            recovery.problems.joinToString(),
        )
        assertEquals("new but incomplete", Files.readString(live.resolve("blobs/new-partial.bin")))
        assertEquals("stale blob", Files.readString(old.resolve("stale.bin")))
        assertFalse(Files.exists(staging), "incomplete staging can still be cleaned")
    }

    @Test
    fun `rejects a dangling symlinked live leaf and parent`() {
        assumeFalse("symlink test", PlatformPaths.isWindows)

        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        live.resolve("blobs").toFile().deleteRecursively()
        Files.createSymbolicLink(live.resolve("blobs"), live.resolve("missing-blobs"))
        val leafError = assertFailsWith<RestoreException> {
            RestorePlanner.plan(restoreTestConfig(live), backup, live)
        }
        assertTrue(
            leafError.message.orEmpty().contains("symbolic link"),
            leafError.message,
        )

        Files.deleteIfExists(live.resolve("blobs"))
        Files.createDirectories(live.resolve("blobs"))
        val danglingParent = live.resolve("dangling-parent")
        Files.createSymbolicLink(danglingParent, live.resolve("missing-parent"))
        val parentConfig = restoreTestConfig(live).copy(
            blobDirectory = danglingParent.resolve("blobs").toString(),
        )
        val parentError = assertFailsWith<RestoreException> {
            RestorePlanner.plan(parentConfig, backup, live)
        }
        assertTrue(
            parentError.message.orEmpty().contains("symbolic link"),
            parentError.message,
        )
    }

    @Test
    fun `rejects a symlinked live destination`() {
        assumeFalse("symlink test", PlatformPaths.isWindows)

        val backup = writeBackupFolder(directory.resolve("backup"))
        val live = directory.resolve("live")
        writeLiveData(live)
        val outside = directory.resolve("outside-tls")
        Files.createDirectories(outside)
        live.resolve("tls").toFile().deleteRecursively()
        Files.createSymbolicLink(live.resolve("tls"), outside)

        val error = assertFailsWith<RestoreException> {
            RestorePlanner.plan(restoreTestConfig(live), backup, live)
        }

        assertTrue(error.message.orEmpty().contains("symbolic link"), error.message)
    }
}

private fun writeSafetyBackup(parent: Path, name: String, marker: String): Path {
    val destination = parent.resolve(name)
    writeBackupFolder(
        destination,
        databaseBytes = "safety database".toByteArray(),
        tls = false,
        manifestTls = false,
        blobFiles = emptyMap(),
        avatarFiles = emptyMap(),
        kind = "safety",
    )
    Files.writeString(destination.resolve("marker"), marker)
    return destination
}

private class SimulatedCrash : Error("simulated crash")

private fun assertNoRestoreArtifacts(root: Path) {
    Files.walk(root).use { paths ->
        assertFalse(
            paths.anyMatch { it.fileName.toString().startsWith(".syna-restore") },
            "restore journal, staging, and previous-copy paths should be gone",
        )
    }
}
