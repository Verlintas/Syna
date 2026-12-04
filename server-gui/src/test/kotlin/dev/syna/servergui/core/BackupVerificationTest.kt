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
        assertEquals(sha256Hex(testDatabaseBytes()), manifest.databaseSha256)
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
    fun `detects a modified blob through the per-tree hash`() {
        val backup = writeBackupFolder(directory.resolve("backup"))
        val inspection = BackupInspector.inspect(backup)
        assertTrue(inspection.verified, inspection.problems.joinToString())
        assertTrue(inspection.treeSha256.containsKey(BackupInspector.BLOB_DIRECTORY))

        Files.writeString(backup.resolve("blobs/nested/blob-1.bin"), "changed blob")

        val tampered = BackupInspector.inspect(backup)
        assertFalse(tampered.verified)
        assertTrue(
            tampered.problems.any { it.contains("blobs tree SHA-256") },
            tampered.problems.joinToString(),
        )
    }

    @Test
    fun `verifies per-file hashes written by the server manifest`() {
        val backup = writeBackupFolder(directory.resolve("per-file"))
        val manifest = Files.readString(backup.resolve("backup.json"))
        val blob = backup.resolve("blobs/nested/blob-1.bin")
        val blobSha = sha256Hex(Files.readAllBytes(blob))
        Files.writeString(
            backup.resolve("backup.json"),
            manifest.replace(
                "\"created_at_ms\"",
                "\"files\": [{\"path\": \"blobs/nested/blob-1.bin\", " +
                    "\"sha256\": \"$blobSha\", \"bytes\": ${Files.size(blob)}}],\n" +
                    "          \"created_at_ms\"",
            ),
        )
        assertTrue(BackupInspector.inspect(backup).verified)

        // Same byte count, different content: only the per-file hash notices.
        Files.writeString(blob, "BLOB ONE")
        val tampered = BackupInspector.inspect(backup)
        assertFalse(tampered.verified)
        assertTrue(
            tampered.problems.any { it.contains("blob-1.bin SHA-256 does not match") },
            tampered.problems.joinToString(),
        )
    }

    @Test
    fun `rejects empty or unparseable TLS material`() {
        val emptyKey = writeBackupFolder(directory.resolve("empty-key"))
        Files.writeString(emptyKey.resolve("tls/key.pem"), "")
        val emptyInspection = BackupInspector.inspect(emptyKey)
        assertFalse(emptyInspection.verified)
        assertTrue(
            emptyInspection.problems.any { it.contains("key.pem is empty") },
            emptyInspection.problems.joinToString(),
        )

        val badCert = writeBackupFolder(directory.resolve("bad-cert"))
        Files.writeString(badCert.resolve("tls/cert.pem"), "not a certificate")
        val badCertInspection = BackupInspector.inspect(badCert)
        assertFalse(badCertInspection.verified)
        assertTrue(
            badCertInspection.problems.any { it.contains("cert.pem is not a PEM certificate") },
            badCertInspection.problems.joinToString(),
        )
    }

    @Test
    fun `rejects a manual backup whose database lacks a SQLite header`() {
        val backup = writeBackupFolder(
            directory.resolve("not-sqlite"),
            databaseBytes = "plain text".toByteArray(),
        )

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("SQLite header") },
            inspection.problems.joinToString(),
        )
    }

    @Test
    fun `rejects an oversized manifest`() {
        val backup = writeBackupFolder(directory.resolve("oversized"))
        Files.writeString(
            backup.resolve("backup.json"),
            " ".repeat((BackupInspector.MAX_MANIFEST_BYTES + 1).toInt()),
        )

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("larger than") },
            inspection.problems.joinToString(),
        )
    }

    @Test
    fun `enrichment records kind and tree hashes without replacing the server hash`() {
        val backup = writeBackupFolder(directory.resolve("enriched"))
        val original = BackupManifestParser.parse(Files.readString(backup.resolve("backup.json")))

        BackupInspector.enrich(backup, BackupManifest.KIND_MANUAL, "manual backup")
        val enriched = BackupManifestParser.parse(Files.readString(backup.resolve("backup.json")))

        assertEquals(original.databaseSha256, enriched.databaseSha256)
        assertEquals(original.blobs, enriched.blobs)
        assertEquals(BackupManifest.KIND_MANUAL, enriched.kind)
        assertTrue(enriched.treeSha256.containsKey(BackupInspector.BLOB_DIRECTORY))
        assertTrue(BackupInspector.inspect(backup).verified)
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

    @Test
    fun `parses and verifies a server-written manifest with schema complete server id and file hashes`() {
        val backup = writeBackupFolder(directory.resolve("server-manifest"))
        val databaseSha = sha256Hex(Files.readAllBytes(backup.resolve("syna.db")))
        val files = listOf(
            "blobs/nested/blob-1.bin",
            "avatars/nested/avatar-1.png",
            "tls/key.pem",
            "tls/cert.pem",
        ).joinToString(",\n") { path ->
            val file = backup.resolve(path)
            "    {\"path\":\"$path\",\"sha256\":\"${sha256Hex(Files.readAllBytes(file))}\"," +
                "\"bytes\":${Files.size(file)}}"
        }
        Files.writeString(
            backup.resolve("backup.json"),
            """
            {
              "schema": 1,
              "complete": true,
              "server_id": "${"11".repeat(16)}",
              "database": "syna.db",
              "database_sha256": "$databaseSha",
              "blobs": 1,
              "avatars": 1,
              "tls": true,
              "files": [
$files
              ],
              "created_at_ms": 1764600000000
            }
            """.trimIndent(),
        )

        val inspection = BackupInspector.inspect(backup)

        assertTrue(inspection.verified, inspection.problems.joinToString())
        val manifest = assertNotNull(inspection.manifest)
        assertEquals(1, manifest.schema)
        assertEquals(true, manifest.complete)
        assertEquals("11".repeat(16), manifest.serverId)
        assertEquals(4, manifest.files.size)
        assertTrue(inspection.tlsPresent)
    }

    @Test
    fun `incomplete or future backup manifests fail closed`() {
        val incomplete = writeBackupFolder(
            directory.resolve("incomplete"),
            manifestOverride =
                """
                {"schema": 1, "complete": false, "server_id": "${"11".repeat(16)}",
                 "database": "syna.db", "database_sha256": "${sha256Hex(testDatabaseBytes())}",
                 "blobs": 1, "avatars": 1, "tls": true}
                """.trimIndent(),
        )
        val incompleteInspection = BackupInspector.inspect(incomplete)
        assertFalse(incompleteInspection.verified)
        assertTrue(
            incompleteInspection.problems.any { it.contains("incomplete") },
            incompleteInspection.problems.joinToString(),
        )

        val future = writeBackupFolder(
            directory.resolve("future"),
            manifestOverride =
                """
                {"schema": 2, "complete": true, "database": "syna.db",
                 "database_sha256": "${sha256Hex(testDatabaseBytes())}",
                 "blobs": 1, "avatars": 1, "tls": true}
                """.trimIndent(),
        )
        val futureInspection = BackupInspector.inspect(future)
        assertFalse(futureInspection.verified)
        assertTrue(
            futureInspection.problems.any { it.contains("schema 2") },
            futureInspection.problems.joinToString(),
        )
    }

    @Test
    fun `manifest without a tls field fails closed`() {
        val backup = writeBackupFolder(
            directory.resolve("missing-tls-field"),
            manifestOverride =
                """
                {"database": "syna.db",
                 "database_sha256": "${sha256Hex(testDatabaseBytes())}",
                 "blobs": 1, "avatars": 1}
                """.trimIndent(),
        )

        val inspection = BackupInspector.inspect(backup)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("missing \"tls\"") },
            inspection.problems.joinToString(),
        )
    }
}
