import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.1.21"
    kotlin("plugin.serialization") version "2.1.21"
    id("org.jetbrains.compose") version "1.8.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
}

group = "dev.syna"

// server/version.properties is the release version source for the Server GUI.
// It is independent of the Android client so a client-only release never
// rebuilds the relay packages. A server release tag is server-v<versionName>.
val synaVersionPropertiesFile = file("../server/version.properties")
require(synaVersionPropertiesFile.isFile) {
    "Missing ${synaVersionPropertiesFile.absolutePath}; it is the server release version source."
}
val synaVersionProperties = Properties().apply {
    synaVersionPropertiesFile.inputStream().use { load(it) }
}
val synaVersionName = synaVersionProperties.getProperty("syna.server.versionName")?.trim().orEmpty()
require(synaVersionName.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+([-.][0-9A-Za-z0-9.-]+)?"""))) {
    "syna.server.versionName in server/version.properties is not a release version: '$synaVersionName'"
}
val synaVersionCode = synaVersionProperties.getProperty("syna.server.versionCode")?.trim()?.toIntOrNull()
require(synaVersionCode != null && synaVersionCode > 0) {
    "syna.server.versionCode in server/version.properties must be a positive integer."
}
val synaPackageVersion = synaVersionName.substringBefore('-')
version = synaVersionName

/**
 * Stages the release relay binary in a generated directory that Compose Desktop
 * copies into the packaged app resources. Nothing is written into src/.
 */
abstract class StageBundledServerBinary : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceFiles: ConfigurableFileCollection

    /** Only used to produce a useful error; the resolved file comes from [sourceFiles]. */
    @get:Input
    @get:Optional
    abstract val configuredSource: Property<String>

    @get:Input
    abstract val binaryName: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun stage() {
        val source = sourceFiles.files.firstOrNull()?.takeIf { it.isFile }
        if (source == null) {
            val configured = configuredSource.orNull?.takeIf { it.isNotBlank() }
            val detail = if (configured == null) {
                "target/release/${binaryName.get()} is missing from the repository root"
            } else {
                "SYNA_SERVER_BINARY='$configured' does not point to a file"
            }
            throw GradleException(
                "Cannot bundle syna-server into the desktop package: $detail. " +
                    "Build it with 'cargo build --release -p syna-server' from the repository root, " +
                    "or set SYNA_SERVER_BINARY to an existing release binary. " +
                    "This is only required for native packaging; 'build' and 'test' work without it.",
            )
        }
        if (source.length() == 0L) {
            throw GradleException("Cannot bundle syna-server: ${source.absolutePath} is empty.")
        }

        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        // Compose reads app resources from common/, <os>/, and <os>-<arch>/.
        val destination = output.resolve("common").resolve(binaryName.get())
        destination.parentFile.mkdirs()
        source.copyTo(destination, overwrite = true)

        if (!binaryName.get().endsWith(".exe", ignoreCase = true)) {
            if (!destination.setExecutable(true, false)) {
                throw GradleException(
                    "Cannot make the bundled server executable: ${destination.absolutePath}. " +
                        "Check the filesystem permissions.",
                )
            }
        }

        logger.lifecycle("Bundled syna-server: ${source.absolutePath} -> ${destination.absolutePath}")
    }
}

/**
 * Smoke-checks the packaged app image for the GUI jar, the bundled relay binary,
 * the runtime modules it needs, and the absence of user data or secrets.
 */
abstract class VerifyReleaseArtifacts : DefaultTask() {
    @get:Input
    abstract val packageName: Property<String>

    @get:Input
    abstract val serverBinaryName: Property<String>

    @get:Input
    abstract val guiMainClassEntry: Property<String>

    @get:Input
    abstract val requiredRuntimeModules: ListProperty<String>

    @get:Internal
    abstract val appImageRoot: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val root = appImageRoot.get().asFile
        val image = sequenceOf(
            root.resolve("${packageName.get()}.app"),
            root.resolve(packageName.get()),
        ).firstOrNull { it.isDirectory }
            ?: throw GradleException(
                "Packaged release app image was not found under ${root.absolutePath}. " +
                    "Run './gradlew createReleaseDistributable' or " +
                    "'./gradlew packageReleaseDistributionForCurrentOS' first.",
            )

        val guiJar = image.walkTopDown()
            .filter { it.isFile && it.extension == "jar" }
            .firstOrNull { jar ->
                runCatching {
                    ZipFile(jar).use { zip -> zip.getEntry(guiMainClassEntry.get()) != null }
                }.getOrDefault(false)
            }
            ?: throw GradleException(
                "No GUI jar containing ${guiMainClassEntry.get()} was found in ${image.absolutePath}.",
            )

        val resourcesDir = listOf(
            File(image, "Contents/app/resources"),
            File(image, "lib/app/resources"),
            File(image, "app/resources"),
        ).firstOrNull { it.isDirectory }
            ?: throw GradleException(
                "The app image has no app resources directory (Contents/app/resources or lib/app/resources). " +
                    "The bundled server would not be resolvable.",
            )

        val bundledServer = resourcesDir.resolve(serverBinaryName.get())
        if (!bundledServer.isFile) {
            throw GradleException(
                "The bundled server was not found at ${bundledServer.absolutePath}. " +
                    "Run './gradlew prepareBundledServerBinary' with target/release/" +
                    "${serverBinaryName.get()} or SYNA_SERVER_BINARY set.",
            )
        }
        if (!serverBinaryName.get().endsWith(".exe", ignoreCase = true) && !bundledServer.canExecute()) {
            throw GradleException(
                "The bundled server is not executable: ${bundledServer.absolutePath}. " +
                    "Unix packages must preserve the executable bit.",
            )
        }

        val releaseFile = image.walkTopDown().firstOrNull { file ->
            file.isFile && file.name == "release" &&
                file.path.contains("${File.separator}runtime${File.separator}")
        } ?: throw GradleException(
            "The packaged runtime 'release' file was not found in ${image.absolutePath}.",
        )

        val moduleLine = releaseFile.useLines { lines ->
            lines.firstOrNull { it.startsWith("MODULES=") }
        } ?: throw GradleException(
            "The packaged runtime has no MODULES entry: ${releaseFile.absolutePath}.",
        )
        val installedModules = moduleLine.substringAfter('=')
            .trim()
            .trim('"')
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .toSet()
        val missingModules = requiredRuntimeModules.get().filterNot { it in installedModules }

        if (missingModules.isNotEmpty()) {
            throw GradleException(
                "The packaged runtime is missing required modules: ${missingModules.joinToString(", ")}. " +
                    "Add them to nativeDistributions.modules in build.gradle.kts.",
            )
        }

        val forbiddenExtensions = setOf(
            "db",
            "sqlite",
            "sqlite3",
            "db-wal",
            "db-shm",
            "db-journal",
            "jks",
            "keystore",
            "p12",
            "pfx",
            "pem",
            "key",
            "token",
            "env",
        )
        val forbiddenNames = setOf(
            "syna.db",
            "syna.db-wal",
            "syna.db-shm",
            "server-gui.json",
            "admin.token",
            "key.pem",
            "backup.json",
            "mapping.txt",
            "configuration.txt",
            "seeds.txt",
            "usage.txt",
        )
        val forbiddenFiles = image.walkTopDown()
            .filter { it.isFile }
            .filter { file ->
                val lowerName = file.name.lowercase(Locale.ROOT)
                lowerName in forbiddenNames ||
                    file.extension.lowercase(Locale.ROOT) in forbiddenExtensions
            }
            .map { it.relativeTo(image).invariantSeparatorsPath }
            .toList()
        if (forbiddenFiles.isNotEmpty()) {
            throw GradleException(
                "The packaged app contains user data, secret, or debug files: " +
                    "${forbiddenFiles.joinToString(", ")}. " +
                    "Packages must not embed databases, TLS keys, config, tokens, or R8 mapping files.",
            )
        }

        val bundledServerSha256 = MessageDigest.getInstance("SHA-256")
            .digest(bundledServer.readBytes())
            .joinToString("") { "%02x".format(it) }

        val report = buildString {
            appendLine("Syna Server release artifact verification")
            appendLine("App image: ${image.absolutePath}")
            appendLine("GUI jar: ${guiJar.relativeTo(image).invariantSeparatorsPath}")
            appendLine("Bundled server: ${bundledServer.relativeTo(image).invariantSeparatorsPath}")
            appendLine("Bundled server SHA-256: $bundledServerSha256")
            appendLine("Bundled server executable: yes")
            appendLine("Runtime modules (${installedModules.size}): ${installedModules.sorted().joinToString(" ")}")
            appendLine("Required modules present: ${requiredRuntimeModules.get().joinToString(", ")}")
            appendLine("User data, secret, or debug files: none")
        }
        reportFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText(report)
        }
        logger.lifecycle(report.trimEnd())
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

val hostOs = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
val isWindowsHost = hostOs.contains("win")
val isMacHost = hostOs.contains("mac")
val isLinuxHost = hostOs.contains("linux")

val hostTargetFormat = when {
    isMacHost -> TargetFormat.Dmg
    isWindowsHost -> TargetFormat.Msi
    else -> TargetFormat.Deb
}

// jpackage requires MAJOR > 0 for macOS app and DMG versions. The project is on
// 0.x, so map 0.MINOR.PATCH to (MAJOR+1).MINOR.PATCH: 0.1.2 -> 1.1.2,
// 1.0.0 -> 2.0.0. This is monotonic across the 0.x -> 1.x transition, unlike
// mapping every 0.x release to 1.0.0. dmgPackageBuildVersion uses versionCode
// so rebuilds and prereleases still increase.
val macPackageVersion = run {
    val parts = synaPackageVersion.split('.')
    val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
    val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
    val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
    "${major + 1}.$minor.$patch"
}

// java.base/java.desktop/java.logging/jdk.crypto.ec come from Compose defaults.
// java.instrument, java.net.http, and jdk.unsupported are what
// `./gradlew suggestRuntimeModules` reported for this dependency set.
val runtimeModules = listOf(
    "java.base",
    "java.desktop",
    "java.logging",
    "jdk.crypto.ec",
    "java.instrument",
    "java.net.http",
    "jdk.unsupported",
)

val bundledServerBinaryName = if (isWindowsHost) "syna-server.exe" else "syna-server"
val bundledServerResourcesDir = layout.buildDirectory.dir("generated/bundled-app-resources")
// Compose writes both build types: createDistributable uses main/, while
// createReleaseDistributable (and every packageRelease* task) uses main-release/.
val debugAppImageRoot = layout.buildDirectory.dir("compose/binaries/main/app")
val releaseAppImageRoot = layout.buildDirectory.dir("compose/binaries/main-release/app")
val releaseDebRoot = layout.buildDirectory.dir("compose/binaries/main-release/deb")
val packagedAppImageRoots = listOf(debugAppImageRoot, releaseAppImageRoot)
val repositoryRoot = layout.projectDirectory.dir("..")
val defaultServerBinary = repositoryRoot.file("target/release/$bundledServerBinaryName")
val configuredServerBinary = providers.environmentVariable("SYNA_SERVER_BINARY")
val serverBinarySource = layout.file(
    configuredServerBinary
        .map { raw ->
            val candidate = File(raw)
            if (candidate.isAbsolute) candidate else repositoryRoot.dir(raw).asFile
        }
        .orElse(providers.provider { defaultServerBinary.asFile }),
)

/** Locates the .app bundle (macOS) or app-image directory (Linux/Windows) under an app image root. */
fun findPackagedAppImage(appImageRoot: File): File? = sequenceOf(
    appImageRoot.resolve("Syna Server.app"),
    appImageRoot.resolve("Syna Server"),
).firstOrNull { it.isDirectory }

/**
 * Locates the packaged app image under [appImageRoot] and restores the
 * executable bit on its bundled relay binary.
 *
 * jpackage drops Unix file modes when it builds the app image, so every image
 * must be fixed after the matching create*Distributable task and before a
 * package* task feeds the image to jpackage. Resources live under
 * Contents/app/resources on macOS, lib/app/resources on Linux, and
 * app/resources on Windows; Windows ships syna-server.exe and needs no chmod.
 */
fun fixBundledServerExecutable(appImageRoot: File, binaryName: String): File {
    val image = findPackagedAppImage(appImageRoot)
        ?: throw GradleException(
            "Packaged app image was not found under ${appImageRoot.absolutePath}; " +
                "run the matching createDistributable/createReleaseDistributable task first.",
        )
    val resourcesDir = listOf(
        File(image, "Contents/app/resources"),
        File(image, "lib/app/resources"),
        File(image, "app/resources"),
    ).firstOrNull { it.isDirectory }
        ?: throw GradleException(
            "The packaged app has no app resources directory: ${image.absolutePath}.",
        )

    val binary = resourcesDir.resolve(binaryName)
    if (!binary.isFile) {
        throw GradleException("The packaged app has no bundled server at ${binary.absolutePath}.")
    }
    if (!binaryName.endsWith(".exe", ignoreCase = true) &&
        !binary.canExecute() && !binary.setExecutable(true, false)
    ) {
        throw GradleException(
            "Could not make the packaged bundled server executable: ${binary.absolutePath}.",
        )
    }
    return binary
}

/** Returns the first executable named [name] on PATH, or null when it is not installed. */
fun findExecutableOnPath(name: String): File? = System.getenv("PATH")
    .orEmpty()
    .split(File.pathSeparator)
    .asSequence()
    .filter { it.isNotBlank() }
    .map { File(it, name) }
    .firstOrNull { it.isFile && it.canExecute() }

/** Runs dpkg-deb, failing with the command output when it exits non-zero. */
fun runDpkgDeb(dpkgDeb: File, vararg arguments: String) {
    val command = listOf(dpkgDeb.absolutePath) + arguments
    val process = try {
        ProcessBuilder(command).redirectErrorStream(true).start()
    } catch (error: IOException) {
        throw GradleException(
            "Could not run '${command.joinToString(" ")}': ${error.message}",
            error,
        )
    }
    val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
    val exitCode = process.waitFor()
    if (exitCode != 0) {
        throw GradleException(
            "Command failed with exit code $exitCode: ${command.joinToString(" ")}" +
                if (output.isEmpty()) "" else "\n$output",
        )
    }
}

/**
 * Restores the executable bit on the bundled relay inside a finished DEB.
 *
 * jpackage drops Unix file modes when it copies app resources into the package
 * payload: the relay is executable in the app image after
 * [fixBundledServerExecutable], but the DEB stores it as a non-executable file.
 * The installer is already archived at this point, so the app-image fix cannot
 * repair it; the final .deb has to be unpacked, chmodded, and rebuilt.
 *
 * The DEBIAN control directory from `dpkg-deb -R` is reused as-is, preserving
 * the package name, version, scripts, and other control metadata. The rebuilt
 * archive is written to a temporary file and moved over the original so a
 * failed rebuild never leaves a truncated installer behind.
 */
fun repackDebWithExecutableRelay(deb: File, binaryName: String) {
    val dpkgDeb = findExecutableOnPath("dpkg-deb")
        ?: throw GradleException(
            "dpkg-deb was not found on PATH. It is required to restore the executable " +
                "bit on $binaryName inside ${deb.name}; install dpkg (or dpkg-dev).",
        )

    val tempRoot = Files.createTempDirectory(deb.parentFile.toPath(), ".deb-repack-").toFile()
    val extractedRoot = File(tempRoot, "root")
    val rebuiltDeb = File(tempRoot, "${deb.name}.tmp")
    try {
        runDpkgDeb(dpkgDeb, "-R", deb.absolutePath, extractedRoot.absolutePath)

        val expectedRelay = File(
            extractedRoot,
            "opt/syna-server-gui/lib/app/resources/$binaryName",
        )
        val relay = expectedRelay.takeIf { it.isFile }
            ?: extractedRoot.walkTopDown()
                .filter { it.isFile && it.name == binaryName }
                .firstOrNull { file ->
                    file.parentFile?.name == "resources" &&
                        file.parentFile?.parentFile?.name == "app"
                }
            ?: throw GradleException(
                "The extracted DEB ${deb.name} has no app/resources/$binaryName payload, " +
                    "so its executable bit cannot be restored. Expected $expectedRelay or " +
                    "any */app/resources/$binaryName under ${extractedRoot.absolutePath}.",
            )

        val executablePermissions = PosixFilePermissions.fromString("rwxr-xr-x")
        Files.setPosixFilePermissions(relay.toPath(), executablePermissions)
        if (Files.getPosixFilePermissions(relay.toPath()) != executablePermissions) {
            throw GradleException(
                "Could not set mode 0755 on the bundled server: ${relay.absolutePath}.",
            )
        }

        // --root-owner-group keeps the conventional root:root ownership in the
        // rebuilt data archive even though this build runs as an ordinary user.
        runDpkgDeb(
            dpkgDeb,
            "--root-owner-group",
            "-b",
            extractedRoot.absolutePath,
            rebuiltDeb.absolutePath,
        )

        try {
            Files.move(
                rebuiltDeb.toPath(),
                deb.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (notAtomic: AtomicMoveNotSupportedException) {
            Files.move(
                rebuiltDeb.toPath(),
                deb.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    } finally {
        tempRoot.deleteRecursively()
    }
}

val prepareBundledServerBinary = tasks.register<StageBundledServerBinary>("prepareBundledServerBinary") {
    group = "distribution"
    description = "Stages target/release/syna-server (or SYNA_SERVER_BINARY) in the app resources."
    sourceFiles.from(serverBinarySource)
    configuredSource.set(configuredServerBinary)
    binaryName.set(bundledServerBinaryName)
    outputDirectory.set(bundledServerResourcesDir)
}

// jpackage copies --app-content without preserving Unix modes. Restore the
// executable bit on every app image produced in this build: the debug image
// under main/app and the release image under main-release/app. A standalone
// packaging run normally has only one of them, so absent roots are skipped.
val ensureBundledServerExecutable = tasks.register("ensureBundledServerExecutable") {
    group = "distribution"
    description = "Ensures the bundled syna-server is executable in packaged app images."
    // The task is shared by debug and release packaging, so order it after
    // whichever create task generated the image consumed by the graph.
    mustRunAfter("createDistributable", "createReleaseDistributable")
    onlyIf { !isWindowsHost }
    doLast {
        val imageRoots = packagedAppImageRoots.map { it.get().asFile }
            .filter { findPackagedAppImage(it) != null }
        if (imageRoots.isEmpty()) {
            throw GradleException(
                "No packaged app image was found under " +
                    packagedAppImageRoots.joinToString { it.get().asFile.absolutePath } +
                    "; cannot fix the bundled server permissions.",
            )
        }

        imageRoots.forEach { root ->
            val binary = fixBundledServerExecutable(root, bundledServerBinaryName)
            logger.lifecycle("Bundled server executable: ${binary.absolutePath}")
        }
    }
}

val verifyReleaseArtifacts = tasks.register<VerifyReleaseArtifacts>("verifyReleaseArtifacts") {
    group = "verification"
    description = "Verifies the packaged release GUI jar, bundled syna-server, runtime modules, and absence of secrets."
    dependsOn("createReleaseDistributable", ensureBundledServerExecutable)
    packageName.set("Syna Server")
    serverBinaryName.set(bundledServerBinaryName)
    guiMainClassEntry.set("dev/syna/servergui/MainKt.class")
    requiredRuntimeModules.set(runtimeModules)
    appImageRoot.set(releaseAppImageRoot)
    reportFile.set(layout.buildDirectory.file("reports/server-gui/release-artifacts.txt"))
    // A smoke check should inspect the image every time it is requested.
    outputs.upToDateWhen { false }
}

tasks.matching { it.name in setOf("createDistributable", "createReleaseDistributable") }.configureEach {
    // Keep a standalone app-image task launchable even though jpackage dropped
    // the mode on the app-content copy.
    finalizedBy(ensureBundledServerExecutable)
}

// `run` also depends on prepareAppResources, so staging is deliberately not a
// dependency there: development runs must keep working without a release binary.
tasks.matching { it.name == "prepareAppResources" }.configureEach {
    mustRunAfter(prepareBundledServerBinary)
}

// The binary is only needed for app images and installers, never for plain
// build/test/run. Both Compose build types are covered: debug (main/) and
// release (main-release/), including every packageRelease* and runRelease* task.
val appImageTaskNames = setOf(
    "createDistributable",
    "createReleaseDistributable",
)
val installerTaskNames = setOf(
    "packageDistributionForCurrentOS",
    "packageReleaseDistributionForCurrentOS",
    "packageDmg",
    "packageReleaseDmg",
    "packageMsi",
    "packageReleaseMsi",
    "packageDeb",
    "packageReleaseDeb",
)
val packagedAppTaskNames = appImageTaskNames + installerTaskNames + setOf(
    "runDistributable",
    "runReleaseDistributable",
)

// A finalizer of create*Distributable is not guaranteed to run before tasks
// that depend on the finalized task, so packageReleaseDeb could capture the
// app image before the relay's executable bit was restored. Every package task
// waits for its create*Distributable dependency, so repairing the image in
// doFirst guarantees jpackage sees an executable relay. The finalizer task
// below still covers standalone app-image and run tasks.
tasks.matching { it.name in installerTaskNames }.configureEach {
    val appImageRoot = if (name.startsWith("packageRelease")) {
        releaseAppImageRoot
    } else {
        debugAppImageRoot
    }
    doFirst {
        val binary = fixBundledServerExecutable(appImageRoot.get().asFile, bundledServerBinaryName)
        logger.lifecycle("Bundled server ready for packaging: ${binary.absolutePath}")
    }
}

// Fixing the app image is not enough on Linux: jpackage archives the app
// resources into the DEB without Unix modes, so the relay is executable before
// jpackage runs but non-executable inside the finished package. The installer
// is already built at that point, so repack the final .deb after jpackage's own
// actions. doLast is part of packageReleaseDeb itself, which guarantees it runs
// before the task completes and therefore before verifyReleaseArtifacts and the
// release workflow's verify-installer.sh step. Non-Linux hosts never register
// the repack (and do not build this task at all).
tasks.matching { it.name == "packageReleaseDeb" }.configureEach {
    if (isLinuxHost) {
        doLast {
            val debDirectory = releaseDebRoot.get().asFile
            val producedDebs = debDirectory.listFiles { file ->
                file.isFile && file.extension.equals("deb", ignoreCase = true)
            }.orEmpty()
            if (producedDebs.isEmpty()) {
                throw GradleException(
                    "packageReleaseDeb did not produce a .deb under " +
                        "${debDirectory.absolutePath}; cannot restore the bundled " +
                        "server's executable bit.",
                )
            }
            producedDebs.sortedBy { it.name }.forEach { deb ->
                logger.lifecycle(
                    "Repacking ${deb.name} to restore the bundled server executable bit.",
                )
                repackDebWithExecutableRelay(deb, bundledServerBinaryName)
                logger.lifecycle("Linux DEB repacked: ${deb.absolutePath}")
            }
        }
    }
}

tasks.matching { it.name in packagedAppTaskNames }.configureEach {
    dependsOn(prepareBundledServerBinary)
    // createDistributable's appResourcesDir is @Internal in Compose 1.8.2, so
    // declare the staged binary here to avoid reusing an app image with an old
    // relay after a rebuild.
    inputs.dir(bundledServerResourcesDir)
        .withPropertyName("bundledServerResources")
        .optional()

    if (name !in appImageTaskNames) {
        dependsOn(ensureBundledServerExecutable)
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(kotlin("test-junit"))
}

tasks.test {
    maxParallelForks = 1
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

compose.desktop {
    application {
        mainClass = "dev.syna.servergui.MainKt"

        nativeDistributions {
            // Only the host format is configured; cross-platform packaging needs
            // the target OS toolchain and is intentionally not attempted here.
            targetFormats(hostTargetFormat)
            packageName = "Syna Server"
            // jpackage rejects app-version 0.x on macOS; the other hosts keep
            // the numeric project version exactly.
            packageVersion = if (isMacHost) macPackageVersion else synaPackageVersion
            vendor = "Syna"
            description = "Desktop control panel for the Syna self-hosted relay."
            copyright = "Copyright © 2026 Syna contributors"
            appResourcesRootDir.set(bundledServerResourcesDir)
            modules(*runtimeModules.toTypedArray())

            macOS {
                bundleID = "dev.syna.server"
                minimumSystemVersion = "12.0"
                iconFile.set(project.file("icons/syna.icns"))
                dmgPackageVersion = macPackageVersion
                dmgPackageBuildVersion = synaVersionCode.toString()
            }
            windows {
                iconFile.set(project.file("icons/syna.ico"))
                perUserInstall = true
                shortcut = true
                menu = true
                menuGroup = "Syna"
            }
            linux {
                packageName = "syna-server-gui"
                iconFile.set(project.file("icons/syna.png"))
                appCategory = "Utility"
                debMaintainer = "Syna contributors"
                shortcut = true
            }
        }
    }
}
