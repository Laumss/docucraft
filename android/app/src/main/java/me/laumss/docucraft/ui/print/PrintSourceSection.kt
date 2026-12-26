package me.laumss.docucraft.ui.print

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.grid.HcPagePickerPager
import me.laumss.docucraft.grid.HcPagePickerViewport
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.picker.HcPagePickerCell
import me.laumss.docucraft.ui.picker.PagePickerGridGeometry
import me.laumss.docucraft.ui.picker.PagePickerPagination
import me.laumss.docucraft.ui.widgets.HcWidgets

/**
 * Linked files initially expose the destination page but only enter the job when checked.
 * [title] is the caller's name for the file (Mosaic's print); the panel shows it instead of the file name.
 */
internal class PrintSource(
    val path: String,
    val total: Int,
    current: Int,
    val title: String = "",
    val external: Boolean = false,
) {
    val cover = current.coerceIn(0, (total - 1).coerceAtLeast(0))
    val pdf = path.endsWith(".pdf", true)
    val name = File(path).name
    val selected = PagePickerPagination.initialSelection(total, cover, emptyList()).toSortedSet()
    var included = true
    var includeAnnotations = !external
    private val copies = mutableMapOf<Int, Int>()

    init { require(total > 0) }

    fun count(page: Int): Int = copies[page] ?: 1

    fun copies(page: Int, value: Int) {
        if (page in selected) copies[page] = value.coerceIn(1, 99)
    }

    fun toggle(page: Int) {
        if (page !in 0 until total) return
        if (!selected.add(page)) selected.remove(page)
        included = selected.isNotEmpty()
    }

    fun preset(kind: String) {
        val pages = (0 until total).filter { index ->
            when (kind) {
                "odd" -> index % 2 == 0
                "even" -> index % 2 == 1
                "invert" -> index !in selected
                "all" -> true
                else -> error("Unknown page preset $kind")
            }
        }
        selected.clear()
        selected.addAll(pages)
        included = selected.isNotEmpty()
    }

    fun draft() = PrintSource(path, total, cover, title, external).also {
        it.selected.clear()
        it.selected.addAll(selected)
        it.included = included
        it.includeAnnotations = includeAnnotations
        it.copies.putAll(copies)
    }

    fun scopeItem() = PrintDocumentScopeSheet.Item(path, name, selected.size, total, included)

    fun pages() = buildList {
        if (included) for (page in selected) repeat(count(page)) { add(path to page) }
    }
}

