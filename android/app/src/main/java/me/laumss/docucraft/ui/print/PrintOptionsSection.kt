package me.laumss.docucraft.ui.print

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.print.PrintSession
import me.laumss.docucraft.settings.PrintPrefs
import me.laumss.docucraft.ui.widgets.HcScrollHost
import me.laumss.docucraft.ui.widgets.HcWidgets
import me.laumss.docucraft.ui.widgets.PaperCards
import me.laumss.docucraft.ui.widgets.buildTextStepper

private fun PrintPrefs.layout(document: Boolean) = when {
    noteBlank && !document -> "noteblank"
    perSheet == 4 -> "4up"
    perSheet == 2 -> if (reverse) "2upr" else "2up"
    else -> "single"
}

internal fun PrintPrefs.inkMap() = intArrayOf(black, deepGray, lightGray)

internal fun PrintPrefs.options(sources: List<PrintSource>, document: Boolean): PrintSession.Options {
    val files = sources.filter { it.included && it.selected.isNotEmpty() }
    return PrintSession.Options(
        pages = files.flatMap { it.pages() }, paper = paper, layout = layout(document),
        landscape = if (document) pdfLandscape else noteLandscape,
        marginMm = if (document) pdfMarginMm else noteMarginMm,
        sides = duplex, copies = copies, precise = highQuality,
        ink = inkMap(), noteText = if (document) 0 else noteText, noteLink = if (document) 0 else noteLink,
        pdfText = if (files.any { it.pdf }) pdfText else 0,
        withoutAnnotations = files.filter { it.pdf && !it.includeAnnotations }.mapTo(mutableSetOf()) { it.path },
        jobName = files.firstOrNull()?.name ?: "Supernote",
    )
}

