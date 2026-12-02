package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

internal fun writeBackupFolder(
    root: Path,
    databaseBytes: ByteArray = "restored database".toByteArray(),
    includeDatabase: Boolean = true,
    tls: Boolean = true,
    tlsKey: Boolean = true,
    tlsCert: Boolean = true,
    blobFiles: Map<String, String> = mapOf("nested/blob-1.bin" to "blob one"),
    avatarFiles: Map<String, String> = mapOf("nested/avatar-1.png" to "avatar one"),
    manifestBlobs: Int = blobFiles.size,
    manifestAvatars: Int = avatarFiles.size,
    manifestTls: Boolean = tls,
    databaseSha256: String = sha256Hex(databaseBytes),
    databaseName: String = "syna.db",
    manifestOverride: String? = null,
): Path {
    Files.createDirectories(root)
    if (includeDatabase) Files.write(root.resolve("syna.db"), databaseBytes)

    if (tls) {
        val tlsDirectory = root.resolve("tls")
        Files.createDirectories(tlsDirectory)
        if (tlsKey) Files.writeString(tlsDirectory.resolve("key.pem"), "restored tls key")
        if (tlsCert) Files.writeString(tlsDirectory.resolve("cert.pem"), "restored tls cert")
    }

    val blobs = root.resolve("blobs")
    Files.createDirectories(blobs)
    blobFiles.forEach { (relative, content) ->
        val target = blobs.resolve(relative)
        target.parent?.let(Files::createDirectories)
        Files.writeString(target, content)
    }

    val avatars = root.resolve("avatars")
    Files.createDirectories(avatars)
    avatarFiles.forEach { (relative, content) ->
        val target = avatars.resolve(relative)
        target.parent?.let(Files::createDirectories)
        Files.writeString(target, content)
    }

    val manifest = manifestOverride ?: """
        {
          "database": "$databaseName",
          "database_sha256": "$databaseSha256",
          "blobs": $manifestBlobs,
          "avatars": $manifestAvatars,
          "tls": $manifestTls,
          "created_at_ms": 1764600000000
        }
    """.trimIndent() + "\n"
    Files.writeString(root.resolve("backup.json"), manifest)
    return root
}

internal fun restoreTestConfig(live: Path): AppConfig = AppConfig(
    databasePath = live.resolve("syna.db").toString(),
    tlsEnabled = true,
    tlsDirectory = live.resolve("tls").toString(),
    blobDirectory = live.resolve("blobs").toString(),
    avatarDirectory = live.resolve("avatars").toString(),
)

internal fun writeLiveData(live: Path) {
    Files.createDirectories(live)
    Files.writeString(live.resolve("syna.db"), "old database")
    val tls = live.resolve("tls")
    Files.createDirectories(tls)
    Files.writeString(tls.resolve("key.pem"), "old tls key")
    Files.writeString(tls.resolve("cert.pem"), "old tls cert")
    val blobs = live.resolve("blobs")
    Files.createDirectories(blobs)
    Files.writeString(blobs.resolve("stale.bin"), "stale blob")
    val avatars = live.resolve("avatars")
    Files.createDirectories(avatars)
    Files.writeString(avatars.resolve("stale.png"), "stale avatar")
}

/** Path -> kind/content/last-modified snapshot for asserting a tree is untouched. */
internal fun snapshotTree(root: Path): Map<String, String> {
    val entries = mutableMapOf<String, String>()
    Files.walk(root).use { paths ->
        paths.sorted().forEach { path ->
            val relative = root.relativize(path).toString()
            val kind = when {
                Files.isDirectory(path) -> "dir"
                Files.isRegularFile(path) -> "file:" + sha256Hex(Files.readAllBytes(path))
                else -> "other"
            }
            entries[relative] = "$kind:${Files.getLastModifiedTime(path)}"
        }
    }
    return entries
}
