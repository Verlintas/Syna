package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Secrets must not sit in the GUI's log buffer, its copied diagnostics, or a
 * backup/restore message. The GUI never holds the backup passphrase itself; the
 * redaction here is the second layer that stops one from appearing in output
 * when a child process echoes it.
 */
class SecretRedactionTest {
    private val directory = Files.createTempDirectory("syna-gui-secret-redaction")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `pairing codes are still hidden`() {
        assertEquals(
            "Setup code: <hidden; see Pairing>",
            SecretRedaction.redact("Setup code: r6rq105hzm"),
        )
        assertEquals(
            "Invite code: <hidden; see Pairing>",
            SecretRedaction.redact("Invite code: a1b2c3d4e5"),
        )
        // A status line that merely mentions a used invite is not a secret.
        assertEquals(
            "Invite code: already used",
            SecretRedaction.redact("Invite code: already used"),
        )
    }

    @Test
    fun `passphrase values are hidden but the label survives`() {
        val line = "backup passphrase=correct horse battery staple"
        val redacted = SecretRedaction.redact(line)
        assertFalse(redacted.contains("correct horse battery staple"), redacted)
        assertTrue(redacted.contains("passphrase"), redacted)
        assertTrue(redacted.contains("<hidden>"), redacted)

        val colon = SecretRedaction.redact("Password: hunter2")
        assertFalse(colon.contains("hunter2"), colon)
    }

    @Test
    fun `a passphrase file path is hidden`() {
        val redacted = SecretRedaction.redact(
            "SYNA_BACKUP_PASSPHRASE_FILE=/srv/syna/secrets/backup.passphrase",
        )
        assertFalse(redacted.contains("/srv/syna/secrets"), redacted)
        assertTrue(redacted.contains("SYNA_BACKUP_PASSPHRASE_FILE"), redacted)
    }

    @Test
    fun `bearer tokens and authorization values are hidden`() {
        val bearer = SecretRedaction.redact("Authorization: Bearer abcdef1234567890abcdef")
        assertFalse(bearer.contains("abcdef1234567890abcdef"), bearer)

        val token = SecretRedaction.redact("token=s3cr3t-value")
        assertFalse(token.contains("s3cr3t-value"), token)
    }

    @Test
    fun `a PEM private key block is hidden entirely`() {
        val text = """
            writing backup
            -----BEGIN PRIVATE KEY-----
            MIIEvQIBADANBgkqhkiG9w0BAQEFAASC
            -----END PRIVATE KEY-----
            done
        """.trimIndent()
        val redacted = SecretRedaction.redact(text)
        assertFalse(redacted.contains("MIIEvQIBADANBgkqhkiG9w0BAQEFAASC"), redacted)
        assertTrue(redacted.contains("<hidden private key>"), redacted)
        assertTrue(redacted.contains("writing backup"), redacted)
    }

    @Test
    fun `ordinary output is unchanged`() {
        val lines = listOf(
            "Backup written to /srv/syna-backups/2026-12-01",
            "Sealed archive: backup.syna-backup (48213 bytes, AES-256-GCM, Argon2id 64 MiB/t=3/p=1).",
            "Server ID: f270d4cc23c61803e653237e09c4c32c",
            "TLS fingerprint: bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
        )
        lines.forEach { line -> assertEquals(line, SecretRedaction.redact(line)) }
    }

    @Test
    fun `ansi escapes are stripped before redaction`() {
        val redacted = SecretRedaction.redact("\u001B[32mSetup code: r6rq105hzm\u001B[0m")
        assertEquals("Setup code: <hidden; see Pairing>", redacted)
    }

    @Test
    fun `the config file never holds the passphrase value`() {
        val store = AppConfigStore(directory)
        val passphraseFile = directory.resolve("backup.passphrase")
        Files.writeString(passphraseFile, "top-secret-passphrase\n")

        val config = AppConfig(
            databasePath = directory.resolve("syna.db").toString(),
            backupPassphraseFile = passphraseFile.toString(),
        )
        assertTrue(store.save(config).isSuccess)

        val text = Files.readString(store.file)
        assertFalse(text.contains("top-secret-passphrase"), text)
        // Only the path is persisted, and it round-trips.
        assertTrue(text.contains(passphraseFile.toString()), text)
        assertEquals(passphraseFile.toString(), store.load().config.backupPassphraseFile)
    }

