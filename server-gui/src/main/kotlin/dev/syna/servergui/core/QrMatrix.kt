package dev.syna.servergui.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Quiet zone, in modules, around every generated symbol. */
const val QR_MARGIN_MODULES = 2

/**
 * Encodes [payload] into the smallest matrix ZXing can produce.
 *
 * A width and height of zero makes ZXing return the native module grid (module
 * count plus [QR_MARGIN_MODULES]) instead of expanding every module into
 * hundreds of pixels. Drawing that small grid keeps the pairing panel fast;
 * the old 512x512 matrix needed over 130k individual draw calls and could leave
 * the panel blank or unresponsive.
 *
 * Error correction level M is used by default. A long setup link that cannot fit
 * at M is retried at level L so the code stays readable instead of silently
 * disappearing. Returns null only when no QR can be encoded.
 */
fun generateQrMatrix(payload: String): BitMatrix? {
    if (payload.isEmpty()) return null
    return encodeQrMatrix(payload, ErrorCorrectionLevel.M)
        ?: encodeQrMatrix(payload, ErrorCorrectionLevel.L)
}

private fun encodeQrMatrix(payload: String, level: ErrorCorrectionLevel): BitMatrix? =
    runCatching {
        QRCodeWriter().encode(
            payload,
            BarcodeFormat.QR_CODE,
            0,
            0,
            mapOf(
                EncodeHintType.MARGIN to QR_MARGIN_MODULES,
                EncodeHintType.ERROR_CORRECTION to level,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }.getOrNull()
