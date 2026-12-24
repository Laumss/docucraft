package me.laumss.docucraft.ui.convert

import android.content.Context
import android.widget.LinearLayout
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.ui.picker.HcPagePickerCell
import me.laumss.docucraft.ui.picker.PagePickerGridGeometry
import me.laumss.docucraft.ui.print.PrintSource
import me.laumss.docucraft.ui.print.PrintThumbnails

internal fun parsePageRange(value: String, count: Int): Set<Int>? {
    if (value.isBlank()) return emptySet()
    val result = sortedSetOf<Int>()
    for (part in value.split(',', '，', '、')) {
        val ends = part.split('-', '–', '－')
        if (ends.size > 2) return null
        val start = ends.first().trim().toIntOrNull() ?: return null
        val end = ends.last().trim().toIntOrNull() ?: return null
        if (start !in 1..count || end !in start..count) return null
        result.addAll(start-1 until end)
    }
    return result
}

internal class PdfScopeGrid(ctx: Context, module: PanelSurfaceHost, path: String, count: Int) : LinearLayout(ctx) {
    private val thumbnails = PrintThumbnails(module)
    private val source = PrintSource(path,count,0,external = true)
    private val cells = mutableMapOf<Int,HcPagePickerCell>()
    private var ids = emptyList<Int>()
    private var selected: Set<Int> = emptySet()
    private var toggle: (Int) -> Unit = {}

    init { orientation = VERTICAL }

    fun bind(pages: List<Int>, selection: Set<Int>, click: (Int) -> Unit) {
        selected = selection
        toggle = click
        if (ids != pages) {
            ids = pages
            rebuild()
        }
        cells.forEach { (id,cell) -> cell.setPageSelected(id in selected) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        rebuild()
    }

    override fun onDetachedFromWindow() {
        thumbnails.invalidate()
        super.onDetachedFromWindow()
    }

    private fun rebuild() {
        if (width <= 0 || height <= 0) return
        thumbnails.invalidate()
        removeAllViews()
        cells.clear()
        val geometry = PagePickerGridGeometry.fit(width,height,4,3,HcPagePickerCell.inset(context),
            HcPagePickerCell.footerHeight(context),HcPagePickerCell.bottomInset(context),HcPagePickerCell.topInset(context))
        for (group in ids.chunked(4)) {
            val row = LinearLayout(context)
            addView(row)
            for (id in group) {
                val cell = HcPagePickerCell(context,geometry,(id+1).toString())
                cells[id] = cell
                row.addView(cell)
                cell.setPageSelected(id in selected)
                cell.setOnClickListener { toggle(id) }
                thumbnails.load(source,id,cell.image,geometry.thumbnailWidth)
            }
        }
    }
}
