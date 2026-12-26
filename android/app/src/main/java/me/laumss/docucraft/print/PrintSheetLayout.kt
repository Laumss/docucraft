package me.laumss.docucraft.print

import android.graphics.Matrix
import android.graphics.RectF

/** Shared paper layout for bitmap PDF output and the precise vector pipeline. */
object PrintSheetLayout {
    data class Cell(val left: Float, val top: Float, val right: Float, val bottom: Float)
    data class Sheet(
        val widthPoints: Int,
        val heightPoints: Int,
        val cells: List<Cell>,
        val dividers: List<FloatArray>,
        val rotate90: Boolean = false,
        val stretchContent: Boolean = false,
    )

    const val DEFAULT_MARGIN_MM = 5
    private const val POINTS_PER_MM = 72f / 25.4f

    fun marginPoints(marginMm: Int): Float =
        marginMm.coerceIn(0, 30) * POINTS_PER_MM

    fun paperPoints(paper: String): Pair<Int, Int> = when (paper.uppercase()) {
        "A4" -> 595 to 842
        "A5" -> 420 to 595
        "A6" -> 298 to 420
        "B4" -> 709 to 1001
        "B5" -> 499 to 709
        "B4J" -> 729 to 1032
        "B5J" -> 516 to 729
        else -> throw IllegalArgumentException("unknown paper: $paper")
    }

    fun sheetFor(
        paper: String,
        layout: String,
        landscape: Boolean,
        sourceLandscape: Boolean = false,
        marginMm: Int = DEFAULT_MARGIN_MM,
    ): Sheet {
        val (paperW, paperH) = paperPoints(paper)
        val margin = marginPoints(marginMm)
        return when (layout) {
            "single" -> {
                val w = if (landscape) paperH else paperW
                val h = if (landscape) paperW else paperH
                Sheet(
                    w,
                    h,
                    listOf(Cell(margin, margin, w - margin, h - margin)),
                    emptyList(),
                )
            }

            "2up", "2upr" -> {
                val midY = paperH / 2f
                val cells = listOf(
                    Cell(margin, margin, paperW - margin, midY - margin / 2f),
                    Cell(margin, midY + margin / 2f, paperW - margin, paperH - margin),
                )
                Sheet(
                    paperW,
                    paperH,
                    if (layout == "2upr") cells.reversed() else cells,
                    listOf(floatArrayOf(margin, midY, paperW - margin, midY)),
                    rotate90 = true,
                )
            }

            "4up" -> {
                val w = if (landscape) paperH else paperW
                val h = if (landscape) paperW else paperH
                val midX = w / 2f
                val midY = h / 2f
                Sheet(
                    w,
                    h,
                    listOf(
                        Cell(margin, margin, midX - margin / 2f, midY - margin / 2f),
                        Cell(midX + margin / 2f, margin, w - margin, midY - margin / 2f),
                        Cell(margin, midY + margin / 2f, midX - margin / 2f, h - margin),
                        Cell(midX + margin / 2f, midY + margin / 2f, w - margin, h - margin),
                    ),
                    listOf(
                        floatArrayOf(midX, margin, midX, h - margin),
                        floatArrayOf(margin, midY, w - margin, midY),
                    ),
                )
            }

            "noteblank" -> {
                val w = if (sourceLandscape) paperH else paperW
                val h = if (sourceLandscape) paperW else paperH
                val designW = if (sourceLandscape) 2560f else 1920f
                val designH = if (sourceLandscape) 1920f else 2560f
                val designMarginX = w * (100f / designW)
                val designMarginY = h * (100f / designH)
                val cell = if (sourceLandscape) {
                    Cell(designMarginX, designMarginY, w / 2f - designMarginX / 2f, h - designMarginY)
                } else {
                    Cell(designMarginX, designMarginY, w - designMarginX, h / 2f - designMarginY / 2f)
                }
                Sheet(w, h, listOf(cell), emptyList(), stretchContent = true)
            }

            else -> throw IllegalArgumentException("unknown layout: $layout")
        }
    }

    fun pageToCellMatrix(
        pageWidth: Int,
        pageHeight: Int,
        bounds: Cell,
        rotate90: Boolean,
        stretchContent: Boolean,
    ): Matrix {
        require(pageWidth > 0 && pageHeight > 0) {
            "invalid source page: ${pageWidth}x$pageHeight"
        }
        val cell = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
        val source = RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat())
        if (stretchContent && !rotate90) {
            return Matrix().apply { setRectToRect(source, cell, Matrix.ScaleToFit.FILL) }
        }

        if (!rotate90) {
            return Matrix().apply { setRectToRect(source, cell, Matrix.ScaleToFit.CENTER) }
        }

        val scale = minOf(cell.width() / pageHeight, cell.height() / pageWidth)
        val drawnW = pageHeight * scale
        val drawnH = pageWidth * scale
        val left = cell.left + (cell.width() - drawnW) / 2f
        val top = cell.top + (cell.height() - drawnH) / 2f
        val right = left + drawnW
        val bottom = top + drawnH
        val sourceCorners = floatArrayOf(
            0f, 0f,
            pageWidth.toFloat(), 0f,
            pageWidth.toFloat(), pageHeight.toFloat(),
            0f, pageHeight.toFloat(),
        )
        val targetCorners = floatArrayOf(
            right, top,
            right, bottom,
            left, bottom,
            left, top,
        )
        return Matrix().apply {
            check(setPolyToPoly(sourceCorners, 0, targetCorners, 0, 4)) {
                "unable to map rotated page into print cell"
            }
        }
    }
}
