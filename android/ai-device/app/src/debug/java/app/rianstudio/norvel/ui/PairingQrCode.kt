package app.rianstudio.norvel.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal class QrMatrix(val size: Int, val modules: BooleanArray) {
    init {
        require(size > 0 && modules.size == size * size)
    }

    fun isDark(x: Int, y: Int): Boolean = modules[y * size + x]
}

internal fun encodePairingQr(url: String): QrMatrix? {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || trimmed.length > 512 || !trimmed.startsWith("https://")) return null
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 2,
    )
    return try {
        val bitMatrix = QRCodeWriter().encode(trimmed, BarcodeFormat.QR_CODE, 0, 0, hints)
        val size = bitMatrix.width
        if (size <= 0 || bitMatrix.height != size) return null
        val modules = BooleanArray(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                modules[y * size + x] = bitMatrix.get(x, y)
            }
        }
        QrMatrix(size, modules)
    } catch (_: WriterException) {
        null
    }
}

@Composable
internal fun PairingQrCard(origin: String, modifier: Modifier = Modifier) {
    val matrix = remember(origin) { encodePairingQr(origin) } ?: return
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Fixed black-on-white scannable media surface even under dark UI themes.
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = Color.White,
            ) {
                Canvas(
                    Modifier
                        .padding(10.dp)
                        .size(164.dp)
                        .semantics { contentDescription = "LAN pairing QR code: $origin" },
                ) {
                    val cell = size.width / matrix.size.toFloat()
                    for (y in 0 until matrix.size) {
                        for (x in 0 until matrix.size) {
                            if (matrix.isDark(x, y)) {
                                drawRect(
                                    color = Color.Black,
                                    topLeft = Offset(x * cell, y * cell),
                                    size = Size(cell + 0.5f, cell + 0.5f),
                                )
                            }
                        }
                    }
                }
            }
            Text(
                "Scan to fill in this device's LAN pairing URL (still verify fingerprint and pairing code)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
