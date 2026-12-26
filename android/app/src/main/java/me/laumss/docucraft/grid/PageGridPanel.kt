package me.laumss.docucraft.grid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.facebook.react.bridge.ReactApplicationContext
import kotlin.math.abs
import kotlin.math.roundToInt
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.host.EinkRefresh
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.host.Panel
import me.laumss.docucraft.host.PanelHost
import me.laumss.docucraft.host.PanelRoute
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.host.PanelWorkflow
import me.laumss.docucraft.host.SideSlider
import me.laumss.docucraft.host.jumpToDocumentPage

/**
 * Show the current document as a grid of saved PDF images or archive entries. Tap to navigate and
 * close, long-press to enlarge, or swipe to change screens. Keep the previous screen until all
 * incoming thumbnails arrive. Pinch around a page to change layouts. A6 devices start at 2×2 and
 * other devices at 3×3. Portrait documents in landscape stay at 4×2. Side-slider scrubbing snaps to
 * the current page and previous jump origins. Use A2 only while the panel is in the foreground.
 */
class PageGridPanel(
    ctx: ReactApplicationContext,
    module: PanelSurfaceHost,
    host: PanelHost,
) : Panel(ctx, module, host) {

    override val workflow = PanelWorkflow.PAGE_GRID
    override val entrySection: Int get() = PanelRoute.PAGE_GRID_SECTION

    // Use the device's layouts and initial grid (2×2 on A6, 3×3 elsewhere).
    private val layouts = PageGridCache.layouts(ctx)
    private val defaultLevel = layouts.indexOf(PageGridCache.defaultLayout(ctx)).coerceAtLeast(0)
    // Index into layouts. Reset to defaultLevel on each entry.
    private var level = defaultLevel
    // Hide the pager to let thumbnails fill the screen. Swipe horizontally to navigate.
    private val showPager = false

    private var slider: SideSlider? = null
    private val main = Handler(Looper.getMainLooper())

    private companion object {
        // Commit the current screen if scrubbing does not resume within this interval.
        const val SCRUB_CONTINUE_MS = 1500L
        // Hide the indicator after lift-off. Show it again if scrubbing resumes.
        const val SCRUB_HIDE_MS = 300L
        // Clamp slider travel per screen so short documents need less travel and long documents
        // remain controllable.
        const val SCRUB_MIN_UNITS = 4f
        const val SCRUB_MAX_UNITS = 24f
        // Snap to the starting screen and previous jump origins within this distance, bounded to
        // 0.5–0.9 screens.
        const val SCRUB_SNAP_UNITS = 8f
        const val A2_OWNER = "page-grid"
    }

    // This panel switched the plugin container to A2.
    private var a2Held = false

    // Scrubbing includes the grace period after the finger lifts.
    private var scrubbing = false
    private var scrubRefPos = 0
    private var scrubRefScreen = 0
    private var scrubScreen = 0
    private var scrubMarks: List<Int> = emptyList()
    private val landScrub = Runnable { finishScrub(land = true) }
    private val hideScrubBar = Runnable {
        if (scrubbing && scrubBar?.visibility == View.VISIBLE) {
            scrubBar?.visibility = View.GONE
            viewport?.invalidate()
        }
    }
    private var scrubBar: PageGridScrubBar? = null
    // Snap to prior grid jump origins, newest first.
    private var history: List<Int> = emptyList()

    private val sliderListener = object : SideSlider.Listener {
        override fun onTurn(step: Int) {
            if (rootView != null && zoomOverlay?.visibility != View.VISIBLE) turn(step)
        }
        override fun onScrubStart(pos: Int) = scrubStart(pos)
        override fun onScrubMove(pos: Int) = scrubMove(pos)
        override fun onScrubEnd() = scrubEnd()
    }

    // Advance on document change or close so pending reads and decodes cannot update the panel.
    private var generation = 0
    private var doc: PageGridCache.Doc? = null
    private var spec: PageGridCache.Spec? = null
    private var currentPage: Int? = null
    // Track the visible screen (-1 before first display) and the pending replacement.
    private var shownScreen = -1
    private var shownPages = IntRange.EMPTY
    // Keep the first requested page as the anchor when the layout or viewport changes.
    private var anchorPage: Int? = null
    private var targetScreen: Int? = null
    private var screenToken = 0
    private val cells = mutableMapOf<Int, View>()

    private var grid: LinearLayout? = null
    private var viewport: HcPagePickerViewport? = null
    private var pager: HcPagePickerPager? = null
    private var messageLabel: TextView? = null
    // Long-press for a full-screen preview on white with a 2 px black frame. Tap anywhere to close.
    private var zoomOverlay: FrameLayout? = null
    private var zoomImage: ImageView? = null
    private var zoomTag = 0

    override fun buildContent(): View {
        val root = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    if (zoomOverlay?.visibility == View.VISIBLE) hideZoom() else hide()
                    return true
                }
                // Consume slider keys while the plugin has focus. SideSlider handles navigation.
                if (SideSlider.isSliderKey(event.keyCode)) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        AppLog.i(TAG, "slider key ${event.keyCode} consumed")
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply { setBackgroundColor(Color.WHITE) }

        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        val gridView = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(-1, LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        }
        grid = gridView
        messageLabel = TextView(ctx).apply {
            textSize = sp(15.5f)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            setPadding(dp(28), 0, dp(28), 0)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        viewport = HcPagePickerViewport(
            ctx,
            onDragStart = { delta -> prepareTurn(delta) },
            onPinch = { step, x, y -> zoom(step, x, y) },
            penSwipe = true,
        ) { delta -> turn(delta) }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            addView(gridView)
            addView(messageLabel)
            addView(PageGridScrubBar(ctx).apply {
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            }.also { scrubBar = it })
            addOnLayoutChangeListener { _, l, tp, r, b, oldL, oldT, oldR, oldB ->
                if (r - l != oldR - oldL || b - tp != oldB - oldT) post { refreshLayout() }
            }
        }
        column.addView(viewport)
        if (showPager) {
            pager = HcPagePickerPager(ctx) { showScreen(it) }.also {
                column.addView(it)
                it.update(0, 1)
            }
        }

        root.addView(column)
        root.addView(buildZoomOverlay())
        return root
    }

    override fun onCurrentFilePath(requestId: Int, path: String) = runOnMain {
        if (requestId != currentFileRequestId || rootView == null) return@runOnMain
        load(path)
    }

    override fun onCurrentFileError(requestId: Int, msg: String, fromPicker: Boolean) = runOnMain {
        if (requestId != currentFileRequestId || rootView == null) return@runOnMain
        showMessage(msg)
    }

    /**
     * Request document metadata and the reader position in parallel. Wait for both before loading
     * the current screen.
     */
    private fun load(path: String) {
        val gen = ++generation
        // checkDocumentBinding uses this path to close the panel when the reader switches files.
        boundDocumentPath = path
        finishScrub(land = false)
        history = emptyList()
        doc = null
        spec = null
        currentPage = null
        anchorPage = null
        shownScreen = -1
        shownPages = IntRange.EMPTY
        targetScreen = null
        hideZoom()
        clearGrid()
        if (!PageGridCache.supports(path)) {
            showMessage(t("page_grid_unavailable"))
            return
        }
        showMessage(null)
        var found: PageGridCache.Doc? = null
        var rawCurrentPage: Int? = null
        var docReady = false
        var pageReady = false
        fun ready() {
            if (gen != generation || rootView == null || !docReady || !pageReady) return
            val d = found
            if (d == null) {
                showMessage(t(if (isPdfPath(path)) "page_grid_none" else "page_grid_unavailable"))
                return
            }
            doc = d
            currentPage = rawCurrentPage?.let { d.displayPage(it) }
            history = PageGridCache.history(ctx, d).filter { it != currentPage }
            PageGridCache.focus(d)
            showPage(currentPage ?: 0)
        }
        PageGridCache.doc(path, PageGridCache.PRIORITY_SCREEN) { d ->
            found = d
            docReady = true
            ready()
        }
        module.requestCurrentPageForPicker(path) { page ->
            rawCurrentPage = page
            pageReady = true
            ready()
        }
    }

    private fun isFixedLandscapeGrid(): Boolean {
        val vp = viewport ?: return false
        val d = doc ?: return false
        val w = vp.width - vp.paddingLeft - vp.paddingRight
        val h = vp.height - vp.paddingTop - vp.paddingBottom
        return w > 0 && h > 0 && PageGridCache.isFixedLandscapeGrid(w, h, d)
    }

    /**
     * Size cells from the measured area and zoom level. Use 4×2 for portrait documents in landscape
     * and remember the dimensions for preloading.
     */
    private fun currentSpec(): PageGridCache.Spec? {
        val vp = viewport ?: return null
        val d = doc ?: return null
        val w = vp.width - vp.paddingLeft - vp.paddingRight
        val h = vp.height - vp.paddingTop - vp.paddingBottom
        if (w <= 0 || h <= 0) return null
        val layout = PageGridCache.layoutFor(ctx, w, h, d, layouts[level])
        spec?.takeIf { it.innerW == w && it.innerH == h && it.layout == layout }?.let { return it }
        PageGridCache.rememberViewport(ctx, w, h)
        return PageGridCache.spec(ctx, w, h, d, layout).also { spec = it }
    }

    private fun refreshLayout() {
        if (doc == null) return
        spec = null
        showPage(anchorPage ?: currentPage ?: 0, force = true)
    }

    /** Show the screen containing [page]. Defer until layout if the grid is still unmeasured. */
    private fun showPage(page: Int, force: Boolean = false) {
        val d = doc ?: return
        anchorPage = page
        val sp = currentSpec() ?: return
        showScreen(d.screenOf(page, sp.perScreen), force)
    }

    /** Keep the old screen visible until all pages of [screen] are ready. */
    private fun showScreen(screen: Int, force: Boolean = false) {
        val d = doc ?: return
        val sp = currentSpec() ?: return  // Retry in the layout callback once the grid has dimensions.
        val s = screen.coerceIn(0, d.screenCount(sp.perScreen) - 1)
        anchorPage = s * sp.perScreen
        if (!force && s == shownScreen && targetScreen == null) return
        targetScreen = s
        val token = ++screenToken
        val gen = generation
        PageGridCache.ensureScreen(
            d, sp, s, PageGridCache.PRIORITY_SCREEN,
            // Use the old thumbnail while annotations render, then update just that cell.
            onFresh = { page, bmp ->
                if (gen == generation && doc === d && spec == sp && shownScreen == s) {
                    (cells[page]?.tag as? ImageView)?.setImageBitmap(bmp)
                }
            },
        ) { bitmaps ->
            if (gen != generation || token != screenToken || doc !== d || spec != sp) return@ensureScreen
            build(d, sp, s, bitmaps)
        }
    }

    private fun turn(delta: Int) {
        if (scrubbing) return
        val d = doc ?: return
        val sp = spec ?: return
        val base = targetScreen ?: shownScreen.takeIf { it >= 0 } ?: return
        val next = (base + delta).coerceIn(0, d.screenCount(sp.perScreen) - 1)
        if (next != base) showScreen(next)
    }

    /** Spread (+1) for fewer columns or pinch (-1) for more. Spreading from 2×2 closes the grid. */
    private fun zoom(step: Int, x: Float, y: Float) {
        if (doc == null || scrubbing || zoomOverlay?.visibility == View.VISIBLE) return
        if (isFixedLandscapeGrid()) {
            AppLog.i(TAG, "zoom ignored: fixed 4x2 landscape portrait-doc grid")
            return
        }
        val next = level + step
        if (next > layouts.lastIndex) {
            AppLog.i(TAG, "spread at ${layouts[level]}: close")
            hide()
            return
        }
        if (next < 0) {
            // The smallest thumbnails use three columns on A6 devices and four on other devices.
            AppLog.i(TAG, "pinch at ${layouts[level]}: no smaller layout")
            return
        }
        val anchor = pageAt(x, y)
            ?: currentPage?.takeIf { it in shownPages }
            ?: shownPages.takeIf { !it.isEmpty() }?.first
            ?: anchorPage
            ?: 0
        val previous = level
        level = next
        spec = null
        val sp = currentSpec()
        if (sp == null) {
            level = previous
            spec = null
            return
        }
        AppLog.i(TAG, "${if (step > 0) "spread" else "pinch"}: ${sp.columns}x${sp.rows} anchor p${anchor + 1} " +
            "box ${sp.boxW}x${sp.boxH}")
        showPage(anchor, force = true)
    }

    /** Find the page under viewport coordinates ([x], [y]). */
    private fun pageAt(x: Float, y: Float): Int? {
        val g = grid ?: return null
        for ((page, cell) in cells) {
            val row = cell.parent as? View ?: continue
            val left = g.left + row.left + cell.left
            val top = g.top + row.top + cell.top
            if (x >= left && x < left + cell.width && y >= top && y < top + cell.height) return page
        }
        return null
    }

    /**
     * Ignore taps and long presses within 800 ms of a side-slider gesture to prevent accidental edge
     * touches.
     */
    private fun sliderBlocksTap(kind: String, page: Int): Boolean {
        if (slider?.blocksTap() != true) return false
        AppLog.i(TAG, "$kind p${page + 1} ignored: side slider")
        return true
    }

    private fun startSlider() {
        val s = slider ?: SideSlider(ctx, { rootView?.display?.rotation ?: Surface.ROTATION_0 }, sliderListener)
            .also { slider = it }
        s.start()
    }

    private fun scrubUnits(d: PageGridCache.Doc, sp: PageGridCache.Spec): Float =
        (SideSlider.LENGTH.toFloat() / d.screenCount(sp.perScreen)).coerceIn(SCRUB_MIN_UNITS, SCRUB_MAX_UNITS)

    /** Anchor [pos] to the current screen when a drag begins or resumes. */
    private fun scrubStart(pos: Int) {
        val d = doc ?: return
        val sp = spec ?: return
        if (rootView == null || zoomOverlay?.visibility == View.VISIBLE) return
        main.removeCallbacks(landScrub)
        main.removeCallbacks(hideScrubBar)
        if (scrubbing && scrubBar?.visibility != View.VISIBLE) showScrubBar(d, sp)
        if (!scrubbing) {
            val base = targetScreen ?: shownScreen.takeIf { it >= 0 } ?: return
            scrubbing = true
            holdA2()
            slider?.scrubSession = true
            scrubScreen = base
            scrubMarks = (listOfNotNull(currentPage) + history).map { d.screenOf(it, sp.perScreen) }.distinct()
            showScrubBar(d, sp)
            AppLog.i(TAG, "scrub start screen ${base + 1}/${d.screenCount(sp.perScreen)} " +
                "units/screen=${scrubUnits(d, sp)} marks=$scrubMarks")
        }
        scrubRefPos = pos
        scrubRefScreen = scrubScreen
    }

    private fun scrubMove(pos: Int) {
        if (!scrubbing) return
        val d = doc ?: return
        val sp = spec ?: return
        val count = d.screenCount(sp.perScreen)
        val unit = scrubUnits(d, sp)
        // Decreasing positions move forward, matching a quick forward swipe (down on Manta).
        var exact = scrubRefScreen - (pos - scrubRefPos) / unit
        // Reanchor at the boundary so reversing direction takes effect immediately.
        if (exact < 0f || exact > count - 1f) {
            exact = exact.coerceIn(0f, count - 1f)
            scrubRefScreen = exact.roundToInt()
            scrubRefPos = pos
        }
        val snapRange = (SCRUB_SNAP_UNITS / unit).coerceIn(0.5f, 0.9f)
        val snap = scrubMarks.minByOrNull { abs(it - exact) }?.takeIf { abs(it - exact) < snapRange }
        val target = (snap ?: exact.roundToInt()).coerceIn(0, count - 1)
        if (target == scrubScreen) return
        scrubScreen = target
        val pages = d.pagesOf(target, sp.perScreen)
        scrubBar?.setRange(pages.first, pages.last)
        showScrubScreen(d, sp, target)
    }

    private fun scrubEnd() {
        if (!scrubbing) return
        main.removeCallbacks(landScrub)
        main.removeCallbacks(hideScrubBar)
        main.postDelayed(hideScrubBar, SCRUB_HIDE_MS)
        main.postDelayed(landScrub, SCRUB_CONTINUE_MS)
    }

    /**
     * End scrubbing. When [land] is set, finish loading the target or preload its neighbors if
     * already visible.
     */
    private fun finishScrub(land: Boolean) {
        main.removeCallbacks(landScrub)
        main.removeCallbacks(hideScrubBar)
        if (!scrubbing) return
        scrubbing = false
        slider?.scrubSession = false
        scrubBar?.visibility = View.GONE
        viewport?.invalidate()
        if (land) {
            AppLog.i(TAG, "scrub land screen ${scrubScreen + 1}")
            val d = doc
            val sp = spec
            if (d != null && sp != null && shownScreen == scrubScreen && targetScreen == null) {
                prefetchNeighbors(d, sp, scrubScreen)
            } else {
                showScreen(scrubScreen, force = true)
            }
        }
        // Request the final screen before cancelling scrub-only work so its pages survive cancellation.
        PageGridCache.dropScrubRequests()
    }

    /** Swap in [screen] once complete. New scrub requests supersede pending screens before decoding. */
    private fun showScrubScreen(d: PageGridCache.Doc, sp: PageGridCache.Spec, screen: Int) {
        targetScreen = screen
        anchorPage = screen * sp.perScreen
        val token = ++screenToken
        val gen = generation
        PageGridCache.ensureScreen(d, sp, screen, PageGridCache.PRIORITY_SCREEN, scrub = true) { bitmaps ->
            if (gen != generation || token != screenToken || doc !== d || spec != sp) return@ensureScreen
            build(d, sp, screen, bitmaps, scrub = true)
        }
    }

    private fun showScrubBar(d: PageGridCache.Doc, sp: PageGridCache.Spec) {
        val bar = scrubBar ?: return
        val vp = viewport ?: return
        bar.rightSide = slider?.side != SideSlider.SIDE_LEFT
        bar.setDocument(d.pageCount, d.outline, currentPage, history)
        val pages = d.pagesOf(scrubScreen, sp.perScreen)
        bar.setRange(pages.first, pages.last)
        bar.visibility = View.VISIBLE
        if (vp.width > 0 && vp.height > 0) {
            bar.measure(
                View.MeasureSpec.makeMeasureSpec(vp.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(vp.height, View.MeasureSpec.EXACTLY),
            )
            bar.layout(0, 0, vp.width, vp.height)
        }
        bar.invalidate()
    }

    /** Switch the plugin container to A2 while the grid is visible. */
    private fun holdA2() {
        if (a2Held) return
        a2Held = EinkRefresh.apply(ctx, rootView, EinkRefresh.MODE_A2, A2_OWNER)
        AppLog.i(TAG, "A2 on ok=$a2Held")
    }

    private fun releaseA2Now() {
        if (!a2Held) return
        a2Held = false
        EinkRefresh.reset(A2_OWNER)
        AppLog.i(TAG, "A2 off")
    }

    /** Start decoding the destination on drag start so it is ready by release. */
    private fun prepareTurn(delta: Int) {
        val d = doc ?: return
        val sp = spec ?: return
        val base = targetScreen ?: shownScreen.takeIf { it >= 0 } ?: return
        PageGridCache.ensureScreen(d, sp, base + delta, PageGridCache.PRIORITY_SCREEN)
    }

    private fun clearGrid() {
        grid?.removeAllViews()
        cells.clear()
    }

    private fun showMessage(text: String?) {
        messageLabel?.apply {
            this.text = text.orEmpty()
            visibility = if (text == null) View.GONE else View.VISIBLE
        }
        grid?.visibility = if (text == null) View.VISIBLE else View.GONE
        if (text != null) {
            clearGrid()
            pager?.update(0, 1)
        }
        module.panelSurface()?.layoutContentNow()
    }

    /** Present [bitmaps] together. Preload the adjacent screens outside scrub mode. */
    private fun build(
        d: PageGridCache.Doc,
        sp: PageGridCache.Spec,
        screen: Int,
        bitmaps: Map<Int, Bitmap?>,
        scrub: Boolean = false,
    ) {
        val vp = viewport ?: return
        val g = grid ?: return
        clearGrid()
        val columns = sp.columns
        val pages = d.pagesOf(screen, sp.perScreen)
        var row: LinearLayout? = null
        for (page in pages) {
            val index = page - pages.first
            val col = index % columns
            val r = index / columns
            if (col == 0) {
                row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sp.rowHeight(r))
                }
                g.addView(row)
            }
            val cell = makeCell(
                page = page,
                width = sp.colWidth(col),
                height = sp.rowHeight(r),
                spec = sp,
                bitmap = bitmaps[page],
                lineRight = col < columns - 1,
                lineBottom = r < sp.rows - 1,
            )
            cells[page] = cell
            row!!.addView(cell)
        }
        shownScreen = screen
        shownPages = pages
        targetScreen = null
        pager?.update(screen, d.screenCount(sp.perScreen))
        // The host defers native layout, so measure and position the grid during this event.
        val visibleRows = (pages.count() + columns - 1) / columns
        val contentH = (0 until visibleRows).sumOf { sp.rowHeight(it) }
        g.layoutParams = FrameLayout.LayoutParams(sp.innerW, contentH, Gravity.TOP)
        g.measure(
            View.MeasureSpec.makeMeasureSpec(sp.innerW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(contentH, View.MeasureSpec.EXACTLY),
        )
        g.layout(vp.paddingLeft, vp.paddingTop, vp.paddingLeft + sp.innerW, vp.paddingTop + contentH)
        g.invalidate()
        if (!scrub) prefetchNeighbors(d, sp, screen)
    }

    private fun prefetchNeighbors(d: PageGridCache.Doc, sp: PageGridCache.Spec, screen: Int) {
        PageGridCache.ensureScreen(d, sp, screen + 1, PageGridCache.PRIORITY_NEIGHBOR)
        PageGridCache.ensureScreen(d, sp, screen - 1, PageGridCache.PRIORITY_NEIGHBOR)
    }

    /**
     * Center each thumbnail horizontally, leaving room for the bottom rule. Overlay its page number
     * at the lower left.
     */
    private fun makeCell(
        page: Int,
        width: Int,
        height: Int,
        spec: PageGridCache.Spec,
        bitmap: Bitmap?,
        lineRight: Boolean,
        lineBottom: Boolean,
    ): View {
        val current = page == currentPage
        // Inset the page number by the current page's border width to keep the frame clear of the text.
        val frame = HcScale.px(ctx, 6).coerceAtLeast(3)
        val availH = height - if (lineBottom) spec.lineWidth else 0
        val imageLeft = (width - spec.boxW) / 2
        val imageTop = ((availH - spec.boxH) / 2).coerceAtLeast(0)
        val image = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setBackgroundColor(Color.WHITE)
            if (bitmap != null) setImageBitmap(bitmap)
        }
        val number = TextView(ctx).apply {
            text = "${page + 1}"
            textSize = sp(11f)
            typeface = Typeface.create(Typeface.DEFAULT, if (current) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.WHITE)
            gravity = Gravity.CENTER
            setSingleLine(true)
            includeFontPadding = false
            setPadding(dp(3), dp(1), dp(3), dp(1))
        }
        return PageGridCell(
            ctx = ctx,
            lineRight = lineRight,
            lineBottom = lineBottom,
            lineWidth = spec.lineWidth,
            current = current,
            frameWidth = frame,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(width, height)
            tag = image
            addView(image, FrameLayout.LayoutParams(spec.boxW, spec.boxH, Gravity.TOP or Gravity.START).apply {
                leftMargin = imageLeft
                topMargin = imageTop
            })
            addView(number, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply {
                leftMargin = frame
                bottomMargin = maxOf(height - imageTop - spec.boxH, frame)
            })
            setOnClickListener {
                if (sliderBlocksTap("tap", page)) return@setOnClickListener
                val d = doc
                if (d != null) PageGridCache.rememberJump(ctx, d, currentPage, page)
                module.jumpToDocumentPage(d?.physicalPage(page) ?: page, this@PageGridPanel)
            }
            setOnLongClickListener {
                if (!sliderBlocksTap("long-press", page)) showZoom(page)
                true
            }
        }
    }

    private fun updateZoomImageBounds(hostW: Int = 0, hostH: Int = 0) {
        val metrics = ctx.resources.displayMetrics
        val w = hostW.takeIf { it > 0 } ?: zoomOverlay?.width?.takeIf { it > 0 } ?: metrics.widthPixels
        val h = hostH.takeIf { it > 0 } ?: zoomOverlay?.height?.takeIf { it > 0 } ?: metrics.heightPixels
        zoomImage?.apply {
            val mw = (w - dp(60)).coerceAtLeast(dp(120))
            val mh = (h - dp(60)).coerceAtLeast(dp(120))
            if (maxWidth != mw || maxHeight != mh) {
                maxWidth = mw
                maxHeight = mh
                requestLayout()
            }
        }
    }

    private fun buildZoomOverlay(): View {
        val overlay = FrameLayout(ctx).apply {
            // Use white because translucent black dithers to gray dots on e-ink.
            setBackgroundColor(Color.WHITE)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setOnClickListener { hideZoom() }
            addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
                if (r - l != oldR - oldL || b - t != oldB - oldT) {
                    post { updateZoomImageBounds(r - l, b - t) }
                }
            }
        }
        zoomImage = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            val metrics = ctx.resources.displayMetrics
            maxWidth = metrics.widthPixels - dp(60)
            maxHeight = metrics.heightPixels - dp(60)
            val border = HcScale.px(ctx, 2).coerceAtLeast(1)
            setPadding(border, border, border, border)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(border, Color.BLACK)
                cornerRadius = 0f
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }
        overlay.addView(zoomImage)
        zoomOverlay = overlay
        return overlay
    }

    private fun showZoom(page: Int) {
        val overlay = zoomOverlay ?: return
        val d = doc ?: return
        val tag = ++zoomTag
        val gen = generation
        zoomImage?.setImageBitmap(null)
        updateZoomImageBounds(rootView?.width ?: 0, rootView?.height ?: 0)
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
        layoutOverlay(overlay)
        val width = maxOf(screenW, rootView?.height ?: 0).coerceIn(720, 1600)
        val height = (width / (d.aspect.takeIf { it > 0f } ?: 0.75f)).roundToInt().coerceAtLeast(1)
        val physical = d.physicalPage(page)
        PageGridCache.submit(PageGridCache.PRIORITY_SCREEN, {
            d.source.decode(physical, width, height)?.bitmap
        }) { bmp ->
            if (bmp == null) AppLog.w(TAG, "zoom p${page + 1}: no image")
            if (bmp != null && gen == generation && tag == zoomTag && zoomOverlay?.visibility == View.VISIBLE) {
                zoomImage?.setImageBitmap(bmp)
                zoomOverlay?.let { layoutOverlay(it) }
            }
        }
    }

    /** Measure and position the overlay now because the host defers native layout. */
    private fun layoutOverlay(overlay: View) {
        val parent = overlay.parent as? View ?: return
        if (parent.width <= 0 || parent.height <= 0) return
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(parent.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(parent.height, View.MeasureSpec.EXACTLY),
        )
        overlay.layout(0, 0, parent.width, parent.height)
        overlay.invalidate()
    }

    private fun hideZoom() {
        zoomTag++
        zoomOverlay?.visibility = View.GONE
        zoomImage?.setImageBitmap(null)
    }

    override fun onOrientationOrDensityChanged() {
        super.onOrientationOrDensityChanged()
        refreshLayout()
        module.panelSurface()?.layoutContentNow()
    }

    override fun onContentMounted() {
        holdA2()
        startSlider()
    }

    override fun onForegroundChanged(active: Boolean) {
        if (active) {
            holdA2()
            startSlider()
        } else {
            finishScrub(land = false)
            releaseA2Now()
            hideZoom()
            slider?.stop()
        }
    }

    override fun clearContent(preserveDocumentSource: Boolean) {
        // Restore the host refresh mode immediately on close or jump. Keep thumbnails in
        // PageGridCache for the next visit.
        finishScrub(land = false)
        releaseA2Now()
        PageGridCache.dropScrubRequests()
        slider?.stop()
        slider = null
        scrubBar = null
        history = emptyList()
        level = defaultLevel
        generation++
        screenToken++
        hideZoom()
        cells.clear()
        grid = null
        viewport = null
        pager = null
        messageLabel = null
        zoomOverlay = null
        zoomImage = null
        doc = null
        spec = null
        currentPage = null
        anchorPage = null
        shownScreen = -1
        shownPages = IntRange.EMPTY
        targetScreen = null
    }

}

/** Draw a thin rule between cells, omitting the outer right and bottom edges. */
private class PageGridCell(
    ctx: Context,
    private val lineRight: Boolean,
    private val lineBottom: Boolean,
    private val lineWidth: Int,
    private val current: Boolean,
    private val frameWidth: Int,
) : FrameLayout(ctx) {
    private val paint = Paint().apply { style = Paint.Style.FILL }

    init {
        setBackgroundColor(Color.WHITE)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = Color.rgb(110, 110, 110)
        if (lineRight) canvas.drawRect(w - lineWidth, 0f, w, h, paint)
        if (lineBottom) canvas.drawRect(0f, h - lineWidth, w, h, paint)
        if (current) {
            val t = frameWidth.toFloat()
            paint.color = Color.BLACK
            canvas.drawRect(0f, 0f, w, t, paint)
            canvas.drawRect(0f, h - t, w, h, paint)
            canvas.drawRect(0f, 0f, t, h, paint)
            canvas.drawRect(w - t, 0f, w, h, paint)
        }
    }
}
