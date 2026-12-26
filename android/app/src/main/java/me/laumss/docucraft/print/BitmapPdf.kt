package me.laumss.docucraft.print

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.File
import me.laumss.docucraft.common.Dirs

/** Bitmap and vector output share paper geometry, rotation, gutters and note margins. */
internal object BitmapPdf {
    fun write(
        paths: List<String>, paper: String, layout: String, outputPath: String, landscape: Boolean,
        marginMm: Int, isCancelled: () -> Boolean,
    ) {
        require(paths.isNotEmpty())
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = 0.5f
            color = Color.rgb(180, 180, 180)
        }
        val pdf = PdfDocument()
        try {
            var index = 0
            var number = 0
            while (index < paths.size) {
                Dirs.checkActive(isCancelled)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                if (layout == "noteblank") BitmapFactory.decodeFile(paths[index], bounds)
                val sheet = PrintSheetLayout.sheetFor(
                    paper, layout, landscape, bounds.outWidth > bounds.outHeight, marginMm,
                )
                val page = pdf.startPage(
                    PdfDocument.PageInfo.Builder(sheet.widthPoints, sheet.heightPoints, ++number).create(),
                )
                try {
                    for (cell in sheet.cells) {
                        if (index == paths.size) break
                        Dirs.checkActive(isCancelled)
                        val bitmap = requireNotNull(BitmapFactory.decodeFile(paths[index++]))
                        try {
                            val matrix = PrintSheetLayout.pageToCellMatrix(
                                bitmap.width, bitmap.height, cell, sheet.rotate90, sheet.stretchContent,
                            )
                            page.canvas.drawBitmap(bitmap, matrix, paint)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    sheet.dividers.forEach { page.canvas.drawLine(it[0], it[1], it[2], it[3], rule) }
                } finally {
                    pdf.finishPage(page)
                }
            }
            Dirs.publish(File(outputPath), isCancelled) { file -> file.outputStream().use(pdf::writeTo) }
        } finally {
            pdf.close()
        }
    }
}
