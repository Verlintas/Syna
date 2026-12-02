package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
