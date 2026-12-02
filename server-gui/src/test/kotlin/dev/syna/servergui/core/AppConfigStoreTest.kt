package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppConfigStoreTest {
    private val directory = Files.createTempDirectory("syna-gui-config-test")
    private val store = AppConfigStore(directory)

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `round trips non-secret settings`() {
        val config = AppConfig(
            databasePath = "/tmp/syna/syna.db",
            bindAddress = "127.0.0.1:9443",
            serverBinaryPath = "/opt/syna/syna-server",
            wizardCompleted = true,
            language = LanguagePreference.SIMPLIFIED_CHINESE,
        )

        assertTrue(store.save(config).isSuccess)

        val loaded = store.load()
        assertNull(loaded.warning)
        assertEquals(config, loaded.config)
        assertFalse(Files.readString(store.file).contains("Invite code", ignoreCase = true))
        assertFalse(Files.readString(store.file).contains("Setup code", ignoreCase = true))
    }

    @Test
    fun `falls back to defaults with a warning for malformed json`() {
        Files.createDirectories(directory)
        Files.writeString(store.file, "{ this is not json")

        val loaded = store.load()

        assertEquals(AppConfig(), loaded.config)
        assertEquals(true, loaded.warning?.contains("Using defaults"))
    }

    @Test
    fun `automatic backups default to disabled and unscheduled`() {
        val config = AppConfig()

        assertFalse(config.autoBackupEnabled)
        assertEquals("", config.autoBackupDestination)
        assertEquals(24, config.autoBackupIntervalHours)
        assertEquals(7, config.autoBackupRetention)
        assertEquals(0L, config.autoBackupLastRunEpochMs)
        assertEquals(0L, config.autoBackupNextRunEpochMs)
        assertFalse(config.autoBackupLastSucceeded)
        assertEquals("", config.autoBackupLastResult)
        assertEquals(LanguagePreference.SYSTEM, config.language)
        assertEquals(4, config.schemaVersion)
    }

    @Test
    fun `round trips automatic backup settings and status`() {
        val config = AppConfig(
            autoBackupEnabled = true,
            autoBackupDestination = "/tmp/syna/backups",
            autoBackupIntervalHours = 12,
            autoBackupRetention = 5,
            autoBackupLastRunEpochMs = 1_764_600_000_000L,
            autoBackupNextRunEpochMs = 1_764_643_200_000L,
            autoBackupLastSucceeded = true,
            autoBackupLastResult = "Backup written to /tmp/syna/backups/syna-backup-20261201-000000.",
        )

        assertTrue(store.save(config).isSuccess)

        val loaded = store.load()
        assertNull(loaded.warning)
        assertEquals(config, loaded.config)
    }

    @Test
    fun `older config without automatic fields loads with safe defaults`() {
        Files.createDirectories(directory)
        Files.writeString(
            store.file,
            """
            {
              "schemaVersion": 2,
              "databasePath": "/tmp/syna/syna.db",
              "wizardCompleted": true
            }
            """.trimIndent(),
        )

        val loaded = store.load()

        assertNull(loaded.warning)
        assertFalse(loaded.config.autoBackupEnabled)
        assertEquals("", loaded.config.autoBackupDestination)
        assertEquals(24, loaded.config.autoBackupIntervalHours)
        assertEquals(7, loaded.config.autoBackupRetention)
        assertEquals(LanguagePreference.SYSTEM, loaded.config.language)
    }

    @Test
    fun `unknown language value keeps the rest of the config`() {
        Files.createDirectories(directory)
        Files.writeString(
            store.file,
            """
            {
              "schemaVersion": 4,
              "databasePath": "/tmp/syna/custom.db",
              "language": "KLINGON"
            }
            """.trimIndent(),
        )

        val loaded = store.load()

        assertNull(loaded.warning)
        assertEquals("/tmp/syna/custom.db", loaded.config.databasePath)
        assertEquals(LanguagePreference.SYSTEM, loaded.config.language)
    }

    @Test
    fun `out of range automatic settings are clamped while loading`() {
        Files.createDirectories(directory)
        Files.writeString(
            store.file,
            """
            {
              "schemaVersion": 3,
              "autoBackupEnabled": true,
              "autoBackupDestination": "  /tmp/syna/backups  ",
              "autoBackupIntervalHours": 0,
              "autoBackupRetention": 99,
              "autoBackupNextRunEpochMs": -5
            }
            """.trimIndent(),
        )

        val loaded = store.load()

        assertEquals(1, loaded.config.autoBackupIntervalHours)
        assertEquals(30, loaded.config.autoBackupRetention)
        assertEquals("/tmp/syna/backups", loaded.config.autoBackupDestination)
        assertEquals(0L, loaded.config.autoBackupNextRunEpochMs)
    }
}
