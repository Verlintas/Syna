import com.android.build.api.artifact.SingleArtifact
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// ---------------------------------------------------------------------------
// Release identity and versioning
//
// These values are the single source of truth for the release build. Change
// them together in android/gradle.properties; never hardcode a different
// version in CI or a release script. See docs/release.md.
// ---------------------------------------------------------------------------

val synaApplicationId = "com.syna.app"
val synaMinSdk = 28
val synaTargetSdk = 36
val synaCompileSdk = 37
val synaCompileSdkMinor = 2

val synaVersionCode = providers.gradleProperty("syna.versionCode").orNull
    ?.toIntOrNull()
    ?.takeIf { it > 0 }
    ?: throw GradleException(
        "Missing or invalid syna.versionCode in android/gradle.properties. " +
            "It must be a positive integer and increase for every distributed build.",
    )
val synaVersionName = providers.gradleProperty("syna.versionName").orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: throw GradleException(
        "Missing or invalid syna.versionName in android/gradle.properties. " +
            "Set a non-empty release version such as 0.1.0.",
    )

// ---------------------------------------------------------------------------
// Release signing
//
// Values are read from the environment first, then from Gradle properties
// (for example -PSYNA_KEYSTORE=... or ~/.gradle/gradle.properties). The
// committed android/gradle.properties file must never contain secrets.
//
// With no signing values, release builds are explicitly unsigned. With only
// some values, release packaging fails before it starts. Set
// syna.requireReleaseSigning=true (or SYNA_REQUIRE_RELEASE_SIGNING=1) to make
// that requirement explicit in CI. Debug builds never use this configuration.
// ---------------------------------------------------------------------------

val releaseSigningNames = listOf(
    "SYNA_KEYSTORE",
    "SYNA_KEYSTORE_PASSWORD",
    "SYNA_KEY_ALIAS",
    "SYNA_KEY_PASSWORD",
)

fun releaseSigningValue(name: String): String? =
    providers.environmentVariable(name).orNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: providers.gradleProperty(name).orNull?.trim()?.takeIf { it.isNotEmpty() }

val releaseSigningValues = releaseSigningNames.associateWith(::releaseSigningValue)
val missingReleaseSigningValues = releaseSigningNames.filter { releaseSigningValues[it] == null }
val hasAnyReleaseSigning = missingReleaseSigningValues.size < releaseSigningNames.size
val hasCompleteReleaseSigning = missingReleaseSigningValues.isEmpty()

val requireReleaseSigningRaw = providers.gradleProperty("syna.requireReleaseSigning").orNull
    ?: providers.environmentVariable("SYNA_REQUIRE_RELEASE_SIGNING").orNull
val requireReleaseSigning = when (requireReleaseSigningRaw?.trim()?.lowercase()) {
    null, "", "false", "0", "no" -> false
    "true", "1", "yes" -> true
    else -> throw GradleException(
        "Invalid release signing requirement '$requireReleaseSigningRaw'. " +
            "Use true/false in syna.requireReleaseSigning or SYNA_REQUIRE_RELEASE_SIGNING.",
    )
}

val releaseKeystoreFile = releaseSigningValues["SYNA_KEYSTORE"]?.let { path ->
    val candidate = File(path)
    if (candidate.isAbsolute) candidate else rootProject.file(path)
}

/**
 * Verifies that a release signing request has all of its inputs.
 *
 * This is deliberately only wired to release packaging tasks. A normal debug
 * build does not require, validate, or print any signing material.
 */
val validateReleaseSigning = tasks.register("validateReleaseSigning") {
    group = "verification"
    description = "Checks that the requested release signing configuration is complete."

    doLast {
        val problems = mutableListOf<String>()
        if (requireReleaseSigning || hasAnyReleaseSigning) {
            if (missingReleaseSigningValues.isNotEmpty()) {
                problems += "missing release signing value(s): " +
                    missingReleaseSigningValues.joinToString(", ")
            }
            if (releaseKeystoreFile == null) {
                problems += "release keystore not provided"
            } else if (!releaseKeystoreFile.isFile || !releaseKeystoreFile.canRead()) {
                problems += "release keystore not found or not readable: $releaseKeystoreFile"
            }
        }

        if (problems.isNotEmpty()) {
            throw GradleException(
                "Release signing was requested but is incomplete.\n" +
                    problems.joinToString("\n") { " - $it" } +
                    "\nSet all of ${releaseSigningNames.joinToString(", ")} " +
                    "(environment or Gradle properties), or unset them for an unsigned build. " +
                    "See docs/release.md.",
            )
        }

        if (hasCompleteReleaseSigning) {
            logger.lifecycle("Release signing configured; packaged release artifacts will be signed.")
        } else {
            logger.lifecycle(
                "Release signing not configured; release artifacts will be unsigned. " +
                    "Set ${releaseSigningNames.joinToString(", ")} to sign.",
            )
        }
    }
}

