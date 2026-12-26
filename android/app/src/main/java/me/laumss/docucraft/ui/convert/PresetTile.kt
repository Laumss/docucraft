package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import me.laumss.docucraft.host.HcScale

/** Selection uses the same footprint as an ordinary tile, with a check in the upper corner. */
internal class PresetTile(ctx: Context, private val framed: Boolean) : LinearLayout(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corner = Path()
    private val fold = HcScale.dp(ctx, 10).toFloat()
    private val thin = HcScale.px(ctx, 2).coerceAtLeast(1).toFloat()
    private val thick = HcScale.px(ctx, 6).coerceAtLeast(2).toFloat()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setWillNotDraw(false)
    }

    // Cap the space above the caption on tall screens. Let the drawing shrink first on short ones.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val glyph = getChildAt(0)
        if (glyph is PresetGlyph) {
            val room = MeasureSpec.getSize(heightMeasureSpec) - HcScale.dp(context, if (orientation == HORIZONTAL) 12 else 34)
            glyph.layoutParams.height = room.coerceIn(1, HcScale.dp(context, 52))
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        if (!framed && !isSelected) return
        paint.color = if (isSelected) Color.BLACK else Color.BLACK
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (isSelected) thick else thin
        val inset = paint.strokeWidth / 2
        val radius = HcScale.dp(context, 5).toFloat()
        if (isSelected) {
            paint.style = Paint.Style.FILL
            paint.color = PANEL_GRAY
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.color = Color.BLACK
        }
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, paint)
        if (isSelected) {
            val x = width - fold * 1.5f
            val y = if (orientation == HORIZONTAL) (height - fold) / 2 else fold * .45f
            corner.rewind()
            corner.moveTo(x, y + fold * .5f)
            corner.lineTo(x + fold * .35f, y + fold * .85f)
            corner.lineTo(x + fold, y + fold * .1f)
            paint.strokeWidth = thick * .65f
            canvas.drawPath(corner, paint)
        }
    }
}

/** Small line drawings for the built-in layouts. Use the same strokes in both selection states. */
internal class PresetGlyph(ctx: Context, private val key: String) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val limit = HcScale.dp(ctx, 46).toFloat()

    override fun onDraw(canvas: Canvas) {
        val scale = minOf(width / 40f, height / 44f, limit / 44f)
        if (scale <= 0f) return
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        fun line(x: Int, y: Int, u: Int, v: Int) =
            canvas.drawLine(x.toFloat(), y.toFloat(), u.toFloat(), v.toFloat(), paint)
        fun box(x: Int, y: Int, u: Int, v: Int) =
            canvas.drawRect(x.toFloat(), y.toFloat(), u.toFloat(), v.toFloat(), paint)
        paint.color = Color.BLACK
        paint.strokeWidth = maxOf(1.5f, 1f / scale)
        paint.style = if (key == "invert") Paint.Style.FILL else Paint.Style.STROKE
        when (key) {
            "spread" -> {
                box(-19, -13, 19, 13)
                line(0, -13, 0, 13)
                for (y in -8..8 step 4) {
                    line(-16, y, -3, y)
                    line(3, y, 16, y)
                }
            }
            "rtl", "ltr" -> {
                if (key == "rtl") canvas.scale(-1f, 1f)
                line(-14, 0, 14, 0)
                line(5, -9, 14, 0)
                line(5, 9, 14, 0)
            }
            "keep" -> {
                box(-15, -19, 15, 19)
                box(-11, -15, 11, 1)
                box(-11, 5, 11, 15)
            }
            "merge", "split" -> {
                box(-19, -13, -2, 13)
                box(2, -13, 19, 13)
                repeat(2) {
                    val tip = if (key == "merge") 5 else 16
                    val tail = 21 - tip
                    val wing = if (key == "merge") 10 else 11
                    line(tail, 0, tip, 0)
                    line(wing, -5, tip, 0)
                    line(wing, 5, tip, 0)
                    canvas.scale(-1f, 1f)
                }
            }
            else -> {
                box(-15, -19, 15, 19)
                paint.strokeWidth = if (key == "darken") 2.8f else maxOf(1.2f, 1f / scale)
                if (key == "invert") paint.color = Color.WHITE
                when (key) {
                    "compact" -> {
                        for (y in -6..6 step 4) line(-11, y, 11, y)
                        for (side in listOf(-1, 1)) {
                            line(0, side * 17, 0, side * 9)
                            line(-4, side * 13, 0, side * 9)
                            line(4, side * 13, 0, side * 9)
                        }
                    }
                    "vertical" -> for (x in -10..10 step 5) line(x, -14, x, if (x == -10) 5 else 14)
                    "columns" -> for (y in -14..14 step 4) {
                        line(-11, y, -2, y)
                        line(2, y, 11, y)
                    }
                    "note" -> {
                        for (y in -14..14 step 4) line(-11, y, 3, y)
                        for (y in -14..14 step 5) line(7, y, 7, y + 2)
                    }
                    else -> {
                        val gap = when (key) { "web" -> 3; "fresh" -> 7; "publish" -> 4; else -> 5 }
                        for (y in -14..14 step gap) line(-11, y, if (y + gap > 14) 3 else 11, y)
                    }
                }
            }
        }
        canvas.restore()
    }
}