/** One visible screen of thumbnails. A source owns selection across all pages and rotations. */
internal class PrintSourceSection(
    private val ctx: Context,
    parent: FrameLayout,
    private val document: Boolean,
    private val thumbnails: PrintThumbnails,
    private val onScope: () -> Unit,
    private val changed: () -> Unit,
    private val sources: List<PrintSource>,
    sides: View,
) {
    val view = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val pagination = PagePickerPagination()
    private val viewport = HcPagePickerViewport(ctx) { delta -> moveTo(pagination.page + delta) }
    private val pager = HcPagePickerPager(ctx, ::moveTo)
    private val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val visible = mutableMapOf<Int, HcPagePickerCell>()
    private val zoom = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.WHITE)
        visibility = View.GONE
        setOnClickListener { closeZoom() }
    }
    private val name = HcWidgets.colHeader(ctx, "").apply {
        setPadding(0, 0, 0, 0)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        setOnClickListener { onScope() }
    }
    private val count = TextView(ctx).apply {
        textSize = HcScale.sp(ctx, 15.5f)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setTextColor(Color.BLACK)
    }
    private val annotations = HcWidgets.checkRow(ctx, Strings.t("include_sn_annotations")) {
        val file = active ?: return@checkRow
        file.includeAnnotations = !file.includeAnnotations
        refresh()
        rebuild()
    }
    private val pdfOptions = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(annotations)
        addView(TextView(ctx).apply {
            text = Strings.t("picker_ann_hint")
            textSize = HcScale.sp(ctx, 13f)
            setTextColor(Color.BLACK)
            setPadding(0, dp(4), 0, dp(8))
        })
    }
    private val buttons = mutableListOf<View>()
    private var active: PrintSource? = null
    private var focus: Int? = null

    private fun dp(n: Int) = HcScale.dp(ctx, n)

    init {
        parent.addView(zoom, FrameLayout.LayoutParams(-1,-1))
        pdfOptions.setPadding(dp(28), 0, dp(28), 0)
        view.addView(line().apply {
            setPadding(dp(28), dp(12), dp(28), dp(2))
            addView(name, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(16) })
            if (!document) addView(HcWidgets.viewAllLink(ctx, Strings.t("print_document_scope"), onScope))
        })
        view.addView(line().apply {
            setPadding(dp(28), 0, dp(28), 0)
            for ((key, label) in listOf("all" to "picker_select_all", "odd" to "picker_odd_pages",
                "even" to "picker_even_pages", "invert" to "picker_invert")) {
                val button = HcWidgets.underlinedTextLink(ctx, Strings.t(label)) {
                    active?.preset(key)
                    refresh()
                }
                buttons += button
                addView(button, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(24) })
            }
        }, LinearLayout.LayoutParams(-1, dp(44)))
        view.addView(pdfOptions)
        viewport.addView(grid, FrameLayout.LayoutParams(-1, -1))
        viewport.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r-l != or-ol || b-t != ob-ot) viewport.post { rebuild() }
        }
        view.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            setMargins(dp(28), dp(8), dp(28), if (document) dp(8) else dp(52))
        })
        view.addView(pager)
        view.addView(HcWidgets.divider(ctx))
        view.addView(line().apply {
            setPadding(dp(28), dp(10), dp(28), dp(10))
            addView(count, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(16) })
            addView(sides)
        })
    }

    private fun line() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
    }

    fun show(file: PrintSource?) {
        if (active !== file) focus = file?.cover
        active = file
        refresh()
        view.post { rebuild() }
    }

    fun refresh() {
        val file = active
        name.text = file?.let {
            when {
                it.title.isNotEmpty() -> it.title
                document -> it.name
                else -> it.name.substringBeforeLast('.')
            }
        } ?: Strings.t("empty_sources")
        name.isClickable = !document
        buttons.forEach { it.isEnabled = file != null }
        pdfOptions.visibility = if (file?.pdf == true && !file.external) View.VISIBLE else View.GONE
        HcWidgets.setCheckChecked(annotations, file?.includeAnnotations == true)
        count.text = when {
            file == null -> ""
            document -> Strings.t("print_dock_current", file.selected.size, file.total)
            else -> {
                val key = if (file.included || file.selected.isEmpty()) "print_dock_current"
                    else "print_dock_current_excluded"
                val current = Strings.t(key, file.selected.size, file.total)
                val included = sources.filter { it.included && it.selected.isNotEmpty() }
                if (included.any { it !== file }) current + " · " +
                    Strings.t("print_selection_summary", included.size, included.sumOf { it.selected.size })
                else current
            }
        }
        visible.forEach { (page, cell) -> cell.setPageSelected(file?.selected?.contains(page) == true) }
        changed()
    }

    private fun moveTo(page: Int) {
        val before = pagination.page
        pagination.moveTo(page)
        if (before != pagination.page) rebuild()
    }

    private fun rebuild() {
        val width = viewport.width
        val height = viewport.height
        if (!view.isShown || width <= 0 || height <= 0) return
        grid.removeAllViews()
        visible.clear()
        val file = active
        val columns = 4
        val rows = 3
        pagination.configure(file?.total ?: 0, columns * rows, focus)
        focus = null
        pager.update(pagination.page, pagination.pageCount)
        if (file == null) {
            grid.addView(TextView(ctx).apply {
                text = Strings.t("reading")
                textSize = HcScale.sp(ctx, 13f)
                gravity = Gravity.CENTER
                setTextColor(Color.BLACK)
                setPadding(0, dp(60), 0, dp(60))
            })
            return
        }
        val geometry = PagePickerGridGeometry.fit(width, height, columns, rows, HcPagePickerCell.inset(ctx),
            HcPagePickerCell.footerHeight(ctx), HcPagePickerCell.bottomInset(ctx), HcPagePickerCell.topInset(ctx))
        pagination.visibleItems.chunked(columns).forEach { pages ->
            val row = LinearLayout(ctx)
            grid.addView(row)
            for (page in pages) {
                val label = if (page == file.cover) Strings.t("page_current", page+1) else (page+1).toString()
                val cell = HcPagePickerCell(ctx, geometry, label)
                row.addView(cell)
                visible[page] = cell
                cell.setPageSelected(page in file.selected)
                cell.setOnClickListener {
                    file.toggle(page)
                    refresh()
                }
                cell.setOnLongClickListener {
                    zoom.setImageDrawable(cell.image.drawable)
                    zoom.visibility = View.VISIBLE
                    zoom.bringToFront()
                    thumbnails.load(file, page, zoom, viewport.width, priority = true)
                    true
                }
                thumbnails.load(file, page, cell.image, geometry.thumbnailWidth)
            }
        }
    }

    private fun closeZoom() {
        zoom.visibility = View.GONE
        zoom.setImageDrawable(null)
        zoom.tag = null
    }

    fun dismissDialog(): Boolean {
        when {
            zoom.visibility == View.VISIBLE -> closeZoom()
            else -> return false
        }
        return true
    }

    fun pause() {
        closeZoom()
        grid.removeAllViews()
        visible.clear()
    }

    fun destroy() {
        pause()
        active = null
    }
}
