package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.HcWidgets.SelectFieldRefs
import me.laumss.docucraft.ui.widgets.HcWidgets.selectFieldRefs
import me.laumss.docucraft.ui.widgets.HcWidgets.setSelectFieldValue

/** Separate dropdown entries with full-width dashed rules. */
private class DashedHLine(ctx: Context) : View(ctx) {
    private val paint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        isAntiAlias = false
        strokeWidth = HcScale.px(ctx, 2).toFloat().coerceAtLeast(1f)
        pathEffect = DashPathEffect(
            floatArrayOf(HcScale.px(ctx, 10).toFloat(), HcScale.px(ctx, 8).toFloat()),
            0f,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        canvas.drawLine(0f, y, width.toFloat(), y, paint)
    }
}

private fun dashedDivider(ctx: Context): View =
    DashedHLine(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, HcScale.px(ctx, 3))
    }

/** Track active dropdowns for dismissal on panel close or switch. */
private val activeSelectPopups = ArrayList<PopupWindow>()

internal fun dismissSelectPopups() {
    val copy = activeSelectPopups.toList()
    activeSelectPopups.clear()
    copy.forEach { popup ->
        runCatching { popup.dismiss() }.onFailure { AppLog.w("HcWidgets", "Popup dismissal failed", it) }
    }
}

internal fun selectFieldLabel(ctx: Context, label: String) = TextView(ctx).apply {
    text = label
    textSize = HcScale.sp(ctx, 15.5f)
    setTextColor(Color.BLACK)
    setPadding(0, 0, 0, HcScale.dp(ctx, 8))
}

internal fun buildSelectField(
    ctx: Context,
    label: String,
    options: List<String>,
    selected: Int,
    listLabels: List<String>? = null,
    listDetails: List<String>? = null,
    onSelect: (Int) -> Unit,
): LinearLayout {
    fun d(v: Int) = HcScale.dp(ctx, v)
    val refs: SelectFieldRefs
    val field = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }
    if (label.isNotEmpty()) {
        field.addView(selectFieldLabel(ctx, label))
    }
    val value = TextView(ctx).apply {
        textSize = HcScale.noteSp(ctx, 34)
        setTextColor(Color.BLACK)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    // Build the list in advance but attach it only while expanded.
    val list = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
    }
    val dots = ArrayList<View>(options.size)
    lateinit var box: LinearLayout
    val rows = listLabels ?: options
    options.forEachIndexed { index, option ->
        if (index > 0) list.addView(dashedDivider(ctx))
        val dot = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                HcScale.px(ctx, 16), HcScale.px(ctx, 16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            visibility = View.INVISIBLE
        }
        dots.add(dot)
        list.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = HcScale.px(ctx, 88)
            setPadding(HcScale.px(ctx, 30), 0, HcScale.px(ctx, 30), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            addView(TextView(ctx).apply {
                text = rows.getOrElse(index) { option }
                textSize = HcScale.noteSp(ctx, 34)
                setTextColor(Color.BLACK)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            listDetails?.getOrNull(index)?.let { spec ->
                addView(TextView(ctx).apply {
                    text = spec
                    textSize = HcScale.noteSp(ctx, 34)
                    setTextColor(Color.BLACK)
                    maxLines = 1
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = HcScale.px(ctx, 16) }
                })
            }
            addView(dot)
            setOnClickListener {
                selectFieldRefs(field)?.popup?.dismiss()
                onSelect(index)
            }
        })
    }
    val caret = TextView(ctx).apply {
        text = "▼"
        textSize = HcScale.noteSp(ctx, 22)
        setTextColor(Color.BLACK)
    }
    box = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = HcScale.px(ctx, 88)
        setPadding(HcScale.px(ctx, 30), 0, HcScale.px(ctx, 30), 0)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(HcScale.px(ctx, 3), Color.BLACK)
            cornerRadius = 0f
        }
        addView(value)
        addView(caret)
        setOnClickListener { toggleSelectPopup(ctx, field) }
    }
    field.addView(box)
    refs = SelectFieldRefs(box, value, caret, list, dots, options, selected)
    field.tag = refs
    setSelectFieldValue(field, selected)
    return field
}

/** Align the popup below the field and match its width. */
private fun toggleSelectPopup(ctx: Context, field: LinearLayout) {
    val refs = selectFieldRefs(field) ?: return
    if (refs.popup?.isShowing == true) {
        refs.popup?.dismiss()
        return
    }
    dismissSelectPopups()
    val boxW = refs.box.width
    if (boxW <= 0) return
    fun d(v: Int) = HcScale.dp(ctx, v)
    val gap = d(4)
    val maxH = d(400)
    refs.list.measure(
        View.MeasureSpec.makeMeasureSpec(boxW, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
    )
    val contentH = minOf(refs.list.measuredHeight, maxH)
    val stroke = HcScale.px(ctx, 3)
    val border = FrameLayout(ctx).apply {
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(stroke, Color.BLACK)
            cornerRadius = 0f
        }
        setPadding(stroke, stroke, stroke, stroke)
    }
    (refs.list.parent as? ViewGroup)?.removeView(refs.list)
    val scroll = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }
    scroll.addView(refs.list)
    border.addView(scroll)
    val popupH = contentH + stroke * 2
    val popup = PopupWindow(border, boxW, popupH, true).apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        isOutsideTouchable = true
        animationStyle = 0
        setOnDismissListener {
            activeSelectPopups.remove(this)
            if (refs.popup === this) refs.popup = null
            applySelectOpenVisual(refs, false)
        }
    }
    refs.popup = popup
    activeSelectPopups.add(popup)
    applySelectOpenVisual(refs, true)
    val loc = IntArray(2)
    refs.box.getLocationOnScreen(loc)
    val screenH = refs.box.rootView.height.takeIf { it > 0 } ?: ctx.resources.displayMetrics.heightPixels
    val below = screenH - (loc[1] + refs.box.height) - gap
    val above = loc[1] - gap
    if (below < popupH && above > below) {
        popup.showAtLocation(refs.box, Gravity.NO_GRAVITY, loc[0], above - popupH)
    } else {
        popup.showAsDropDown(refs.box, 0, gap)
    }
}

/** Flip only the arrow when expanded. Keep black text on white. */
private fun applySelectOpenVisual(refs: SelectFieldRefs, open: Boolean) {
    refs.caret.text = if (open) "▲" else "▼"
}
