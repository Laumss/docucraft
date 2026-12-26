package me.laumss.docucraft.convert

import android.graphics.*
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.translate.BilingualText
import java.io.Closeable

/** Deliberately has no document path, translation client or remote peer. */
class SamplePreview(private val device: Pair<Int,Int>? = null) : Closeable {
    data class Sheet(val bitmap: Bitmap? = null, val pages: Int = 1, val text: String? = null,
                     val secondBitmap: Bitmap? = null)
    private val queue = WorkQueue("DocuCraft-preview")

    fun request(settings: AppSettings, mode: Mode, page: Int, twoPages: Boolean = false,
                callback: (Result<Sheet>) -> Unit) {
        queue.submit(80, { runCatching { render(settings, mode, page, twoPages) } }, callback)
    }

    private fun render(settings: AppSettings, mode: Mode, page: Int, twoPages: Boolean): Sheet {
        if (mode == Mode.BILINGUAL_TXT) return Sheet(text = BilingualText.preview())
        val (w,h) = settings.previewPageSize(mode, device)
        val opts = settings.options(mode, device).apply {
            put("pdfOcr", false)
            put("keepSession", true)
        }.toString()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var second: Bitmap? = null
        try {
            val pages = when (mode) {
                Mode.COMIC -> DocConverter.nativePreviewComic(opts, page, bitmap)
                Mode.PDF_RASTER -> DocConverter.nativePreviewPdfTone(opts, bitmap)
                Mode.IMAGE_PDF -> {
                    val source = template()
                    try { ImagePdfConverter.drawCover(Canvas(bitmap), source, w, h) }
                    finally { source.recycle() }
                    1
                }
                else -> DocConverter.nativePreviewText(opts, Strings.locale(), bitmap)
            }
            PreviewLog.debug { "sample.result mode=$mode page=${page + 1} target=${w}x$h result=$pages" }
            if (pages < 0) DocConverter.checkCode(-pages)
            if (twoPages && w <= h && mode == Mode.COMIC && pages > page + 1) {
                val companion = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val code = DocConverter.nativePreviewComic(opts, page + 1, companion)
                if (code >= 0) second = companion else {
                    PreviewLog.warn { "sample.companion page=${page + 2} status=${-code} fallback=single" }
                    companion.recycle()
                }
            }
            return Sheet(bitmap, pages, secondBitmap = second)
        } catch (e: Throwable) {
            bitmap.recycle()
            second?.recycle()
            throw e
        }
    }
    override fun close() = queue.close()

    // Off-centre sun and registration marks make both crop axes easy to see.
    private fun template(): Bitmap = Bitmap.createBitmap(1200, 1200, Bitmap.Config.ARGB_8888).also {
        val canvas = Canvas(it)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(240,240,240))
        pen.color = Color.WHITE
        canvas.drawCircle(800f, 380f, 165f, pen)
        for (layer in 0..2) {
            val y = 510f + layer * 120
            val gray = 185 - 55 * layer
            pen.color = Color.rgb(gray,gray,gray)
            val path = Path().apply {
                moveTo(0f, y)
                cubicTo(450f, y - 380, 700f, y + 380, 1200f, y - 30)
                lineTo(1200f,1200f)
                lineTo(0f,1200f)
                close()
            }
            canvas.drawPath(path, pen)
        }
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = 3f
        pen.color = Color.BLACK
        for (i in 50..200 step 50) canvas.drawRect(i.toFloat(), i.toFloat(),1200f-i,1200f-i, pen)
    }
}
