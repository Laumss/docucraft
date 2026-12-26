package me.laumss.docucraft.ui.print

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.HcWidgets

/** Use a transparent backdrop and the paper style dialog's frame for per-page copies. */
class CopiesDialog(
    private val ctx: Context,
    private val parent: FrameLayout,
) {
    private var overlay: FrameLayout? = null
    private var rowsContainer: LinearLayout? = null
    private var titleView: TextView? = null

    // Selected pages and callbacks for reading and writing copy counts.
    private val draft = mutableMapOf<Int, Int>()
    private var pages: List<Int> = emptyList()
    private var copiesOf: (Int) -> Int = { 1 }
    private var onCopiesChanged: ((Int, Int) -> Unit)? = null
    private var canInteract: () -> Boolean = { true }

    private fun dp(v: Int) = HcScale.dp(ctx, v)
    private fun sp(v: Float) = HcScale.sp(ctx, v)

    fun attach() {
        if (overlay != null) return
        val bg = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
            visibility = View.INVISIBLE
            setOnClickListener { dismiss() }
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            HcWidgets.applyPanelCard(this)
            layoutParams = FrameLayout.LayoutParams(
                dp(520), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ).apply {
                topMargin = dp(60)
                bottomMargin = dp(60)
            }
            isClickable = true
        }

        titleView = TextView(ctx).apply {
            textSize = sp(17f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(28), dp(22), dp(28), dp(10))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        card.addView(titleView)
        card.addView(HcWidgets.divider(ctx, false))

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(360))
        }
        bg.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val h = bottom - top
            if (h > 0 && h != oldBottom - oldTop) {
                val targetH = minOf(dp(360), (h - dp(210)).coerceAtLeast(dp(180)))
                val lp = scroll.layoutParams as? LinearLayout.LayoutParams
                if (lp != null && lp.height != targetH) {
                    bg.post {
                        lp.height = targetH
                        scroll.layoutParams = lp
                    }
                }
            }
        }
        rowsContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(6), dp(28), dp(6))
        }
        scroll.addView(rowsContainer)
        card.addView(scroll)

        card.addView(HcWidgets.divider(ctx, false))
        card.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // textLink reserves px(10) of bottom padding for the underline.
            setPadding(dp(28), dp(12) + HcScale.px(ctx, 10), dp(28), dp(12))
            addView(HcWidgets.textLink(ctx, Strings.t("cancel")) { dismiss() })
            addView(HcWidgets.textLink(ctx, Strings.t("done")) {
                if (canInteract()) draft.forEach { (page, value) -> onCopiesChanged?.invoke(page, value) }
                dismiss()
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(28) })
        })

        bg.addView(card)
        overlay = bg
        parent.addView(bg)
    }

    val isShowing: Boolean get() = overlay?.visibility == View.VISIBLE

    /**
     * @param title Document name appended to the dialog title.
     * @param pages Selected page indices, zero-based and sorted.
     * @param copiesOf Current copy count for a page.
     * @param onCopiesChanged Receives (page, newCopies) after an edit.
     */
    fun show(
        title: String,
        pages: List<Int>,
        copiesOf: (Int) -> Int,
        canInteract: () -> Boolean = { true },
        onCopiesChanged: (Int, Int) -> Unit,
    ) {
        attach()
        draft.clear()
        this.pages = pages
        this.copiesOf = copiesOf
        this.canInteract = canInteract
        this.onCopiesChanged = onCopiesChanged
        titleView?.text = Strings.t("copies_title", title)
        rebuildRows()
        overlay?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }
    }

    fun dismiss() {
        overlay?.visibility = View.INVISIBLE
        draft.clear()
        pages = emptyList()
        copiesOf = { 1 }
        onCopiesChanged = null
    }

    fun destroy() {
        dismiss()
        overlay?.let { parent.removeView(it) }
        overlay = null
        rowsContainer = null
        titleView = null
    }

    private fun rebuildRows() {
        val container = rowsContainer ?: return
        container.removeAllViews()
        if (pages.isEmpty()) {
            container.addView(TextView(ctx).apply {
                text = Strings.t("copies_empty")
                textSize = sp(13f)
                setTextColor(Color.BLACK)
                setPadding(0, dp(18), 0, dp(18))
            })
            return
        }
        pages.forEach { page ->
            container.addView(buildRow(page))
        }
    }

    private fun buildRow(page: Int): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        row.addView(TextView(ctx).apply {
            text = Strings.t("page_n", page + 1)
            textSize = sp(15.5f)
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        // Reuse the circular buttons from the conversion slider for increment and decrement.
        val minus = HcWidgets.stepperButton(ctx, plus = false) { change(page, -1) }
        row.addView(minus, LinearLayout.LayoutParams(dp(26), dp(26)))
        val current = copiesOf(page)
        val value = TextView(ctx).apply {
            text = Strings.t("copies_n", current)
            textSize = sp(16f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            // Reserve space for the widest count label, including the English plural.
            val widest = listOf(1, 88, 99).maxOf { paint.measureText(Strings.t("copies_n", it)) }
            minWidth = maxOf(dp(76), kotlin.math.ceil(widest).toInt() + paddingLeft + paddingRight)
        }
        row.addView(value)
        val plus = HcWidgets.stepperButton(ctx, plus = true) { change(page, 1) }
        row.addView(plus, LinearLayout.LayoutParams(dp(26), dp(26)))
        HcWidgets.setDrawnEnabled(minus, current > 1)
        HcWidgets.setDrawnEnabled(plus, current < 99)
        row.tag = value
        return row
    }

    private fun change(page: Int, delta: Int) {
        if (!canInteract()) return
        val current = draft[page] ?: copiesOf(page)
        val next = (current + delta).coerceIn(1, 99)
        if (next == current) return
        draft[page] = next
        // Refresh only this row's count and button states.
        rowsContainer?.let { container ->
            val index = pages.indexOf(page)
            val row = container.getChildAt(index)
            val value = row?.tag as? TextView
            value?.text = Strings.t("copies_n", next)
            (row as? LinearLayout)?.let { r ->
                r.getChildAt(1)?.let { HcWidgets.setDrawnEnabled(it, next > 1) }
                r.getChildAt(3)?.let { HcWidgets.setDrawnEnabled(it, next < 99) }
            }
        }
    }
}
