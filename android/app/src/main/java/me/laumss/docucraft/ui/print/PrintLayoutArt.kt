package me.laumss.docucraft.ui.print

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View

/** Print layout thumbnails on the shared 252 × 336 paper face. */
internal class PrintLayoutArt(ctx: Context, private val layout: String) : View(ctx) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        textSize = 30f
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(width / 252f, height / 336f)
        val columns = if (layout == "4up") 2 else 1
        val rows = if (layout == "single") 1 else 2
        val cellWidth = (252f - 40f - 14f * (columns - 1)) / columns
        val cellHeight = (336f - 48f - 14f * (rows - 1)) / rows
        val minStroke = 252f / width
        for (row in 0 until rows) for (column in 0 until columns) {
            if (layout == "noteblank" && row == 1) continue
            val x = 20f + column * (cellWidth + 14f)
            val y = 24f + row * (cellHeight + 14f)
            stroke.strokeWidth = maxOf(2f, minStroke)
            canvas.drawRect(x, y, x + cellWidth, y + cellHeight, stroke)
            var line = y + 16f
            if (layout == "2up" || layout == "2upr") {
                val page = if (layout == "2up") row + 1 else 2 - row
                canvas.drawRect(x + 12f, y + 12f, x + 56f, y + 56f, badge)
                val baseline = y + 34f - (number.descent() + number.ascent()) / 2f
                canvas.drawText(page.toString(), x + 34f, baseline, number)
                line = y + 70f
            }
            stroke.strokeWidth = maxOf(3f, minStroke)
            while (line <= y + cellHeight - 12f) {
                canvas.drawLine(x + 12f, line, x + cellWidth - 12f, line, stroke)
                line += 18f
            }
        }
        canvas.restore()
    }
}