/**
 * Fails release packaging when the Android native libraries are absent or
 * empty. release-local.sh and the release workflow also inspect the final APK
 * for lib/arm64-v8a/libsyna_ffi.so and lib/x86_64/libsyna_ffi.so.
 */
val verifyReleaseNativeLibraries = tasks.register("verifyReleaseNativeLibraries") {
    group = "verification"
    description = "Checks that both Rust Android ABI libraries were built before release packaging."

    val jniLibs = layout.projectDirectory.dir("src/main/jniLibs")
    inputs.dir(jniLibs).withPropertyName("jniLibs").optional()

    doLast {
        val failures = mutableListOf<String>()
        for (abi in listOf("arm64-v8a", "x86_64")) {
            val library = jniLibs.file("$abi/libsyna_ffi.so").asFile
            if (!library.isFile || library.length() == 0L) {
                failures += "missing or empty native library: ${library.absolutePath}"
                continue
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(library.readBytes())
                .joinToString("") { "%02x".format(it) }
            logger.lifecycle("Release native library $abi: $digest")
        }
        if (failures.isNotEmpty()) {
            throw GradleException(
                "Release native libraries are incomplete:\n" +
                    failures.joinToString("\n") { " - $it" } +
                    "\nRun ./android/scripts/build-rust.sh (pinned NDK 27.0.12077973) before packaging.",
            )
        }
    }
}

/**
 * Fails the build unless the merged release manifest matches the release
 * configuration and contains none of the debug-only overlay.
 */
abstract class VerifyReleaseConfigTask : DefaultTask() {
    @get:InputFile
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val expectedApplicationId: Property<String>

    @get:Input
    abstract val expectedVersionCode: Property<Int>

    @get:Input
    abstract val expectedVersionName: Property<String>

    @get:Input
    abstract val expectedMinSdk: Property<Int>

    @get:Input
    abstract val expectedTargetSdk: Property<Int>

    @TaskAction
    fun verify() {
        val manifestFile = mergedManifest.get().asFile
        if (!manifestFile.isFile) {
            throw GradleException("Merged release manifest not found: $manifestFile")
        }

        val document = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder().parse(manifestFile)

        val androidNamespace = "http://schemas.android.com/apk/res/android"
        fun Element.androidAttr(name: String): String? =
            getAttributeNS(androidNamespace, name).takeIf { it.isNotEmpty() }

        val failures = mutableListOf<String>()
        fun check(label: String, actual: String?, expected: Any) {
            if (actual != expected.toString()) {
                failures += "$label: expected '${expected}', found '${actual ?: "<missing>"}'"
            }
        }

        val manifest = document.documentElement
        check("applicationId", manifest.getAttribute("package"), expectedApplicationId.get())
        check("versionCode", manifest.androidAttr("versionCode"), expectedVersionCode.get())
        check("versionName", manifest.androidAttr("versionName"), expectedVersionName.get())

        val usesSdk = document.getElementsByTagName("uses-sdk").item(0) as? Element
        check("minSdkVersion", usesSdk?.androidAttr("minSdkVersion"), expectedMinSdk.get())
        check("targetSdkVersion", usesSdk?.androidAttr("targetSdkVersion"), expectedTargetSdk.get())

        val application = document.getElementsByTagName("application").item(0) as? Element
        if (application == null) {
            failures += "application element is missing"
        } else {
            check("allowBackup", application.androidAttr("allowBackup"), "false")
            // Release must not inherit the debug manifest's plain-HTTP overlay.
            check("usesCleartextTraffic", application.androidAttr("usesCleartextTraffic"), "false")
            val networkSecurityConfig = application.androidAttr("networkSecurityConfig")
            if (networkSecurityConfig == null) {
                failures += "networkSecurityConfig: release manifest must reference a config"
            } else if (!networkSecurityConfig.contains("network_security_config")) {
                failures += "networkSecurityConfig: unexpected resource '$networkSecurityConfig'"
            }
            val debuggable = application.androidAttr("debuggable")
            if (debuggable != null && debuggable != "false") {
                failures += "debuggable: release manifest must not be debuggable (found '$debuggable')"
            }
            val testOnly = application.androidAttr("testOnly")
            if (testOnly != null && testOnly != "false") {
                failures += "testOnly: release manifest must not be test-only (found '$testOnly')"
            }
        }

        if (failures.isNotEmpty()) {
            throw GradleException(
                "Release configuration check failed for $manifestFile:\n" +
                    failures.joinToString("\n") { " - $it" },
            )
        }

        logger.lifecycle(
            "Release configuration OK: ${expectedApplicationId.get()} " +
                "version ${expectedVersionName.get()} (${expectedVersionCode.get()}), " +
                "minSdk ${expectedMinSdk.get()}, targetSdk ${expectedTargetSdk.get()}, " +
                "allowBackup=false, cleartext=false, debuggable=false.",
        )
    }
}

android {
    namespace = synaApplicationId
    compileSdk {
        version = release(synaCompileSdk) {
            minorApiLevel = synaCompileSdkMinor
        }
    }

    defaultConfig {
        applicationId = synaApplicationId
        minSdk = synaMinSdk
        targetSdk = synaTargetSdk
        versionCode = synaVersionCode
        versionName = synaVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The PQ-08 and PQ-05 probes need a running relay and a pin, so the
        // ordinary instrumented suite excludes them; scripts/android-pq08-probe.sh
        // and scripts/android-pq05-probe.sh invoke one directly with
        // `am instrument -e class`, which bypasses this.
        testInstrumentationRunnerArguments["notAnnotation"] =
            "com.syna.app.data.DeviceProbe"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        if (hasCompleteReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseSigningValues.getValue("SYNA_KEYSTORE_PASSWORD")
                keyAlias = releaseSigningValues.getValue("SYNA_KEY_ALIAS")
                keyPassword = releaseSigningValues.getValue("SYNA_KEY_PASSWORD")
                // minSdk is 28: APK Signature Scheme v2/v3 is sufficient and
                // avoids shipping the weaker v1 JAR signature.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            // The Liquid Glass preview installs beside the release app without
            // sharing its package. Release identity stays com.syna.app.
            applicationIdSuffix = ".glass"
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = true
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Never fall back to the debug key. Without a complete release
            // signing config AGP emits app-release-unsigned.apk / an unsigned AAB.
            signingConfig = if (hasCompleteReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                null
            }
        }
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/DEPENDENCIES",
        )
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }
}