internal class PrintOptionsSection(
    private val ctx: Context,
    parent: FrameLayout,
    initial: PrintPrefs,
    private val document: Boolean,
    companionEnabled: Boolean,
    private val onPages: () -> Unit,
    private val onPick: () -> Unit,
    private val export: (sendToPc: Boolean) -> Unit,
    private val onChange: () -> Unit,
) {
    private val scroll = HcScrollHost(ctx)
    val view get() = scroll.view
    private val controls = column()
    private val source = label().apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
    }
    private val summary = label().apply { setPadding(0, dp(6), 0, 0) }
    private val modeHint = label(13f).apply { setPadding(0, dp(4), 0, 0) }
    private val modes = listOf("mode_editable", "mode_print").mapIndexed { i, key ->
        HcWidgets.radioRow(ctx, Strings.t(key)) { selectMode(i == 0) }
    }
    private val styleTitle = Strings.t(if (document) "document_style" else "paper_style")
    private val style = InkColorDialog(ctx, parent, styleTitle)
    private val styleLink = HcWidgets.viewAllLink(ctx, styleTitle, ::showInk)
    private val orientationRow = HcWidgets.checkRow(ctx, Strings.t("rotate_page")) {
        prefs = if (document) prefs.copy(pdfLandscape = !prefs.pdfLandscape)
            else prefs.copy(noteLandscape = !prefs.noteLandscape)
        refreshLayout()
    }.apply { setPadding(0, dp(20), 0, 0) }
    private val copies = buildTextStepper(ctx, Strings.t("copies_label"), { changeCopies(-1) }, { changeCopies(1) },
        onSliderProgress = { setCopies(it + 1) }, maxProgress = 98).apply {
        // Reserve two digits so dragging across 9/10 copies never moves the track.
        HcWidgets.stepperValueLabel(this)?.apply {
            minWidth = maxOf(minWidth, kotlin.math.ceil(paint.measureText(Strings.t("copies_n", 88))).toInt() +
                paddingLeft + paddingRight)
        }
    }
    private val sideLabels = listOf("sides_one", "sides_duplex", "sides_tumble").map { Strings.t(it) }
    private val sideRows = sideLabels.mapIndexed { i, name ->
        HcWidgets.radioRow(ctx, name) { selectSides(i) }
    }
    private var draftSide: Int? = null
    val dockSides = HcWidgets.underlinedTextLink(ctx, "") {
        val next = ((draftSide ?: PrintPrefs.sides.indexOf(prefs.duplex)) + 1) % sideLabels.size
        if (document) {
            draftSide = next
            showDockSide(next)
        } else selectSides(next)
    }.apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        minHeight = dp(40)
        minWidth = sideLabels.maxOf { kotlin.math.ceil(paint.measureText(it)).toInt() }
    }
    private val paper = HcWidgets.selectField(ctx, "", PrintPrefs.papers, PrintPrefs.papers.indexOf(initial.paper),
        listDetails = listOf("21.0 × 29.7 cm", "14.8 × 21.0 cm", "10.5 × 14.8 cm", "25.0 × 35.3 cm",
            "17.6 × 25.0 cm", "25.7 × 36.4 cm", "18.2 × 25.7 cm")) {
        selectPaper(PrintPrefs.papers[it])
    }
    private val margin = HcWidgets.selectField(ctx, "", PrintPrefs.margins.map { "$it mm" },
        PrintPrefs.margins.indexOf(if (document) initial.pdfMarginMm else initial.noteMarginMm)) {
        selectMargin(it)
    }
    private val marginGroup = column().apply {
        setPadding(0, dp(24), 0, 0)
        addView(HcWidgets.colHeader(ctx, Strings.t("header_margin")))
        addView(margin)
    }
    private val sendToPc = HcWidgets.textLink(ctx, Strings.t("send_pc")) { export(true) }
    val exportActions = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(sendToPc)
    }
    private val layouts = buildList {
        addAll(listOf("single", "4up", "2up", "2upr"))
        if (!document) add("noteblank")
    }
    private val cards = PaperCards(ctx, layouts.map { Strings.t("arr_$it") },
        layouts.indexOf(initial.layout(document)), { PrintLayoutArt(ctx, layouts[it]) }, ::selectLayout)

    var editable = document
        private set

    var prefs = initial
        private set

    private fun dp(value: Int) = HcScale.dp(ctx, value)

    private fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun label(size: Float = 15.5f) = TextView(ctx).apply {
        setTextColor(Color.BLACK)
        textSize = HcScale.sp(ctx, size)
    }

    init {
        if (document) {
            scroll.content.setPadding(dp(28), dp(14), dp(28), dp(14))
            addDocumentSource()
        } else {
            // The embedded printer section supplies its own insets.
            scroll.content.setPadding(0, 0, 0, dp(20))
            controls.setPadding(dp(28), 0, dp(28), dp(6))
        }
        scroll.content.addView(controls)
        controls.addView(HcWidgets.sectionDivider(ctx, dp(if (document) 12 else 26)))
        if (document) {
            addPages("header_print_pages")
            controls.addView(HcWidgets.sectionDivider(ctx, dp(12)))
        }
        controls.addView(HcWidgets.sectionHeader(ctx, Strings.t("header_layout"),
            if (document) null else styleLink, bottomPad = dp(14)))
        controls.addView(cards)
        controls.addView(HcWidgets.sectionDivider(ctx, dp(if (document) 12 else 26)))
        controls.addView(sidesAndPaper())
        if (!document) {
            controls.addView(HcWidgets.sectionDivider(ctx))
            addPages("print_content")
        }
        controls.addView(twoColumns(copies, orientationRow).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        })
        showCompanion(companionEnabled)
        refreshMode()
        resetPrintJob()
    }

    fun resetPrintJob() {
        draftSide = null
        prefs = prefs.copy(perSheet = 1, reverse = false, noteBlank = false,
            pdfLandscape = !document && prefs.pdfLandscape, noteLandscape = false)
        selectSides(PrintPrefs.sides.indexOf("one-sided"))
        setCopies(1)
        refreshLayout()
    }

    private fun addDocumentSource() = with(scroll.content) {
        addView(HcWidgets.sectionHeader(ctx, Strings.t("doc_source"), styleLink))
        addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
            addView(source, LinearLayout.LayoutParams(0, -2, 1f))
            addView(HcWidgets.underlinedTextLink(ctx, Strings.t("switch"), onPick),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
        })
        addView(HcWidgets.sectionDivider(ctx, dp(12)))
        addView(HcWidgets.colHeader(ctx, Strings.t("header_action")))
        modes.forEach { addView(it) }
        addView(modeHint)
    }

    private fun addPages(title: String) {
        controls.addView(HcWidgets.sectionHeader(ctx, Strings.t(title),
            HcWidgets.viewAllLink(ctx, Strings.t("choose_pages"), onPages)))
        controls.addView(summary)
    }

    private fun twoColumns(left: View, right: View) = LinearLayout(ctx).apply {
        addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(28) })
    }

    private fun sidesAndPaper() = twoColumns(
        column().apply {
            addView(HcWidgets.colHeader(ctx, Strings.t("header_sides")))
            sideRows.forEach { addView(it) }
        },
        object : LinearLayout(ctx) {
            init { orientation = VERTICAL }
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(dp(230), MeasureSpec.getSize(widthMeasureSpec))
                paper.layoutParams.width = width
                margin.layoutParams.width = width
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            addView(HcWidgets.colHeader(ctx, Strings.t("header_paper")))
            addView(paper)
            addView(marginGroup)
        },
    )

    fun finishPageSelection(commit: Boolean) {
        val choice = draftSide ?: return
        draftSide = null
        if (commit) selectSides(choice) else showDockSide(PrintPrefs.sides.indexOf(prefs.duplex))
    }

    private fun showDockSide(index: Int) { dockSides.text = sideLabels[index] }

    private fun selectSides(index: Int) {
        prefs = prefs.copy(duplex = PrintPrefs.sides[index])
        sideRows.forEachIndexed { i, row -> HcWidgets.setRadioChecked(row, i == index) }
        showDockSide(index)
    }

    fun showCompanion(enabled: Boolean) {
        sendToPc.visibility = if (enabled) View.VISIBLE else View.GONE
        scroll.refreshThumb()
    }

    fun attachPrinter(printerView: View) = scroll.content.addView(printerView, 0)

    fun summarize(files: List<PrintSource>) {
        if (document) {
            val pdf = files.firstOrNull()
            source.text = pdf?.let { it.title.ifEmpty { it.name } } ?: Strings.t("need_pdf")
            summary.text = pdf?.let { Strings.t("selected_n_of_m", it.selected.size, it.total) } ?: Strings.t("need_pdf")
        } else {
            val included = files.filter { it.included && it.selected.isNotEmpty() }
            summary.text = Strings.t("print_selection_summary", included.size, included.sumOf { it.selected.size })
        }
        scroll.refreshThumb()
    }

    fun selectPaper(value: String) {
        val index = PrintPrefs.papers.indexOf(value)
        if (index < 0) return
        prefs = prefs.copy(paper = value)
        HcWidgets.setSelectFieldValue(paper, index)
    }

    private fun selectMargin(index: Int) {
        val mm = PrintPrefs.margins[index]
        prefs = if (document) prefs.copy(pdfMarginMm = mm) else prefs.copy(noteMarginMm = mm)
        HcWidgets.setSelectFieldValue(margin, index)
    }

    fun selectMode(annotations: Boolean) {
        editable = annotations
        refreshMode()
        onChange()
    }

    private fun refreshMode() {
        controls.visibility = if (editable) View.GONE else View.VISIBLE
        exportActions.visibility = controls.visibility
        modes.forEachIndexed { i, row -> HcWidgets.setRadioChecked(row, editable == (i == 0)) }
        modeHint.text = Strings.t(if (editable) "export_help_editable" else "export_help_print")
        scroll.refreshThumb()
    }

    private fun selectLayout(index: Int) {
        val choice = layouts[index]
        prefs = prefs.copy(
            perSheet = when (choice) { "4up" -> 4; "2up", "2upr" -> 2; else -> 1 },
            reverse = choice == "2upr",
            noteBlank = if (document) prefs.noteBlank else choice == "noteblank",
        )
        refreshLayout()
    }

    private fun refreshLayout() {
        val layout = prefs.layout(document)
        cards.select(layouts.indexOf(layout))
        orientationRow.visibility = if (layout == "single") View.VISIBLE else View.INVISIBLE
        marginGroup.visibility = if (layout == "noteblank") View.GONE else View.VISIBLE
        HcWidgets.setCheckChecked(orientationRow, if (document) prefs.pdfLandscape else prefs.noteLandscape)
        scroll.refreshThumb()
    }

    private fun changeCopies(delta: Int) = setCopies(prefs.copies + delta)

    private fun setCopies(count: Int) {
        prefs = prefs.copy(copies = count.coerceIn(1, 99))
        HcWidgets.setStepperProgress(copies, prefs.copies - 1)
        HcWidgets.stepperValueLabel(copies)?.text = Strings.t("copies_n", prefs.copies)
    }

    private fun showInk() {
        style.show(prefs) {
            prefs = prefs.copy(highQuality = it.highQuality, black = it.black, deepGray = it.deepGray,
                lightGray = it.lightGray, noteText = it.noteText, noteLink = it.noteLink, pdfText = it.pdfText)
        }
    }

    fun dismissDialog(): Boolean = style.isShowing.also { if (it) style.dismiss() }
    fun refresh() = scroll.refreshThumb()
    fun destroy() = style.destroy()
}
