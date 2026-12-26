package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import me.laumss.docucraft.host.HcScale
import android.text.TextUtils
import android.view.*
import android.widget.*
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.translate.*
import me.laumss.docucraft.ui.widgets.*

internal fun ParameterForm.translationFields(item: ConversionItem?, actions: PrimaryActions) {
    val target = settings.translate.target.ifBlank { TranslatePrompt.defaultTarget(Strings.isZh) }
    val languages = TranslatePrompt.targets
    val language = HcWidgets.selectField(ctx, t("bi_target"), languages.map { it.label },
        languages.indexOfFirst { it.code == target }.coerceAtLeast(0)) { index ->
        HcWidgets.dismissAllSelectPopups()
        edit(true) { copy(translate = translate.copy(target = languages[index].code)) }
    }
    if (actions.service.isNotBlank()) {
        into(language).hint(actions.service).setOnClickListener { actions.probe() }
    }
    val scope = item?.let {
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(selectFieldLabel(ctx, t("bi_scope")))
            addView(scopeOptions(it, actions), LinearLayout.LayoutParams(-1, -2))
        }
    }
    content.addView(pairRow(language, scope).apply { gravity = Gravity.TOP })
}

internal fun ParameterForm.scopeOptions(item: ConversionItem, actions: PrimaryActions): LinearLayout {
    val scope = item.scope
    val group = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    fun scopeOption(key: String, checked: Boolean, onClick: () -> Unit) {
        val row = HcWidgets.radioRow(ctx, t(key), onClick)
        HcWidgets.setRadioChecked(row, checked)
        group.addView(row, LinearLayout.LayoutParams(0,-2,1f))
    }
    scopeOption("bi_scope_whole", scope == Scope.Whole) {
        actions.changeItem(ConversionItem(item.paths,item.mode,Scope.Whole,item.ocr,item.ignoreText))
    }
    scopeOption("bi_scope_sections", scope is Scope.Sections) { actions.openScope(false) }
    if (item.pdfSource) scopeOption("bi_scope_pages", scope is Scope.Pages) { actions.openScope(true) }
    return group
}

/** Bilingual controls for output, PDF layout and target language. */
internal fun ParameterForm.bilingual(mode: Mode, item: ConversionItem?, actions: PrimaryActions) {
    if (item != null) {
        heading("bi_output")
        val outputs = listOf(Mode.BILINGUAL_PDF,Mode.BILINGUAL_TXT)
        content.addView(choiceRow(ctx,listOf("PDF","TXT"),outputs.indexOf(mode)) { i ->
            if (outputs[i] != item.mode) actions.changeItem(ConversionItem(item.paths,outputs[i],item.scope,item.ocr,item.ignoreText))
        })
    }
    if (mode == Mode.BILINGUAL_PDF) {
        heading("bi_layout_mode")
        val columns = settings.translate.columns
        content.addView(choiceRow(ctx,listOf(t("bi_layout_stacked"),t("bi_layout_columns")),if (columns) 1 else 0) { i ->
            edit(true) { copy(translate=translate.copy(columns=i == 1)) }
        })
    }
    translationFields(item, actions)
    if (item == null) return
    val scope = item.scope
    val detail = when (scope) {
        is Scope.Sections -> t("bi_scope_chapters_picked",scope.indices.size)
        is Scope.Pages -> t("bi_scope_pages_picked",scope.pages.size,pageRangesLabel(scope.pages))
        Scope.Whole -> null
    }
    if (detail != null) {
        val link = HcWidgets.viewAllLink(ctx,detail) { actions.openScope(scope is Scope.Pages) }
        HcWidgets.viewAllLinkLabel(link)?.apply {
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(-2,-2,1f)
        }
        content.addView(link,LinearLayout.LayoutParams(-2,-2))
    }
}

private fun pageRangesLabel(pages: Set<Int>): String {
    val sorted = pages.sorted()
    val ranges = mutableListOf<String>()
    var i = 0
    while (i < sorted.size && ranges.size < 8) {
        val first = sorted[i] + 1
        while (i < sorted.lastIndex && sorted[i + 1] == sorted[i] + 1) i++
        val last = sorted[i] + 1
        ranges.add(if (first == last) "$first" else "$first–$last")
        i++
    }
    val label = ranges.joinToString(Strings.t("bi_pages_sep"))
    return if (i < sorted.size) "$label…" else label
}

/**
 * Chapters ([chapters]) or pages ([pageCount], with [pages]) to pick. Translation picks several and confirms; the
 * preview locator picks one ([single]) and returns on the tap.
 */
