package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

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
        assertEquals(5, config.schemaVersion)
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

    @Test
    fun `concurrent updates serialize the whole read-merge-write cycle`() {
        assertTrue(store.save(AppConfig(databasePath = "/tmp/syna/syna.db")).isSuccess)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val database = executor.submit<Unit> {
                start.await()
                store.update { it.copy(databasePath = "/tmp/syna/new.db") }.getOrThrow()
            }
            val bind = executor.submit<Unit> {
                start.await()
                store.update { it.copy(bindAddress = "127.0.0.1:9555") }.getOrThrow()
            }
            start.countDown()
            database.get(10, TimeUnit.SECONDS)
            bind.get(10, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        val loaded = store.load().config
        assertEquals("/tmp/syna/new.db", loaded.databasePath)
        assertEquals("127.0.0.1:9555", loaded.bindAddress)
    }

    @Test
    fun `editable update preserves a newer runtime backup result`() {
        val initial = AppConfig(
            databasePath = "/tmp/syna/syna.db",
            autoBackupLastRunEpochMs = 10L,
            autoBackupLastSucceeded = true,
            autoBackupLastResult = "newest scheduler result",
        )
        assertTrue(store.save(initial).isSuccess)

        store.update { current ->
            current.withEditableFrom(current.copy(bindAddress = "127.0.0.1:9666"))
        }.getOrThrow()

        val loaded = store.load().config
        assertEquals("127.0.0.1:9666", loaded.bindAddress)
        assertEquals(10L, loaded.autoBackupLastRunEpochMs)
        assertTrue(loaded.autoBackupLastSucceeded)
        assertEquals("newest scheduler result", loaded.autoBackupLastResult)
    }

    @Test
    fun `relative paths are persisted as absolute paths`() {
        val config = AppConfig(
            databasePath = "data/syna.db",
            blobDirectory = "data/blobs",
            avatarDirectory = "data/avatars",
        )
        val expectedDatabase = java.nio.file.Path.of("data/syna.db").toAbsolutePath().normalize()

        assertTrue(store.save(config).isSuccess)

        val loaded = store.load().config
        val stored = java.nio.file.Path.of(loaded.databasePath)
        assertTrue(stored.isAbsolute, loaded.databasePath)
        assertEquals(expectedDatabase.toString(), loaded.databasePath)
        assertTrue(java.nio.file.Path.of(loaded.blobDirectory).isAbsolute)
        // The persisted file no longer contains a relative path that would
        // resolve against whatever directory the next launch happens to use.
        assertTrue(Files.readString(store.file).contains(expectedDatabase.toString()))
    }

    @Test
    fun `a world-writable config file is not trusted`() {
        assumeFalse("POSIX permissions test", PlatformPaths.isWindows)
        assertTrue(store.save(AppConfig(databasePath = "/tmp/syna/syna.db")).isSuccess)
        Files.setPosixFilePermissions(
            store.file,
            PosixFilePermissions.fromString("rw-rw-rw-"),
        )

        val loaded = store.load()

        assertEquals(AppConfig(), loaded.config)
        assertTrue(
            loaded.warning.orEmpty().contains("writable by other local accounts"),
            loaded.warning,
        )
    }

    @Test
    fun `a symlinked config file is not trusted`() {
        assumeFalse("symlink test", PlatformPaths.isWindows)
        assertTrue(store.save(AppConfig(databasePath = "/tmp/syna/syna.db")).isSuccess)
        val target = directory.resolve("elsewhere.json")
        Files.move(store.file, target)
        Files.createSymbolicLink(store.file, target)

        val loaded = store.load()

        assertEquals(AppConfig(), loaded.config)
        assertTrue(loaded.warning.orEmpty().contains("symbolic link"), loaded.warning)
    }

    @Test
    fun `withEditableFrom does not copy runtime status or unknown future fields`() {
        val current = AppConfig(
            databasePath = "/tmp/syna/current.db",
            autoBackupLastResult = "runtime",
        )
        val stale = current.copy(
            databasePath = "/tmp/syna/stale.db",
            autoBackupLastResult = "stale",
        )

        val merged = current.withEditableFrom(stale)

        assertEquals("/tmp/syna/stale.db", merged.databasePath)
        assertEquals("runtime", merged.autoBackupLastResult)
        assertFalse(merged.editableEquals(current) && stale.databasePath != current.databasePath)
    }
}
