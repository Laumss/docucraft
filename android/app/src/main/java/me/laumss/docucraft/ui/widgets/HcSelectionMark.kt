package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Keep a white backing behind the mark even when drawn on a dark page. */
internal object HcSelectionArtwork {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(canvas: Canvas, selected: Boolean, bounds: RectF) {
        val size = minOf(bounds.width(), bounds.height())
        if (size <= 0f) return
        val saved = canvas.save()
        canvas.translate(bounds.centerX(), bounds.centerY())
        canvas.scale(size / 32f, size / 32f)
        pen.style = Paint.Style.FILL
        pen.color = Color.WHITE
        canvas.drawRoundRect(-16f, -16f, 16f, 16f, 4f, 4f, pen)
        pen.color = Color.BLACK
        pen.strokeWidth = 2f
        pen.style = if (selected) Paint.Style.FILL else Paint.Style.STROKE
        canvas.drawRoundRect(-14f, -14f, 14f, 14f, 3f, 3f, pen)
        if (selected) {
            pen.color = Color.WHITE
            pen.strokeWidth = 3f
            pen.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(-8f, 0f, -2f, 6f, pen)
            canvas.drawLine(-2f, 6f, 9f, -7f, pen)
        }
        canvas.restoreToCount(saved)
    }
}

internal class HcSelectionMark(ctx: Context) : View(ctx) {
    var checked = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private val bounds = RectF()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        HcSelectionArtwork.draw(canvas, checked, bounds)
    }
}