internal class ScopeSelection(
    private val ctx: Context,
    private val tree: TranslateScopePages,
    private val pageCount: Int,
    private val pages: Boolean,
    initial: Scope,
    private val single: Boolean = false,
    private val grid: PdfScopeGrid? = null,
    private val finish: (Scope?) -> Unit,
) {
    private val selected = (if (pages) (initial as? Scope.Pages)?.pages else (initial as? Scope.Sections)?.let(tree::resolve))
        .orEmpty().toMutableSet()
    private val rows = HcScrollHost(ctx)
    private var page = 0
    private val size = if (grid != null) 12 else if (pages) 30 else 10
    private val bar = HcPanelBar.buildTabs(ctx,emptyList(),{}, { finish(null) },{
        if (selected.isNotEmpty()) finish(if (pages) Scope.Pages(selected.toSet()) else tree.selection(selected.toSet()))
    },closeLabel=Strings.t("cancel"),actionLabel=Strings.t("confirm"),actionVisible=!single)
    private fun dp(n: Int) = HcScale.dp(ctx,n)
    private fun go(target: Int) {
        page = target
        refresh()
        rows.scrollToTop()
    }
    private val pager = PreviewPager(ctx, { go(page-1) }, { go(page+1) })
    private val total = TextView(ctx).apply {
        textSize = HcScale.sp(ctx,15.5f)
        setTextColor(Color.BLACK)
    }
    private var valid = true
    private var syncing = false
    private val range = if (pages && !single) EinkEditText(ctx).apply {
        isSingleLine = true
        hint = "1-5, 8, 12-15"
        setTextColor(Color.BLACK)
        textSize = HcScale.sp(ctx,15f)
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (!syncing) input(s.toString())
            }
        })
    } else null

    private fun input(value: String) {
        val parsed = parsePageRange(value,pageCount)
        valid = parsed != null
        selected.clear()
        if (parsed != null) selected.addAll(parsed)
        refresh(typing = true)
    }

    private val clear = HcWidgets.underlinedTextLink(ctx,Strings.t("clear_selection")) {
        selected.clear()
        refresh()
    }
    val view = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setBackgroundColor(Color.WHITE)
        addView(bar.view)
        if (!single) {
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24),0,dp(24),0)
                addView(total,LinearLayout.LayoutParams(0,-2,1f))
                addView(clear)
            },LinearLayout.LayoutParams(-1,dp(56)))
            addView(HcWidgets.divider(ctx))
        }
        range?.let { addView(it,LinearLayout.LayoutParams(-1,dp(48)).apply { marginStart = dp(24); marginEnd = dp(24) }) }
        addView(grid ?: rows.view,LinearLayout.LayoutParams(-1,0,1f))
        addView(pager,LinearLayout.LayoutParams(-2,dp(56)).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    init { refresh() }
    private fun refresh(typing: Boolean = false) {
        if (!typing && range != null) {
            valid = true
            syncing = true
            range.setText(bilingualPageRanges(selected, Int.MAX_VALUE))
            syncing = false
        }
        val offset = rows.scrollOffset
        rows.content.removeAllViews()
        val count = if (pages) pageCount else tree.visible().size
        val last = (count-1).coerceAtLeast(0)/size
        page = page.coerceIn(0,last)
        val ids = if (pages) (page*size until minOf(count,(page+1)*size)).toList() else tree.page(page,size)
        bar.setSingleTitle(Strings.t(if (pages) "bi_pick_pages_title" else "bi_pick_chapters_title"))
        bar.setAction(Strings.t("confirm"),!single,selected.isNotEmpty())
        val pad = dp(18)
        rows.content.setPadding(dp(24),pad,dp(24),pad)
        pager.setUnitActions({ go(0) }, { go(last) })
        pager.bind(FullscreenNavState(last > 0, "${page+1} / ${last+1}", page > 0, page > 0, page < last, page < last))
        total.text = when {
            !valid -> Strings.t("bi_bad_range",pageCount)
            range != null -> Strings.t("bi_page_total",pageCount,selected.size)
            else -> Strings.t("selected_count",selected.size)
        }
        clear.isEnabled = !valid || selected.isNotEmpty()
        clear.alpha = if (clear.isEnabled) 1f else .35f
        if (count == 0) rows.content.addView(HcWidgets.colHeader(ctx,Strings.t("bi_scope_unavailable")))
        fun click(id: Int) {
            if (single) return finish(if (pages) Scope.Pages(setOf(id)) else Scope.Sections(setOf(id)))
            if (!selected.add(id)) selected.remove(id)
            refresh()
        }
        if (grid != null) {
            grid.bind(ids,selected,::click)
            return
        }
        if (pages) for (group in ids.chunked(5)) {
            val line = LinearLayout(ctx)
            repeat(5) { column ->
                val cell = LinearLayout.LayoutParams(0,dp(58),1f).apply {
                    val gap = dp(5)
                    setMargins(gap,gap,gap,gap)
                }
                val id = group.getOrNull(column)
                if (id == null) {
                    line.addView(Space(ctx),cell)
                    return@repeat
                }
                val label = (id+1).toString()
                val button = if (id in selected) HcWidgets.filledButton(ctx,label) { click(id) }
                    else HcWidgets.outlinedButton(ctx,label) { click(id) }
                line.addView(button,cell)
            }
            rows.content.addView(line)
        } else for (id in ids) {
            val chapter = tree.chapters[id]
            val row = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad*(chapter.level-1).coerceIn(0,5),0,0,0)
            }
            if (tree.parent(id)) {
                row.addView(HcWidgets.textLink(ctx,if (tree.expanded(id)) "−" else "+") {
                    tree.toggle(id)
                    refresh()
                }.apply {
                    gravity = Gravity.CENTER
                    setPadding(0,0,0,0)
                    textSize = HcScale.sp(ctx,24f)
                    contentDescription = Strings.t("chapter_toggle")
                },LinearLayout.LayoutParams(dp(44),dp(48)))
            } else {
                row.addView(Space(ctx),LinearLayout.LayoutParams(dp(44),0))
            }
            val label = chapter.title.ifBlank { "#${id+1}" }
            val choice = HcWidgets.checkRow(ctx,label) { click(id) }
            HcWidgets.setCheckChecked(choice,id in selected)
            row.addView(choice,LinearLayout.LayoutParams(0,-2,1f))
            row.minimumHeight = dp(58)
            rows.content.addView(row)
            rows.content.addView(HcWidgets.divider(ctx))
        }
        rows.restoreScrollOffset(offset)
    }
}
