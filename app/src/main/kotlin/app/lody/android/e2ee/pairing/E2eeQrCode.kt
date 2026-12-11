package app.lody.android.e2ee.pairing

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySpacing
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.floor

/** Pure QR bit-matrix representation for rendering and unit-test verification. */
class QrCodeMatrix(
    val size: Int,
    private val bits: BooleanArray,
) {
    init {
        require(size > 0 && bits.size == size * size) { "Invalid QR matrix size $size" }
    }

    operator fun get(x: Int, y: Int): Boolean = bits[y * size + x]

    override fun toString(): String = "QrCodeMatrix(size=$size)"

    companion object {
        fun encode(payload: String, margin: Int = 2): QrCodeMatrix? {
            if (payload.isEmpty()) return null
            return runCatching {
                val hints = mapOf(
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN to margin,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                )
                val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0, hints)
                val side = maxOf(matrix.width, matrix.height)
                val bits = BooleanArray(side * side)
                for (y in 0 until side) {
                    for (x in 0 until side) {
                        bits[y * side + x] = x < matrix.width && y < matrix.height && matrix[x, y]
                    }
                }
                QrCodeMatrix(side, bits)
            }.getOrNull()
        }

        /** Decodes a QR payload from a YUV/grayscale luminance buffer (used by CameraX analyzer & tests). */
        fun decodeFromLuminance(
            luminance: ByteArray,
            width: Int,
            height: Int,
        ): String? {
            if (width <= 0 || height <= 0 || luminance.size < width * height) return null
            return runCatching {
                val source = PlanarYUVLuminanceSource(
                    luminance,
                    width,
                    height,
                    0,
                    0,
                    width,
                    height,
                    false,
                )
                val bitmap = BinaryBitmap(HybridBinarizer(source))
                val hints = mapOf(DecodeHintType.TRY_HARDER to true)
                QRCodeReader().decode(bitmap, hints)?.text
            }.getOrNull()
        }
    }
}

private val QrCardBackground = Color(0xFFFFFFFF)
private val QrModuleInk = Color(0xFF111113)

/**
 * High-contrast QR code card with white quiet-zone framing so scanning works reliably in both light and dark themes.
 */
@Composable
fun E2eePairingQrCard(
    payload: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    qrSize: Dp = 216.dp,
) {
    val matrix = remember(payload) { QrCodeMatrix.encode(payload) }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(LodyRadius.xl))
            .background(QrCardBackground)
            .padding(LodySpacing.lg)
            .semantics { this.contentDescription = contentDescription }
            .testTag("e2ee-pairing-qr-card"),
        contentAlignment = Alignment.Center,
    ) {
        if (matrix != null) {
            Canvas(Modifier.size(qrSize)) {
                val moduleCount = matrix.size
                val cell = floor(minOf(size.width, size.height) / moduleCount).coerceAtLeast(1f)
                val totalSide = cell * moduleCount
                val offsetX = (size.width - totalSide) / 2f
                val offsetY = (size.height - totalSide) / 2f
                for (y in 0 until moduleCount) {
                    for (x in 0 until moduleCount) {
                        if (matrix[x, y]) {
                            drawRect(
                                color = QrModuleInk,
                                topLeft = Offset(offsetX + x * cell, offsetY + y * cell),
                                size = Size(cell, cell),
                            )
                        }
                    }
                }
            }
        }
    }
}
