package dev.syna.servergui.core

import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.Base64

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

/** A minimal file with the 100-byte SQLite header followed by test text. */
internal fun testDatabaseBytes(content: String = "restored database"): ByteArray {
    val header = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(84)
    return header + content.toByteArray(Charsets.UTF_8)
}

internal fun readTestDatabaseContent(path: Path): String =
    Files.readAllBytes(path).drop(100).toByteArray().toString(Charsets.UTF_8)

/**
 * Runtime-generated test-only PKCS#8 RSA key. Keeping no private-key literal
 * in the repository avoids secret-scanning noise while still exercising the
 * PEM parser and byte-for-byte restore comparisons within one test JVM.
 */
internal val TEST_TLS_KEY: String = generateTestTlsPrivateKeyPem()

private fun generateTestTlsPrivateKeyPem(): String {
    val generator = KeyPairGenerator.getInstance("RSA")
    generator.initialize(2048)
    val encoded = generator.generateKeyPair().private.encoded
    val body = Base64.getMimeEncoder(64, "\n".toByteArray(Charsets.US_ASCII))
        .encodeToString(encoded)
    return buildString {
        appendLine("-----BEGIN PRIVATE KEY-----")
        appendLine(body)
        appendLine("-----END PRIVATE KEY-----")
    }
}

internal const val TEST_TLS_CERT = """-----BEGIN CERTIFICATE-----
MIIC6jCCAdKgAwIBAgIUTxvGq1PHggkWns4LFEr+SYjje8UwDQYJKoZIhvcNAQEL
BQAwFDESMBAGA1UEAwwJc3luYS10ZXN0MCAXDTI2MTIwNDA2MTgwMFoYDzIxMjYx
MTEwMDYxODAwWjAUMRIwEAYDVQQDDAlzeW5hLXRlc3QwggEiMA0GCSqGSIb3DQEB
AQUAA4IBDwAwggEKAoIBAQDicR36Uj0cSlXh7qp+Smh5tB3/gwdpNGPj046ARPrZ
0oMEgEtpTjehL+GoWP80VF51AiabZhLFEZN9jCIFgJ8A5kN6PYRQOpS+vMa3XxWB
lYQ5jWHo4lMaDiGG91mTG46DU4sdw0P98vkRwhbmCGL4wSnUPmMXgSC0z5AzTBuU
UO8tXATdiwTUYQz6MLk1FHIa8DveTK/z7b82F0nCDpXMngt5Xgy6PKEliJ2JXqvE
MT/RqKQfVb0VkWhIVQ+xjHzUqB2XcjxATVRmM5vvoHbQEfJf446eb7E8jYHZPQUo
dI/daWYYAAILfU5lsfFsKxIvzVf16qiqFK9QiWaGkTHtAgMBAAGjMjAwMB0GA1Ud
DgQWBBQ3C7U9wIAboPfWViikMGASqTX9vjAPBgNVHRMBAf8EBTADAQH/MA0GCSqG
SIb3DQEBCwUAA4IBAQCt4n8kmvm+MxcOF8MA7rtnm4X531vjAoHnJcwC3dWI8I5P
sZrUduDtrAQ4tJx1Hh2fBT0SysM+y2vceiOL1ul4M/AczDKo+39SYWuIwRZpDco8
N+pMV9FsgVbAl1xqrrfdGAZkM26T1vdQSrG+t8ULerC+zz57rur86TbkBeRqTEvm
c/4QHh+tobCQc+hFNN4CrG0UZnr28qUfnvloNlAqO1vjX8eoCVF2ayzmtMfuiIbs
Bf2Rb7V7d098zDaGDqYQA+JIgoh6SOCij2BC5MHn6tYLYT+imX15epQjdRdFyixk
OJpwDaIQi3pcyqotBy3dosuURoiZ853bpOrhEfi/
-----END CERTIFICATE-----
"""

internal fun writeBackupFolder(
    root: Path,
    databaseBytes: ByteArray = testDatabaseBytes(),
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
    kind: String? = null,
): Path {
    Files.createDirectories(root)
    if (includeDatabase) Files.write(root.resolve("syna.db"), databaseBytes)

    if (tls) {
        val tlsDirectory = root.resolve("tls")
        Files.createDirectories(tlsDirectory)
        if (tlsKey) Files.writeString(tlsDirectory.resolve("key.pem"), TEST_TLS_KEY)
        if (tlsCert) Files.writeString(tlsDirectory.resolve("cert.pem"), TEST_TLS_CERT)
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

    val treeLabels = buildList {
        if (tls) add("tls")
        add("blobs")
        add("avatars")
    }
    val treeHashes = treeLabels.joinToString(",\n") { label ->
        val directory = root.resolve(label)
        val hash = BackupInspector.treeSha256(directory)
        "          \"$label\": \"$hash\""
    }
    val kindField = kind?.let { "\n          \"kind\": \"$it\"," } ?: ""
    val manifest = manifestOverride ?: """
        {
          "database": "$databaseName",
          "database_sha256": "$databaseSha256",$kindField
          "blobs": $manifestBlobs,
          "avatars": $manifestAvatars,
          "tls": $manifestTls,
          "created_at_ms": 1764600000000,
          "tree_sha256": {
$treeHashes
          }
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
    Files.writeString(tls.resolve("key.pem"), TEST_TLS_KEY)
    Files.writeString(tls.resolve("cert.pem"), TEST_TLS_CERT)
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
