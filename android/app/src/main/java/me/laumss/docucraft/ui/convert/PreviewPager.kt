package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale

/** Fullscreen has separate side arrows. Detail keeps all four actions together on the left. */
internal class PreviewPager(
    ctx: Context,
    previous: (() -> Unit)? = null,
    next: (() -> Unit)? = null,
) : LinearLayout(ctx) {
    private fun dp(n: Int) = HcScale.dp(context, n)
    private val label = TextView(ctx).apply {
        textSize = HcScale.sp(ctx, 14f)
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        maxLines = 1
        setHorizontallyScrolling(false)
        ellipsize = TextUtils.TruncateAt.MIDDLE
        setPadding(dp(6), 0, dp(6), 0)
    }
    private val first = arrow("first", "picker_first_page")
    private val back = previous?.let { action -> arrow("pre", "picker_previous_page").apply { setOnClickListener { action() } } }
    private val forward = next?.let { action -> arrow("next", "picker_next_page").apply { setOnClickListener { action() } } }
    private val last = arrow("last", "picker_last_page")

    init {
        gravity = if (back == null) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL
        visibility = GONE
        fun button(box: View) = addView(box, LayoutParams(dp(38), -1))
        button(first)
        back?.let { button(it) }
        addView(label, LayoutParams(-2, -1))
        forward?.let { button(it) }
        button(last)
    }

    private fun arrow(key: String, description: String) = FrameLayout(context).apply {
        contentDescription = Strings.t(description)
        addView(FullscreenPagerArrow(context, key), FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER))
    }

    fun setUnitActions(prev: () -> Unit, next: () -> Unit, pick: (() -> Unit)? = null) {
        first.setOnClickListener { prev() }
        last.setOnClickListener { next() }
        if (pick != null) label.setOnClickListener { pick() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - dp(38) * (childCount - 1)).coerceAtLeast(0)
        if (label.maxWidth != available) label.maxWidth = available
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(state: FullscreenNavState) {
        visibility = if (state.visible) VISIBLE else GONE
        label.text = state.label
        fun enable(box: FrameLayout?, enabled: Boolean) {
            box ?: return
            box.isEnabled = enabled
            box.getChildAt(0).isEnabled = enabled
            box.getChildAt(0).invalidate()
        }
        enable(first, state.canPrevUnit)
        enable(back, state.canPrevPage)
        enable(forward, state.canNextPage)
        enable(last, state.canNextUnit)
    }
}
