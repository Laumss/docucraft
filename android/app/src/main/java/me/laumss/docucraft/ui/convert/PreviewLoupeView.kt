package me.laumss.docucraft.ui.convert

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import me.laumss.docucraft.host.HcScale
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Preview zoom modes toggled from the preview zoom icon (normal ↔ 2x split loupe). */
internal enum class PreviewZoomMode(val factor: Float) {
    NORMAL(1f),
    LOUPE_2X(2f);

    fun next(): PreviewZoomMode = if (this == NORMAL) LOUPE_2X else NORMAL

    val isLoupe: Boolean get() = this != NORMAL
}

/** Spatial arrangement of the full-page thumbnail and magnified detail region. */
internal enum class LoupeLayoutMode {
    SIDE_BY_SIDE,
    STACKED,
    OVERLAY_RIGHT,
}

/** Pure normalized crop & clamping math for the split thumbnail + magnified crop view. */
internal object LoupeGeometry {
    data class ViewportRect(
        val cx: Float,
        val cy: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top

        fun toBitmapRect(bmpW: Int, bmpH: Int): Rect {
            val l = (left * bmpW).roundToInt().coerceIn(0, (bmpW - 1).coerceAtLeast(0))
            val t = (top * bmpH).roundToInt().coerceIn(0, (bmpH - 1).coerceAtLeast(0))
            val r = (right * bmpW).roundToInt().coerceIn(l + 1, bmpW.coerceAtLeast(l + 1))
            val b = (bottom * bmpH).roundToInt().coerceIn(t + 1, bmpH.coerceAtLeast(t + 1))
            return Rect(l, t, r, b)
        }
    }

    /**
     * Computes a clamped normalized crop rectangle matching [detailW]:[detailH] at magnification [zoom]
     * inside a bitmap of size [bmpW]x[bmpH], centered as close as possible to ([cx], [cy]).
     */
    fun compute(
        bmpW: Int,
        bmpH: Int,
        detailW: Int,
        detailH: Int,
        zoom: Float,
        cx: Float,
        cy: Float,
    ): ViewportRect {
        if (bmpW <= 0 || bmpH <= 0) return ViewportRect(0.5f, 0.5f, 0f, 0f, 1f, 1f)
        val z = zoom.coerceAtLeast(1f)
        val detailAspect = if (detailW > 0 && detailH > 0) detailW.toFloat() / detailH else bmpW.toFloat() / bmpH
        var cropW = (bmpW / z).coerceIn(1f, bmpW.toFloat())
        var cropH = (cropW / detailAspect).coerceAtMost(bmpH.toFloat())
        if (cropH >= bmpH.toFloat()) {
            cropW = (cropH * detailAspect).coerceAtMost(bmpW.toFloat())
        }
        val normW = (cropW / bmpW).coerceIn(0.05f, 1f)
        val normH = (cropH / bmpH).coerceIn(0.05f, 1f)
        val halfW = normW * 0.5f
        val halfH = normH * 0.5f
        val clampedX = cx.coerceIn(halfW, 1f - halfW)
        val clampedY = cy.coerceIn(halfH, 1f - halfH)
        return ViewportRect(
            cx = clampedX,
            cy = clampedY,
            left = (clampedX - halfW).coerceIn(0f, 1f),
            top = (clampedY - halfH).coerceIn(0f, 1f),
            right = (clampedX + halfW).coerceIn(0f, 1f),
            bottom = (clampedY + halfH).coerceIn(0f, 1f),
        )
    }
}

/**
 * Split thumbnail + magnified detail preview modeled on Mosaic's OverviewMap interaction:
 * - Overview at left or below shows the full page with a draggable viewport box.
 * - Detail at right or above shows the live crop and accepts drag panning.
 * - The panes share a throttled redraw. The panel holds A2 refresh until the drag ends.
 */
