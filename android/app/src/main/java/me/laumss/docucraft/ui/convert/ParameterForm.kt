package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.*
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.ui.widgets.HcWidgets
import kotlin.math.roundToInt

/** Read the latest settings on each event to avoid a second slider silently undoing changes made by the first
 * one. [tracking] hears slider drags start (true) and end (false). */
internal class ParameterForm(
    val ctx: Context,
    val content: LinearLayout,
    private val read: () -> AppSettings,
    private val update: (AppSettings,Boolean) -> Unit,
    private val tracking: ((Boolean) -> Unit)? = null,
) {
    val settings get() = read()
    fun dp(n: Int) = HcScale.dp(ctx,n)
    fun t(key: String, vararg args: Any) = Strings.t(key,*args)
    fun edit(rebuild: Boolean = false, apply: AppSettings.() -> AppSettings) = update(apply(read()),rebuild)

    fun heading(key: String) {
        content.addView(HcWidgets.colHeader(ctx,t(key)))
    }

    /** The same settings and callbacks, adding views to [container]. */
    fun into(container: LinearLayout) = ParameterForm(ctx,container,read,update,tracking)

    fun space(height: Int = 12) = content.addView(Space(ctx), LinearLayout.LayoutParams(-1,dp(height)))

    fun select(key: String, options: List<String>, index: Int, apply: (Int) -> Unit) {
        val field = HcWidgets.selectField(ctx,t(key),options,index) { selected ->
            HcWidgets.dismissAllSelectPopups()
            apply(selected)
        }
        // Clip to the column on a narrow host, never stretch across the whole page.
        val box = object : FrameLayout(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = resolveSize(dp(230),widthMeasureSpec)
                super.onMeasure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),heightMeasureSpec)
            }
        }
        box.addView(field,FrameLayout.LayoutParams(-1,-2))
        content.addView(box,LinearLayout.LayoutParams(-2,-2).apply {
            if (content.childCount != 0) topMargin = dp(14)
            bottomMargin = dp(10)
        })
    }

    fun plus(key: String, detail: String, action: () -> Unit) {
        content.addView(HcWidgets.plusRow(ctx,t(key),action))
        if (detail.isNotBlank()) hint(detail).apply {
            setPadding(dp(38),0,0,dp(8))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
    }

    fun caption(message: String): TextView = TextView(ctx).apply {
        text = message
        textSize = HcScale.sp(ctx,13f)
        setTextColor(Color.DKGRAY)
        setPadding(0,dp(7),0,dp(9))
    }

    fun hint(message: String): TextView = caption(message).also { content.addView(it) }

    fun batchNavigation(count: Int, index: Int, go: (Int) -> Unit) {
        val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
        fun button(label: String, target: Int) = HcWidgets.textLink(ctx,label) { go(target) }.apply {
            isEnabled = target in 0 until count
            alpha = if (isEnabled) 1f else .35f
            gravity = Gravity.CENTER
            textSize = HcScale.sp(ctx,24f)
            setPadding(0, 0, 0, 0)
        }
        row.addView(button("‹", index - 1),LinearLayout.LayoutParams(dp(34),dp(36)))
        row.addView(caption("${index+1} / $count").apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 0); maxLines = 1 })
        row.addView(button("›", index + 1),LinearLayout.LayoutParams(dp(34),dp(36)))
        content.addView(row, LinearLayout.LayoutParams(-2, -2))
    }

    fun link(label: String, click: () -> Unit) = HcWidgets.outlinedButton(ctx,label,click).also {
        it.isSingleLine = false
        content.addView(it,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) })
    }

    fun toggle(key: String, checked: Boolean, change: (Boolean) -> Unit) {
        var value = checked
        lateinit var row: LinearLayout
        row = HcWidgets.checkRow(ctx,t(key)) {
            value = !value
            HcWidgets.setCheckChecked(row,value)
            change(value)
        }
        HcWidgets.setCheckChecked(row,value)
        content.addView(row)
    }

    fun choices(labels: List<String>, active: Int, columns: Int = 3, select: (Int) -> Unit) {
        labels.indices.chunked(columns).forEach { indices ->
            val row = LinearLayout(ctx)
            for (index in indices) {
                val action = { select(index) }
                val button = if (active == index) HcWidgets.filledButton(ctx,labels[index],action)
                    else HcWidgets.outlinedButton(ctx,labels[index],action)
                button.isSingleLine = false
                button.maxLines = 2
                row.addView(button, LinearLayout.LayoutParams(0,-2,1f).apply {
                    if (index != indices.last()) marginEnd = dp(8)
                })
            }
            content.addView(row, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(8) })
        }
    }

    fun step(key: String, initial: Int, range: IntRange, format: (Int) -> String = { it.toString() },
             change: (Int) -> Unit) {
        var value = initial.coerceIn(range)
        lateinit var row: LinearLayout
        fun sync() {
            HcWidgets.stepperValueLabel(row)?.text = format(value)
            HcWidgets.setStepperProgress(row, ((value-range.first)*100f/(range.last-range.first)).roundToInt())
        }
        fun changeTo(new: Int) {
            val adjusted = new.coerceIn(range)
            if (adjusted != value) {
                value = adjusted
                sync()
                change(value)
            }
        }
        row = HcWidgets.textStepperRow(ctx,t(key),{ changeTo(value-1) },{ changeTo(value+1) },onSliderProgress = {
            changeTo(range.first + ((range.last-range.first)*it/100f).roundToInt())
        },onTracking = tracking)
        sync()
        content.addView(row)
    }
}
