package me.laumss.docucraft.print

import android.graphics.PointF
import me.laumss.docucraft.host.Element

/** Coordinate helpers for Element geometry returned by the current plugin host. */
object SupernotePointMapper {
    /**
     * sn-plugin-lib 0.2.3 returns actual page pixels for samples and geometry.
     * getPageSize supplies the matching source size, including cross-device notes.
     */
    fun androidToPage(x: Float, y: Float, pageW: Int, pageH: Int): PointF {
        require(pageW > 1 && pageH > 1) { "invalid Supernote page size: ${pageW}x$pageH" }
        return PointF(x, y)
    }

    /** Legacy mapping retained for callers handling pre-0.1.65 Element data. */
    fun emrToPage(
        x: Float,
        y: Float,
        pageW: Int,
        pageH: Int,
        elementMaxX: Int = 0,
        elementMaxY: Int = 0,
    ): PointF {
        require(pageW > 1 && pageH > 1) { "invalid Supernote page size: ${pageW}x$pageH" }
        val fallback = fallbackMax(pageW, pageH)
        val maxX = elementMaxX.takeIf { it > 0 }?.toFloat() ?: fallback.first
        val maxY = elementMaxY.takeIf { it > 0 }?.toFloat() ?: fallback.second
        val sourceX = x / (maxX / (pageH - 1))
        val sourceY = y / (maxY / (pageW - 1))
        return PointF(pageW - 1f - sourceY, sourceX)
    }

    private fun fallbackMax(pageW: Int, pageH: Int): Pair<Float, Float> = when (pageW to pageH) {
        1920 to 2560 -> 21632f to 16224f
        1404 to 1872 -> 15819f to 11864f
        2560 to 3414 -> 28854f to 21632f
        1872 to 2496 -> 21098f to 15819f
        2560 to 1920 -> 16224f to 21632f
        1872 to 1404 -> 11864f to 15819f
        3414 to 2560 -> 21632f to 28854f
        2496 to 1872 -> 15819f to 21098f
        else -> throw IllegalArgumentException(
            "unsupported Supernote page size without Element maxX/maxY: ${pageW}x$pageH",
        )
    }
}
