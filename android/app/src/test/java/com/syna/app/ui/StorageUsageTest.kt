package com.syna.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

class StorageUsageTest {
    private fun newTempDir(): File =
        kotlin.io.path.createTempDirectory("syna-storage-test").toFile()

    private fun writeFile(root: File, relativePath: String, bytes: Int): File {
        val file = File(root, relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes))
        return file
    }

    @Test
    fun formatsBytesWithUsefulPrecision() {
        assertEquals("0 B", StorageUsage.format(0L))
        assertEquals("512 B", StorageUsage.format(512L))
        assertEquals("1023 B", StorageUsage.format(1023L))
        assertEquals("0 B", StorageUsage.format(-5L))
        assertEquals("1 KiB", StorageUsage.format(1024L))
        assertEquals("1.5 KiB", StorageUsage.format(1536L))
        assertEquals("1 MiB", StorageUsage.format(1024L * 1024L))
        assertEquals("5.5 MiB", StorageUsage.format(5L * 1024L * 1024L + 512L * 1024L))
        assertEquals("3 GiB", StorageUsage.format(3L * 1024L * 1024L * 1024L))
        assertEquals("1.5 GiB", StorageUsage.format(1_610_612_736L))
    }

    @Test
    fun measuresNestedDirectoryTrees() {
        val root = newTempDir()
        try {
            writeFile(root, "a.bin", 3)
            writeFile(root, "nested/b.bin", 7)
            writeFile(root, "nested/deeper/c.bin", 11)
            File(root, "empty").mkdirs()

            val usage = StorageUsage.measure(root)

            assertEquals(21L, usage.bytes)
            assertEquals(3, usage.files)
            assertFalse(usage.truncated)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingDirectoryMeasuresAsEmpty() {
        val root = newTempDir()
        try {
            val usage = StorageUsage.measure(File(root, "does-not-exist"))
            assertEquals(StorageSize.ZERO, usage)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun measureSkipsSymbolicLinksOutsideRoot() {
        val root = newTempDir()
        val outside = newTempDir()
        val fileLink = File(root, "file-link")
        val directoryLink = File(root, "directory-link")
        try {
            writeFile(root, "inside.bin", 4)
            val outsideFile = writeFile(outside, "outside.bin", 500)
            val linksCreated = runCatching {
                Files.createSymbolicLink(fileLink.toPath(), outsideFile.toPath())
                Files.createSymbolicLink(directoryLink.toPath(), outside.toPath())
            }.isSuccess
            if (!linksCreated) {
                Files.deleteIfExists(fileLink.toPath())
                Files.deleteIfExists(directoryLink.toPath())
                Assume.assumeTrue("Symbolic links are not available on this platform", false)
            }

            val usage = StorageUsage.measure(root)

            assertEquals(4L, usage.bytes)
            assertEquals(1, usage.files)
        } finally {
            Files.deleteIfExists(fileLink.toPath())
            Files.deleteIfExists(directoryLink.toPath())
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }

    @Test
    fun snapshotGroupsKnownPathsWithoutCountingDecryptedCopiesTwice() {
        val root = newTempDir()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            writeFile(filesDir, "attachments/a.enc", 10)
            writeFile(filesDir, "attachments/b.enc", 6)
            writeFile(filesDir, "avatars/avatar", 4)
            writeFile(filesDir, "secure/state.bin", 8)
            writeFile(cacheDir, "syna-open/media", 3)
            writeFile(cacheDir, "voice.m4a", 5)

            val snapshot = StorageUsage.snapshot(filesDir, cacheDir)

            assertEquals(16L, snapshot.encryptedAttachments.bytes)
            assertEquals(2, snapshot.encryptedAttachments.files)
            assertEquals(3L, snapshot.decryptedMedia.bytes)
            assertEquals(1, snapshot.decryptedMedia.files)
            assertEquals(8L, snapshot.appCache.bytes)
            assertEquals(2, snapshot.appCache.files)
            assertEquals(5L, snapshot.otherCache.bytes)
            assertEquals(1, snapshot.otherCache.files)
            assertEquals(4L, snapshot.avatarCache.bytes)
            assertEquals(8L, snapshot.encryptedState.bytes)
            assertEquals(36L, snapshot.localBytes)
            assertEquals(6, snapshot.localFiles)
            assertEquals("36 B", StorageUsage.format(snapshot.localBytes))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun temporaryMediaCleanupRemovesOnlyDecryptedCache() {
        val root = newTempDir()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val decrypted = writeFile(cacheDir, "syna-open/decrypted.jpg", 23)
            val otherCache = writeFile(cacheDir, "voice-temp.m4a", 31)
            val attachment = writeFile(filesDir, "attachments/encrypted.enc", 17)
            val state = writeFile(filesDir, "secure/state.bin", 13)
            val preferences = writeFile(root, "shared_prefs/syna.xml", 9)
            val database = writeFile(root, "databases/syna.db", 11)
            val sentinel = writeFile(root, "sentinel.txt", 5)

            val result = StorageUsage.clear(cacheDir, StorageClearTarget.TEMPORARY_MEDIA)

            assertFalse(decrypted.exists())
            assertTrue(otherCache.exists())
            assertTrue(attachment.exists())
            assertTrue(state.exists())
            assertTrue(preferences.exists())
            assertTrue(database.exists())
            assertTrue(sentinel.exists())
            assertEquals(23L, result.deletedBytes)
            assertEquals(1, result.deletedFiles)
            assertTrue(result.complete)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun appCacheCleanupPreservesEverythingOutsideCache() {
        val root = newTempDir()
        try {
            val filesDir = File(root, "files").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            writeFile(cacheDir, "syna-open/decrypted.jpg", 3)
            writeFile(cacheDir, "voice-temp.m4a", 5)
            writeFile(cacheDir, "nested/thumbs/thumb.jpg", 7)
            val attachment = writeFile(filesDir, "attachments/encrypted.enc", 17)
            val avatar = writeFile(filesDir, "avatars/avatar", 4)
            val state = writeFile(filesDir, "secure/state.bin", 13)
            val preferences = writeFile(root, "shared_prefs/syna.xml", 9)
            val database = writeFile(root, "databases/syna.db", 11)
            val sentinel = writeFile(root, "sentinel.txt", 5)

            val result = StorageUsage.clear(cacheDir, StorageClearTarget.APP_CACHE)

            assertTrue(cacheDir.isDirectory)
            assertEquals(0L, StorageUsage.measure(cacheDir).bytes)
            assertTrue(attachment.exists())
            assertTrue(avatar.exists())
            assertTrue(state.exists())
            assertTrue(preferences.exists())
            assertTrue(database.exists())
            assertTrue(sentinel.exists())
            assertEquals(15L, result.deletedBytes)
            assertEquals(3, result.deletedFiles)
            assertTrue(result.complete)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun appCacheCleanupUnlinksSymlinkWithoutDeletingItsTarget() {
        val root = newTempDir()
        val outside = newTempDir()
        val link = File(File(root, "cache"), "external")
        try {
            File(root, "cache").mkdirs()
            val sentinel = writeFile(outside, "sentinel.txt", 99)
            val linkCreated = runCatching {
                Files.createSymbolicLink(link.toPath(), outside.toPath())
            }.isSuccess
            if (!linkCreated) {
                Files.deleteIfExists(link.toPath())
                Assume.assumeTrue("Symbolic links are not available on this platform", false)
            }

            val result = StorageUsage.clear(File(root, "cache"), StorageClearTarget.APP_CACHE)

            assertTrue(result.complete)
            assertEquals(0L, result.deletedBytes)
            assertTrue(sentinel.exists())
            assertTrue(outside.isDirectory)
            assertFalse(Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS))
        } finally {
            Files.deleteIfExists(link.toPath())
            root.deleteRecursively()
            outside.deleteRecursively()
        }
    }
}
