package com.syna.app.ui

import androidx.compose.runtime.mutableStateOf
import com.google.zxing.client.android.Intents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrScannerTest {
    @Test
    fun scanOptionsUseClearPromptAndNonIntrusiveCaptureSettings() {
        val extras = buildSynaScanOptions().moreExtras

        assertEquals(SYNA_QR_SCAN_ACTION_LABEL, extras[Intents.Scan.PROMPT_MESSAGE])
        assertEquals(false, extras[Intents.Scan.BEEP_ENABLED])
        assertEquals(false, extras[Intents.Scan.BARCODE_IMAGE_ENABLED])
        assertEquals(true, extras[Intents.Scan.ORIENTATION_LOCKED])
        assertEquals(true, extras[Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG])
        assertTrue(
            extras[Intents.Scan.MISSING_CAMERA_PERMISSION_DIALOG_MESSAGE]
                .toString()
                .contains("Camera access"),
        )

        // zxing-android-embedded 4.3.0 has no user-visible torch control, so the
        // helper must not force the torch on as a substitute.
        assertFalse(extras.containsKey(Intents.Scan.TORCH_ENABLED))
    }

    @Test
    fun onlyEmptyScansAreDropped() {
        assertFalse(isDeliverableScanText(null))
        assertFalse(isDeliverableScanText(""))
        assertTrue(isDeliverableScanText(" "))
        assertTrue(isDeliverableScanText("  syna:abc  "))
    }

    @Test
    fun cancellationHasNoErrorWhileLibraryFailuresAreClassified() {
        assertNull(scanErrorFor(missingCameraPermission = false, timedOut = false))
        assertEquals(
            SynaQrScanError.MISSING_CAMERA_PERMISSION,
            scanErrorFor(missingCameraPermission = true, timedOut = false),
        )
        assertEquals(
            SynaQrScanError.TIMED_OUT,
            scanErrorFor(missingCameraPermission = false, timedOut = true),
        )
        assertEquals(
            SynaQrScanError.MISSING_CAMERA_PERMISSION,
            scanErrorFor(missingCameraPermission = true, timedOut = true),
        )
    }

    @Test
    fun launcherClearsPreviousErrorAndKeepsItsActionLabel() {
        val errorState = mutableStateOf<SynaQrScanError?>(SynaQrScanError.TIMED_OUT)
        var launches = 0
        val launcher = SynaQrScanLauncher(errorState) { launches++ }

        assertEquals(SYNA_QR_SCAN_ACTION_LABEL, launcher.actionLabel)
        launcher.launch()

        assertEquals(1, launches)
        assertNull(launcher.lastError)
    }

    @Test
    fun launcherReportsFailureInsteadOfCrashing() {
        val launcher = SynaQrScanLauncher(mutableStateOf<SynaQrScanError?>(null)) {
            throw IllegalStateException("capture activity unavailable")
        }

        launcher.launch()

        assertEquals(SynaQrScanError.LAUNCH_FAILED, launcher.lastError)
    }
}
