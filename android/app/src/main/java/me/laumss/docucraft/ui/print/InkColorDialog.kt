package me.laumss.docucraft.ui.print

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.print.InkColorRemap
import me.laumss.docucraft.settings.PrintPrefs
import me.laumss.docucraft.ui.widgets.HcWidgets

/** Edit a private copy. Back, outside taps and teardown discard all changes. */
internal class InkColorDialog(
    private val ctx: Context,
    private val parent: FrameLayout,
    private val title: String,
) {
    private var overlay: FrameLayout? = null
    private var rowsContainer: LinearLayout? = null
    private var draft = PrintPrefs()
    private var accept: ((PrintPrefs) -> Unit)? = null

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
                dp(600), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ).apply {
                topMargin = dp(60)
                bottomMargin = dp(60)
            }
            isClickable = true
        }

        card.addView(HcWidgets.panelTitle(ctx, title))
        card.addView(HcWidgets.divider(ctx))

        val scroll = object : ScrollView(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availH = this@InkColorDialog.overlay?.height?.takeIf { it > 0 }
                    ?: this@InkColorDialog.parent.height.takeIf { it > 0 }
                    ?: ctx.resources.displayMetrics.heightPixels
                val maxH = (availH - dp(235)).coerceAtLeast(dp(180))
                val cappedSpec = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
                } else {
                    MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(heightMeasureSpec), maxH), MeasureSpec.AT_MOST)
                }
                super.onMeasure(widthMeasureSpec, cappedSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        rowsContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(10), dp(28), dp(28))
        }
        scroll.addView(rowsContainer)
        card.addView(scroll)
        card.addView(HcWidgets.divider(ctx))
        card.addView(LinearLayout(ctx).apply {
            gravity = Gravity.END
            setPadding(dp(28), dp(10), dp(28), dp(12))
            addView(HcWidgets.textLink(ctx, Strings.t("cancel")) { dismiss() })
            addView(HcWidgets.textLink(ctx, Strings.t("confirm")) {
                accept?.invoke(draft)
                dismiss()
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(28) })
        })

        bg.addView(card)
        overlay = bg
        parent.addView(bg)
    }

    val isShowing: Boolean get() = overlay?.visibility == View.VISIBLE

    fun show(prefs: PrintPrefs, onConfirm: (PrintPrefs) -> Unit) {
        attach()
        draft = prefs
        accept = onConfirm
        rebuildRows()
        overlay?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }
    }

    fun dismiss() {
        overlay?.visibility = View.INVISIBLE
        accept = null
    }

    fun destroy() {
        dismiss()
        overlay?.let { parent.removeView(it) }
        overlay = null
        rowsContainer = null
    }

    private fun rebuildRows() {
        val container = rowsContainer ?: return
        container.removeAllViews()
        container.addView(HcWidgets.colHeader(ctx, Strings.t("ink_render")))
        lateinit var quality: LinearLayout
        quality = HcWidgets.checkRow(ctx, Strings.t("ink_hd")) {
            draft = draft.copy(highQuality = !draft.highQuality)
            HcWidgets.setCheckChecked(quality, draft.highQuality)
        }
        HcWidgets.setCheckChecked(quality, draft.highQuality)
        container.addView(quality)
        container.addView(TextView(ctx).apply {
            text = Strings.t("ink_color_printer_note")
            textSize = sp(13f)
            setTextColor(Color.BLACK)
            setPadding(0, dp(12), 0, dp(20))
        })
        container.addView(matrixHeader(InkColorRemap.OPTION_LABELS))
        addSection(container, Strings.t("ink_handwriting"))
        fun color(key: String, choice: Int, update: (Int) -> PrintPrefs) {
            container.addView(matrixRow(Strings.t(key), choice) { draft = update(it) })
        }
        color("ink_black", draft.black) { draft.copy(black = it) }
        color("ink_dark_gray", draft.deepGray) { draft.copy(deepGray = it) }
        color("ink_light_gray", draft.lightGray) { draft.copy(lightGray = it) }
        addSection(container, Strings.t("ink_note_print"))
        color("ink_textbox", draft.noteText) { draft.copy(noteText = it) }
        color("ink_note_link", draft.noteLink) { draft.copy(noteLink = it) }
        addSection(container, Strings.t("ink_doc_export"))
        color("ink_text", draft.pdfText) { draft.copy(pdfText = it) }
    }

    private fun addSection(container: LinearLayout, title: String) {
        container.addView(HcWidgets.sectionDivider(ctx))
        container.addView(HcWidgets.colHeader(ctx, title).apply {
            setPadding(0, 0, 0, dp(8))
        })
    }

    private val labelColumnWidth get() = dp(88)

    private fun matrixHeader(options: List<String>): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(View(ctx), LinearLayout.LayoutParams(labelColumnWidth, 1))
            options.forEach { name ->
                addView(TextView(ctx).apply {
                    text = name
                    textSize = sp(14f)
                    setTextColor(Color.BLACK)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }

    private fun matrixRow(label: String, selected: Int, onSelect: (Int) -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        row.addView(TextView(ctx).apply {
            text = label
            textSize = sp(15.5f)
            setTextColor(Color.BLACK)
        }, LinearLayout.LayoutParams(labelColumnWidth, LinearLayout.LayoutParams.WRAP_CONTENT))
        val marks = InkColorRemap.OPTION_LABELS.indices.map { HcWidgets.radioMark(ctx) }
        fun show(index: Int) = marks.forEachIndexed { i, m -> HcWidgets.setRadioMarkChecked(m, i == index) }
        show(selected)
        marks.forEachIndexed { index, mark ->
            row.addView(FrameLayout(ctx).apply {
                minimumHeight = dp(40)
                addView(mark, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                contentDescription = "$label · ${InkColorRemap.OPTION_LABELS[index]}"
                setOnClickListener {
                    onSelect(index)
                    show(index)
                }
            }, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        return row
    }
}
