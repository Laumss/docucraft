package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.widget.EditText
import me.laumss.docucraft.host.HcScale

/** Use a steady cursor on e-ink to avoid periodic refreshes from Android's blinking cursor. */
open class EinkEditText(ctx: Context) : EditText(ctx) {
    private val caretPaint = Paint()

    init {
        isCursorVisible = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = layout ?: return
        val offset = selectionStart
        if (!isFocused || offset < 0 || offset != selectionEnd) return
        val line = layout.getLineForOffset(offset)
        val vSpace = height - extendedPaddingTop - extendedPaddingBottom
        val verticalOffset = when (gravity and Gravity.VERTICAL_GRAVITY_MASK) {
            Gravity.CENTER_VERTICAL -> ((vSpace - layout.height) / 2).coerceAtLeast(0)
            Gravity.BOTTOM -> (vSpace - layout.height).coerceAtLeast(0)
            else -> 0
        }
        val fm = paint.fontMetrics
        val baseline = extendedPaddingTop + verticalOffset + layout.getLineBaseline(line).toFloat()
        val x = compoundPaddingLeft + layout.getPrimaryHorizontal(offset)
        val w = HcScale.px(context, 3).coerceAtLeast(2).toFloat()
        caretPaint.color = currentTextColor
        canvas.drawRect(x, baseline + fm.ascent, x + w, baseline + fm.descent, caretPaint)
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        invalidate()
    }
}
