package com.syna.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas as GraphicsCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

private const val QR_MARGIN_MODULES = 2
private val QrForeground = Color(0xFF101114)
private val QrBackground = Color.White
private val QrUnavailableText = Color(0xFF6E6862)

@Composable
fun QrCode(payload: String, modifier: Modifier = Modifier) {
    // The bitmap is generated once per payload at the QR module resolution and
    // drawn as a single image. Drawing a 512x512 expanded matrix as one rect per
    // pixel produced over 130k draw calls per frame, which froze or crashed some
    // GPU drivers (notably on Xiaomi and OPPO devices).
    val bitmap = remember(payload) {
        generateQrMatrix(payload)?.let { matrix ->
            runCatching { matrix.toQrImageBitmap() }.getOrNull()
        }
    }
    Box(
        modifier = modifier
            .background(QrBackground, RoundedCornerShape(20.dp))
            .padding(16.dp)
            .a11yLabel("Syna ID QR code"),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap == null) {
            Text(
                text = "QR unavailable",
                style = MaterialTheme.typography.bodyMedium,
                color = QrUnavailableText,
            )
        } else {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier
                    .aspectRatio(1f)
                    .background(QrBackground),
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.None,
            )
        }
    }
}

/**
 * Encodes [payload] into the smallest matrix ZXing can produce.
 *
 * Passing zero width and height makes ZXing return the native module grid
 * (module count plus the quiet-zone margin) instead of a pre-expanded, mostly
 * redundant pixel matrix. Rendering that grid as one scaled image keeps the
 * result crisp and cheap to draw.
 *
 * Error correction level M is used by default. A long payload that cannot fit at
 * M is retried at level L so the QR stays available instead of silently
 * disappearing. Returns null only when no QR can be encoded.
 */
internal fun generateQrMatrix(payload: String): BitMatrix? {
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

/** Rasterizes one bitmap pixel per QR module; scaling is left to the draw call. */
private fun BitMatrix.toQrImageBitmap(): ImageBitmap {
    val bitmap = ImageBitmap(width, height)
    val canvas = GraphicsCanvas(bitmap)
    val background = Paint().apply { color = QrBackground }
    val foreground = Paint().apply { color = QrForeground }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)
    for (y in 0 until height) {
        for (x in 0 until width) {
            if (get(x, y)) {
                canvas.drawRect(
                    x.toFloat(),
                    y.toFloat(),
                    (x + 1).toFloat(),
                    (y + 1).toFloat(),
                    foreground,
                )
            }
        }
    }
    return bitmap
}
