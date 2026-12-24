package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.TextView

internal class HcSwitchMark(ctx: Context) : View(ctx) {
    var checked = false
        set(value) {
            if (field == value) return
            field = value
            stateLabel?.text = if (value) "ON" else "OFF"
            invalidate()
        }

    var stateLabel: TextView? = null
        set(value) {
            field = value
            value?.text = if (checked) "ON" else "OFF"
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val u = height / 60f
        val stroke = 4f * u
        val r = height / 2f
        rect.set(stroke / 2, stroke / 2, width - stroke / 2, height - stroke / 2)
        paint.style = Paint.Style.FILL
        paint.color = if (checked) Color.BLACK else Color.WHITE
        canvas.drawRoundRect(rect, r - stroke / 2, r - stroke / 2, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.color = Color.BLACK
        canvas.drawRoundRect(rect, r - stroke / 2, r - stroke / 2, paint)
        val cx = if (checked) width - r else r
        paint.style = Paint.Style.FILL
        paint.color = if (checked) Color.WHITE else Color.BLACK
        canvas.drawCircle(cx, r, 20f * u, paint)
    }
}
