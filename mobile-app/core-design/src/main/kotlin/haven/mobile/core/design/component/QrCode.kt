package haven.mobile.core.design.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * QR code rendered from the ZXing bit matrix straight onto a Canvas —
 * no bitmap, no image loader. A white card with a quiet zone keeps it
 * scannable on the dark theme. Used for deposit addresses (EIP-681)
 * and WalletConnect pairing links alike.
 */
@Composable
fun QrCode(
    payload: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val matrix = remember(payload) {
        runCatching {
            MultiFormatWriter().encode(
                payload,
                BarcodeFormat.QR_CODE,
                1,
                1,
                mapOf(
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN to 2,
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                ),
            )
        }.getOrNull()
    }
    // Matrix is module-resolution (~30-80 cells), so draw cost is tiny.
    Box(
        modifier = modifier
            .background(Color.White, RoundedCornerShape(16.dp))
            .padding(12.dp)
            .semantics { this.contentDescription = contentDescription },
    ) {
        if (matrix != null) {
            Canvas(modifier = Modifier.size(196.dp)) {
                val cellW = size.width / matrix.width
                val cellH = size.height / matrix.height
                for (x in 0 until matrix.width) {
                    for (y in 0 until matrix.height) {
                        if (matrix[x, y]) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(x * cellW, y * cellH),
                                size = Size(cellW + 0.6f, cellH + 0.6f),
                            )
                        }
                    }
                }
            }
        } else {
            // Encoding failed (oversized payload): callers always keep a
            // copyable text fallback beside the QR, so nothing is blocked.
            Box(modifier = Modifier.size(196.dp).background(MaterialTheme.colorScheme.surfaceVariant))
        }
    }
}