    @Test
    fun `a passphrase file path must name a regular file`() {
        val missing = AppConfig(backupPassphraseFile = directory.resolve("absent").toString())
        assertTrue(missing.backupPassphraseProblem()?.contains("not a regular file") == true)

        val real = directory.resolve("backup.passphrase")
        Files.writeString(real, "secret\n")
        assertTrue(
            AppConfig(backupPassphraseFile = real.toString()).backupPassphraseProblem() == null,
        )

        // A blank path is allowed: the relay then fails closed with its own error.
        assertTrue(AppConfig(backupPassphraseFile = "").backupPassphraseProblem() == null)
    }

    @Test
    fun `backup environment carries the passphrase path but never a value`() {
        val passphraseFile = directory.resolve("backup.passphrase")
        Files.writeString(passphraseFile, "top-secret-passphrase\n")
        val database = directory.resolve("syna.db")
        Files.writeString(database, "fake database for planning")
        val destination = directory.resolve("backups/syna-backup-20261201-153045")
        Files.createDirectories(destination.parent)

        val config = AppConfig(
            databasePath = database.toString(),
            blobDirectory = directory.resolve("blobs").toString(),
            avatarDirectory = directory.resolve("avatars").toString(),
            backupPassphraseFile = passphraseFile.toString(),
        )
        val environment = BackupPlanner.environment(
            config = config,
            destination = destination,
            baseEnvironment = mapOf("SYNA_BACKUP_PASSPHRASE_FILE" to "/stale/attacker"),
        ).values

        assertEquals(passphraseFile.toString(), environment["SYNA_BACKUP_PASSPHRASE_FILE"])
        assertTrue(
            environment.values.none { it.contains("top-secret-passphrase") },
            environment.toString(),
        )
    }

    @Test
    fun `a sealed backup folder is inspected without a passphrase`() {
        val root = directory.resolve("sealed")
        Files.createDirectories(root)
        // A header-only archive: enough to prove the folder shape is accepted.
        val archive = root.resolve(BackupInspector.SEALED_ARCHIVE_NAME)
        val header = BackupInspector.SEALED_MAGIC +
            ByteArray(BackupInspector.SEALED_HEADER_BYTES - BackupInspector.SEALED_MAGIC.size)
        Files.write(archive, header)
        Files.writeString(
            root.resolve(BackupInspector.MANIFEST_NAME),
            """
            {
              "schema": 2,
              "complete": true,
              "server_id": "f270d4cc23c61803e653237e09c4c32c",
              "database": "syna.db",
              "database_sha256": "${"a".repeat(64)}",
              "blobs": 0,
              "avatars": 0,
              "tls": true,
              "files": [],
              "created_at_ms": 1764600000000,
              "sealed": true,
              "archive": "${BackupInspector.SEALED_ARCHIVE_NAME}"
            }
            """.trimIndent(),
        )

        val inspection = BackupInspector.inspect(root)

        assertTrue(inspection.verified, inspection.problems.joinToString())
        assertTrue(inspection.manifest?.sealed == true)
        assertEquals(BackupInspector.SEALED_ARCHIVE_NAME, inspection.manifest?.archive)
        assertTrue(inspection.warnings.any { it.contains("sealed") }, inspection.warnings.toString())
    }

