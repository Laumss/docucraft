package me.laumss.docucraft.print

import me.laumss.docucraft.host.Element

/** Shared page-pixel geometry for print rendering and editable PDF annotations. */
object SupernoteInk {
    /** Convert contours to page pixels using [scale] from [PageContourFrame.resolve]. */
    fun contours(
        element: Element,
        scale: PageContourFrame.Scale = PageContourFrame.Scale.IDENTITY,
    ): List<FloatArray> = element.contoursSrc.orEmpty().map { ring ->
        require(ring.size % 2 == 0 && ring.all(Float::isFinite)) {
            "Invalid contour: trail=${element.trailNumInPage} values=${ring.size}"
        }
        if (scale.identity) ring
        else FloatArray(ring.size) { i -> ring[i] * if (i % 2 == 0) scale.x else scale.y }
    }.filter { it.isNotEmpty() }

    fun copyAnnotation(
        element: Element, pageW: Int, pageH: Int, page: Int, elementIndex: Int,
        contourScale: PageContourFrame.Scale = PageContourFrame.Scale.IDENTITY,
    ): PdfAnnotationExporter.Stroke? {
        val isStroke = element.type == Element.TRAIL_TYPE_STROKE
        val isGeometry = element.type == Element.TRAIL_TYPE_GEO
        val isStar = element.type == Element.TRAIL_TYPE_FIVE_STAR
        if (!isStroke && !isGeometry && !isStar) return null
        require(pageW > 1 && pageH > 1) { "Invalid annotation page size: ${pageW}x$pageH" }
        val outlines = contours(element, contourScale).map { it.copyOf() }
        val stroke = element.stroke
        val geometry = if (isGeometry) element.geometry else null
        val raw = when {
            isStroke -> stroke?.points
            isStar -> element.fiveStar?.points
            else -> null
        }
        val segments = ArrayList<FloatArray>()
        var current = ArrayList<Float>()
        fun flush() {
            if (current.isNotEmpty()) segments.add(current.toFloatArray())
            current = ArrayList()
        }
        if (raw != null) {
            require(raw.size % 2 == 0) { "Invalid sample count: trail=${element.trailNumInPage}" }
            val flags = if (isStroke) stroke?.flagDraw else null
            for (i in 0 until raw.size / 2) {
                if (flags?.getOrNull(i) == false) {
                    flush()
                } else {
                    val point = SupernotePointMapper.androidToPage(
                        raw[i * 2].toFloat(), raw[i * 2 + 1].toFloat(), pageW, pageH,
                    )
                    current.add(point.x); current.add(point.y)
                }
            }
        }
        flush()
        if (segments.isEmpty() && outlines.isEmpty()) return null
        val rawColor = geometry?.penColor ?: stroke?.penColor ?: 0
        val unsigned = rawColor.toLong() and 0xFFFFFFFFL
        val rgb = if (unsigned <= 0xFFL) {
            val gray = if (unsigned == 0xFEL) 255 else unsigned.toInt()
            gray * 0x010101
        } else (unsigned and 0x00FFFFFFL).toInt()
        return PdfAnnotationExporter.Stroke(
            penType = geometry?.penType ?: stroke?.penType ?: 10,
            rgb = rgb,
            thicknessPx = (geometry?.penWidth ?: element.thickness)
                .takeIf { it > 0 }?.div(100f) ?: 2f,
            uuid = element.uuid?.takeIf { it.isNotBlank() }?.let { "hardcopy:sn:$it" }
                ?: "hardcopy:sn:p$page:e$elementIndex",
            segments = segments,
            contours = outlines,
        )
    }
}
