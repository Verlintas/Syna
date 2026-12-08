package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DataRootLayoutTest {
    @Test
    fun `root edit derives all four paths in the same draft`() {
        val root = Files.createTempDirectory("syna-root-draft")
        try {
            val config = AppConfig().withStorageRoot(root.toString())
            val layout = DataRootLayout.forRoot(root)
            assertEquals(root.toAbsolutePath().normalize().toString(), config.storageRoot)
            assertEquals(layout.database.toString(), config.databasePath)
            assertEquals(layout.tlsDirectory.toString(), config.tlsDirectory)
            assertEquals(layout.blobDirectory.toString(), config.blobDirectory)
            assertEquals(layout.avatarDirectory.toString(), config.avatarDirectory)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `normalized config makes a raw root absolute and consistent`() {
        val root = Files.createTempDirectory("syna-root-normalize")
        try {
            val config = AppConfig(
                storageRoot = root.toString(),
                databasePath = "/stale/syna.db",
                tlsDirectory = "/stale/tls",
                blobDirectory = "/stale/blobs",
                avatarDirectory = "/stale/avatars",
            ).normalized()
            val layout = DataRootLayout.forRoot(root)
            assertEquals(root.toAbsolutePath().normalize().toString(), config.storageRoot)
            assertEquals(layout.database.toString(), config.databasePath)
            assertTrue(DataRootLayout.matches(config, layout))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `empty root keeps legacy per-component paths`() {
        val config = AppConfig(
            databasePath = "/legacy/syna.db",
            tlsDirectory = "/legacy/tls",
            blobDirectory = "/legacy/blobs",
            avatarDirectory = "/legacy/avatars",
        ).normalized()
        assertEquals("", config.storageRoot)
        assertEquals("/legacy/syna.db", config.databasePath)
        assertEquals("/legacy/tls", config.tlsDirectory)
        assertEquals("/legacy/blobs", config.blobDirectory)
        assertEquals("/legacy/avatars", config.avatarDirectory)
    }

    @Test
    fun `root is preserved by editable merge and dirty comparison`() {
        val original = AppConfig()
        val candidate = original.withStorageRoot("/srv/syna")
        val merged = original.withEditableFrom(candidate)
        assertEquals(candidate.storageRoot, merged.storageRoot)
        assertTrue(candidate.editableEquals(merged))
        assertFalse(original.editableEquals(merged))
    }

    @Test
    fun `a data root that is a file is rejected`() {
        val file = Files.createTempFile("syna-root-file", ".txt")
        try {
            val config = AppConfig(storageRoot = file.toString())
            val message = assertNotNull(config.validate())
            assertTrue(message.contains("data root", ignoreCase = true), message)
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
