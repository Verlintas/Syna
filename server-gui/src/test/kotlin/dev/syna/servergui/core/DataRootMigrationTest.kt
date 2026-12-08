package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DataRootMigrationTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC)

    @Test
    fun `plan and execute copy every component and keep the source`() {
        withSource { sourceRoot, source ->
            val target = sourceRoot.resolve("moved")
            val safety = sourceRoot.resolve("safety")
            val plan = DataRootMigration.plan(source, target, safety).getOrThrow()
            assertEquals(sourceRoot.resolve("syna.db").toAbsolutePath().normalize(), plan.sourceDatabase)
            assertTrue(plan.totalBytes > 0)

            val progress = mutableListOf<DataRootMigrationStage>()
            val result = DataRootMigration.execute(plan, clock = clock) {
                progress += it.stage
            }

            assertTrue(result.success, result.message)
            assertEquals(target.toAbsolutePath().normalize(), result.targetRoot)
            assertEquals(
                target.toAbsolutePath().normalize().toString(),
                result.targetConfig?.storageRoot,
            )
            assertNotNull(result.safetyBackup)
            assertTrue(Files.isRegularFile(target.resolve("syna.db")))
            assertTrue(Files.isRegularFile(target.resolve("tls").resolve("key.pem")))
            assertEquals("blob-data", target.resolve("blobs").resolve("a.bin").readText())
            assertEquals("avatar-data", target.resolve("avatars").resolve("b.png").readText())
            assertEquals("wal-data", target.resolve("syna.db-wal").readText())

            // The old data remains the fallback source.
            assertTrue(Files.isRegularFile(Path.of(source.databasePath)))
            assertTrue(Files.isRegularFile(sourceRoot.resolve("blobs").resolve("a.bin")))

            val safetyDirectory = result.safetyBackup!!
            assertTrue(Files.isRegularFile(safetyDirectory.resolve("syna.db")))
            assertTrue(Files.isRegularFile(safetyDirectory.resolve("tls").resolve("key.pem")))
            assertTrue(safetyDirectory.resolve("migration-safety.json").readText().contains("data-root-migration-safety"))

            assertTrue(progress.contains(DataRootMigrationStage.SAFETY_BACKUP))
            assertTrue(progress.contains(DataRootMigrationStage.BLOBS))
            assertTrue(progress.contains(DataRootMigrationStage.DONE))
        }
    }

    @Test
    fun `plan can adopt a selected legacy database`() {
        withSource { sourceRoot, source ->
            val target = sourceRoot.resolve("adopted")
            val safety = sourceRoot.resolve("safety-adopted")
            val unrelated = AppConfig(
                databasePath = sourceRoot.resolve("missing").resolve("syna.db").toString(),
                tlsEnabled = false,
                tlsDirectory = sourceRoot.resolve("missing").resolve("tls").toString(),
                blobDirectory = sourceRoot.resolve("missing").resolve("blobs").toString(),
                avatarDirectory = sourceRoot.resolve("missing").resolve("avatars").toString(),
            )
            val plan = DataRootMigration.plan(
                source = unrelated,
                targetRoot = target,
                safetyParent = safety,
                sourceDatabase = Path.of(source.databasePath),
            ).getOrThrow()
            assertEquals(Path.of(source.databasePath), plan.sourceDatabase)
            val result = DataRootMigration.execute(plan, clock = clock)
            assertTrue(result.success, result.message)
            assertTrue(Files.isRegularFile(target.resolve("syna.db")))
            assertTrue(Files.isRegularFile(target.resolve("blobs").resolve("a.bin")))
            assertTrue(Files.isRegularFile(target.resolve("tls").resolve("key.pem")))
        }
    }

    @Test
    fun `non-empty target is refused before anything is copied`() {
        withSource { sourceRoot, source ->
            val target = sourceRoot.resolve("occupied")
            target.createDirectories()
            target.resolve("keep.txt").writeText("do not overwrite")
            val error = DataRootMigration.plan(source, target, sourceRoot.resolve("safety")).exceptionOrNull()
            assertNotNull(error)
            assertTrue(error.message.orEmpty().contains("empty"), error.message)
        }
    }

    @Test
    fun `target inside the live tree is refused`() {
        withSource { sourceRoot, source ->
            val error = DataRootMigration.plan(
                source,
                sourceRoot.resolve("blobs").resolve("nested"),
                sourceRoot.resolve("safety"),
            ).exceptionOrNull()
            assertNotNull(error)
            assertTrue(error.message.orEmpty().contains("overlap"), error.message)
        }
    }

    @Test
    fun `non-Syna SQLite file is refused`() {
        val root = Files.createTempDirectory("syna-migration-wrong-db")
        try {
            val database = root.resolve("syna.db")
            database.writeBytes("SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(512))
            val source = AppConfig(
                databasePath = database.toString(),
                tlsEnabled = false,
                tlsDirectory = root.resolve("tls").toString(),
                blobDirectory = root.resolve("blobs").toString(),
                avatarDirectory = root.resolve("avatars").toString(),
            )
            val error = DataRootMigration.plan(source, root.resolve("target"), root.resolve("safety"))
                .exceptionOrNull()
            assertNotNull(error)
            assertTrue(error.message.orEmpty().contains("Syna"), error.message)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `migration into the current layout is a no-op error`() {
        withSource { sourceRoot, source ->
            val unified = source.copy(storageRoot = sourceRoot.toAbsolutePath().normalize().toString()).normalized()
            val error = DataRootMigration.plan(unified, sourceRoot, sourceRoot.resolve("safety"))
                .exceptionOrNull()
            assertNotNull(error)
            assertTrue(error.message.orEmpty().contains("already uses"), error.message)
        }
    }

    private fun withSource(block: (Path, AppConfig) -> Unit) {
        val root = Files.createTempDirectory("syna-migration")
        try {
            val database = root.resolve("syna.db")
            database.writeBytes(databaseBytes())
            root.resolve("syna.db-wal").writeText("wal-data")
            root.resolve("tls").createDirectories()
            root.resolve("tls").resolve("key.pem").writeText("key-data")
            root.resolve("tls").resolve("cert.pem").writeText("cert-data")
            root.resolve("blobs").createDirectories()
            root.resolve("blobs").resolve("a.bin").writeText("blob-data")
            root.resolve("avatars").createDirectories()
            root.resolve("avatars").resolve("b.png").writeText("avatar-data")
            val source = AppConfig(
                databasePath = database.toString(),
                tlsEnabled = true,
                tlsDirectory = root.resolve("tls").toString(),
                blobDirectory = root.resolve("blobs").toString(),
                avatarDirectory = root.resolve("avatars").toString(),
                wizardCompleted = true,
            )
            block(root, source)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun databaseBytes(): ByteArray {
        val header = "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1)
        val schema = "CREATE TABLE server_meta (key TEXT PRIMARY KEY, value TEXT);"
            .toByteArray(Charsets.ISO_8859_1)
        return header + ByteArray(100) + schema
    }
}
