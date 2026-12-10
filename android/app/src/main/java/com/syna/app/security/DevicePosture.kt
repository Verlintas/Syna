package com.syna.app.security

/**
 * Advisory device-posture inputs (CLI-04).
 *
 * All values are plain data so [DevicePosture.evaluate] is unit-testable on a
 * JVM. Nothing here blocks a login, an identity, or a send: a rooted or
 * debug build gets a warning row, not a lockout.
 */
data class DevicePostureInput(
    val buildTags: String? = null,
    val buildType: String? = null,
    val fingerprint: String? = null,
    /** `ro.boot.verifiedbootstate` when readable; null when the platform hides it. */
    val verifiedBootState: String? = null,
    /** `ro.debuggable` when readable. */
    val debuggableProperty: Boolean? = null,
    /** FLAG_DEBUGGABLE of this app's ApplicationInfo. */
    val appDebuggable: Boolean = false,
    /** `Build.VERSION.SECURITY_PATCH`, e.g. 2026-09-01. */
    val securityPatch: String? = null,
    /** Emulator detection from Build hardware/fingerprint. */
    val isEmulator: Boolean = false,
)

/** One advisory finding. `severity` only drives the colour of a Settings row. */
data class PostureFinding(
    val id: String,
    val title: String,
    val detail: String,
    val severity: Severity,
) {
    enum class Severity { INFO, WARNING }
}

data class DevicePostureReport(
    val findings: List<PostureFinding>,
    val patchLevel: Int?,
    val patchBelowFloor: Boolean,
) {
    val hasWarning: Boolean get() = findings.any { it.severity == PostureFinding.Severity.WARNING }

    fun summary(): String = when {
        findings.isEmpty() -> "No known posture issues"
        else -> findings.joinToString("; ") { it.title }
    }
}

/**
 * Minimum Android security patch level Syna warns below.
 *
 * This is a product floor, not a platform guarantee: an OEM that ships a newer
 * build date with an older patch is still warned, and a user may accept it.
 * Bump it with the release notes when the supported baseline moves.
 */
const val MIN_SECURITY_PATCH = "2026-06-01"

object DevicePosture {
    private val TEST_KEY_MARKERS = listOf("test-keys", "dev-keys")
    private val PREVIEW_FINGERPRINT_MARKERS = listOf("userdebug", "eng")

    /** Parses `YYYY-MM-DD` (or `YYYY/MM/DD`) into a comparable integer. */
    fun patchLevel(securityPatch: String?): Int? {
        val value = securityPatch?.trim().orEmpty()
        if (value.isEmpty()) return null
        val parts = value.replace('/', '-').split('-')
        if (parts.size < 3) return null
        val year = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val day = parts[2].toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31) return null
        return year * 10_000 + month * 100 + day
    }

    fun isBelowFloor(securityPatch: String?, floor: String = MIN_SECURITY_PATCH): Boolean {
        val actual = patchLevel(securityPatch) ?: return false
        val minimum = patchLevel(floor) ?: return false
        return actual < minimum
    }

    fun evaluate(
        input: DevicePostureInput,
        floor: String = MIN_SECURITY_PATCH,
    ): DevicePostureReport {
        val findings = mutableListOf<PostureFinding>()
        val tags = input.buildTags?.lowercase().orEmpty()
        val fingerprint = input.fingerprint?.lowercase().orEmpty()
        val buildType = input.buildType?.lowercase().orEmpty()

        if (TEST_KEY_MARKERS.any { tags.contains(it) }) {
            findings += PostureFinding(
                id = "test-keys",
                title = "Test signing keys",
                detail = "This build is signed with test keys and is not a release build.",
                severity = PostureFinding.Severity.WARNING,
            )
        }
        if (PREVIEW_FINGERPRINT_MARKERS.any { fingerprint.contains(it) } ||
            buildType in PREVIEW_FINGERPRINT_MARKERS
        ) {
            findings += PostureFinding(
                id = "engineering-build",
                title = "Engineering system build",
                detail = "The operating system is a userdebug/eng build.",
                severity = PostureFinding.Severity.WARNING,
            )
        }
        val bootState = input.verifiedBootState?.trim()?.lowercase().orEmpty()
        if (bootState.isNotEmpty() && bootState != "green") {
            findings += PostureFinding(
                id = "verified-boot",
                title = "Verified boot is not green",
                detail = "ro.boot.verifiedbootstate reports \"$bootState\".",
                severity = PostureFinding.Severity.WARNING,
            )
        }
        if (input.debuggableProperty == true) {
            findings += PostureFinding(
                id = "debuggable-os",
                title = "Debuggable operating system",
                detail = "ro.debuggable=1 allows system-level debugging.",
                severity = PostureFinding.Severity.WARNING,
            )
        }
        if (input.appDebuggable) {
            findings += PostureFinding(
                id = "debuggable-app",
                title = "Debuggable Syna build",
                detail = "This is a development build; it is not hardened for release.",
                severity = PostureFinding.Severity.INFO,
            )
        }
        if (input.isEmulator) {
            findings += PostureFinding(
                id = "emulator",
                title = "Emulator",
                detail = "Virtual devices do not provide the same Keystore protection as phones.",
                severity = PostureFinding.Severity.INFO,
            )
        }
        val level = patchLevel(input.securityPatch)
        val below = isBelowFloor(input.securityPatch, floor)
        if (below) {
            findings += PostureFinding(
                id = "security-patch",
                title = "Old security patch",
                detail = "Patch level ${input.securityPatch} is older than $floor.",
                severity = PostureFinding.Severity.WARNING,
            )
        }
        return DevicePostureReport(
            findings = findings,
            patchLevel = level,
            patchBelowFloor = below,
        )
    }
}
