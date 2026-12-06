package dev.syna.servergui.core

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QrMatrixTest {
    private val synaId = "0123456789abcdef0123456789abcdef"
    private val setupLink = buildSetupQrPayload(
        "https://relay.example.com:8443",
        "abcde12345",
        setupMode = true,
        tlsFingerprint = "ab".repeat(32),
    )!!

    @Test
    fun encodesSynaIdAtNativeModuleSize() {
        val matrix = generateQrMatrix(synaId)

        assertNotNull(matrix)
        assertTrue(matrix!!.width < 100, "QR matrices should stay at module resolution")
        assertEquals(synaId, decode(matrix))
    }

    @Test
    fun encodesRealisticSetupLinkReadably() {
        val matrix = generateQrMatrix(setupLink)

        assertNotNull(matrix)
        assertTrue(matrix!!.width < 100, "QR matrices should stay at module resolution")
        assertEquals(setupLink, decode(matrix))
    }

    @Test
    fun fallsBackToLowerErrorCorrectionForLongPayloads() {
        // Too large for version 40 at error correction M, but still fits at L.
        val payload = "x".repeat(2_400)

        val matrix = generateQrMatrix(payload)

        assertNotNull(matrix)
        assertEquals(payload, decode(matrix!!))
    }

    @Test
    fun emptyPayloadIsUnavailableInsteadOfCrashing() {
        assertNull(generateQrMatrix(""))
    }

    /**
     * Decodes the generated module grid the same way a reader would, proving the
     * matrix contains a readable QR rather than merely being non-null.
     */
    private fun decode(matrix: BitMatrix): String {
        val pixels = IntArray(matrix.width * matrix.height) { index ->
            val x = index % matrix.width
            val y = index / matrix.width
            if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val source = RGBLuminanceSource(matrix.width, matrix.height, pixels)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return QRCodeReader().decode(
            bitmap,
            mapOf(
                DecodeHintType.PURE_BARCODE to true,
                DecodeHintType.CHARACTER_SET to "UTF-8",
            ),
        ).text
    }
}
