package com.syna.app.ui.next.screens.qr

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSpacing
import com.syna.app.ui.next.theme.LocalSynaTypography

/**
 * A QR is one of the two places in the new UI that must keep its own colours
 * (the other is a user photo). A theme-tinted QR is not reliably scannable, so
 * the modules stay pure black on pure white while the frame around the card is
 * fully themed. The float constructor is used deliberately: these are not
 * design-system colours and must never follow an accent.
 */
private object QrCodePalette {
    val ink: Color = Color(red = 0f, green = 0f, blue = 0f, alpha = 1f)
    val paper: Color = Color(red = 1f, green = 1f, blue = 1f, alpha = 1f)
}

private const val QrMarginModules = 2

/**
 * Renders one bitmap pixel per QR module and lets the Image scale it with
 * nearest-neighbour filtering. The old per-module rect drawing caused tens of
 * thousands of draw calls per frame on some GPUs.
 */
@Composable
fun QrCodeImage(
    payload: String,
    modifier: Modifier = Modifier,
    contentDescription: String = "QR code",
) {
    val radii = LocalSynaRadii.current
    val spacing = LocalSynaSpacing.current
    val type = LocalSynaTypography.current
    val bitmap = remember(payload) {
        generateQrMatrix(payload)?.let { matrix ->
            runCatching { matrix.toQrImageBitmap() }.getOrNull()
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(QrCodePalette.paper, RoundedCornerShape(radii.md))
            .padding(spacing.md),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap == null) {
            Text(
                text = "QR unavailable",
                style = type.bodySmall,
                color = QrCodePalette.ink,
            )
        } else {
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                modifier = Modifier
                    .aspectRatio(1f)
                    .background(QrCodePalette.paper),
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.None,
            )
        }
    }
}

internal fun generateQrMatrix(payload: String): BitMatrix? {
    if (payload.isBlank()) return null
    return encode(payload, ErrorCorrectionLevel.M) ?: encode(payload, ErrorCorrectionLevel.L)
}

private fun encode(payload: String, level: ErrorCorrectionLevel): BitMatrix? =
    runCatching {
        QRCodeWriter().encode(
            payload,
            BarcodeFormat.QR_CODE,
            0,
            0,
            mapOf(
                EncodeHintType.MARGIN to QrMarginModules,
                EncodeHintType.ERROR_CORRECTION to level,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }.getOrNull()

private fun BitMatrix.toQrImageBitmap(): ImageBitmap {
    val bitmap = ImageBitmap(width, height)
    val canvas = Canvas(bitmap)
    val background = Paint().apply { color = QrCodePalette.paper }
    val foreground = Paint().apply { color = QrCodePalette.ink }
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
