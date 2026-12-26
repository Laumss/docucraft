package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.host.HcScale

/** One line of plain-text choices sharing the width. The selected one is bold and underlined; no boxes. */
internal fun choiceRow(ctx: Context, labels: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
    val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    val items = labels.map { label ->
        TextView(ctx).apply {
            text = label
            contentDescription = label
            textSize = HcScale.sp(ctx, 16f)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            val pad = HcScale.dp(ctx, 10)
            setPadding(pad / 2, pad, pad / 2, pad)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
    }
    fun mark(index: Int) = items.forEachIndexed { i, item ->
        item.isSelected = i == index
        item.typeface = Typeface.create(Typeface.DEFAULT, if (i == index) Typeface.BOLD else Typeface.NORMAL)
        item.paint.isUnderlineText = i == index
        item.invalidate()
    }
    items.forEachIndexed { index, item ->
        item.setOnClickListener {
            mark(index)
            onSelect(index)
        }
        row.addView(item)
    }
    mark(selected)
    return row
}
