package me.laumss.docucraft.ui.convert

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.HcScrollHost
import kotlin.math.abs

internal const val PANEL_GRAY = 0xffdbdbdb.toInt()

/**
 * Preserve the paper aspect ratio. Paired pages share a stable frame, while a
 * single page uses its own bounds. The gray surround is outside the paper.
 */
internal class ExactPageView(ctx: Context) : ImageView(ctx) {
    private val borderPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = HcScale.px(ctx, 3).coerceAtLeast(2).toFloat()
    }
    private val boundsRect = RectF()

    init {
        scaleType = ScaleType.FIT_CENTER
        adjustViewBounds = false
    }

    private var paired = false

    fun setPaired(value: Boolean) {
        if (paired == value) return
        paired = value
        val pad = if (value) borderPaint.strokeWidth.toInt() else 0
        setPadding(pad, pad, pad, pad)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val half = borderPaint.strokeWidth / 2f
        if (paired) {
            boundsRect.set(half, half, width - half, height - half)
            canvas.drawRect(boundsRect, borderPaint)
            return
        }
        val d = drawable ?: return
        val dw = d.intrinsicWidth
        val dh = d.intrinsicHeight
        if (dw <= 0 || dh <= 0) return
        val availW = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
        val availH = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
        val scale = minOf(availW / dw, availH / dh)
        val drawW = dw * scale
        val drawH = dh * scale
        val left = paddingLeft + (availW - drawW) / 2f
        val top = paddingTop + (availH - drawH) / 2f
        boundsRect.set(left + half, top + half, left + drawW - half, top + drawH - half)
        canvas.drawRect(boundsRect, borderPaint)
    }
}

