package com.syna.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePostureTest {
    @Test
    fun cleanReleaseDeviceHasNoFindings() {
        val posture = DevicePosture.evaluate(
            DevicePostureInput(
                buildTags = "release-keys",
                buildType = "user",
                fingerprint = "google/husky/husky:15/AP4A/123:user/release-keys",
                verifiedBootState = "green",
                debuggableProperty = false,
                appDebuggable = false,
                securityPatch = "2026-10-01",
            ),
        )
        assertTrue(posture.findings.isEmpty())
        assertFalse(posture.hasWarning)
        assertEquals("No known posture issues", posture.summary())
    }

    @Test
    fun testKeysAndDebugBootAreWarnings() {
        val posture = DevicePosture.evaluate(
            DevicePostureInput(
                buildTags = "test-keys",
                buildType = "userdebug",
                fingerprint = "vendor/userdebug/device:14:eng/123:userdebug/test-keys",
                verifiedBootState = "orange",
                debuggableProperty = true,
                securityPatch = "2026-10-01",
            ),
        )
        val ids = posture.findings.map { it.id }
        assertTrue("test-keys" in ids)
        assertTrue("engineering-build" in ids)
        assertTrue("verified-boot" in ids)
        assertTrue("debuggable-os" in ids)
        assertTrue(posture.hasWarning)
    }

    @Test
    fun appDebuggableIsInformationalNotAWarning() {
        val posture = DevicePosture.evaluate(
            DevicePostureInput(buildTags = "release-keys", appDebuggable = true),
        )
        val finding = posture.findings.single()
        assertEquals("debuggable-app", finding.id)
        assertEquals(PostureFinding.Severity.INFO, finding.severity)
        assertFalse(posture.hasWarning)
    }

    @Test
    fun patchLevelParsesIsoDate() {
        assertEquals(20260901, DevicePosture.patchLevel("2026-09-01"))
        assertEquals(20260901, DevicePosture.patchLevel("2026/09/01"))
        assertEquals(null, DevicePosture.patchLevel(""))
        assertEquals(null, DevicePosture.patchLevel("September 2026"))
        assertEquals(null, DevicePosture.patchLevel("2026-13-01"))
    }

    @Test
    fun oldPatchIsWarnedAndMissingPatchIsNot() {
        assertTrue(DevicePosture.isBelowFloor("2025-01-01"))
        assertFalse(DevicePosture.isBelowFloor("2026-09-01"))
        assertFalse(DevicePosture.isBelowFloor(null))
    }

    @Test
    fun patchFloorWarnsBelowTheConfiguredMinimum() {
        val posture = DevicePosture.evaluate(
            DevicePostureInput(
                buildTags = "release-keys",
                securityPatch = "2025-12-01",
            ),
            floor = "2026-06-01",
        )
        assertTrue(posture.patchBelowFloor)
        assertTrue(posture.findings.any { it.id == "security-patch" })
    }

    @Test
    fun emulatorIsInformational() {
        val posture = DevicePosture.evaluate(
            DevicePostureInput(buildTags = "release-keys", isEmulator = true),
        )
        assertEquals(PostureFinding.Severity.INFO, posture.findings.single().severity)
    }

    @Test
    fun hiddenBootStateIsNotAWarning() {
        val posture = DevicePosture.evaluate(
            DevicePostureInput(buildTags = "release-keys", verifiedBootState = null),
        )
        assertTrue(posture.findings.none { it.id == "verified-boot" })
    }

    @Test
    fun everyInputMissingStillProducesAnAdvisoryReport() {
        // Defaults model an unreadable device (API < 31 hides verified boot and
        // ro.debuggable); decide, do not throw.
        val posture = DevicePosture.evaluate(DevicePostureInput())
        assertFalse(posture.hasWarning)
        assertEquals("No known posture issues", posture.summary())
    }

    @Test
    fun warningsNeverEscalateIntoABlockWithReason() {
        // The report is data only: findings carry severity and detail but no
        // "block" field, so nothing in the posture path can gate identity or send.
        val posture = DevicePosture.evaluate(
            DevicePostureInput(
                buildTags = "test-keys",
                buildType = "eng",
                fingerprint = "a/eng/b:1:eng/x:eng/test-keys",
                verifiedBootState = "orange",
                debuggableProperty = true,
                securityPatch = "2024-01-01",
            ),
        )
        assertTrue(posture.hasWarning)
        assertTrue(posture.findings.all { it.severity == PostureFinding.Severity.WARNING })
        assertTrue(posture.findings.all { it.title.isNotBlank() && it.detail.isNotBlank() })
    }

    @Test
    fun unparseableOrFuturePatchDoesNotWarn() {
        assertFalse(DevicePosture.isBelowFloor("unknown"))
        assertFalse(DevicePosture.isBelowFloor("2027-01-01"))
        assertEquals(null, DevicePosture.patchLevel(null))
    }
}