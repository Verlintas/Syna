package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class BackupVerificationTest {
    private val directory = Files.createTempDirectory("syna-gui-verify-test")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `parses the manifest and verifies the database SHA-256`() {
        val backup = writeBackupFolder(directory.resolve("backup"))

        val inspection = BackupInspector.inspect(backup)

        assertTrue(inspection.verified, inspection.problems.joinToString())
        val manifest = assertNotNull(inspection.manifest)
        assertEquals("syna.db", manifest.database)
        assertEquals(sha256Hex("restored database".toByteArray()), manifest.databaseSha256)
        assertEquals(manifest.databaseSha256, inspection.databaseSha256)
        assertTrue(inspection.databaseVerified)
        assertEquals(1, inspection.blobCount)
        assertEquals(1, inspection.avatarCount)
        assertTrue(inspection.tlsPresent)
        assertTrue(inspection.warnings.isEmpty(), inspection.warnings.joinToString())
    }

    @Test
    fun `rejects a database that does not match the manifest SHA-256`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        Files.writeString(backup.resolve("syna.db"), "tampered database")

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("SHA-256 does not match") },
            inspection.problems.joinToString(),
        )
        assertFalse(inspection.databaseVerified)
    }

    @Test
    fun `rejects malformed manifests and a wrong database name`() {
        val malformed = writeBackupFolder(
            directory.resolve("malformed"),
            manifestOverride = "{\"database\":\"syna.db\"}\n",
        )
        val malformedInspection = BackupInspector.inspect(malformed)
        assertFalse(malformedInspection.verified)
        assertTrue(
            malformedInspection.problems.any { it.contains("database_sha256") },
            malformedInspection.problems.joinToString(),
        )

        val wrongName = writeBackupFolder(
            directory.resolve("wrong-name"),
            databaseName = "../elsewhere.db",
        )
        val wrongNameInspection = BackupInspector.inspect(wrongName)
        assertFalse(wrongNameInspection.verified)
        assertTrue(
            wrongNameInspection.problems.any { it.contains("elsewhere.db") },
            wrongNameInspection.problems.joinToString(),
        )

        val missingManifest = writeBackupFolder(directory.resolve("missing-manifest"))
        Files.delete(missingManifest.resolve("backup.json"))
        val missingManifestInspection = BackupInspector.inspect(missingManifest)
        assertFalse(missingManifestInspection.verified)
        assertTrue(
            missingManifestInspection.problems.any { it.contains("backup.json is missing") },
            missingManifestInspection.problems.joinToString(),
        )
    }

    @Test
    fun `rejects a missing database`() {
        val backup = writeBackupFolder(directory.resolve("backup"), includeDatabase = false)

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("syna.db is missing") },
            inspection.problems.joinToString(),
        )
    }

    @Test
    fun `rejects missing TLS key and certificate files`() {
        val missingKey = writeBackupFolder(directory.resolve("missing-key"), tlsKey = false)
        val keyInspection = BackupInspector.inspect(missingKey)
        assertFalse(keyInspection.verified)
        assertTrue(
            keyInspection.problems.any { it.contains("key.pem is missing") },
            keyInspection.problems.joinToString(),
        )

        val missingCert = writeBackupFolder(directory.resolve("missing-cert"), tlsCert = false)
        val certInspection = BackupInspector.inspect(missingCert)
        assertFalse(certInspection.verified)
        assertTrue(
            certInspection.problems.any { it.contains("cert.pem is missing") },
            certInspection.problems.joinToString(),
        )
    }

    @Test
    fun `rejects a mismatch between manifest counts and files on disk`() {
        val backup = writeBackupFolder(
            directory.resolve("count-mismatch"),
            blobFiles = emptyMap(),
            manifestBlobs = 2,
        )

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("records 2 blob files") },
            inspection.problems.joinToString(),
        )
    }

    @Test
    fun `rejects symlinks inside a backup tree instead of following them`() {
        assumeFalse("symlink test", PlatformPaths.isWindows)

        val backup = writeBackupFolder(directory.resolve("backup"))
        val outside = directory.resolve("outside.bin")
        Files.writeString(outside, "outside data")
        Files.createSymbolicLink(backup.resolve("blobs").resolve("link.bin"), outside)

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("symbolic link") },
            inspection.problems.joinToString(),
        )
    }

    @Test
    fun `reports a manifest that declares TLS but has no tls directory`() {
        val backup = writeBackupFolder(
            directory.resolve("backup"),
            tls = false,
            manifestTls = true,
        )

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("tls/ is missing") },
            inspection.problems.joinToString(),
        )
    }
}
