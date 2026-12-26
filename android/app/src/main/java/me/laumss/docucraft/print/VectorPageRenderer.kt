package me.laumss.docucraft.print

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.PathParser
import java.io.File
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.host.Element

/**
 * Draws the host's native Element list into either a print-resolution bitmap or
 * a PdfDocument canvas. The PDF path keeps stroke contours and geometry as
 * native drawing operations until the printer performs its final raster pass.
 * Coordinates from contours, geometry, text boxes, picture rects and five-star
 * records use actual note-page pixels supplied by sn-plugin-lib 0.2.3.
 */
object VectorPageRenderer {

    private const val PEN_TYPE_MARKER = 11
    // Geometry.penWidth uses the host's hundredths-of-a-page-pixel fixed-point
    // unit, matching the note app's EditLineView conversion before Paint.
    private const val GEOMETRY_PEN_WIDTH_SCALE = 100f
    private const val FIVE_STAR_THICKNESS_SCALE = 100f
    private const val TITLE_DARK_GRAY = 0x9D
    private const val TITLE_LIGHT_GRAY = 0xC9
    private const val TITLE_HATCH_STEP = 10f
    private const val LINK_STROKE_WIDTH = 3f
    private const val LINK_ICON_SIZE = 42f
    private const val LINK_ICON_OFFSET = 50f
    private const val TEXT_FRAME_RADIUS = 8f
    private const val LINK_ICON_PATH_1 =
        "M17.408,14.592a5.855,5.855 45,0 1,0 8.28l-2.3,2.3 -2.3,2.3a5.855,5.855 0,0 1,-8.28,0a5.855,5.855 0,0 1,0,-8.28l2.3,-2.3 2.3,-2.3"
    private const val LINK_ICON_PATH_2 =
        "M14.592,17.408a5.855,5.855 0,0 1,0,-8.28l2.3,-2.3 2.3,-2.3a5.855,5.855 0,0 1,8.28,0a5.855,5.855 0,0 1,0,8.28l-2.3,2.3 -2.3,2.3"

    private const val TAG = "VectorPageRenderer"

