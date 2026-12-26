package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.translate.Chapter
import me.laumss.docucraft.translate.Scope
import me.laumss.docucraft.translate.TranslateScopePages
import me.laumss.docucraft.ui.widgets.HcWidgets
import java.io.File

/**
 * Manages the live conversion preview above the controls:
 * - Renders the current document with the current settings, or a sample before a file is chosen.
 * - Pairs portrait pages horizontally and stacks wide pages on a portrait screen.
 * - Keeps the previous page & locator stable while slow renders run, showing a waiting indicator after 400ms.
 */
internal class ConversionPreviewController(
    private val ctx: Context,
    private val handler: Handler,
    private val currentItem: () -> ConversionItem?,
    private val readSettings: () -> AppSettings,
    private val deviceSize: () -> Pair<Int, Int>,
    private val isDetailMode: () -> Boolean,
    private val isLandscape: () -> Boolean,
    private val isLoupeMode: () -> Boolean,
    private val isFullscreen: () -> Boolean,
    private val isRemote: () -> Boolean,
    private val boundDocPath: () -> String,
    private val hostFrame: () -> FrameLayout?,
    private val onShowChapters: (ScopeSelection?) -> Unit,
    private val notices: SourceNotices,
    private val onEnableOcr: (ConversionItem) -> Unit,
    private val onComicOutlined: (ConversionItem, Boolean) -> Unit = { _, _ -> },
    private val onSheetChanged: () -> Unit = {},
) {
    var sampleMode = Mode.REFLOW
    var dragging = false
    private var view: ConversionLayout? = null
    private var locator: PreviewLocator? = null
    private var sample: SamplePreview? = null
    private val samplePdfItems = mutableMapOf<Mode, ConversionItem>()
    private var documents: DocumentPreview? = null
    private var key: String? = null
    private var rasterSpread = false
    private var rasterPage: Int? = null // physical source page, including the right page of a sheet
    private var outline: PreviewOutline? = null
    private var outlining = false
    private var position: PreviewPosition? = null
    private val spreadBackStack = ArrayDeque<PreviewPosition>()
    private var shown: PreviewSheet? = null
    private var waiting: String? = null
    private var error: String? = null
    private var renders = 0
    private var rendering = false

    private var boundBitmap: Bitmap? = null
    private var boundSecondBitmap: Bitmap? = null
    private var boundText: String? = null
    private var footerKey: List<Any?>? = null

    private fun sampleAssetFor(mode: Mode): String? = when (mode) {
        Mode.PDF_RASTER -> "sample_paper.pdf"
        Mode.COMIC -> "sample_comic.pdf"
        else -> null
    }

    private fun ensureSamplePdfItem(): ConversionItem? {
        val mode = sampleMode
        val assetName = sampleAssetFor(mode) ?: return null
        samplePdfItems[mode]?.let { if (File(it.source.path).isFile) return it }
        return runCatching {
            val target = File(ctx.cacheDir, assetName)
            val bytes = ctx.assets.open(assetName).use { it.readBytes() }
            if (!target.isFile || target.length() != bytes.size.toLong()) {
                val tmp = File(ctx.cacheDir, "$assetName.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true).also { tmp.delete() }
            }
            ConversionItem(listOf(target.absolutePath), mode).also { samplePdfItems[mode] = it }
        }.onFailure {
            PreviewLog.warn { "sample.asset.unavailable asset=$assetName err=${it.message}" }
        }.getOrNull()
    }

    private fun activeItem(): ConversionItem? = currentItem() ?: ensureSamplePdfItem()

    private fun t(k: String, vararg args: Any) = Strings.t(k, *args)
    private fun isPdf(item: ConversionItem) = Modes.ext(item.source.path) == "pdf"
    private fun sameFile(first: String, second: String): Boolean {
        fun canonical(path: String) = runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }
        return second.isNotEmpty() && canonical(first) == canonical(second)
    }

    private class ReaderAnchor(val path: String) {
        var page: Int? = null
        var total: Int? = null
        var pending = true
        var ready: (() -> Unit)? = null
    }
    private var anchor: ReaderAnchor? = null

    /** Start while the input is being identified. Only this opening owns the result. */
    fun captureReader(path: String, query: ((Int?, Int?) -> Unit) -> Unit) {
        if (!sameFile(path, boundDocPath())) return
        val request = ReaderAnchor(path)
        anchor = request
        fun valid() = anchor === request && request.pending
        fun finish(page: Int?, total: Int?) {
            if (!valid()) return
            request.pending = false
            request.page = page
            request.total = total
            request.ready?.invoke()
            request.ready = null
        }
        fun attempt(n: Int) {
            if (!valid()) return
            query { page, total ->
                if (valid()) {
                    if (page != null && page >= 0) finish(page, total)
                    else if (n < 3) handler.postDelayed({ attempt(n + 1) }, 150L shl n)
                    else finish(null, null)
                }
            }
        }
        handler.postDelayed({ finish(null, null) }, 2000)
        attempt(0)
    }

    fun attach(split: ConversionLayout) {
        footerKey = null
        boundBitmap = null
        boundSecondBitmap = null
        boundText = null
        view = split
        split.detailPager.setUnitActions(::stepPrevUnit, ::stepNextUnit, ::pickUnit)
        locator = PreviewLocator(ctx, ::go, ::pickUnit)
    }

    fun detach(preserveState: Boolean = false) {
        if (!preserveState) {
            reset()
            sample?.close()
            sample = null
        }
        view = null
        locator = null
        footerKey = null
        boundBitmap = null
        boundSecondBitmap = null
        boundText = null
    }

    // Once the new file's controls are live, never pair them with the old
    // file's page. Leave the new outline/render request running.
    fun discardPreviousSource() {
        show(null, notify = false)
        view?.footer?.removeAllViews()
        footerKey = null
    }

    fun hasContent() = shown?.bitmap != null || shown?.text != null

    fun reset(keepSheet: Boolean = false) {
        PreviewLog.debug { "ui.reset generation=$renders" }
        notices.reset()
        documents?.close()
        documents = null
        key = null
        anchor = null
        rasterPage = null
        outline = null
        outlining = false
        position = null
        spreadBackStack.clear()
        waiting = null
        error = null
        renders++
        rendering = false
        footerKey = null
        if (keepSheet) return
        show(null, notify = false)
        view?.footer?.apply {
            removeAllViews()
            minimumHeight = 0
        }
    }

    /** Re-renders the current page/sample (e.g. on orientation change) without resetting [position] or re-outlining. */
    fun rerenderCurrent() {
        if (view == null || dragging) return
        val item = activeItem()
        if (item == null) {
            sample()
        } else if (position != null && !outlining) {
            render(item)
        } else {
            bind()
        }
    }

    fun refresh() {
        if (view == null || dragging) return
        val item = activeItem() ?: return sample()
        sample?.close()
        sample = null
        val docs = documents ?: DocumentPreview(ctx, deviceSize()).also { documents = it }
        val settings = readSettings()
        val spread = item.mode == Mode.PDF_RASTER && settings.usesBookSpread(item.mode)
        val wanted = "${item.paths}|${item.mode}|${item.ocr}|${item.ignoreText}"
        if (wanted != key || spread != rasterSpread || outline == null && !outlining) {
            if (wanted != key) rasterPage = null
            rasterSpread = spread
            key = wanted
            val generation = ++renders
            rendering = false
            outline = null
            position = null
            spreadBackStack.clear()
            outlining = true
            error = null
            handler.postDelayed({
                if (generation == renders && key == wanted && outlining && !hasContent()) {
                    PreviewLog.debug { "ui.slow stage=outline mode=${item.mode} thresholdMs=400" }
                    waiting = label(item)
                    bind()
                }
            }, 400)
            val reader = anchor?.takeIf { sameFile(it.path, item.source.path) }
            val opening: ((PreviewSheet) -> Unit)? = if (reader != null) null else { sheet ->
                if (generation == renders && wanted == key) {
                    PreviewLog.debug { "ui.epubOpening generation=$generation" }
                    waiting = null
                    show(sheet)
                    bind()
                }
            }
            docs.outline(item, settings, onOpening = opening) { result ->
                val deliver = { outlined(generation, wanted, result) }
                if (generation == renders && result.isSuccess && reader?.pending == true) reader.ready = deliver
                else deliver()
            }
        } else if (!outlining) render(item)
        else docs.refreshOpening(item, settings, wantsTwoPages()) { sheet ->
            if (outlining && key == wanted) {
                waiting = null
                show(sheet)
                bind()
            }
        }
    }

    private fun outlined(generation: Int, wanted: String, result: Result<PreviewOutline>) {
        // A scope edit or repeated tab selection can replace the item while
        // reusing its pending outline. Deliver to the current item for this request.
        val item = activeItem()
        if (generation != renders || wanted != key || item == null) {
            PreviewLog.debug { "ui.drop stage=outline stale=true" }
            return
        }
        outlining = false
        result.onSuccess { found ->
            outline = found
            if (currentItem() === item && item.mode == Mode.COMIC) {
                val hasPages = found.units.isNotEmpty()
                onComicOutlined(item, hasPages)
                if (!hasPages) return@onSuccess
            }
            if (currentItem() != null) notices.outlined(item, found)
            val reader = anchor?.takeIf { sameFile(it.path, item.source.path) }
            val page = rasterPage ?: reader?.page
            if (item.mode == Mode.PDF_RASTER) rasterPage = page
            position = PreviewDefaults.position(found, item.mode, page, reader?.total)
            render(item)
        }.onFailure(::fail)
    }

    fun currentBitmap(): Bitmap? = shown?.let { if (it.companionBefore && isShowingTwoPages()) it.secondBitmap else it.bitmap }
    fun currentSecondBitmap(): Bitmap? = shown?.let { if (it.companionBefore && isShowingTwoPages()) it.bitmap else it.secondBitmap }
    fun currentText(): String? = shown?.text
    fun currentStatusMessage(): String? = waiting ?: error
    fun isShowingTwoPages(): Boolean {
        if (shown?.secondBitmap == null) return false
        return if (isFullscreen()) isLandscape() else !isLoupeMode() && wantsTwoPages()
    }

    private fun nextTarget(twoPageStep: Boolean): PreviewPosition? {
        val found = outline ?: return null
        val at = position ?: return null
        val sheet = shown ?: return null
        val pages = sheet.pages.coerceAtLeast(1)
        if (twoPageStep && sheet.secondBitmap != null && sheet.secondUnit >= 0) {
            if (sheet.companionBefore) return null
            return found.next(
                PreviewPosition(sheet.secondUnit, sheet.secondPage),
                sheet.secondPages.coerceAtLeast(1),
            )
        }
        val one = found.next(at, pages) ?: return null
        return if (twoPageStep) found.next(one, pages) ?: one else one
    }

    private fun prevTarget(twoPageStep: Boolean): PreviewPosition? {
        val found = outline ?: return null
        val at = position ?: return null
        val pages = shown?.pages?.coerceAtLeast(1) ?: 1
        if (twoPageStep && spreadBackStack.isNotEmpty()) return spreadBackStack.last()
        val sheet = shown
        val start = if (twoPageStep && sheet?.companionBefore == true)
            PreviewPosition(sheet.secondUnit, sheet.secondPage) else at
        val one = found.previous(start, pages) ?: return null
        if (!twoPageStep) return one
        return when {
            one.page > 0 && one.page != PreviewPosition.LAST_PAGE -> one.copy(page = one.page - 1)
            one.page == 0 && one.unit > 0 -> PreviewPosition(one.unit - 1, PreviewPosition.LAST_PAGE)
            found.pages && activeItem()?.mode != Mode.REFLOW && activeItem()?.mode != Mode.BILINGUAL_PDF && one.unit > 0 ->
                PreviewPosition(one.unit - 1, 0)
            else -> one
        }
    }

    fun fullscreenNavState(): FullscreenNavState {
        val item = activeItem() ?: return FullscreenNavState(visible = false)
        val found = outline ?: return FullscreenNavState(visible = false)
        val at = position ?: return FullscreenNavState(visible = false)
        val sheet = shown ?: return FullscreenNavState(visible = false)
        if (at.page == PreviewPosition.LAST_PAGE || at.unit >= found.units.size) {
            return FullscreenNavState(visible = false)
        }
        val twoPage = isShowingTwoPages()
        val reverse = twoPage && sheet.companionBefore
        val start = if (reverse) PreviewPosition(sheet.secondUnit, sheet.secondPage) else at
        val end = if (reverse) at else if (twoPage) PreviewPosition(sheet.secondUnit, sheet.secondPage) else null
        val pages = if (reverse) sheet.secondPages else sheet.pages
        val label = found.label(start, pages.coerceAtLeast(1), isPdf(item), end?.unit ?: -1, end?.page ?: 0)
        return FullscreenNavState(
            visible = true,
            label = label,
            canPrevUnit = start.unit > 0,
            canPrevPage = prevTarget(twoPage) != null,
            canNextPage = nextTarget(twoPage) != null,
            canNextUnit = (if (found.pages && end != null) end.unit else at.unit) < found.units.lastIndex,
        )
    }

    fun stepPrevUnit() {
        val found = outline ?: return
        val at = position ?: return
        if (at.unit <= 0) return
        spreadBackStack.clear()
        val targetUnit = if (found.pages) 0 else at.unit - 1
        go(PreviewPosition(targetUnit, 0))
    }

    fun stepNextUnit() {
        val found = outline ?: return
        val at = position ?: return
        if (at.unit + 1 >= found.units.size) return
        spreadBackStack.clear()
        val targetUnit = if (found.pages) found.units.lastIndex else at.unit + 1
        go(PreviewPosition(targetUnit, 0))
    }

    fun stepPrevious(twoPageStep: Boolean = false) {
        val target = prevTarget(twoPageStep) ?: return
        if (!twoPageStep) spreadBackStack.clear()
        if (twoPageStep && spreadBackStack.isNotEmpty() && spreadBackStack.last() == target) {
            spreadBackStack.removeLast()
        }
        go(target)
    }

    fun stepNext(twoPageStep: Boolean = false) {
        val at = position ?: return
        val target = nextTarget(twoPageStep) ?: return
        if (!twoPageStep) spreadBackStack.clear()
        if (twoPageStep && at.page != PreviewPosition.LAST_PAGE) {
            if (spreadBackStack.size >= 64) spreadBackStack.removeFirst()
            spreadBackStack.addLast(at)
        }
        go(target)
    }

    private fun widePage(settings: AppSettings = readSettings()): Boolean {
        val item = currentItem()
        val (width, height) = settings.previewPageSize(
            item?.mode ?: sampleMode, deviceSize(), outline?.landscape == true, item?.pdfSource == true,
        )
        return width > height
    }

    /** Keep the pair ready under the loupe so returning to thumbnails is immediate. */
    internal fun wantsTwoPages(): Boolean = if (widePage()) !isLandscape() && !isDetailMode()
        else isDetailMode() || (isLandscape() && (isFullscreen() || !isLoupeMode()))

    private fun render(item: ConversionItem) {
        val docs = documents ?: return
        val at = position ?: return
        val token = ++renders
        rendering = true
        val twoPages = wantsTwoPages()
        val unitCount = outline?.units?.size ?: 0
        val sourceLandscape = outline?.landscape == true
        PreviewLog.debug {
            "ui.render generation=$token mode=${item.mode} ${PreviewLog.position(at)} units=$unitCount " +
                "twoPages=$twoPages detail=${isDetailMode()} fullscreen=${isFullscreen()} loupe=${isLoupeMode()}"
        }
        handler.postDelayed({
            if (token == renders && rendering) {
                PreviewLog.debug { "ui.slow stage=render generation=$token thresholdMs=400" }
                waiting = label(item)
                if (!hasContent()) bind()
            }
        }, 400)
        docs.render(item, readSettings(), at, twoPages = twoPages, unitCount = unitCount,
            sourceLandscape = sourceLandscape, detail = isDetailMode()) { result ->
            if (token != renders || item !== activeItem()) {
                PreviewLog.debug { "ui.drop stage=render generation=$token stale=true" }
                return@render
            }
            rendering = false
            waiting = null
            result.onSuccess { sheet ->
                error = null
                if (at.page == PreviewPosition.LAST_PAGE || sheet.page != at.page || at.fraction != null) {
                    position = PreviewPosition(at.unit, sheet.page)
                }
                show(sheet)
                if (currentItem() != null) notices.rendered(item, sheet)
            }.onFailure(::fail)
            bind()
        }
    }

    private fun sample() {
        notices.reset()
        documents?.close()
        documents = null
        key = null
        outline = null
        position = null
        val samples = sample ?: SamplePreview(deviceSize()).also { sample = it }
        val token = ++renders
        val twoPages = wantsTwoPages()
        PreviewLog.debug { "ui.sample generation=$token mode=$sampleMode twoPages=$twoPages" }
        samples.request(readSettings(), sampleMode, 0, twoPages = twoPages) { result ->
            if (token != renders || currentItem() != null) return@request
            waiting = null
            result.onSuccess {
                error = null
                show(PreviewSheet(it.bitmap, it.pages, it.text, secondBitmap = it.secondBitmap))
            }.onFailure(::fail)
            bind()
        }
    }

    private fun fail(e: Throwable) {
        PreviewLog.failure(e) { "ui.failed mode=${currentItem()?.mode ?: sampleMode} generation=$renders" }
        waiting = null
        error = e.message ?: t("unknown_error")
        show(null)
        bind()
    }

    private fun label(item: ConversionItem) = t(
        if (isPdf(item) && item.ocr && item.mode in listOf(Mode.REFLOW, Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT))
            "preview_recognizing" else "preview_reading"
    )

    private fun show(sheet: PreviewSheet?, notify: Boolean = true) {
        val oldFirst = shown?.bitmap
        val oldSecond = shown?.secondBitmap
        shown = sheet
        if (sheet != null) PreviewLog.debug {
            fun size(bitmap: Bitmap?) = bitmap?.let { "${it.width}x${it.height}" } ?: "none"
            "ui.show generation=$renders mode=${currentItem()?.mode ?: sampleMode} " +
                "${position?.let(PreviewLog::position) ?: "sample"} pages=${sheet.pages} " +
                "first=${size(sheet.bitmap)} second=${size(sheet.secondBitmap)} text=${sheet.text != null} note=${sheet.note != null}"
        }
        view?.let { bindBitmaps(it, sheet) }
        if (notify) onSheetChanged()
        if (oldFirst != null && oldFirst !== sheet?.bitmap && oldFirst !== sheet?.secondBitmap) oldFirst.recycle()
        if (oldSecond != null && oldSecond !== oldFirst && oldSecond !== sheet?.bitmap && oldSecond !== sheet?.secondBitmap) {
            oldSecond.recycle()
        }
    }

    private fun go(to: PreviewPosition, sourcePage: Int? = null) {
        if (outlining || (rendering && position?.page == PreviewPosition.LAST_PAGE)) {
            PreviewLog.debug { "ui.navigate ignored outlining=$outlining rendering=$rendering" }
            return
        }
        position = to
        val item = activeItem() ?: return
        if (item.mode == Mode.PDF_RASTER) rasterPage = sourcePage ?: to.unit * (outline?.pagesPerUnit ?: 1)
        render(item)
    }

    private fun pickUnit() {
        val found = outline ?: return
        val at = position ?: return
        val parent = hostFrame() ?: return
        lateinit var sheet: ScopeSelection
        fun done(scope: Scope?) {
            parent.removeView(sheet.view)
            onShowChapters(null)
            // Book-spread sheets list source pages; a page opens the sheet holding it.
            val unit = when (scope) {
                is Scope.Pages -> scope.pages.firstOrNull()?.let { it / found.pagesPerUnit }
                is Scope.Sections -> scope.indices.firstOrNull()
                else -> null
            } ?: return
            spreadBackStack.clear()
            go(PreviewPosition(unit, 0), (scope as? Scope.Pages)?.pages?.firstOrNull())
        }
        sheet = if (found.pages) {
            ScopeSelection(
                ctx, TranslateScopePages(emptyList()), found.sourcePages, true,
                Scope.Pages(setOf(at.unit * found.pagesPerUnit)), single = true, finish = ::done
            )
        } else {
            val tree = TranslateScopePages(found.units.mapIndexed { i, unit ->
                Chapter(unit.title.ifBlank { t("preview_chapter_n", i + 1) }, unit.level, i, i)
            })
            ScopeSelection(ctx, tree, 0, false, Scope.Sections(setOf(at.unit)), single = true, finish = ::done)
        }
        onShowChapters(sheet)
        parent.addView(sheet.view, FrameLayout.LayoutParams(-1, -1))
    }

    private fun bindBitmaps(split: ConversionLayout, sheet: PreviewSheet?) {
        val previous = sheet?.companionBefore == true
        split.image.setImageBitmap(if (previous) sheet?.secondBitmap else sheet?.bitmap)
        split.secondImage.setImageBitmap(if (previous) sheet?.bitmap else sheet?.secondBitmap)
        split.loupe.setBitmap(sheet?.bitmap)
        boundBitmap = sheet?.bitmap
        boundSecondBitmap = sheet?.secondBitmap
    }

    fun bind() {
        val split = view ?: return
        val sheet = shown
        val showText = sheet?.text != null
        val detail = isDetailMode()
        val loupeOn = isLoupeMode()
        split.showText(showText)
        split.showLoupe(!showText && loupeOn)
        val activeMode = currentItem()?.mode ?: sampleMode
        val settings = readSettings()
        val activeQuality = when (activeMode) {
            Mode.COMIC -> settings.comic.quality
            Mode.PDF_RASTER -> 95
            else -> settings.convert.quality
        }
        split.loupe.setJpegQuality(activeQuality)
        val sheetText = sheet?.text.orEmpty()
        if (sheetText != boundText) {
            split.text.text = sheetText
            boundText = sheetText
        }
        if (sheet?.bitmap !== boundBitmap || sheet?.secondBitmap !== boundSecondBitmap) bindBitmaps(split, sheet)
        val wide = widePage(settings)
        val stacked = wide && !isLandscape() && !detail
        val loupeMode = when {
            wide && detail -> LoupeLayoutMode.OVERLAY_RIGHT
            stacked -> LoupeLayoutMode.STACKED
            else -> LoupeLayoutMode.SIDE_BY_SIDE
        }
        // Keep a pair's slots while its second bitmap is being refreshed.
        val hasNeighbour = (outline?.units?.size ?: 0) > 1 || (sheet?.pages ?: 0) > 1
        val reservePair = detail && currentItem() != null && (!wide || hasNeighbour)
        val showPair = !showText && wantsTwoPages() && (reservePair || sheet?.secondBitmap != null)
        split.showSecondPage(showPair, stacked, loupeMode)

        val message = waiting ?: error
        val shownMessage = message.orEmpty()
        if (split.status.text.toString() != shownMessage) split.status.text = shownMessage
        val statusVisibility = if (message != null) View.VISIBLE else View.GONE
        if (split.status.visibility != statusVisibility) split.status.visibility = statusVisibility

        if (detail) {
            if (!rendering && !outlining && !isFullscreen()) {
                val nav = fullscreenNavState()
                split.detailPager.bind(nav)
                split.setPageNav(nav.visible && !loupeOn && !showText, nav.canPrevPage, nav.canNextPage)
            }
            return
        }
        val item = activeItem()
        val realItem = currentItem()
        val found = outline
        val at = position
        val locatorShown = item != null && found != null && at != null && sheet != null &&
            at.page != PreviewPosition.LAST_PAGE && at.unit < found.units.size
        val twoPage = isShowingTwoPages()
        split.setPageNav(
            visible = locatorShown && !loupeOn && !showText,
            canPrev = locatorShown && prevTarget(twoPage) != null,
            canNext = locatorShown && nextTarget(twoPage) != null,
        )
        val remoteNote = isRemote() && readSettings().general.enableCompanion && realItem != null && !realItem.localOnly
        val secUnit = if (twoPage) (sheet?.secondUnit ?: -1) else -1
        val secPage = if (twoPage) (sheet?.secondPage ?: 0) else 0
        val wantedFooter = listOf(locatorShown, item, found, at, sheet?.pages, sheet?.note, remoteNote, secUnit, secPage, sheet)
        val loadingPage = item != null && error == null && (outlining || rendering || found != null && at == null)
        if (loadingPage || wantedFooter == footerKey) return
        footerKey = wantedFooter
        split.footer.removeAllViews()
        if (locatorShown) {
            locator?.let {
                it.bind(found!!, at!!, sheet!!.pages.coerceAtLeast(1), pdf = isPdf(item!!),
                    secondUnit = secUnit, secondPage = secPage)
                split.footer.addView(it.view)
            }
        }
        for (note in listOfNotNull(sheet?.note, t("pc_preview").takeIf { remoteNote })) {
            split.footer.addView(TextView(ctx).apply {
                text = note
                textSize = HcScale.sp(ctx, 13f)
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
            })
        }
        if (realItem != null && sheet?.note == t("preview_needs_ocr")) {
            split.footer.addView(HcWidgets.underlinedTextLink(ctx, t("preview_enable_ocr")) {
                onEnableOcr(realItem)
            })
        }
    }
}