internal class PreviewLoupeView(
    ctx: Context,
    private val onDragStateChanged: (Boolean) -> Unit,
) : FrameLayout(ctx) {
    private var bitmap: Bitmap? = null
    private var zoomFactor: Float = 2f
    private var jpegQuality: Int = 100
    private var centerX: Float = 0.5f
    private var centerY: Float = 0.42f
    private var dragOrigin: LoupeGeometry.ViewportRect? = null
    private var dragging: Boolean = false
    private var framePosted = false
    private var lastMotionFrame = 0L
    private val motionFrame = Runnable {
        framePosted = false
        lastMotionFrame = SystemClock.uptimeMillis()
        overviewPane.invalidate()
        detailPane.invalidate()
    }
    private val splitBox = LinearLayout(ctx).apply { gravity = Gravity.CENTER }

    var layoutMode: LoupeLayoutMode = LoupeLayoutMode.SIDE_BY_SIDE
        private set

    val overviewPane = OverviewPane(ctx)
    val detailPane = DetailPane(ctx)

    init {
        setLayoutMode(LoupeLayoutMode.SIDE_BY_SIDE)
    }

    fun setStacked(stacked: Boolean) {
        setLayoutMode(if (stacked) LoupeLayoutMode.STACKED else LoupeLayoutMode.SIDE_BY_SIDE)
    }

    fun setLayoutMode(mode: LoupeLayoutMode) {
        if (layoutMode == mode && childCount > 0) return
        cancelDrag()
        (overviewPane.parent as? ViewGroup)?.removeView(overviewPane)
        (detailPane.parent as? ViewGroup)?.removeView(detailPane)
        splitBox.removeAllViews()
        removeAllViews()
        layoutMode = mode
        val gap = HcScale.dp(context, 10)
        when (mode) {
            LoupeLayoutMode.STACKED -> {
                splitBox.orientation = LinearLayout.VERTICAL
                splitBox.addView(detailPane, LinearLayout.LayoutParams(-1, 0, .56f))
                splitBox.addView(overviewPane, LinearLayout.LayoutParams(-1, 0, .44f).apply { topMargin = gap })
                addView(splitBox, LayoutParams(-1, -1))
            }
            LoupeLayoutMode.SIDE_BY_SIDE -> {
                splitBox.orientation = LinearLayout.HORIZONTAL
                splitBox.addView(overviewPane, LinearLayout.LayoutParams(0, -1, .44f))
                splitBox.addView(detailPane, LinearLayout.LayoutParams(0, -1, .56f).apply { marginStart = gap })
                addView(splitBox, LayoutParams(-1, -1))
            }
            LoupeLayoutMode.OVERLAY_RIGHT -> {
                addView(overviewPane, LayoutParams(-1, -1))
                addView(detailPane, LayoutParams(-2, -1, Gravity.END or Gravity.CENTER_VERTICAL))
                if (centerX > 0.45f) centerX = 0.28f
            }
        }
        detailPane.clearQualityCache()
        overviewPane.invalidate()
        detailPane.invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (layoutMode == LoupeLayoutMode.OVERLAY_RIGHT) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val pad = HcScale.dp(context, 8)
            val detailW = ((w - pad * 2) * 0.48f).roundToInt().coerceAtLeast(1)
            val detailH = (h - pad * 2).coerceAtLeast(1)
            (detailPane.layoutParams as LayoutParams).apply {
                width = detailW
                height = detailH
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                marginEnd = pad
                topMargin = pad
                bottomMargin = pad
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun setBitmap(bmp: Bitmap?) {
        if (bitmap !== bmp) detailPane.clearQualityCache()
        bitmap = bmp
        overviewPane.invalidate()
        detailPane.invalidate()
    }

    /**
     * Sets the target JPEG quality (85/90/95/100) simulated ONLY in the magnified right pane when resting.
     * Normal thumbnails stay raw uncompressed bitmaps for maximum preview speed.
     */
    fun setJpegQuality(quality: Int) {
        val clamped = quality.coerceIn(75, 100)
        if (jpegQuality == clamped) return
        jpegQuality = clamped
        detailPane.clearQualityCache()
        detailPane.invalidate()
    }

    fun setZoom(factor: Float) {
        if (zoomFactor == factor) return
        zoomFactor = factor.coerceAtLeast(1f)
        detailPane.clearQualityCache()
        overviewPane.invalidate()
        detailPane.invalidate()
    }

    fun viewportCenter(): Pair<Float, Float> = centerX to centerY

    fun setCenter(nx: Float, ny: Float) {
        val vp = currentViewport(nx, ny)
        centerX = vp.cx
        centerY = vp.cy
        overviewPane.invalidate()
        detailPane.invalidate()
    }

    private fun requestMotionFrame() {
        val now = SystemClock.uptimeMillis()
        val wait = (70L - (now - lastMotionFrame)).coerceAtLeast(0L)
        if (framePosted) return
        if (wait == 0L) {
            lastMotionFrame = now
            overviewPane.invalidate()
            detailPane.invalidate()
        } else {
            framePosted = true
            postDelayed(motionFrame, wait)
        }
    }

    fun cancelDrag() {
        if (!dragging) return
        dragging = false
        dragOrigin = null
        onDragStateChanged(false)
        removeCallbacks(motionFrame)
        framePosted = false
        overviewPane.invalidate()
        detailPane.invalidate()
    }

    internal fun currentViewport(cx: Float = centerX, cy: Float = centerY): LoupeGeometry.ViewportRect {
        val bmp = bitmap ?: return LoupeGeometry.ViewportRect(0.5f, 0.5f, 0f, 0f, 1f, 1f)
        val effectiveZoom = if (layoutMode == LoupeLayoutMode.OVERLAY_RIGHT) {
            val pageW = overviewPane.renderedWidth(bmp.width, bmp.height)
            val detailW = detailPane.width
            if (pageW > 0f && detailW > 0) (zoomFactor * (pageW / detailW)).coerceAtLeast(zoomFactor) else zoomFactor
        } else {
            zoomFactor
        }
        return LoupeGeometry.compute(bmp.width, bmp.height, detailPane.width, detailPane.height, effectiveZoom, cx, cy)
    }

    private fun startDrag() {
        if (dragging) return
        dragging = true
        dragOrigin = currentViewport()
        onDragStateChanged(true)
    }

    private fun endDrag(commit: Boolean) {
        if (!dragging) return
        if (!commit) {
            dragOrigin?.let {
                centerX = it.cx
                centerY = it.cy
            }
        }
        dragging = false
        dragOrigin = null
        onDragStateChanged(false)
        overviewPane.invalidate()
        detailPane.invalidate()
    }

    private fun moveTo(nx: Float, ny: Float) {
        val prev = currentViewport()
        val next = currentViewport(nx, ny)
        if (prev.cx == next.cx && prev.cy == next.cy) return
        centerX = next.cx
        centerY = next.cy
        if (dragging) requestMotionFrame() else {
            overviewPane.invalidate()
            detailPane.invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        removeCallbacks(motionFrame)
        detailPane.clearQualityCache()
        super.onDetachedFromWindow()
    }

    /** Left pane: full page thumbnail with Mosaic-style black-and-halo draggable viewport box. */
    internal inner class OverviewPane(ctx: Context) : View(ctx) {
        private val density = ctx.resources.displayMetrics.density
        private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        private val frameHitPadPx = 8f * density
        private val frameHitMinPx = 32f * density
        private val frameStrokePx = 2.5f * density
        private val frameHaloPx = 1f * density

        private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val paperBorder = Paint().apply {
            color = Color.rgb(185, 185, 185)
            style = Paint.Style.STROKE
            strokeWidth = HcScale.px(ctx, 2).coerceAtLeast(1).toFloat()
        }
        private val overlayPaperBorder = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = HcScale.px(ctx, 3).coerceAtLeast(2).toFloat()
        }
        private val frameHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = frameStrokePx + 2f * frameHaloPx
        }
        private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.BLACK
            strokeWidth = frameStrokePx
        }
        private val originPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.BLACK
            strokeWidth = density.coerceAtLeast(1f)
            pathEffect = DashPathEffect(floatArrayOf(5f * density, 3f * density), 0f)
        }

        private val pageRect = RectF()
        private val boxRect = RectF()
        private val originRect = RectF()

        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var hitFrame = false
        private var moved = false

        internal fun renderedWidth(bmpW: Int, bmpH: Int): Float {
            if (bmpW <= 0 || bmpH <= 0 || width <= 0 || height <= 0) return 0f
            val availW = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
            val availH = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
            return bmpW * minOf(availW / bmpW, availH / bmpH)
        }

        private fun updatePageRect(): Boolean {
            val bmp = bitmap ?: return false
            if (bmp.width <= 0 || bmp.height <= 0 || width <= 0 || height <= 0) return false
            val availW = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
            val availH = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
            val scale = minOf(availW / bmp.width, availH / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val left = paddingLeft + (availW - dw) * 0.5f
            val top = paddingTop + (availH - dh) * 0.5f
            pageRect.set(left, top, left + dw, top + dh)
            return true
        }

        private fun mapViewport(vp: LoupeGeometry.ViewportRect, out: RectF) {
            out.set(
                pageRect.left + vp.left * pageRect.width(),
                pageRect.top + vp.top * pageRect.height(),
                pageRect.left + vp.right * pageRect.width(),
                pageRect.top + vp.bottom * pageRect.height(),
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = bitmap ?: return
            if (!updatePageRect()) return
            canvas.drawBitmap(bmp, null, pageRect, imagePaint)
            val border = if (layoutMode == LoupeLayoutMode.OVERLAY_RIGHT) overlayPaperBorder else paperBorder
            val halfBorder = border.strokeWidth * 0.5f
            canvas.drawRect(
                pageRect.left + halfBorder, pageRect.top + halfBorder,
                pageRect.right - halfBorder, pageRect.bottom - halfBorder, border
            )
            val save = canvas.save()
            canvas.clipRect(pageRect)
            dragOrigin?.let { orig ->
                mapViewport(orig, originRect)
                canvas.drawRect(originRect, originPaint)
            }
            mapViewport(currentViewport(), boxRect)
            val inset = frameStrokePx * 0.5f
            boxRect.inset(inset, inset)
            if (boxRect.width() < 0f) { boxRect.left = boxRect.centerX(); boxRect.right = boxRect.left }
            if (boxRect.height() < 0f) { boxRect.top = boxRect.centerY(); boxRect.bottom = boxRect.top }
            canvas.drawRect(boxRect, frameHalo)
            canvas.drawRect(boxRect, framePaint)
            canvas.restoreToCount(save)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!updatePageRect()) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    downX = event.x
                    downY = event.y
                    lastX = event.x
                    lastY = event.y
                    moved = false
                    mapViewport(currentViewport(), boxRect)
                    val cx = boxRect.centerX()
                    val cy = boxRect.centerY()
                    val hx = max(boxRect.width() * 0.5f + frameHitPadPx, frameHitMinPx * 0.5f)
                    val hy = max(boxRect.height() * 0.5f + frameHitPadPx, frameHitMinPx * 0.5f)
                    hitFrame = event.x in (cx - hx)..(cx + hx) && event.y in (cy - hy)..(cy + hy)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && hypot(event.x - downX, event.y - downY) > touchSlop) {
                        moved = true
                        startDrag()
                        if (!hitFrame && pageRect.width() > 0f && pageRect.height() > 0f) {
                            val nx = ((event.x - pageRect.left) / pageRect.width()).coerceIn(0f, 1f)
                            val ny = ((event.y - pageRect.top) / pageRect.height()).coerceIn(0f, 1f)
                            moveTo(nx, ny)
                        }
                    }
                    if (moved && pageRect.width() > 0f && pageRect.height() > 0f) {
                        if (hitFrame) {
                            val dx = (event.x - lastX) / pageRect.width()
                            val dy = (event.y - lastY) / pageRect.height()
                            moveTo(centerX + dx, centerY + dy)
                        } else {
                            val nx = ((event.x - pageRect.left) / pageRect.width()).coerceIn(0f, 1f)
                            val ny = ((event.y - pageRect.top) / pageRect.height()).coerceIn(0f, 1f)
                            moveTo(nx, ny)
                        }
                    }
                    lastX = event.x
                    lastY = event.y
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                    if (moved) {
                        endDrag(commit = !cancelled)
                    } else if (!cancelled && pageRect.contains(event.x, event.y)) {
                        val nx = ((event.x - pageRect.left) / pageRect.width()).coerceIn(0f, 1f)
                        val ny = ((event.y - pageRect.top) / pageRect.height()).coerceIn(0f, 1f)
                        setCenter(nx, ny)
                    }
                    moved = false
                }
            }
            return true
        }
    }

    /** Right pane: crisp live magnified crop matching the exact viewport box; supports direct pan dragging. */
    internal inner class DetailPane(ctx: Context) : View(ctx) {
        private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
        private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val borderPaint = Paint().apply {
            color = Color.rgb(185, 185, 185)
            style = Paint.Style.STROKE
            strokeWidth = HcScale.px(ctx, 2).coerceAtLeast(1).toFloat()
        }
        private val overlayBorderPaint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = HcScale.px(ctx, 3).coerceAtLeast(2).toFloat()
        }
        private val overlayHaloPaint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = overlayBorderPaint.strokeWidth + HcScale.px(ctx, 2).coerceAtLeast(2) * 2f
        }
        private val dstRect = RectF()
        private var cachedPatch: Bitmap? = null
        private var cachedSrcBmp: Bitmap? = null
        private val cachedSrcRect = Rect()
        private var cachedQuality = 100
        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastY = 0f
        private var panning = false

        fun clearQualityCache() {
            cachedPatch?.recycle()
            cachedPatch = null
            cachedSrcBmp = null
            cachedSrcRect.setEmpty()
            cachedQuality = 100
        }

        private fun jpegPreviewPatch(bmp: Bitmap, src: Rect, quality: Int): Bitmap? {
            if (quality >= 100 || src.width() <= 0 || src.height() <= 0) return null
            if (cachedPatch != null && cachedSrcBmp === bmp && cachedSrcRect == src && cachedQuality == quality) {
                return cachedPatch
            }
            clearQualityCache()
            val decoded = runCatching {
                val crop = Bitmap.createBitmap(bmp, src.left, src.top, src.width(), src.height())
                try {
                    val out = ByteArrayOutputStream()
                    if (!crop.compress(Bitmap.CompressFormat.JPEG, quality, out)) return@runCatching null
                    val bytes = out.toByteArray()
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } finally {
                    crop.recycle()
                }
            }.getOrNull() ?: return null
            cachedPatch = decoded
            cachedSrcBmp = bmp
            cachedSrcRect.set(src)
            cachedQuality = quality
            return decoded
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            clearQualityCache()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = bitmap ?: return
            if (bmp.width <= 0 || bmp.height <= 0 || width <= 0 || height <= 0) return
            val vp = currentViewport()
            val src = vp.toBitmapRect(bmp.width, bmp.height)
            dstRect.set(paddingLeft.toFloat(), paddingTop.toFloat(), (width - paddingRight).toFloat(), (height - paddingBottom).toFloat())
            canvas.drawColor(Color.WHITE)
            // Show actual JPEG quality compression only in the resting magnified view; during drag draw raw for speed.
            val patch = if (!dragging && jpegQuality < 100) jpegPreviewPatch(bmp, src, jpegQuality) else null
            if (patch != null) {
                canvas.drawBitmap(patch, null, dstRect, imagePaint)
            } else {
                canvas.drawBitmap(bmp, src, dstRect, imagePaint)
            }
            if (layoutMode == LoupeLayoutMode.OVERLAY_RIGHT) {
                val half = overlayBorderPaint.strokeWidth * 0.5f
                canvas.drawRect(dstRect.left + half, dstRect.top + half, dstRect.right - half, dstRect.bottom - half, overlayHaloPaint)
                canvas.drawRect(dstRect.left + half, dstRect.top + half, dstRect.right - half, dstRect.bottom - half, overlayBorderPaint)
            } else {
                val half = borderPaint.strokeWidth * 0.5f
                canvas.drawRect(dstRect.left + half, dstRect.top + half, dstRect.right - half, dstRect.bottom - half, borderPaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (bitmap == null || width <= 0 || height <= 0) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    downX = event.x
                    downY = event.y
                    lastX = event.x
                    lastY = event.y
                    panning = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!panning && hypot(event.x - downX, event.y - downY) > touchSlop) {
                        panning = true
                        startDrag()
                    }
                    if (panning) {
                        val vp = currentViewport()
                        val dxNorm = -((event.x - lastX) / width.toFloat()) * vp.width
                        val dyNorm = -((event.y - lastY) / height.toFloat()) * vp.height
                        moveTo(centerX + dxNorm, centerY + dyNorm)
                    }
                    lastX = event.x
                    lastY = event.y
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (panning) endDrag(commit = event.actionMasked != MotionEvent.ACTION_CANCEL)
                    panning = false
                }
            }
            return true
        }
    }
}