    @Test
    fun `a sealed folder with a plaintext database beside it is refused`() {
        val root = directory.resolve("sealed-leak")
        Files.createDirectories(root)
        val header = BackupInspector.SEALED_MAGIC +
            ByteArray(BackupInspector.SEALED_HEADER_BYTES - BackupInspector.SEALED_MAGIC.size)
        Files.write(root.resolve(BackupInspector.SEALED_ARCHIVE_NAME), header)
        Files.write(root.resolve(BackupInspector.DATABASE_NAME), testDatabaseBytes())
        Files.writeString(
            root.resolve(BackupInspector.MANIFEST_NAME),
            """
            {
              "schema": 2,
              "complete": true,
              "server_id": "f270d4cc23c61803e653237e09c4c32c",
              "database": "syna.db",
              "database_sha256": "${"a".repeat(64)}",
              "blobs": 0,
              "avatars": 0,
              "tls": false,
              "files": [],
              "sealed": true,
              "archive": "${BackupInspector.SEALED_ARCHIVE_NAME}"
            }
            """.trimIndent(),
        )

        val inspection = BackupInspector.inspect(root)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("plaintext") },
            inspection.problems.joinToString(),
        )
    }

    @Test
    fun `a file that is not a sealed archive is refused`() {
        val root = directory.resolve("not-sealed")
        Files.createDirectories(root)
        Files.writeString(root.resolve(BackupInspector.SEALED_ARCHIVE_NAME), "not an archive")
        Files.writeString(
            root.resolve(BackupInspector.MANIFEST_NAME),
            """
            {
              "schema": 2,
              "complete": true,
              "server_id": "f270d4cc23c61803e653237e09c4c32c",
              "database": "syna.db",
              "database_sha256": "${"a".repeat(64)}",
              "blobs": 0,
              "avatars": 0,
              "tls": false,
              "files": [],
              "sealed": true,
              "archive": "${BackupInspector.SEALED_ARCHIVE_NAME}"
            }
            """.trimIndent(),
        )

        val inspection = BackupInspector.inspect(root)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("not a sealed Syna backup archive") },
            inspection.problems.joinToString(),
        )
    }

    @Test
    fun `restore refuses a sealed archive and names the relay command`() {
        val root = directory.resolve("sealed-restore")
        Files.createDirectories(root)
        val header = BackupInspector.SEALED_MAGIC +
            ByteArray(BackupInspector.SEALED_HEADER_BYTES - BackupInspector.SEALED_MAGIC.size)
        Files.write(root.resolve(BackupInspector.SEALED_ARCHIVE_NAME), header)
        Files.writeString(
            root.resolve(BackupInspector.MANIFEST_NAME),
            """
            {
              "schema": 2,
              "complete": true,
              "server_id": "f270d4cc23c61803e653237e09c4c32c",
              "database": "syna.db",
              "database_sha256": "${"a".repeat(64)}",
              "blobs": 0,
              "avatars": 0,
              "tls": false,
              "files": [],
              "sealed": true,
              "archive": "${BackupInspector.SEALED_ARCHIVE_NAME}"
            }
            """.trimIndent(),
        )
        val live = directory.resolve("live")

        val error = kotlin.runCatching {
            RestorePlanner.plan(restoreTestConfig(live), root, live)
        }.exceptionOrNull()

        assertTrue(error is RestoreException, error?.toString() ?: "no error")
        val message = error.message.orEmpty()
        assertTrue(message.contains("sealed archive"), message)
        assertTrue(message.contains("syna-server --restore"), message)
    }

    private fun sealedManifest(archiveName: String): String = """
        {
          "schema": 2,
          "complete": true,
          "server_id": "f270d4cc23c61803e653237e09c4c32c",
          "database": "syna.db",
          "database_sha256": "${"a".repeat(64)}",
          "blobs": 0,
          "avatars": 0,
          "tls": false,
          "files": [],
          "sealed": true,
          "archive": "$archiveName"
        }
    """.trimIndent()

    @Test
    fun `a sealed manifest naming an archive outside the folder is refused`() {
        val root: Path = directory.resolve("sealed-escape")
        Files.createDirectories(root)
        Files.writeString(
            root.resolve(BackupInspector.MANIFEST_NAME),
            sealedManifest("../../etc/passwd"),
        )

        val inspection = BackupInspector.inspect(root)

        assertFalse(inspection.verified)
        assertTrue(
            inspection.problems.any { it.contains("unsafe archive name") },
            inspection.problems.joinToString(),
        )
    }
}