    fun render(
        elements: List<Element>,
        pageW: Int,
        pageH: Int,
        templatePath: String,
        targetW: Int,
        colorMode: Boolean = false,
        inkMap: IntArray? = null,
        textColorOverride: Int? = null,
        linkColorOverride: Int? = null,
        layerPreviews: Map<Int, String> = emptyMap(),
        document: Boolean = false,
        contourScale: PageContourFrame.Scale = PageContourFrame.Scale.IDENTITY,
    ): Bitmap {
        require(pageW > 0 && pageH > 0) { "invalid page size: ${pageW}x$pageH" }
        // Preserve RGB if any gray level maps to a color.
        val effectiveColorMode = colorMode || InkColorRemap.isActive(inkMap)
        val scale = targetW.toFloat() / pageW
        val targetH = Math.round(pageH * scale).coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        try {
            drawPage(
                Canvas(bitmap), elements, pageW, pageH, templatePath, scale, effectiveColorMode,
                inkMap, textColorOverride, linkColorOverride, layerPreviews, document, contourScale,
            )
            return bitmap
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
    }

    /**
     * Draw one page in its original Android page coordinate system. The caller
     * supplies the page-to-sheet transform on [canvas], allowing PdfDocument to
     * retain handwriting contours, geometry and text as vector page content.
     */
    fun drawVectorPage(
        canvas: Canvas,
        elements: List<Element>,
        pageW: Int,
        pageH: Int,
        templatePath: String,
        colorMode: Boolean = false,
        inkMap: IntArray? = null,
        textColorOverride: Int? = null,
        linkColorOverride: Int? = null,
        layerPreviews: Map<Int, String> = emptyMap(),
        document: Boolean = false,
        contourScale: PageContourFrame.Scale = PageContourFrame.Scale.IDENTITY,
    ) {
        require(pageW > 0 && pageH > 0) { "invalid page size: ${pageW}x$pageH" }
        drawPage(
            canvas, elements, pageW, pageH, templatePath, 1f, colorMode || InkColorRemap.isActive(inkMap),
            inkMap, textColorOverride, linkColorOverride, layerPreviews, document, contourScale,
        )
    }

    private fun Element.isMarker() = when (type) {
        Element.TRAIL_TYPE_STROKE -> stroke?.penType == PEN_TYPE_MARKER
        Element.TRAIL_TYPE_GEO -> (geometry?.penType ?: stroke?.penType) == PEN_TYPE_MARKER
        else -> false
    }

    // Input is already ordered from bottom to top within each content type.
    private fun drawPage(
        canvas: Canvas,
        elements: List<Element>,
        pageW: Int,
        pageH: Int,
        templatePath: String,
        scale: Float,
        colorMode: Boolean,
        inkMap: IntArray?,
        textColorOverride: Int?,
        linkColorOverride: Int?,
        layerPreviews: Map<Int, String>,
        document: Boolean,
        contourScale: PageContourFrame.Scale,
    ) {
        val bounds = RectF(0f, 0f, pageW * scale, pageH * scale)
        canvas.drawRect(bounds, Paint().apply { color = Color.WHITE })
        val (markers, content) = elements.partition { it.isMarker() }
        fun drawInk(target: Canvas, element: Element, factor: Float, override: Int? = null) {
            when {
                element.type == Element.TRAIL_TYPE_STROKE || !element.contoursSrc.isNullOrEmpty() ->
                    drawStroke(target, element, factor, colorMode, inkMap, override, contourScale)
                element.type == Element.TRAIL_TYPE_GEO ->
                    drawGeometry(target, element, factor, colorMode, inkMap, override)
                else -> drawFiveStar(target, element, pageW, pageH, factor, colorMode, inkMap, override)
            }
        }

        val base = templatePath.takeIf { it.isNotEmpty() }?.let { BitmapFactory.decodeFile(it) }
        val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        try {
            if (document && base != null && markers.isNotEmpty()) {
                // Composite only the PDF base. One opaque marker plane avoids cumulative
                // darkening and keeps expensive blend operations out of PdfDocument.
                val paper = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
                try {
                    paper.eraseColor(Color.WHITE)
                    val background = Canvas(paper)
                    val save = background.save()
                    background.scale(base.width.toFloat() / pageW, base.height.toFloat() / pageH)
                    markers.forEach { drawInk(background, it, 1f) }
                    background.restoreToCount(save)
                    background.drawBitmap(base, 0f, 0f, Paint().apply {
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
                    })
                    canvas.drawBitmap(paper, null, bounds, imagePaint)
                } finally {
                    paper.recycle()
                }
            } else {
                if (base != null) canvas.drawBitmap(base, null, bounds, imagePaint)
                markers.forEach { drawInk(canvas, it, scale) }
            }
        } finally {
            base?.recycle()
        }

        // Only one layer preview needs to be decoded at a time.
        val pictures = content.filter { it.type == Element.TRAIL_TYPE_PICTURE }
        for ((layer, group) in pictures.groupBy { if (document) 0 else it.layerNum }) {
            val loadPreview = lazy {
                layerPreviews[layer]?.let { decodeSampledBitmap(it, bounds.width().toInt(), bounds.height().toInt()) }
            }
            try {
                group.forEach { drawPicture(canvas, it, pageW, pageH, scale, loadPreview) }
            } finally {
                if (loadPreview.isInitialized()) loadPreview.value?.recycle()
            }
        }
        for (element in content) {
            when (element.type) {
                Element.TRAIL_TYPE_TEXT, Element.TRAIL_TYPE_TEXT_DIGEST_QUOTE, Element.TRAIL_TYPE_TEXT_DIGEST_CREATE ->
                    drawText(canvas, element, scale, colorMode, inkMap, textColorOverride)
            }
        }
        for (layer in content.groupBy { it.layerNum }.values) {
            val styles = HashMap<Int, Int>()
            for (element in layer) {
                if (element.type != Element.TRAIL_TYPE_TILE) continue
                val title = element.title ?: continue
                if (title.style !in 1..4) continue
                title.controlTrailNums.orEmpty().forEach { if (it >= 0) styles[it] = title.style }
                drawTitleBackground(canvas, element, scale)
            }
            for (element in layer) {
                when (element.type) {
                    Element.TRAIL_TYPE_STROKE, Element.TRAIL_TYPE_GEO, Element.TRAIL_TYPE_FIVE_STAR -> {
                        val style = styles[element.trailNumInPage] ?: styles[element.trailNum]
                        drawInk(canvas, element, scale, style?.let(::titleInkColor))
                    }
                }
            }
        }
        content.forEach {
            if (it.type == Element.TRAIL_TYPE_LINK) drawLink(canvas, it, scale, linkColorOverride)
        }
    }

    private fun drawTitleBackground(canvas: Canvas, element: Element, scale: Float) {
        val title = element.title ?: return
        val rect = RectF(
            title.x * scale,
            title.y * scale,
            (title.x + title.width) * scale,
            (title.y + title.height) * scale,
        )
        if (rect.width() <= 0f || rect.height() <= 0f) return
        when (title.style) {
            1 -> canvas.drawRect(rect, Paint().apply {
                style = Paint.Style.FILL
                color = Color.BLACK
            })
            2 -> canvas.drawRect(rect, Paint().apply {
                style = Paint.Style.FILL
                color = Color.rgb(TITLE_DARK_GRAY, TITLE_DARK_GRAY, TITLE_DARK_GRAY)
            })
            3 -> canvas.drawRect(rect, Paint().apply {
                style = Paint.Style.FILL
                color = Color.rgb(TITLE_LIGHT_GRAY, TITLE_LIGHT_GRAY, TITLE_LIGHT_GRAY)
            })
            4 -> {
                canvas.drawRect(rect, Paint().apply {
                    style = Paint.Style.FILL
                    color = Color.WHITE
                })
                val hatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = (1.5f * scale).coerceAtLeast(1f)
                    strokeCap = Paint.Cap.SQUARE
                    color = Color.BLACK
                }
                canvas.save()
                canvas.clipRect(rect)
                var x = rect.left - rect.height()
                val step = TITLE_HATCH_STEP * scale
                while (x < rect.right) {
                    canvas.drawLine(x, rect.bottom, x + rect.height(), rect.top, hatchPaint)
                    x += step
                }
                canvas.restore()
            }
        }
    }

