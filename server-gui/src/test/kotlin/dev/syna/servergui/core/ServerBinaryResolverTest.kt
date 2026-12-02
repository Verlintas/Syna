package dev.syna.servergui.core

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class ServerBinaryResolverTest {
    private val directory = Files.createTempDirectory("syna-gui-resolver-test")
    private val bundledResources = directory.resolve("app-resources")

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `uses configured path before environment, bundled, and repository builds`() {
        val configured = executable("configured-server")
        val environment = executable("environment-server")
        val bundled = executable("app-resources/syna-server")
        val debug = executable("target/debug/syna-server")
        val resolver = ServerBinaryResolver(
            repoRoot = directory,
            getenv = { name -> if (name == "SYNA_SERVER_BIN") environment.toString() else null },
            bundledResourcesDir = bundledResources,
        )

        val resolution = resolver.resolve(configured.toString())

        assertEquals(configured.toString(), resolution.found?.displayPath)
        assertEquals(BinarySource.CONFIGURED, resolution.found?.source)
        assertEquals(
            listOf(
                BinarySource.CONFIGURED,
                BinarySource.ENVIRONMENT,
                BinarySource.BUNDLED,
                BinarySource.DEBUG_BUILD,
                BinarySource.RELEASE_BUILD,
            ),
            resolution.candidates.map { it.source },
        )
        assertEquals(BinaryStatus.FOUND, resolution.candidates[3].status)
        assertEquals(debug.toString(), resolution.candidates[3].displayPath)
        assertEquals(bundled.toString(), resolution.candidates[2].displayPath)
    }

    @Test
    fun `falls through a missing configured path`() {
        val environment = executable("environment-server")
        val resolver = ServerBinaryResolver(
            repoRoot = directory,
            getenv = { name -> if (name == "SYNA_SERVER_BIN") environment.toString() else null },
            bundledResourcesDir = bundledResources,
        )

        val resolution = resolver.resolve("/definitely/not/here/syna-server")

        assertEquals(BinarySource.ENVIRONMENT, resolution.found?.source)
        assertEquals(BinaryStatus.MISSING, resolution.candidates.first().status)
    }

    @Test
    fun `finds the bundled binary in application resources`() {
        val bundled = executable("app-resources/syna-server")
        val resolver = ServerBinaryResolver(
            repoRoot = null,
            getenv = { null },
            bundledResourcesDir = bundledResources,
        )

        val resolution = resolver.resolve(null)

        assertEquals(BinarySource.BUNDLED, resolution.found?.source)
        assertEquals(bundled.toString(), resolution.found?.displayPath)
        assertEquals(BinaryStatus.FOUND, resolution.candidates.first().status)
    }

    @Test
    fun `discovers bundled resources from the Compose system property`() {
        val key = "compose.application.resources.dir"
        val previous = System.getProperty(key)
        Files.createDirectories(bundledResources)
        try {
            System.setProperty(key, bundledResources.toString())

            assertEquals(
                bundledResources.toAbsolutePath().normalize(),
                ServerBinaryResolver.discoverBundledResourcesDirectory(),
            )
        } finally {
            if (previous == null) {
                System.clearProperty(key)
            } else {
                System.setProperty(key, previous)
            }
        }
    }

    @Test
    fun `reports missing when no source contains a binary`() {
        val resolver = ServerBinaryResolver(
            repoRoot = directory,
            getenv = { null },
            bundledResourcesDir = bundledResources,
        )

        val resolution = resolver.resolve(null)

        assertNull(resolution.found)
        assertEquals(
            listOf(BinaryStatus.MISSING, BinaryStatus.MISSING, BinaryStatus.MISSING),
            resolution.candidates.map { it.status },
        )
    }

    @Test
    fun `reports a non-executable candidate`() {
        assumeFalse("POSIX executable permission test", PlatformPaths.isWindows)
        val path = directory.resolve("not-executable")
        Files.writeString(path, "not a program")
        path.toFile().setExecutable(false)

        val resolver = ServerBinaryResolver(
            repoRoot = directory,
            getenv = { null },
            bundledResourcesDir = bundledResources,
        )
        val resolution = resolver.resolve(path.toString())

        assertNull(resolution.found)
        assertEquals(BinaryStatus.NOT_EXECUTABLE, resolution.candidates.first().status)
    }

    @Test
    fun `reports a missing bundled candidate without a repository`() {
        val resolver = ServerBinaryResolver(
            repoRoot = null,
            getenv = { null },
            bundledResourcesDir = bundledResources,
        )

        val resolution = resolver.resolve(null)

        assertNull(resolution.found)
        assertTrue(resolution.candidates.first().source == BinarySource.BUNDLED)
        assertEquals(BinaryStatus.MISSING, resolution.candidates.first().status)
    }

    private fun executable(relative: String): java.nio.file.Path {
        val path = directory.resolve(relative)
        Files.createDirectories(path.parent)
        Files.writeString(path, "#!/bin/sh\nexit 0\n")
        path.toFile().setExecutable(true)
        return path
    }
}