androidComponents {
    onVariants(selector().withName("release")) { variant ->
        val verifyReleaseConfig = tasks.register<VerifyReleaseConfigTask>("verifyReleaseConfig") {
            group = "verification"
            description = "Verifies release identity, SDK levels, version, and merged manifest hardening."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            expectedApplicationId.set(synaApplicationId)
            expectedVersionCode.set(synaVersionCode)
            expectedVersionName.set(synaVersionName)
            expectedMinSdk.set(synaMinSdk)
            expectedTargetSdk.set(synaTargetSdk)
            dependsOn(validateReleaseSigning)
            dependsOn(verifyReleaseNativeLibraries)
        }

        tasks.matching {
            it.name in setOf(
                "assembleRelease",
                "bundleRelease",
                "packageRelease",
                "packageReleaseBundle",
                "signReleaseBundle",
            )
        }.configureEach {
            dependsOn(verifyReleaseConfig)
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}

// Backdrop 2.0.2 is a Compose Multiplatform artifact. Its Android AAR is built
// against the current CMP train (Compose 1.13 on Android); the app consumes the
// equivalent AndroidX Compose BOM release. Excluding the CMP wrapper modules
// keeps the dependency graph on the AndroidX artifacts instead of resolving a
// second copy of Compose.
configurations.configureEach {
    exclude(group = "org.jetbrains.compose.foundation")
    exclude(group = "org.jetbrains.compose.ui")
    exclude(group = "org.jetbrains.compose.runtime")
    exclude(group = "org.jetbrains.compose.animation")
    exclude(group = "org.jetbrains.compose.collection-internal")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation("androidx.compose.material:material-icons-extended")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // PQ-08: the platform Conscrypt on supported API levels offers no hybrid
    // key-exchange group. This standalone provider supplies X25519MLKEM768 and
    // Conscrypt.setNamedGroups/getGroupName, and is installed at JSSE priority
    // 1 in SynaApplication before any TLS client is created.
    implementation(libs.conscrypt.android)
    implementation("org.unifiedpush.android:connector:3.1.0")
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    implementation(libs.zxing.core)
    implementation(libs.backdrop)
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
}
