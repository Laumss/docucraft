package me.laumss.docucraft.convert

import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.ExifTransform
import me.laumss.docucraft.common.Strings
import java.io.File

object ImagePdfConverter {
    private const val MAX_DECODE_PIXELS = 8_000_000
    fun pages(inputs: List<String>, isCancelled: () -> Boolean, render: (Int, String) -> Unit) {
        require(inputs.isNotEmpty())
        inputs.forEachIndexed { i, path ->
            Dirs.checkActive(isCancelled)
            render(i, path)
            Dirs.checkActive(isCancelled)
        }
    }

    fun convert(inputs: List<String>, output: File, pageWidth: Int, pageHeight: Int,
                isCancelled: () -> Boolean) = Dirs.publish(output, isCancelled) { stage ->
        require(pageWidth > 0 && pageHeight > 0)
        val pdf = PdfDocument()
        try {
            pages(inputs, isCancelled) { index, path ->
                val bitmap = decodeForPage(path, pageWidth, pageHeight)
                    ?: error(Strings.t("decode_image_failed", File(path).name))
                try {
                    Dirs.checkActive(isCancelled)
                    val page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create())
                    try { drawCover(page.canvas, bitmap, pageWidth, pageHeight) }
                    finally { pdf.finishPage(page) }
                } finally { bitmap.recycle() }
            }
            stage.outputStream().use(pdf::writeTo)
        } finally { pdf.close() }
    }

    fun drawCover(canvas: Canvas, bitmap: Bitmap, w: Int, h: Int) {
        val (x, y, right, bottom) = crop(bitmap.width, bitmap.height, w, h)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, Rect(x,y,right,bottom), Rect(0,0,w,h), Paint(Paint.FILTER_BITMAP_FLAG))
    }
    fun crop(iw: Int, ih: Int, w: Int, h: Int): List<Int> {
        val cw = (ih.toLong() * w / h).coerceIn(1, iw.toLong()).toInt()
        val ch = (iw.toLong() * h / w).coerceIn(1, ih.toLong()).toInt()
        val x = (iw - cw) / 2
        val y = (ih - ch) / 2
        return listOf(x,y,x+cw,y+ch)
    }

    fun decodeForPage(path: String, pageW: Int, pageH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val orientation = readExifOrientation(path)
        val (orientedW, orientedH) = if (isTransposed(orientation)) {
            bounds.outHeight to bounds.outWidth
        } else {
            bounds.outWidth to bounds.outHeight
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(orientedW, orientedH, pageW, pageH)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(path, opts) ?: return null
        val oriented = applyExif(raw, orientation)
        if (oriented !== raw) raw.recycle()
        return oriented
    }

    private fun sampleSize(imgW: Int, imgH: Int, pageW: Int, pageH: Int): Int {
        var sample = 1
        var w = imgW
        var h = imgH
        while (w / 2 >= pageW && h / 2 >= pageH) {
            w /= 2
            h /= 2
            sample *= 2
        }
        while (w.toLong() * h > MAX_DECODE_PIXELS && sample < 16) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    internal fun readExifOrientation(path: String): Int =
        runCatching {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun isTransposed(orientation: Int): Boolean = orientation ==
        ExifInterface.ORIENTATION_TRANSPOSE ||
        orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        orientation == ExifInterface.ORIENTATION_TRANSVERSE ||
        orientation == ExifInterface.ORIENTATION_ROTATE_270

    internal fun applyExif(src: Bitmap, orientation: Int): Bitmap {
        val matrix = ExifTransform.matrix(orientation) ?: return src
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }
}