/** The primary view has a preset rail. Detail reserves two page slots in either orientation. */
@SuppressLint("ClickableViewAccessibility")
internal class ConversionLayout(
    private val ctx: Context,
    onLoupeDrag: (Boolean) -> Unit = {},
    private val onPrevPage: () -> Unit = {},
    private val onNextPage: () -> Unit = {},
) {
    private fun dp(v: Int) = HcScale.dp(ctx, v)

    /** Primary rendered page. */
    val image = ExactPageView(ctx)

    /** Companion page for landscape and detail previews. */
    val secondImage = ExactPageView(ctx).apply { visibility = View.GONE }

    /** Split thumbnail + magnified crop view; the panel holds full-screen auto while it is dragged. */
    val loupe = PreviewLoupeView(ctx, onLoupeDrag).apply { visibility = View.GONE }

    /** Bilingual plain-text preview. */
    val text = TextView(ctx).apply {
        setTextColor(Color.BLACK)
        textSize = HcScale.sp(ctx, 14f)
        val pad = dp(16)
        setPadding(pad, pad, pad, pad)
    }
    private val textScroll = ScrollView(ctx).apply { addView(text); visibility = View.GONE }

    /** Overlay loading, recognition or error status on the page. */
    val status = TextView(ctx).apply {
        setTextColor(Color.BLACK)
        setBackgroundColor(Color.WHITE)
        textSize = HcScale.sp(ctx, 15.5f)
        gravity = Gravity.CENTER
        val pad = dp(12)
        setPadding(pad, pad, pad, pad)
        visibility = View.GONE
    }

    /** Mode tabs bar across top (hidden in Level 2). */
    val topChrome = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
    }

    /** Full-width source and actions row directly above the preview stage (hidden in Level 2). */
    val fileHeaderHost = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
    }

    /** Right-side narrow preset column beside preview in Level 1 (hidden in Level 2 and Image/TXT mode). */
    val presetHost = FrameLayout(ctx).apply {
        setBackgroundColor(Color.WHITE)
    }

    /** Page locator and status notes share the toolbar with zoom and fullscreen. */
    val footer = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }

    internal val loupeIcon = LoupeIconView(ctx)

    val loupeButton = FrameLayout(ctx).apply {
        isClickable = true
        contentDescription = Strings.t("preview_loupe")
        setPadding(dp(8), dp(4), dp(8), dp(4))
        addView(loupeIcon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
    }

    val fullscreenButton = FrameLayout(ctx).apply {
        isClickable = true
        contentDescription = Strings.t("preview_fullscreen")
        setPadding(dp(8), dp(4), dp(8), dp(4))
        addView(FullscreenIconView(ctx), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
    }

    val fontButton = TextView(ctx).apply {
        text = "Aa"
        contentDescription = Strings.t("font_adjust")
        gravity = Gravity.CENTER
        setTextColor(Color.BLACK)
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textSize = HcScale.sp(ctx, 20f)
        includeFontPadding = false
        visibility = View.GONE
    }

    val detailPager = PreviewPager(ctx, onPrevPage, onNextPage)

    private val toolbarRow = object : LinearLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!isDetail) {
                val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                footer.measure(free, free)
                val icons = getChildAt(1)
                icons.measure(free, free)
                val stack = footer.childCount > 1 ||
                    footer.measuredWidth + icons.measuredWidth > MeasureSpec.getSize(widthMeasureSpec)
                orientation = if (stack) VERTICAL else HORIZONTAL
                (footer.layoutParams as LayoutParams).apply {
                    width = if (stack) -1 else 0
                    weight = if (stack) 0f else 1f
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply { setBackgroundColor(Color.WHITE) }

    private val iconWidth get() = dp(if (isLandscape) 40 else 36)

    private fun buildToolbar() {
        listOf(footer, detailPager, loupeButton, fullscreenButton, fontButton).forEach(::detach)
        toolbarRow.removeAllViews()
        toolbarRow.orientation = LinearLayout.HORIZONTAL
        toolbarRow.gravity = if (isDetail) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.CENTER
        if (isDetail) toolbarRow.addView(detailPager, LinearLayout.LayoutParams(0, dp(42), 1f))
        else toolbarRow.addView(footer, LinearLayout.LayoutParams(0, -2, 1f))
        val icons = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            addView(loupeButton, LinearLayout.LayoutParams(iconWidth, dp(42)))
            addView(fullscreenButton, LinearLayout.LayoutParams(iconWidth, dp(42)))
            addView(fontButton, LinearLayout.LayoutParams(iconWidth, dp(42)))
        }
        toolbarRow.addView(icons)
    }

    private val pagesRow = object : LinearLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            if (secondImage.visibility != VISIBLE) return
            // Weighted LinearLayout gives one child the rounding pixel on odd
            // dimensions. Keep both frames identical, leaving that pixel outside.
            val w = minOf(image.measuredWidth, secondImage.measuredWidth)
            val h = minOf(image.measuredHeight, secondImage.measuredHeight)
            for (page in arrayOf(image, secondImage)) {
                if (page.measuredWidth != w || page.measuredHeight != h)
                    page.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            }
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(image, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        addView(secondImage, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(8)
        })
    }

    private var navVisible = false
    private var navCanPrev = false
    private var navCanNext = false

    private val swipeThreshold = maxOf(ViewConfiguration.get(ctx).scaledTouchSlop * 2, dp(36)).toFloat()
    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipeTracking = false

    internal val stageBox = object : FrameLayout(ctx) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (!navVisible || showingLoupe || showingText) return false
            val tool = ev.getToolType(0)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeDownX = ev.x
                    swipeDownY = ev.y
                    swipeTracking = true
                }
                MotionEvent.ACTION_MOVE -> if (swipeTracking) {
                    val dx = ev.x - swipeDownX
                    val dy = ev.y - swipeDownY
                    if (abs(dx) >= swipeThreshold * 0.5f && abs(dx) > abs(dy) * 1.3f) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> swipeTracking = false
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!navVisible || showingLoupe || showingText) return false
            val tool = event.getToolType(0)
            if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeDownX = event.x
                    swipeDownY = event.y
                    swipeTracking = true
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (swipeTracking) {
                        swipeTracking = false
                        val dx = event.x - swipeDownX
                        val dy = event.y - swipeDownY
                        if (abs(dx) >= swipeThreshold && abs(dx) > abs(dy) * 1.3f) {
                            if (dx < 0 && navCanNext) onNextPage()
                            else if (dx > 0 && navCanPrev) onPrevPage()
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    swipeTracking = false
                    return false
                }
                else -> return swipeTracking
            }
        }
    }.apply {
        setBackgroundColor(PANEL_GRAY)
        setPadding(dp(2), dp(2), dp(2), dp(2))
        addView(pagesRow, FrameLayout.LayoutParams(-1, -1))
        addView(loupe, FrameLayout.LayoutParams(-1, -1))
        addView(textScroll, FrameLayout.LayoutParams(-1, -1))
        addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private val detailTitle = TextView(ctx).apply {
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
        setTextColor(Color.BLACK)
        typeface = Typeface.DEFAULT_BOLD
        textSize = HcScale.sp(ctx, 15.5f)
        setBackgroundColor(Color.WHITE)
        setPadding(dp(16), dp(6), dp(16), dp(6))
        visibility = View.GONE
    }

    private val previewColumn = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(stageBox, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    val preview = FrameLayout(ctx).apply {
        setBackgroundColor(Color.WHITE)
        addView(previewColumn, FrameLayout.LayoutParams(-1, -1))
    }

    /** Bottom primary controls or the detail matrix. */
    val controls = HcScrollHost(ctx)

    /**
     * Bottom wrapper for [controls] that tightly wraps short control sets (giving maximum height to the
     * preview above) while capping tall content so [controls] scrolls cleanly without crushing the preview.
     */
    private val controlsDock = object : FrameLayout(ctx) {
        var maxHeightRatio = 0.45f
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val childWSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
            controls.content.measure(childWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val natural = if (controls.content.childCount == 0) 0 else controls.content.measuredHeight + dp(10)
            val dmH = ctx.resources.displayMetrics.heightPixels.coerceAtLeast(dp(640))
            val cap = (dmH * maxHeightRatio).toInt().coerceAtLeast(dp(180))
            val hMode = MeasureSpec.getMode(heightMeasureSpec)
            val hSize = MeasureSpec.getSize(heightMeasureSpec)
            val maxAllowed = if (hMode == MeasureSpec.AT_MOST || hMode == MeasureSpec.EXACTLY) {
                minOf(cap, hSize)
            } else {
                cap
            }
            val targetH = natural.coerceAtMost(maxAllowed).coerceAtLeast(0)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY))
        }
    }

    /** Fixed controls below the preview tools, separate from the scrolling presets. */
    val primaryTools = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    /** Full-width fine-tune entry or back/reset bar. */
    val bottomBarHost = FrameLayout(ctx).apply {
        setBackgroundColor(Color.WHITE)
    }

    /** Pinned footer at the bottom of the right column in Landscape Level 2 (holds the shared Supernote slider). */
    val rightFooterHost = FrameLayout(ctx).apply {
        setBackgroundColor(Color.WHITE)
        visibility = View.GONE
    }

    val view = LinearLayout(ctx).apply { setBackgroundColor(Color.WHITE) }

    val isLandscapeLayout: Boolean get() = isLandscape

    private var isLandscape = false
    private var isDetail = false
    private var hasPresets = true
    private var showingText = false
    private var showingLoupe = false

    /** Shows either page bitmap(s), split loupe magnifier, or bilingual plain text. */
    fun showText(visible: Boolean) {
        showingText = visible
        syncStageVisibility()
    }

    /** Switches between normal/double-page preview and split loupe magnifier. */
    fun showLoupe(visible: Boolean) {
        showingLoupe = visible
        syncStageVisibility()
    }

    /** Updates the loupe icon state ('+' for normal, '−' for 2x zoom; icon only, no text). */
    fun setZoomMode(mode: PreviewZoomMode) {
        loupe.setZoom(mode.factor)
        loupeIcon.zoomOut = mode.isLoupe
        loupeButton.contentDescription = Strings.t(if (mode.isLoupe) "preview_zoom_out" else "preview_loupe")
    }

    /** Updates swipe paging availability on the preview stage (no flanking side buttons). */
    fun setPageNav(visible: Boolean, canPrev: Boolean, canNext: Boolean) {
        navVisible = visible
        navCanPrev = canPrev
        navCanNext = canNext
    }

    private fun syncStageVisibility() {
        textScroll.visibility = if (showingText) View.VISIBLE else View.GONE
        loupe.visibility = if (!showingText && showingLoupe) View.VISIBLE else View.GONE
        pagesRow.visibility = if (!showingText && !showingLoupe) View.VISIBLE else View.GONE
        loupeButton.visibility = if (showingText) View.GONE else View.VISIBLE
    }

    /** A visible slot keeps the first page in place even while the companion bitmap is absent. */
    fun showSecondPage(
        visible: Boolean,
        stacked: Boolean = false,
        loupeMode: LoupeLayoutMode = if (stacked) LoupeLayoutMode.STACKED else LoupeLayoutMode.SIDE_BY_SIDE,
    ) {
        val direction = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (pagesRow.orientation != direction) {
            pagesRow.orientation = direction
            image.layoutParams = if (stacked) LinearLayout.LayoutParams(-1, 0, 1f)
                else LinearLayout.LayoutParams(0, -1, 1f)
            secondImage.layoutParams = if (stacked) LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) }
                else LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(8) }
        }
        image.setPaired(visible)
        secondImage.setPaired(visible)
        loupe.setLayoutMode(loupeMode)
        secondImage.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** Centered document name (or demo mode label) shown above the preview in detail mode. */
    fun setDetailTitle(title: String) {
        detailTitle.text = title
        detailTitle.visibility = if (isDetail && title.isNotEmpty()) View.VISIBLE else View.GONE
    }

    fun setMode(detail: Boolean, showPresets: Boolean) {
        if (isDetail == detail && hasPresets == showPresets && view.childCount > 0) return
        isDetail = detail
        hasPresets = showPresets
        rebuildTree()
    }

    fun orient(landscape: Boolean) {
        if (isLandscape == landscape && view.childCount > 0) return
        isLandscape = landscape
        rebuildTree()
    }

    private fun detach(v: View) {
        (v.parent as? android.view.ViewGroup)?.removeView(v)
    }

    private fun rebuildTree() {
        listOf(topChrome, fileHeaderHost, preview, presetHost, primaryTools, controls.view, controlsDock,
            rightFooterHost, bottomBarHost, toolbarRow, detailTitle).forEach(::detach)
        view.removeAllViews()
        view.orientation = LinearLayout.VERTICAL
        topChrome.visibility = if (isDetail) View.GONE else View.VISIBLE
        footer.visibility = if (isDetail) View.GONE else View.VISIBLE
        presetHost.visibility = if (hasPresets && !isDetail) View.VISIBLE else View.GONE
        rightFooterHost.visibility = View.GONE
        detailTitle.visibility = if (isDetail && detailTitle.text.isNotEmpty()) View.VISIBLE else View.GONE
        buildToolbar()
        when {
            !isDetail -> buildPrimary()
            isLandscape -> {
                previewColumn.addView(detailTitle, 0, LinearLayout.LayoutParams(-1, -2))
                buildLandscapeDetail()
            }
            else -> {
                previewColumn.addView(detailTitle, 0, LinearLayout.LayoutParams(-1, -2))
                previewColumn.addView(toolbarRow, LinearLayout.LayoutParams(-1, -2))
                view.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f).apply {
                    setMargins(dp(8), dp(4), dp(8), dp(4))
                })
                controlsDock.maxHeightRatio = 0.52f
                controlsDock.addView(controls.view, FrameLayout.LayoutParams(-1, -1))
                view.addView(controlsDock, LinearLayout.LayoutParams(-1, -2))
                view.addView(bottomBarHost, LinearLayout.LayoutParams(-1, -2))
            }
        }
    }

    private fun buildPrimary() {
        view.addView(topChrome, LinearLayout.LayoutParams(-1, -2))
        view.addView(fileHeaderHost, LinearLayout.LayoutParams(-1, -2))
        primaryTools.gravity = Gravity.CENTER_VERTICAL
        val rail = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(presetHost, LinearLayout.LayoutParams(-1, 0, 1f))
            if (hasPresets) addView(View(ctx).apply { setBackgroundColor(Color.GRAY) },
                LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(6) })
            addView(primaryTools, LinearLayout.LayoutParams(-1, -2))
            addView(View(ctx).apply { setBackgroundColor(Color.BLACK) },
                LinearLayout.LayoutParams(-1, HcScale.px(ctx, 2).coerceAtLeast(1)))
            addView(toolbarRow, LinearLayout.LayoutParams(-1, -2))
        }
        val previewWeight = if (isLandscape) 0.80f else 0.75f
        val railWeight = 1f - previewWeight
        val stage = LinearLayout(ctx).apply {
            setPadding(dp(6), 0, dp(6), 0)
            addView(preview, LinearLayout.LayoutParams(0, -1, previewWeight))
            addView(rail, LinearLayout.LayoutParams(0, -1, railWeight).apply { marginStart = dp(8) })
        }
        view.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        controlsDock.maxHeightRatio = 0.44f
        controlsDock.addView(controls.view, FrameLayout.LayoutParams(-1, -1))
        view.addView(controlsDock, LinearLayout.LayoutParams(-1, -2))
        view.addView(bottomBarHost, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildLandscapeDetail() {
        previewColumn.addView(toolbarRow, LinearLayout.LayoutParams(-1, -2))
        val options = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(controls.view, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(rightFooterHost, LinearLayout.LayoutParams(-1, -2))
        }
        val row = LinearLayout(ctx).apply {
            addView(preview, LinearLayout.LayoutParams(0, -1, .7f))
            addView(options, LinearLayout.LayoutParams(0, -1, .3f))
        }
        view.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        view.addView(bottomBarHost, LinearLayout.LayoutParams(-1, -2))
    }
}
