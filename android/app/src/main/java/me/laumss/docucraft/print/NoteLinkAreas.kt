package me.laumss.docucraft.print

import android.graphics.RectF
import java.io.File
import me.laumss.docucraft.host.Element

/** Note link bounds in page pixels, matching the element coordinates. */
object NoteLinkAreas {

    /** Allow for a three-pixel stroke, antialiasing and host rendering offsets. */
    private const val BAND = 6f
    private const val ICON_OFFSET = 50f
    private const val ICON_SIZE = 42f

    private val cache = object : LinkedHashMap<String, List<RectF>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<RectF>>?) = size > 400
    }

    private fun key(path: String, page: Int): String {
        val file = File(path)
        return "${file.absolutePath}|${file.lastModified()}|${file.length()}#$page"
    }

    /** Null means elements have not been fetched. An empty result means there are no links. */
    @Synchronized
    fun get(path: String, page: Int): List<RectF>? = cache[key(path, page)]

    @Synchronized
    fun put(path: String, page: Int, areas: List<RectF>) {
        cache[key(path, page)] = areas
    }

    fun fromElements(elements: List<Element>): List<RectF> {
        val areas = ArrayList<RectF>()
        for (element in elements) {
            if (element.type != Element.TRAIL_TYPE_LINK) continue
            val link = element.link ?: continue
            val left = link.x.toFloat()
            val top = link.y.toFloat()
            val right = left + link.width
            val bottom = top + link.height
            if (right <= left || bottom <= top) continue
            if (link.category == 0) {
                areas += RectF(left - 2f, top - 2f, right + 2f, bottom + 2f)
            }
            when (link.style) {
                0 -> areas += band(left, bottom - 2f, right, bottom - 2f)
                1, 2 -> {
                    val l = left + 1f
                    val t = top + 1f
                    val r = right - 2f
                    val b = bottom - 2f
                    areas += band(l, t, r, t)
                    areas += band(l, b, r, b)
                    areas += band(l, t, l, b)
                    areas += band(r, t, r, b)
                }
            }
            val iconLeft = right - ICON_OFFSET
            val iconTop = bottom - ICON_OFFSET
            areas += RectF(iconLeft - 2f, iconTop - 2f, iconLeft + ICON_SIZE + 2f, iconTop + ICON_SIZE + 2f)
        }
        return areas
    }

    /** Expand a horizontal or vertical segment by [BAND]. */
    private fun band(x0: Float, y0: Float, x1: Float, y1: Float) =
        RectF(minOf(x0, x1) - BAND, minOf(y0, y1) - BAND, maxOf(x0, x1) + BAND, maxOf(y0, y1) + BAND)
}
