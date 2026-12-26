package me.laumss.docucraft.grid

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale

/** Draw navigation directly so it also works in a host-owned resource context. */
private class PageArrow(ctx: Context, key: String) : View(ctx) {
    private val direction = if (key == "first" || key == "pre") -1f else 1f
    private val edge = key == "first" || key == "last"
    private val path = Path()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f
    }

    override fun onDraw(canvas: Canvas) {
        val scale = minOf(width, height) / 32f
        val saved = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(direction * scale, scale)
        pen.color = if (isEnabled) Color.BLACK else Color.rgb(169, 169, 169)
        if (edge) {
            canvas.drawLine(10f, -10f, 10f, 10f, pen)
            canvas.translate(-3f, 0f)
        }
        path.rewind()
        path.moveTo(-5f, -10f)
        path.lineTo(5f, 0f)
        path.lineTo(-5f, 10f)
        canvas.drawPath(path, pen)
        canvas.restoreToCount(saved)
    }
}

class HcPagePickerPager(ctx: Context, private val onPage: (Int) -> Unit) : LinearLayout(ctx) {
    private var current = 0
    private var count = 1
    private val icons = mutableMapOf<String, Pair<View, PageArrow>>()
    private val number = TextView(ctx)
    private val nav = LinearLayout(ctx)
    private val minNumberWidth = HcScale.px(ctx, 100)

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.TRANSPARENT)
        nav.apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
        addView(nav, LayoutParams(-1, HcScale.px(ctx, 72)))
        fun pageButton(key: String, label: String, action: () -> Unit): View = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            val icon = PageArrow(ctx, key).apply {
                contentDescription = label
            }
            addView(icon, LayoutParams(HcScale.px(ctx, 32), HcScale.px(ctx, 32)))
            icons[key] = this to icon
            setOnClickListener { if (isEnabled) action() }
        }
        val itemWidth = HcScale.px(ctx, 88)
        nav.addView(pageButton("first", Strings.t("picker_first_page")) { onPage(0) }, LayoutParams(itemWidth, -1))
        nav.addView(pageButton("pre", Strings.t("picker_previous_page")) { onPage(current - 1) }, LayoutParams(itemWidth, -1))
        nav.addView(View(ctx), LayoutParams(HcScale.px(ctx, 68), -1))
        number.apply {
            textSize = HcScale.sp(ctx, 16f)
            setTextColor(Color.rgb(45, 45, 45))
            setLineSpacing(0f, 1.12f)
            gravity = Gravity.CENTER
            maxLines = 1
            setHorizontallyScrolling(false)
        }
        nav.addView(number, LayoutParams(minNumberWidth, -1))
        nav.addView(View(ctx), LayoutParams(HcScale.px(ctx, 68), -1))
        nav.addView(pageButton("next", Strings.t("picker_next_page")) { onPage(current + 1) }, LayoutParams(itemWidth, -1))
        nav.addView(pageButton("last", Strings.t("picker_last_page")) { onPage(count - 1) }, LayoutParams(itemWidth, -1))
        update(0, 1)
    }

    fun update(page: Int, pageCount: Int) {
        count = pageCount.coerceAtLeast(1)
        current = page.coerceIn(0, count - 1)
        number.text = "${current + 1} / $count"
        fitNumberWidth()
        icons.forEach { (key, pair) ->
            val enabled = if (key == "first" || key == "pre") current > 0 else current + 1 < count
            pair.first.isEnabled = enabled
            pair.second.isEnabled = enabled
            pair.second.invalidate()
        }
    }

    /**
     * Measure the widest page label for this digit count (e.g. 88 / 88). A fixed width of 100 clips
     * 13 / 15. Relayout the row immediately when its width changes.
     */
    private fun fitNumberWidth() {
        val digits = "8".repeat(count.toString().length)
        val need = kotlin.math.ceil(number.paint.measureText("$digits / $digits")).toInt() +
            number.paddingLeft + number.paddingRight + HcScale.px(context, 8)
        val width = maxOf(minNumberWidth, need)
        val lp = number.layoutParams ?: return
        if (lp.width == width) return
        lp.width = width
        number.layoutParams = lp
        if (nav.width > 0 && nav.height > 0) {
            nav.measure(
                MeasureSpec.makeMeasureSpec(nav.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(nav.height, MeasureSpec.EXACTLY),
            )
            nav.layout(nav.left, nav.top, nav.right, nav.bottom)
            nav.invalidate()
        }
    }
}
