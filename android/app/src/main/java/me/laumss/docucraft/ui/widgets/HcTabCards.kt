package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.host.HcScale

/** One row of tab cards in a black frame: the selected card is black with white text, the others white with black text. */
internal fun tabCards(ctx: Context, labels: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
    val line = maxOf(1, HcScale.dp(ctx, 2))
    val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(line, Color.BLACK)
        }
        setPadding(line, line, line, line)
    }
    val cards = ArrayList<TextView>()
    labels.forEachIndexed { index, label ->
        if (index > 0) row.addView(View(ctx).apply { setBackgroundColor(Color.BLACK) },
            LinearLayout.LayoutParams(maxOf(1, line / 2), LinearLayout.LayoutParams.MATCH_PARENT))
        val card = TextView(ctx).apply {
            text = label
            contentDescription = label
            textSize = HcScale.sp(ctx, 15f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            val padX = HcScale.dp(ctx, 4)
            val padY = HcScale.dp(ctx, 10)
            setPadding(padX, padY, padX, padY)
        }
        cards.add(card)
        row.addView(card, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
    fun mark(chosen: Int) = cards.forEachIndexed { i, card ->
        val on = i == chosen
        card.isSelected = on
        card.setBackgroundColor(if (on) Color.BLACK else Color.WHITE)
        card.setTextColor(if (on) Color.WHITE else Color.BLACK)
        card.typeface = Typeface.create(Typeface.DEFAULT, if (on) Typeface.BOLD else Typeface.NORMAL)
    }
    cards.forEachIndexed { index, card ->
        card.setOnClickListener {
            mark(index)
            onSelect(index)
        }
    }
    mark(selected)
    return row
}
