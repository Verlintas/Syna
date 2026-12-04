package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue

class BackupRetentionTest {
    private val directory = Files.createTempDirectory("syna-backup-retention-test")
    private val parent = directory.resolve("backups").also(Files::createDirectories)

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `keeps the newest N managed backups and ignores unrelated names`() {
        val dates = listOf(
            "20261101-120000",
            "20261102-120000",
            "20261103-120000",
            "20261104-120000",
            "20261105-120000",
        )
        dates.forEach { date ->
            createManagedBackup(parent.resolve("syna-backup-$date"))
        }

        val unrelated = listOf(
            "notes",
            "syna-backup-not-a-date",
            "syna-backup-20261101-12000",
            "other-backup-20261101-120000",
        )
        unrelated.forEach { name ->
            createManagedBackup(parent.resolve(name))
        }
        createDirectory(parent.resolve("syna-backup-20261106-120000")) // no manifest
        Files.writeString(parent.resolve("syna-backup-20261107-120000.txt"), "not a backup")
        Files.writeString(parent.resolve("syna-backup-20261108-120000"), "not a directory")

        val outside = createManagedBackup(directory.resolve("syna-backup-20260101-000000"))

        val result = BackupRetention.prune(parent, keep = 2)

        assertEquals(
            listOf("syna-backup-20261105-120000", "syna-backup-20261104-120000"),
            result.kept.map { it.fileName.toString() },
        )
        assertEquals(
            listOf("syna-backup-20261103-120000", "syna-backup-20261102-120000", "syna-backup-20261101-120000")
                .sortedDescending(),
            result.deleted.map { it.fileName.toString() }.sortedDescending(),
        )
        assertTrue(result.failures.isEmpty(), result.failures.joinToString())
        assertFalse(Files.exists(parent.resolve("syna-backup-20261101-120000")))
        assertFalse(Files.exists(parent.resolve("syna-backup-20261102-120000")))
        assertFalse(Files.exists(parent.resolve("syna-backup-20261103-120000")))
        assertTrue(Files.isDirectory(parent.resolve("syna-backup-20261104-120000")))
        assertTrue(Files.isDirectory(parent.resolve("syna-backup-20261105-120000")))

        unrelated.forEach { name ->
            assertTrue(Files.isDirectory(parent.resolve(name)), "unrelated name was changed: $name")
        }
        assertTrue(Files.isDirectory(parent.resolve("syna-backup-20261106-120000")))
        assertTrue(Files.isRegularFile(parent.resolve("syna-backup-20261107-120000.txt")))
        assertTrue(Files.isRegularFile(parent.resolve("syna-backup-20261108-120000")))
        assertTrue(Files.isDirectory(outside), "retention escaped the configured parent")
    }

    @Test
    fun `prunes only automatic backups and keeps manual and safety folders`() {
        val autoOld = createManagedBackup(parent.resolve("syna-backup-20261101-120000"))
        val autoNew = createManagedBackup(parent.resolve("syna-backup-20261102-120000"))
        val manual = createManagedBackup(
            parent.resolve("syna-backup-20261103-120000"),
            kind = "manual",
        )
        val safety = createManagedBackup(
            parent.resolve("syna-backup-20261104-120000"),
            kind = "safety",
        )
        val legacy = createManagedBackup(
            parent.resolve("syna-backup-20261105-120000"),
            kind = "",
        )

        val result = BackupRetention.prune(parent, keep = 1)

        assertFalse(Files.exists(autoOld))
        assertTrue(Files.isDirectory(autoNew))
        assertTrue(Files.isDirectory(manual))
        assertTrue(Files.isDirectory(safety))
        assertTrue(Files.isDirectory(legacy))
        assertEquals(listOf(autoNew.toAbsolutePath()), result.kept)
        assertEquals(listOf(autoOld.toAbsolutePath()), result.deleted)
    }

    @Test
    fun `keep is clamped to at least one backup`() {
        val old = createManagedBackup(parent.resolve("syna-backup-20261101-120000"))
        val newest = createManagedBackup(parent.resolve("syna-backup-20261102-120000"))

        val result = BackupRetention.prune(parent, keep = 0)

        assertFalse(Files.exists(old))
        assertTrue(Files.isDirectory(newest))
        assertEquals(listOf(newest.toAbsolutePath()), result.kept)
    }

    @Test
    fun `a symlink with a backup name is never followed or deleted`() {
        assumeFalse("POSIX symlink test", PlatformPaths.isWindows)

        val target = directory.resolve("outside-target").also(Files::createDirectories)
        Files.writeString(target.resolve("keep.txt"), "do not delete")
        val link = parent.resolve("syna-backup-20261101-120000")
        try {
            Files.createSymbolicLink(link, target)
        } catch (_: Exception) {
            assumeTrue("symlinks are unavailable", false)
        }

        val result = BackupRetention.prune(parent, keep = 1)

        assertTrue(Files.isSymbolicLink(link))
        assertTrue(Files.isRegularFile(target.resolve("keep.txt")))
        assertTrue(result.deleted.isEmpty())
        assertTrue(result.kept.isEmpty())
    }

    @Test
    fun `a missing or non-directory parent reports a failure without throwing`() {
        val missing = BackupRetention.prune(directory.resolve("missing"), keep = 3)
        assertTrue(missing.failures.isNotEmpty())
        assertTrue(missing.deleted.isEmpty())

        val file = directory.resolve("not-a-directory")
        Files.writeString(file, "x")
        val notDirectory = BackupRetention.prune(file, keep = 3)
        assertTrue(notDirectory.failures.isNotEmpty())
        assertTrue(notDirectory.deleted.isEmpty())
    }

    private fun createManagedBackup(
        root: Path,
        kind: String = "automatic",
    ): Path {
        createDirectory(root)
        Files.writeString(
            root.resolve("backup.json"),
            """
            {
              "database": "syna.db",
              "database_sha256": "${"0".repeat(64)}",
              "blobs": 0,
              "avatars": 0,
              "tls": false,
              "kind": "$kind"
            }
            """.trimIndent() + "\n",
        )
        return root
    }

    private fun createDirectory(root: Path): Path {
        Files.createDirectories(root)
        return root
    }
}
