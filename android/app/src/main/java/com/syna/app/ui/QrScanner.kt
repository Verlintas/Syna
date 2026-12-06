package com.syna.app.ui

import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanIntentResult
import com.journeyapps.barcodescanner.ScanOptions

/** Shown by the embedded scanner and usable as the label of a scan button. */
const val SYNA_QR_SCAN_ACTION_LABEL = "Scan a Syna ID or invite QR"

private const val CAMERA_PERMISSION_MESSAGE =
    "Camera access is needed to scan a Syna ID or invite QR."

private const val QR_SCANNER_LOG_TAG = "SynaQrScanner"

/** Failures the embedded ZXing capture activity can report back to us. */
enum class SynaQrScanError {
    /** The user denied camera access, so the scanner closed without a result. */
    MISSING_CAMERA_PERMISSION,

    /** The capture activity timed out without decoding anything. */
    TIMED_OUT,

    /** The capture activity could not be started. */
    LAUNCH_FAILED,
}

/**
 * A minimal handle for launching the Syna QR scanner.
 *
 * Obtained from [rememberSynaQrScanner] and safe to call from a button's `onClick`:
 *
 * ```
 * val scanner = rememberSynaQrScanner { raw ->
 *     // Hand `raw` to the repository for Syna ID normalization and verification.
 * }
 * Button(onClick = scanner::launch) { Text(scanner.actionLabel) }
 * ```
 *
 * [lastError] is the latest scanner failure and is `null` after a successful scan,
 * after cancellation, and when a new scan starts. Cancellation and empty scans never
 * invoke the result callback.
 */
@Stable
class SynaQrScanLauncher internal constructor(
    private val errorState: MutableState<SynaQrScanError?>,
    private val launchBlock: () -> Unit,
) {
    /** Clear, user-facing label for a control that launches the scanner. */
    val actionLabel: String = SYNA_QR_SCAN_ACTION_LABEL

    /** The most recent scanner failure, if any. */
    var lastError: SynaQrScanError?
        get() = errorState.value
        private set(value) {
            errorState.value = value
        }

    fun launch() {
        lastError = null
        try {
            launchBlock()
        } catch (error: RuntimeException) {
            // The capture activity can be unavailable while the host is stopping,
            // or if the app's manifest entry is missing. Never crash on a tap, but
            // leave a diagnostic trail for device-specific launch failures.
            lastError = SynaQrScanError.LAUNCH_FAILED
            runCatching {
                Log.e(QR_SCANNER_LOG_TAG, "Could not launch the Syna QR scanner", error)
            }
        }
    }
}

/**
 * Remembers a launcher for the ZXing embedded, QR-only scanner.
 *
 * The scanner displays the prompt "Scan a Syna ID or invite QR", does not beep, and
 * does not save barcode images. It returns the raw scanned text through [onResult]
 * without trimming or validation; normalizing and verifying Syna IDs remains the
 * repository's responsibility. Only null or empty results are dropped here.
 *
 * [onResult] may change between recompositions without recreating the activity-result
 * launcher: the latest callback is always invoked.
 *
 * The stock capture activity has no torch button, and zxing-android-embedded 4.3.0
 * only accepts an initial torch state through [ScanOptions.setTorchEnabled]. A real
 * user-visible toggle would require a custom capture activity, so this helper does
 * not turn the torch on or pretend to offer a control.
 */
@Composable
fun rememberSynaQrScanner(onResult: (String) -> Unit): SynaQrScanLauncher {
    val currentOnResult = rememberUpdatedState(onResult)
    val errorState = remember { mutableStateOf<SynaQrScanError?>(null) }
    val contract = remember { ScanContract() }
    val scannerLauncher = rememberLauncherForActivityResult(contract) { result ->
        errorState.value = scanErrorOf(result)
        val scanned = result.contents
        if (isDeliverableScanText(scanned)) {
            currentOnResult.value(scanned)
        }
    }

    return remember(scannerLauncher, errorState) {
        SynaQrScanLauncher(errorState) {
            scannerLauncher.launch(buildSynaScanOptions())
        }
    }
}

/**
 * Builds the options for the embedded capture activity.
 *
 * Kept separate from the composable so the non-visual configuration is explicit and
 * testable. Do not add a torch extra here: the stock capture activity has no control
 * for changing it after launch.
 */
internal fun buildSynaScanOptions(): ScanOptions =
    ScanOptions()
        .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
        .setPrompt(SYNA_QR_SCAN_ACTION_LABEL)
        .setBeepEnabled(false)
        .setBarcodeImageEnabled(false)
        .setOrientationLocked(true)
        .addExtra(Intents.Scan.SHOW_MISSING_CAMERA_PERMISSION_DIALOG, true)
        .addExtra(Intents.Scan.MISSING_CAMERA_PERMISSION_DIALOG_MESSAGE, CAMERA_PERMISSION_MESSAGE)

/**
 * Only null and genuinely empty scans are ignored. Whitespace and every other
 * character are preserved exactly as decoded for the repository to interpret.
 */
internal fun isDeliverableScanText(contents: String?): Boolean = !contents.isNullOrEmpty()

/**
 * Maps the failure extras set by zxing-android-embedded's capture manager. A normal
 * user cancellation has no extras and therefore no error.
 */
internal fun scanErrorOf(result: ScanIntentResult): SynaQrScanError? {
    val intent = result.originalIntent ?: return null
    return scanErrorFor(
        missingCameraPermission = intent.getBooleanExtra(
            Intents.Scan.MISSING_CAMERA_PERMISSION,
            false,
        ),
        timedOut = intent.getBooleanExtra(Intents.Scan.TIMEOUT, false),
    )
}

internal fun scanErrorFor(
    missingCameraPermission: Boolean,
    timedOut: Boolean,
): SynaQrScanError? = when {
    missingCameraPermission -> SynaQrScanError.MISSING_CAMERA_PERMISSION
    timedOut -> SynaQrScanError.TIMED_OUT
    else -> null
}
