package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale

/** Place the fine-tuning controls on a separate panel page. */
internal class FineTuneSection(
    ctx: Context, expanded: Boolean, modified: Int,
    onToggle: (Boolean) -> Unit, onReset: () -> Unit,
) {
    val view = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = if (expanded) View.VISIBLE else View.GONE
    }

    init {
        fun text(value: String, bold: Boolean, weight: Float = 0f) = TextView(ctx).apply {
            text = value
            textSize = HcScale.sp(ctx, 16f)
            setTextColor(Color.BLACK)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                if (weight > 0) 0 else LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, weight,
            )
        }
        val badge = if (modified == 0) Strings.t("fine_tune_default") else Strings.t("fine_tune_modified", modified)
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = HcScale.dp(ctx, 12)
            setPadding(0, pad, 0, pad)
            isClickable = true
            setOnClickListener { onToggle(!expanded) }
            addView(text(Strings.t("fine_tune"), true, 1f))
            addView(text(badge, false).apply { setPadding(0, 0, HcScale.dp(ctx, 12), 0) })
            addView(text(if (expanded) "▾" else "▸", true))
        }
        view.addView(header)
        if (expanded && modified > 0) {
            view.addView(HcWidgets.underlinedTextLink(ctx, Strings.t("fine_tune_reset"), onReset).apply {
                gravity = Gravity.START
            })
        }
        view.addView(body)
    }
}