    private fun titleInkColor(style: Int): Int = when (style) {
        1, 2 -> Color.WHITE
        else -> Color.BLACK
    }

    private fun drawStroke(
        canvas: Canvas,
        element: Element,
        scale: Float,
        colorMode: Boolean,
        inkMap: IntArray?,
        colorOverride: Int? = null,
        contourScale: PageContourFrame.Scale = PageContourFrame.Scale.IDENTITY,
    ) {
        val contours = SupernoteInk.contours(element, contourScale)
        if (contours.isEmpty()) return
        val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
        contours.forEach { points ->
            path.moveTo(points[0] * scale, points[1] * scale)
            var index = 2
            while (index + 1 < points.size) {
                path.lineTo(points[index] * scale, points[index + 1] * scale)
                index += 2
            }
            path.close()
        }

        val stroke = element.stroke
        val geometry = if (element.type == Element.TRAIL_TYPE_GEO) element.geometry else null
        val color = colorOverride ?: resolveColor(geometry?.penColor ?: stroke?.penColor ?: 0, colorMode, inkMap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        canvas.drawPath(path, paint)
    }

    private fun drawGeometry(
        canvas: Canvas,
        element: Element,
        scale: Float,
        colorMode: Boolean,
        inkMap: IntArray?,
        colorOverride: Int? = null,
    ) {
        val geometry = element.geometry ?: return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (geometry.penWidth / GEOMETRY_PEN_WIDTH_SCALE * scale)
                .coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorOverride ?: resolveColor(geometry.penColor, colorMode, inkMap)
        }

        when (geometry.type) {
            "GEO_circle", "GEO_ellipse" -> {
                val center = geometry.ellipseCenterPoint ?: return
                val cx = center.x * scale
                val cy = center.y * scale
                val rx = geometry.ellipseMajorAxisRadius * scale
                val ry = geometry.ellipseMinorAxisRadius * scale
                canvas.save()
                canvas.rotate(geometry.ellipseAngle.toFloat(), cx, cy)
                canvas.drawOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), paint)
                canvas.restore()
            }
            else -> {
                val points = geometry.points ?: return
                if (points.size < 2) return
                val path = Path().apply {
                    moveTo(points[0].x * scale, points[0].y * scale)
                    for (index in 1 until points.size) {
                        lineTo(points[index].x * scale, points[index].y * scale)
                    }
                    if (geometry.type == "GEO_polygon" || geometry.type == "curvePolygon") close()
                }
                canvas.drawPath(path, paint)
            }
        }
    }

    private fun drawFiveStar(
        canvas: Canvas,
        element: Element,
        pageW: Int,
        pageH: Int,
        scale: Float,
        colorMode: Boolean,
        inkMap: IntArray?,
        colorOverride: Int? = null,
    ) {
        val points = element.fiveStar?.points ?: return
        if (points.size < 6) return
        val first = SupernotePointMapper.androidToPage(
            points[0].toFloat(), points[1].toFloat(), pageW, pageH,
        )
        val path = Path().apply { moveTo(first.x * scale, first.y * scale) }
        var index = 2
        while (index + 1 < points.size) {
            val point = SupernotePointMapper.androidToPage(
                points[index].toFloat(), points[index + 1].toFloat(), pageW, pageH,
            )
            path.lineTo(point.x * scale, point.y * scale)
            index += 2
        }
        path.close()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (element.thickness / FIVE_STAR_THICKNESS_SCALE * scale)
                .coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = colorOverride ?: resolveColor(0, colorMode, inkMap)
        }
        canvas.drawPath(path, paint)
    }

    private fun drawText(
        canvas: Canvas,
        element: Element,
        scale: Float,
        colorMode: Boolean,
        inkMap: IntArray?,
        textColorOverride: Int? = null,
    ) {
        val textBox = element.textBox ?: return
        val content = textBox.textContentFull ?: return
        if (content.isEmpty()) return
        val rect = textBox.textRect ?: return
        val frameRect = RectF(
            rect.left * scale,
            rect.top * scale,
            rect.right * scale,
            rect.bottom * scale,
        )
        if (frameRect.width() <= 0f || frameRect.height() <= 0f) return

        val frameStyle = textBox.textFrameStyle
        val frameWidth = ((textBox.textFrameWidth.takeIf { it > 0 } ?: 2) * scale)
            .coerceAtLeast(1f)
        drawTextFrame(canvas, frameRect, frameStyle, frameWidth, scale, textBox, colorMode)

        val framed = frameStyle in 1..3
        val paddingX = if (framed) maxOf(8f * scale, frameWidth * 1.5f) else 0f
        val paddingY = if (framed) maxOf(4f * scale, frameWidth) else 0f
        val textLeft = frameRect.left + paddingX
        val textTop = frameRect.top + paddingY
        val width = Math.round(frameRect.width() - paddingX * 2f)
        if (width <= 0) return

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColorOverride ?: resolveColor(textBox.textColor, colorMode, inkMap)
            textSize = (textBox.fontSize * scale).coerceAtLeast(1f)
            letterSpacing = textBox.letterSpacing
            typeface = resolveTypeface(textBox.fontPath, textBox.textBold, textBox.textItalics)
        }
        if (element.type == Element.TRAIL_TYPE_TEXT_DIGEST_CREATE) {
            drawDigestCreateMarker(canvas, frameRect, content, textPaint, scale)
            return
        }
        val alignment = when (textBox.textAlign) {
            1 -> Layout.Alignment.ALIGN_CENTER
            2 -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val spacingMultiplier = textBox.lineSpacingMultiplier.takeIf { it > 0f } ?: 1f
        val spacingExtra = textBox.lineSpacingExtra * scale
        @Suppress("DEPRECATION")
        val layout = StaticLayout(
            content, textPaint, width, alignment, spacingMultiplier, spacingExtra, false,
        )
        canvas.save()
        canvas.translate(textLeft, textTop)
        layout.draw(canvas)
        canvas.restore()
    }

    /** Host TEXT_DIGEST_CREATE appearance: brackets around an underlined label. */
    private fun drawDigestCreateMarker(
        canvas: Canvas,
        rect: RectF,
        content: String,
        textPaint: TextPaint,
        scale: Float,
    ) {
        val leftBracket = "["
        val rightBracket = "]"
        val gap = maxOf(3f * scale, textPaint.textSize * 0.12f)
        val leftWidth = textPaint.measureText(leftBracket)
        val contentWidth = textPaint.measureText(content)
        val rightWidth = textPaint.measureText(rightBracket)
        val totalWidth = leftWidth + gap + contentWidth + gap + rightWidth
        val startX = rect.centerX() - totalWidth / 2f
        val metrics = textPaint.fontMetrics
        val baseline = rect.centerY() - (metrics.ascent + metrics.descent) / 2f
        val contentX = startX + leftWidth + gap
        val rightX = contentX + contentWidth + gap

        canvas.drawText(leftBracket, startX, baseline, textPaint)
        canvas.drawText(content, contentX, baseline, textPaint)
        canvas.drawText(rightBracket, rightX, baseline, textPaint)

        val underlineY = baseline + maxOf(2f * scale, textPaint.textSize * 0.07f)
        canvas.drawLine(
            contentX,
            underlineY,
            contentX + contentWidth,
            underlineY,
            Paint(textPaint).apply {
                style = Paint.Style.STROKE
                strokeWidth = maxOf(1.5f * scale, textPaint.textSize * 0.04f)
                strokeCap = Paint.Cap.SQUARE
            },
        )
    }

    private fun drawTextFrame(
        canvas: Canvas,
        rect: RectF,
        frameStyle: Int,
        frameWidth: Float,
        scale: Float,
        textBox: Element.TextBox,
        colorMode: Boolean,
    ) {
        val radius = TEXT_FRAME_RADIUS * scale
        if (frameStyle == 2) {
            canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = resolveColor(textBox.textFrameFillColor, colorMode)
            })
        }
        if (frameStyle in 1..3) {
            val inset = frameWidth / 2f
            val strokeRect = RectF(rect).apply { inset(inset, inset) }
            canvas.drawRoundRect(strokeRect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = frameWidth
                color = resolveColor(textBox.textFrameStrokeColor, colorMode)
            })
        }
    }

    /** Apply the separate link color to frames, underlines, link text and chain icons. */
    private fun drawLink(
        canvas: Canvas,
        element: Element,
        scale: Float,
        linkColorOverride: Int?,
    ) {
        val linkColor = linkColorOverride ?: Color.BLACK
        val link = element.link ?: return
        val rect = RectF(
            link.x * scale,
            link.y * scale,
            (link.x + link.width) * scale,
            (link.y + link.height) * scale,
        )
        if (rect.width() <= 0f || rect.height() <= 0f) return

        val strokeWidth = (LINK_STROKE_WIDTH * scale).coerceAtLeast(1f)
        val decorationPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.MITER
            color = linkColor
            if (link.style == 2) {
                pathEffect = DashPathEffect(floatArrayOf(8f * scale, 4f * scale), 0f)
            }
        }

        if (link.category == 0) {
            val content = link.showText.takeIf { it.isNotBlank() } ?: link.fullText.orEmpty()
            if (content.isNotEmpty()) {
                val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = linkColor
                    textSize = (link.fontSize * scale).takeIf { it > 0f }
                        ?: (36f * scale).coerceAtLeast(1f)
                    typeface = resolveTypeface(link.fontPath, link.bold, link.italic)
                    isFakeBoldText = true
                }
                val metrics = textPaint.fontMetrics
                val baseline = rect.centerY() - (metrics.ascent + metrics.descent) / 2f
                canvas.drawText(content, rect.left + 10f * scale, baseline, textPaint)
            }
        }

        when (link.style) {
            0 -> canvas.drawLine(
                rect.left,
                rect.bottom - 2f * scale,
                rect.right,
                rect.bottom - 2f * scale,
                decorationPaint,
            )
            1, 2 -> canvas.drawRect(
                rect.left + 1f * scale,
                rect.top + 1f * scale,
                rect.right - 2f * scale,
                rect.bottom - 2f * scale,
                decorationPaint,
            )
        }

        val iconSize = LINK_ICON_SIZE * scale
        drawChainIcon(
            canvas,
            rect.right - LINK_ICON_OFFSET * scale,
            rect.bottom - LINK_ICON_OFFSET * scale,
            iconSize,
            linkColor,
        )
    }

    private fun drawChainIcon(
        canvas: Canvas,
        left: Float,
        top: Float,
        size: Float,
        color: Int,
    ) {
        val first = PathParser.createPathFromPathData(LINK_ICON_PATH_1) ?: return
        val second = PathParser.createPathFromPathData(LINK_ICON_PATH_2) ?: return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        }
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / 32f, size / 32f)
        canvas.drawPath(first, paint)
        canvas.drawPath(second, paint)
        canvas.restore()
    }

    private fun resolveTypeface(pathValue: String?, bold: Boolean, italic: Boolean): Typeface {
        val style = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val path = pathValue.orEmpty()
        return if (path.isNotEmpty() && File(path).exists()) {
            try {
                Typeface.create(Typeface.createFromFile(path), style)
            } catch (_: Exception) {
                Typeface.create(Typeface.DEFAULT, style)
            }
        } else {
            Typeface.create(Typeface.DEFAULT, style)
        }
    }

    private fun drawPicture(
        canvas: Canvas,
        element: Element,
        pageW: Int,
        pageH: Int,
        scale: Float,
        layerPreview: Lazy<Bitmap?>,
    ) {
        val picture = element.picture ?: return
        val rect = picture.rect ?: return
        // picture.rect is already in Android page coordinates; map directly by
        // the page-to-output scale.
        val left = minOf(rect.left, rect.right).toFloat()
        val top = minOf(rect.top, rect.bottom).toFloat()
        val right = maxOf(rect.left, rect.right).toFloat()
        val bottom = maxOf(rect.top, rect.bottom).toFloat()
        val destination = RectF(
            left * scale,
            top * scale,
            right * scale,
            bottom * scale,
        )
        if (destination.width() <= 0f || destination.height() <= 0f) {
            AppLog.w(TAG, "picture degenerate rect: l=${rect.left} t=${rect.top} r=${rect.right} b=${rect.bottom}")
            return
        }

        val path = picture.picturePath.orEmpty()
        if (path.isNotEmpty() && File(path).exists()) {
            // Use the original image directly when older firmware writes it to an accessible location.
            val bitmap = decodeSampledBitmap(
                path,
                destination.width().toInt().coerceAtLeast(1),
                destination.height().toInt().coerceAtLeast(1),
            )
            if (bitmap != null) {
                try {
                    canvas.drawBitmap(
                        bitmap, null, destination,
                        Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
                    )
                } finally {
                    bitmap.recycle()
                }
                return
            }
            AppLog.w(TAG, "picture decode failed: $path")
        } else {
            AppLog.i(TAG, "picture path unreadable ($path), using layer preview crop")
        }

        // Host previews include strokes on the same layer. Crop to the image bounds.
        val preview = layerPreview.value ?: return
        val px = preview.width.toFloat() / pageW
        val py = preview.height.toFloat() / pageH
        val src = Rect(
            (left * px).toInt().coerceIn(0, preview.width),
            (top * py).toInt().coerceIn(0, preview.height),
            (right * px).toInt().coerceIn(0, preview.width),
            (bottom * py).toInt().coerceIn(0, preview.height),
        )
        AppLog.i(TAG, "picture crop: pageRect=l$left,t$top,r$right,b$bottom " +
            "page=${pageW}x${pageH} " +
            "preview=${preview.width}x${preview.height} src=$src dst=$destination")
        if (src.width() <= 0 || src.height() <= 0) {
            AppLog.w(TAG, "picture preview crop empty, skipped")
            return
        }
        canvas.drawBitmap(
            preview, src, destination,
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
    }

    private fun decodeSampledBitmap(path: String, targetW: Int, targetH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (
            bounds.outWidth / (sample * 2) >= targetW &&
            bounds.outHeight / (sample * 2) >= targetH
        ) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
    }

    private fun resolveColor(raw: Int, colorMode: Boolean, inkMap: IntArray? = null): Int {
        val value = raw.toLong() and 0xFFFFFFFFL
        return if (value <= 0xFF) {
            val gray = if (value == 0xFEL) 255 else value.toInt()
            val mapped = InkColorRemap.mappedTarget(gray, inkMap)
            if (mapped != null) {
                mapped
            } else {
                Color.rgb(gray, gray, gray)
            }
        } else if (colorMode) {
            (0xFF000000L or (value and 0x00FFFFFFL)).toInt()
        } else {
            val color = value.toInt()
            val luminance = (
                Color.red(color) * 77 + Color.green(color) * 150 + Color.blue(color) * 29
            ) shr 8
            Color.rgb(luminance, luminance, luminance)
        }
    }
}
