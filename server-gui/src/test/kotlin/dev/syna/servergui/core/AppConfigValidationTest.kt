package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class AppConfigValidationTest {
    @Test
    fun `valid external config passes`() {
        assertNull(
            AppConfig(
                bindAddress = "0.0.0.0:8443",
                advertisedUrl = "https://relay.example.test:8443",
            ).validate(),
        )
    }

    @Test
    fun `live data paths must not overlap`() {
        val root = Files.createTempDirectory("syna-live-path-validation")
        try {
            val database = root.resolve("syna.db")
            val tls = root.resolve("tls")
            val blobs = root.resolve("blobs")
            val avatars = root.resolve("avatars")

            fun config(
                databasePath: String = database.toString(),
                tlsDirectory: String = tls.toString(),
                blobDirectory: String = blobs.toString(),
                avatarDirectory: String = avatars.toString(),
            ): AppConfig = AppConfig(
                databasePath = databasePath,
                tlsEnabled = true,
                tlsDirectory = tlsDirectory,
                blobDirectory = blobDirectory,
                avatarDirectory = avatarDirectory,
            )

            fun assertOverlap(
                label: String,
                candidate: AppConfig,
                first: String,
                second: String,
            ) {
                val message = assertNotNull(candidate.validate(), label)
                assertTrue(message.contains("must not overlap"), "$label: $message")
                assertTrue(message.contains(first, ignoreCase = true), "$label: $message")
                assertTrue(message.contains(second, ignoreCase = true), "$label: $message")
            }

            assertOverlap(
                "database inside blobs",
                config(databasePath = blobs.resolve("syna.db").toString()),
                "database",
                "blob",
            )
            assertOverlap(
                "database inside TLS",
                config(databasePath = tls.resolve("syna.db").toString()),
                "database",
                "TLS",
            )
            assertOverlap(
                "database inside avatars",
                config(databasePath = avatars.resolve("syna.db").toString()),
                "database",
                "avatar",
            )
            assertOverlap(
                "TLS inside blobs",
                config(tlsDirectory = blobs.resolve("tls").toString()),
                "TLS",
                "blob",
            )
            assertOverlap(
                "blobs inside TLS",
                config(blobDirectory = tls.resolve("blobs").toString()),
                "TLS",
                "blob",
            )
            assertOverlap(
                "equal TLS and blob paths",
                config(tlsDirectory = blobs.toString(), blobDirectory = blobs.toString()),
                "TLS",
                "blob",
            )
            assertOverlap(
                "equal database and blob paths",
                config(databasePath = blobs.toString(), blobDirectory = blobs.toString()),
                "database",
                "blob",
            )

            assertNull(config().validate())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `bind host must be an IP literal`() {
        assertNotNull(AppConfig(bindAddress = "localhost:8443").validate())
        assertNotNull(AppConfig(bindAddress = "relay.example.test:8443").validate())
        assertNull(AppConfig(bindAddress = "[::]:8443").validate())
        assertNotNull(AppConfig(bindAddress = "::1:8443").validate())
    }

    @Test
    fun `advertised URL must match TLS and be a root origin`() {
        assertNotNull(
            AppConfig(tlsEnabled = true, advertisedUrl = "http://relay.example.test:8443")
                .validate(),
        )
        assertNotNull(
            AppConfig(tlsEnabled = false, advertisedUrl = "https://relay.example.test:8443")
                .validate(),
        )
        assertNotNull(
            AppConfig(tlsEnabled = true, advertisedUrl = "https://relay.example.test:8443/syna")
                .validate(),
        )
        assertNotNull(
            AppConfig(tlsEnabled = true, advertisedUrl = "https://relay.example.test:8443?x=1")
                .validate(),
        )
    }

    @Test
    fun `a blank TLS directory is valid while TLS is disabled`() {
        val root = Files.createTempDirectory("syna-blank-tls-validation")
        try {
            val config = AppConfig(
                databasePath = root.resolve("syna.db").toString(),
                tlsEnabled = false,
                tlsDirectory = "",
                blobDirectory = root.resolve("blobs").toString(),
                avatarDirectory = root.resolve("avatars").toString(),
            )
            assertNull(config.validate())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `advertised URL rejects credentials and compares schemes case-insensitively`() {
        val userInfo = AppConfig(
            tlsEnabled = true,
            advertisedUrl = "https://user:secret@relay.example.test:8443",
        ).validate()
        assertNotNull(userInfo)
        assertTrue(userInfo.contains("username or password"), userInfo)

        assertNull(
            AppConfig(
                tlsEnabled = true,
                advertisedUrl = "HTTPS://relay.example.test:8443",
            ).validate(),
        )
        assertNull(
            AppConfig(
                tlsEnabled = false,
                advertisedUrl = "HTTP://relay.example.test:8443",
            ).validate(),
        )
    }

    @Test
    fun `dangling symlinks in live path components are rejected`() {
        assumeFalse("symlink test", PlatformPaths.isWindows)
        val root = Files.createTempDirectory("syna-dangling-live")
        try {
            val link = root.resolve("dangling")
            Files.createSymbolicLink(link, root.resolve("missing-target"))
            val config = AppConfig(
                databasePath = root.resolve("syna.db").toString(),
                tlsEnabled = false,
                tlsDirectory = "",
                blobDirectory = link.resolve("blobs").toString(),
                avatarDirectory = root.resolve("avatars").toString(),
            )

            val message = assertNotNull(config.validate())
            assertTrue(
                message.contains("dangling symbolic link") || message.contains("symbolic link"),
                message,
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `automatic backup interval and retention are bounded`() {
        assertNotNull(AppConfig(autoBackupIntervalHours = 0).validateAutoBackup())
        assertNotNull(AppConfig(autoBackupIntervalHours = 169).validateAutoBackup())
        assertNotNull(AppConfig(autoBackupRetention = 0).validateAutoBackup())
        assertNotNull(AppConfig(autoBackupRetention = 31).validateAutoBackup())
        assertNull(AppConfig(autoBackupIntervalHours = 1).validateAutoBackup())
        assertNull(AppConfig(autoBackupIntervalHours = 168).validateAutoBackup())
        assertNull(AppConfig(autoBackupRetention = 30).validateAutoBackup())
    }

    @Test
    fun `enabled automatic backups need a usable destination`() {
        assertNotNull(
            AppConfig(autoBackupEnabled = true, autoBackupDestination = "").validateAutoBackup(),
        )

        val directory = Files.createTempDirectory("syna-auto-backup-validate")
        val file = Files.createTempFile("syna-auto-backup-validate-file", ".txt")
        try {
            assertNull(
                AppConfig(
                    autoBackupEnabled = true,
                    autoBackupDestination = directory.toString(),
                ).validateAutoBackup(),
            )
            val message = AppConfig(
                autoBackupEnabled = true,
                autoBackupDestination = file.toString(),
            ).validateAutoBackup()
            assertNotNull(message)
            assertTrue(message.contains("not a directory"), message)
        } finally {
            directory.toFile().deleteRecursively()
            Files.deleteIfExists(file)
        }

        // A schedule can stay disabled with no destination; only enabling it
        // requires one.
        assertNull(AppConfig(autoBackupEnabled = false).validateAutoBackup())
    }
}