/** Crisp drawn magnifying glass icon: '+' for zoom-in, '−' when [zoomOut] is true. */
internal class LoupeIconView(ctx: Context) : View(ctx) {
    var zoomOut: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = HcScale.px(ctx, 3).coerceAtLeast(2).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height).toFloat()
        if (s <= 0f) return
        val cx = width * 0.42f
        val cy = height * 0.42f
        val r = s * 0.28f
        canvas.drawCircle(cx, cy, r, stroke)
        val arm = r * 0.45f
        canvas.drawLine(cx - arm, cy, cx + arm, cy, stroke)
        if (!zoomOut) canvas.drawLine(cx, cy - arm, cx, cy + arm, stroke)
        val diag = r * 0.72f
        canvas.drawLine(cx + diag, cy + diag, width * 0.86f, height * 0.86f, stroke)
    }
}

/** Crisp drawn 4-corner fullscreen icon [ ⛶ ] for the preview toolbar. */
internal class FullscreenIconView(ctx: Context) : View(ctx) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeWidth = HcScale.px(ctx, 3).coerceAtLeast(2).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = stroke.strokeWidth
        val l = pad
        val t = pad
        val r = width - pad
        val b = height - pad
        val seg = minOf(r - l, b - t) * 0.30f
        if (seg <= 0f) return
        // Top-left
        canvas.drawLine(l, t + seg, l, t, stroke)
        canvas.drawLine(l, t, l + seg, t, stroke)
        // Top-right
        canvas.drawLine(r - seg, t, r, t, stroke)
        canvas.drawLine(r, t, r, t + seg, stroke)
        // Bottom-left
        canvas.drawLine(l, b - seg, l, b, stroke)
        canvas.drawLine(l, b, l + seg, b, stroke)
        // Bottom-right
        canvas.drawLine(r - seg, b, r, b, stroke)
        canvas.drawLine(r, b - seg, r, b, stroke)
    }
}
