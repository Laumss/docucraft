package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.host.HcScale

/** A row of paper samples shared by typography and print imposition. */
internal class PaperCards(
    ctx: Context,
    labels: List<String>,
    selected: Int,
    art: (Int) -> View,
    onSelect: (Int) -> Unit,
) : LinearLayout(ctx) {
    private val sheets = labels.mapIndexed { i, name ->
        val sheet = Paper(ctx, art(i))
        val cell = LinearLayout(ctx).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            contentDescription = name
            setOnClickListener { onSelect(i) }
            addView(sheet, LayoutParams(-2, -2))
            addView(TextView(ctx).apply {
                text = name
                textSize = HcScale.noteSp(ctx, 32)
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0,HcScale.px(ctx,8),0,0)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnClickListener { onSelect(i) }
            }, LayoutParams(-1,-2))
        }
        addView(cell, LayoutParams(0,-2,1f))
        sheet
    }

    init {
        orientation = HORIZONTAL
        isBaselineAligned = false
        select(selected)
    }

    fun select(index: Int) {
        sheets.forEachIndexed { i, sheet ->
            getChildAt(i).isSelected = i == index
            sheet.invalidate()
        }
    }

    /** Cap each 3:4 sheet at 252 × 336 design pixels and leave the outer selection gap. */
    private class Paper(ctx: Context, drawing: View) : FrameLayout(ctx) {
        private val gap = HcScale.px(ctx,16)
        private val edge = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
        }

        init {
            setPadding(gap,gap,gap,gap)
            addView(drawing, LayoutParams(-1,-1))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = resolveSize(HcScale.px(context,252) + 2 * gap,widthMeasureSpec)
            val h = (w - 2 * gap).coerceAtLeast(0) * 4 / 3 + 2 * gap
            super.onMeasure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h,MeasureSpec.EXACTLY))
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            fun border(inset: Int, weight: Int) {
                edge.strokeWidth = HcScale.px(context,weight).coerceAtLeast(1).toFloat()
                val margin = inset + edge.strokeWidth / 2
                canvas.drawRect(margin,margin,width-margin,height-margin,edge)
            }
            border(gap,2)
            if (isSelected) border(0,6)
        }
    }
}
