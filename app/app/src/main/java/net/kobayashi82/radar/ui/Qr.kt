package net.kobayashi82.radar.ui

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import net.kobayashi82.radar.Config

/** The invite link for a code: opens the app if installed, otherwise the download page with the code. */
fun inviteLink(code: String) = "${Config.SERVER_URL}/i/$code"

/** The code from a scanned QR or a pasted link (…/i/ABCD2345), or the text itself. */
fun codeFrom(text: String): String {
    val t = text.trim()
    val m = Regex("/i/([A-Za-z0-9-]{6,12})/?$").find(t)
    return (m?.groupValues?.get(1) ?: t).uppercase()
}

/** Scans a QR with Google's scanner (Play Services: no camera permission for the app). */
fun scanQr(context: Context, onCode: (String) -> Unit, onError: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { barcode -> barcode.rawValue?.let { onCode(codeFrom(it)) } }
        .addOnFailureListener { onError("No se pudo abrir el lector de QR") }
}

@Composable
fun QrCode(text: String, size: Dp = 200.dp) {
    val matrix = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 1)) }
    Canvas(
        Modifier.background(Color.White, RoundedCornerShape(12.dp)).padding(10.dp).size(size),
    ) {
        val cell = this.size.width / matrix.width
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}
