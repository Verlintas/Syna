package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ExistingDataDiscoveryTest {
    @Test
    fun missingDatabaseIsNotDetected() {
        val root = Files.createTempDirectory("syna-discovery-empty")
        try {
            assertNull(
                ExistingDataDiscovery.discover(
                    defaultDataDirectory = root,
                    workingDirectory = root.resolve("cwd"),
                    environment = emptyMap(),
                ),
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun existingDatabasePrefillsSiblingDataPaths() {
        val root = Files.createTempDirectory("syna-discovery-found")
        try {
            val database = root.resolve("syna.db")
            database.writeBytes(databaseBytes())
            root.resolve("tls").createDirectories()
            root.resolve("blobs").createDirectories()
            root.resolve("avatars").createDirectories()

            val result = ExistingDataDiscovery.discover(
                defaultDataDirectory = root,
                workingDirectory = root.resolve("cwd"),
                environment = emptyMap(),
            )

            assertNotNull(result)
            val config = result!!.config
            assertEquals(database.toAbsolutePath().normalize().toString(), config.databasePath)
            assertEquals(root.resolve("tls").toString(), config.tlsDirectory)
            assertEquals(root.resolve("blobs").toString(), config.blobDirectory)
            assertEquals(root.resolve("avatars").toString(), config.avatarDirectory)
            assertFalse(config.wizardCompleted)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun explicitEnvironmentPathsWin() {
        val root = Files.createTempDirectory("syna-discovery-env")
        try {
            val database = root.resolve("custom").resolve("syna.db")
            database.parent.createDirectories()
            database.writeBytes(databaseBytes())
            val result = ExistingDataDiscovery.discover(
                defaultDataDirectory = root.resolve("defaults"),
                workingDirectory = root.resolve("cwd"),
                environment = mapOf(
                    "SYNA_DB" to database.toString(),
                    "SYNA_TLS_DIR" to root.resolve("custom-tls").toString(),
                    "SYNA_BLOBS" to root.resolve("custom-blobs").toString(),
                    "SYNA_AVATARS" to root.resolve("custom-avatars").toString(),
                ),
            )
            assertNotNull(result)
            assertEquals(database.toString(), result!!.config.databasePath)
            assertEquals(root.resolve("custom-tls").toString(), result.config.tlsDirectory)
            assertEquals(root.resolve("custom-blobs").toString(), result.config.blobDirectory)
            assertEquals(root.resolve("custom-avatars").toString(), result.config.avatarDirectory)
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
