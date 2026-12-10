package com.syna.app.security

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentCachePolicyTest {
    @Test
    fun openCopiesGoStaleAfterTheBound() {
        val now = 10 * AttachmentCachePolicy.OPEN_CACHE_MAX_AGE_MS
        assertFalse(
            AttachmentCachePolicy.isStaleOpenCopy(
                modifiedMs = now - AttachmentCachePolicy.OPEN_CACHE_MAX_AGE_MS,
                nowMs = now,
            ),
        )
        assertTrue(
            AttachmentCachePolicy.isStaleOpenCopy(
                modifiedMs = now - AttachmentCachePolicy.OPEN_CACHE_MAX_AGE_MS - 1,
                nowMs = now,
            ),
        )
    }

    @Test
    fun plaintextLifetimeIsBoundedToOneHour() {
        assertEquals(60L * 60 * 1000, AttachmentCachePolicy.OPEN_CACHE_MAX_AGE_MS)
    }

    @Test
    fun eraseRemovesTheFileAndItsContent() {
        val root = kotlin.io.path.createTempDirectory("syna-erase").toFile()
        try {
            val file = File(root, "plaintext").apply { writeBytes(ByteArray(4096) { 0x41 }) }
            assertTrue(AttachmentCachePolicy.erase(file))
            assertFalse(file.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun eraseDirectoryRemovesEveryRegularFile() {
        val root = kotlin.io.path.createTempDirectory("syna-erase-dir").toFile()
        try {
            File(root, "one").writeText("secret")
            File(root, "two").writeBytes(ByteArray(32))
            assertEquals(2, AttachmentCachePolicy.eraseDirectory(root))
            assertEquals(0, root.listFiles()?.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun partialAndOpenCopyNamesAreClassified() {
        assertTrue(AttachmentCachePolicy.isOpenCopyName("abc123"))
        assertFalse(AttachmentCachePolicy.isOpenCopyName("abc123.tmp"))
        assertFalse(AttachmentCachePolicy.isOpenCopyName(""))
        assertTrue(AttachmentCachePolicy.isDownloadPartialName("abc123.ct"))
        assertFalse(AttachmentCachePolicy.isDownloadPartialName("abc123"))
    }

    @Test
    fun worldReadableDetectionFollowsPosixMode() {
        val root = kotlin.io.path.createTempDirectory("syna-perms").toFile()
        try {
            val file = File(root, "private").apply { writeText("x") }
            val path = file.toPath()
            java.nio.file.Files.setPosixFilePermissions(
                path,
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"),
            )
            assertFalse(AttachmentCachePolicy.isWorldAccessible(file))
            java.nio.file.Files.setPosixFilePermissions(
                path,
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"),
            )
            assertTrue(AttachmentCachePolicy.isWorldAccessible(file))
        } finally {
            root.deleteRecursively()
        }
    }
}
