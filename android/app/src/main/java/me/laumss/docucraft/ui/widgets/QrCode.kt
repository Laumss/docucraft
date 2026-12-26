package me.laumss.docucraft.ui.widgets

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import me.laumss.docucraft.common.AppLog

/** QR module matrix encoded by ZXing at error correction level M. */
class QrCode private constructor(val size: Int, private val modules: Array<BooleanArray>) {

    fun get(x: Int, y: Int): Boolean = modules[y][x]

    /** Render each module at [scale] pixels with a [quiet]-module margin. */
    fun toBitmap(scale: Int, quiet: Int = 4): Bitmap {
        val dim = (size + quiet * 2) * scale
        val pixels = IntArray(dim * dim) { Color.WHITE }
        for (y in 0 until size) for (x in 0 until size) {
            if (!modules[y][x]) continue
            val px = (x + quiet) * scale
            val py = (y + quiet) * scale
            for (dy in 0 until scale) {
                val row = (py + dy) * dim + px
                for (dx in 0 until scale) pixels[row + dx] = Color.BLACK
            }
        }
        return Bitmap.createBitmap(pixels, dim, dim, Bitmap.Config.RGB_565)
    }

    companion object {
        private const val TAG = "QrCode"

        /** Encode UTF-8 text. Return null on overflow or encoding failure. */
        fun encode(text: String): QrCode? {
            if (text.isEmpty()) return null
            return try {
                val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
                val matrix = Encoder.encode(text, ErrorCorrectionLevel.M, hints).matrix
                val size = matrix.width
                val modules = Array(size) { y -> BooleanArray(size) { x -> matrix.get(x, y).toInt() == 1 } }
                QrCode(size, modules)
            } catch (e: Exception) {
                AppLog.w(TAG, "encode failed: ${e.message}")
                null
            }
        }
    }
}
