package me.laumss.docucraft.convert

import me.laumss.docucraft.host.STANDALONE
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.translate.BilingualPreview
import me.laumss.docucraft.translate.BilingualText
import me.laumss.docucraft.translate.TranslatePrompt
import me.laumss.docucraft.translate.TranslationMemory
import me.laumss.docucraft.translate.SourceCache
import me.laumss.docucraft.translate.isTranslatable
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException

/** chars is -1 when only navigation metadata has been read. */
internal data class PreviewUnit(val title: String, val level: Int, val chars: Int, val sourcePage: Int = -1)
/** [pagesPerUnit] is 2 when a unit is a book-spread sheet of source pages; [sourcePages] then counts the pages. */
internal data class PreviewOutline(
    val pages: Boolean,
    val units: List<PreviewUnit>,
    val landscape: Boolean = false,
    val pagesPerUnit: Int = 1,
    val sourcePages: Int = units.size,
    val partial: Boolean = false,
)
internal data class PreviewPosition(val unit: Int, val page: Int, val fraction: Double? = null) {
    companion object { const val LAST_PAGE = Int.MAX_VALUE }
}
/** [page] is the page shown, with [PreviewPosition.LAST_PAGE] resolved. [secondBitmap] holds the companion page in
 *  2-page preview when available, along with its unit/page coordinates for exact 2-page spread stepping. */
internal data class PreviewSheet(
    val bitmap: Bitmap?,
    val pages: Int,
    val text: String? = null,
    val note: String? = null,
    val page: Int = 0,
    val secondBitmap: Bitmap? = null,
    val secondUnit: Int = -1,
    val secondPage: Int = 0,
    val secondPages: Int = 0,
    val companionBefore: Boolean = false, // primary remains the requested page for single-page views
)

/** The core's document preview. Tests replace it; the real one is the JNI bridge. */
internal interface PreviewNative {
    fun outline(input: String, options: String, job: String): String
    fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray): Int
    fun cancel(job: String)
    fun release()

    object Jni : PreviewNative {
        override fun outline(input: String, options: String, job: String) =
            DocConverter.nativePreviewOutline(input, options, job)
        override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray) =
            DocConverter.nativePreviewPage(input, options, job, unit, page, bitmap, fitted)
        override fun cancel(job: String) {
            try {
                DocConverter.nativeCancel(job)
            } catch (e: UnsatisfiedLinkError) {
                PreviewLog.failure(e) { "nativeCancel unavailable" }
            }
        }
        override fun release() {
            try {
                DocConverter.nativePreviewRelease()
            } catch (e: UnsatisfiedLinkError) {
                PreviewLog.failure(e) { "nativePreviewRelease unavailable" }
            }
        }
    }
}

internal object PreviewDefaults {
    const val BODY_CHARS = 500

    /** A PDF opens at the page the host shows ([hostPage], 0-based), a comic after its cover, a flowing book at its
     *  first chapter with at least [BODY_CHARS] characters. */
    fun position(outline: PreviewOutline, mode: Mode, hostPage: Int?, hostTotal: Int? = null): PreviewPosition {
        // Reflowable books have different pagination on the host. Locate the
        // chapter by cumulative characters, then the page within its new layout.
        if (!outline.pages && hostPage != null && hostTotal != null && hostTotal > 0) {
            val total = outline.units.sumOf { it.chars.coerceAtLeast(1).toLong() }
            var offset = total * (hostPage.coerceIn(0, hostTotal - 1).toDouble() / hostTotal)
            for ((index, section) in outline.units.withIndex()) {
                val chars = section.chars.coerceAtLeast(1)
                if (offset < chars) return PreviewPosition(index, 0, offset / chars)
                offset -= chars
            }
        }
        val last = (outline.units.size - 1).coerceAtLeast(0)
        val unit = when {
            outline.pages && mode == Mode.COMIC -> when {
                hostPage == null -> minOf(1, last)
                (outline.units.firstOrNull()?.sourcePage ?: -1) >= 0 ->
                    outline.units.indexOfFirst { it.sourcePage >= hostPage }.let { if (it < 0) last else it }
                else -> hostPage.coerceIn(0, last)
            }
            outline.pages -> ((hostPage ?: 0) / outline.pagesPerUnit.coerceAtLeast(1)).coerceIn(0, last)
            else -> outline.units.indexOfFirst {
                it.chars >= BODY_CHARS || (it.chars < 0 && it.title.isNotBlank())
            }.coerceAtLeast(0)
        }
        return PreviewPosition(unit, 0)
    }
}

/**
 * Renders the user's own document with the current settings, one unit at a time. Uses the core's preview cache
 * only: never the conversion's session cache, OCR cache writes, translation memory writes or a translator.
 *
 * Normal requests replace each other. While the full EPUB outline loads, edits to the
 * already visible opening can render independently from the cached prefix.
 */
internal class DocumentPreview(
    private val ctx: Context,
    private val device: Pair<Int, Int>,
    private val native: PreviewNative = PreviewNative.Jni,
    private val queue: WorkQueue = WorkQueue("DocuCraft-preview"),
) : Closeable {
    private val bilingual = BilingualPreview(ctx, Dirs.cache(ctx, "preview/bilingual"))
    private var current: Run? = null
    private var outlinedPath: String? = null
    private var closed = false
    private var openingQueue: WorkQueue? = null
    private var openingRun: Run? = null
    private var openingAt: PreviewPosition? = null

    fun outline(item: ConversionItem, settings: AppSettings, onOpening: ((PreviewSheet) -> Unit)? = null,
                done: (Result<PreviewOutline>) -> Unit) {
        val early = onOpening != null && item.mode == Mode.REFLOW && Modes.ext(item.source.name) == "epub"
        submit(item, null, { result: Result<PreviewOutline> ->
            val found = result.getOrNull()
            if (!early || found?.partial != true) {
                done(result)
            } else if (found.units.isEmpty()) {
                outline(item, settings, done = done)
            } else {
                // Render the same initial reading position as the full preview, using
                // only the opening spine files. Navigation waits for the full outline.
                val at = PreviewDefaults.position(found, item.mode, null)
                submit(item, at, { page: Result<PreviewSheet> ->
                    page.getOrNull()?.takeIf { it.bitmap != null }?.let { onOpening?.invoke(it) }
                    // An unusable opening must not prevent the normal full preview.
                    outline(item, settings, done = done)
                    openingAt = at
                }) { run -> drawOpening(item, settings, at, run, false) }
            }
        }) { run ->
            outlineOf(item, settings, run, early).also {
                PreviewLog.debug { "req=${run.id} outline units=${it.units.size} partial=${it.partial} pages=${it.pages} landscape=${it.landscape} perUnit=${it.pagesPerUnit}" }
            }
        }
    }

    private fun drawOpening(item: ConversionItem, settings: AppSettings, at: PreviewPosition,
                            run: Run, twoPages: Boolean): PreviewSheet {
        val opts = options(item, settings).put("previewEpubOpening", true)
        val size = settings.previewPageSize(item.mode, device, sourceLandscape = false)
        return draw(item.source.path, opts.toString(), run, at.unit, at.page, size,
            spread = twoPages)
    }

    @Synchronized fun refreshOpening(item: ConversionItem, settings: AppSettings, twoPages: Boolean,
                                     show: (PreviewSheet) -> Unit) {
        val at = openingAt ?: return
        if (closed) return
        val worker = openingQueue ?: WorkQueue("DocuCraft-opening").also { openingQueue = it }
        openingRun?.stop()
        val run = Run().also { openingRun = it }
        worker.submit(0, {
            runCatching { drawOpening(item, settings, at, run, twoPages) }
        }) { result ->
            openingRun = null
            result.onFailure { PreviewLog.failure(it) { "opening refresh failed" } }
                .getOrNull()?.takeIf { it.bitmap != null }?.let(show)
        }
    }

    private fun cancelOpening() {
        openingAt = null
        openingRun?.stop()
        openingRun = null
        openingQueue?.invalidate()
    }

    fun render(item: ConversionItem, settings: AppSettings, at: PreviewPosition,
               twoPages: Boolean = false, unitCount: Int = 0, sourceLandscape: Boolean = false,
               detail: Boolean = false,
               done: (Result<PreviewSheet>) -> Unit) =
        submit(item, at, done) { run ->
            val first = sheetOf(item, settings, at, twoPages, unitCount, sourceLandscape, run)
            if (!detail || !twoPages || first.bitmap == null || first.secondBitmap != null ||
                first.page + 1 < first.pages) return@submit first
            // Bilingual chapters and individual comic files are rendered from separate inputs.
            val target = when {
                at.unit + 1 < unitCount && (isBilingual(item) || item.mode == Mode.COMIC && isImage(item.source)) ->
                    PreviewPosition(at.unit + 1, 0)
                at.unit != unitCount - 1 -> return@submit first
                first.page > 0 -> at.copy(page = first.page - 1)
                at.unit > 0 -> PreviewPosition(at.unit - 1, PreviewPosition.LAST_PAGE)
                else -> return@submit first
            }
            val other = try {
                sheetOf(item, settings, target, false, unitCount, sourceLandscape, run)
            } catch (e: CancellationException) {
                first.bitmap.recycle()
                throw e
            } catch (e: Exception) {
                PreviewLog.failure(e) { "req=${run.id} detail companion unavailable" }
                return@submit first
            }
            if (other.bitmap == null) return@submit first
            first.copy(secondBitmap = other.bitmap, secondUnit = target.unit, secondPage = other.page,
                secondPages = other.pages, companionBefore = target.unit <= at.unit)
        }

    /** Results still on their way are dropped; the cache is released once the worker is free. */
    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            cancelOpening()
            current?.stop()
            current = null
        }
        fun release() {
            native.release()
            SourceCache.releasePreview(Dirs.cache(ctx, "preview/bilingual"))
            PreviewLog.debug { "cache.release" }
        }
        queue.close { openingQueue?.close(::release) ?: release() }
    }

    private fun <T> submit(item: ConversionItem, at: PreviewPosition?, done: (Result<T>) -> Unit, work: (Run) -> T) {
        val run = Run()
        val delay: Long
        synchronized(this) {
            if (closed) return
            cancelOpening()
            current?.stop()
            current = run
            // Cancel immediately, but let rapid file switches settle before opening the next book.
            val path = item.paths.first()
            delay = if (at == null && outlinedPath != null && outlinedPath != path) 250L else 0L
            if (at == null) outlinedPath = path
        }
        PreviewLog.debug {
            val action = if (at == null) "outline" else "render ${PreviewLog.position(at)}"
            val ext = Modes.ext(item.source.path).takeIf { it in Modes.supported } ?: "other"
            "req=${run.id} start $action mode=${item.mode} type=$ext files=${item.paths.size} ocr=${item.ocr}"
        }
        queue.submit(delay, {
            val start = System.nanoTime()
            val result = runCatching { work(run) }
            result.onFailure { e -> PreviewLog.failure(e) { "req=${run.id} failed" } }
            PreviewLog.debug { "req=${run.id} finished ms=${(System.nanoTime() - start) / 1_000_000} cancelled=${run.ticket.cancelled()}" }
            result
        }) { result ->
            synchronized(this) {
                if (current === run) {
                    current = null
                    cancelOpening()
                }
            }
            PreviewLog.debug { "req=${run.id} deliver" }
            done(result)
        }
    }

    private fun outlineOf(item: ConversionItem, settings: AppSettings, run: Run, early: Boolean): PreviewOutline {
        requireSource(item.source)
        val images = item.mode == Mode.IMAGE_PDF || item.mode == Mode.COMIC && isImage(item.source)
        if (images) return PreviewOutline(true, item.paths.map { PreviewUnit("", 1, 0) })
        if (isBilingual(item) && !isPdf(item.source)) {
            val source = bilingual.source(item, options(item, settings), null, run.ticket)
            return PreviewOutline(false, bilingual.units(source, run.ticket.cancelled))
        }
        val json = JSONObject(run.call { job ->
            PreviewLog.debug { "req=${run.id} job=${job.take(8)} native.outline" }
            val opts = options(item, settings)
            if (early) opts.put("previewEpubOpening", true)
            native.outline(item.source.path, opts.toString(), job)
        })
        if (json.has("error")) {
            val code = json.getInt("error")
            PreviewLog.debug { "req=${run.id} outline status=$code" }
            DocConverter.checkCode(code)
        }
        val units = json.getJSONArray("units")
        return PreviewOutline(
            pages = json.optString("kind") == "pages",
            units = List(units.length()) {
                val unit = units.getJSONObject(it)
                PreviewUnit(unit.optString("title"), unit.optInt("level", 1), unit.optInt("chars"),
                    unit.optInt("sourcePage", -1))
            },
            landscape = json.optBoolean("landscape", false),
            pagesPerUnit = json.optInt("pagesPerUnit", 1).coerceAtLeast(1),
            sourcePages = json.optInt("sourcePages", units.length()),
            partial = json.optBoolean("partial", false),
        )
    }

    private fun sheetOf(item: ConversionItem, settings: AppSettings, at: PreviewPosition,
                        twoPages: Boolean, unitCount: Int, sourceLandscape: Boolean, run: Run): PreviewSheet {
        val images = item.mode == Mode.IMAGE_PDF || item.mode == Mode.COMIC && isImage(item.source)
        val path = if (images) item.paths.getOrNull(at.unit) ?: error(Strings.t("preview_source_missing")) else item.source.path
        requireSource(File(path))
        val size = settings.previewPageSize(item.mode, device, sourceLandscape, item.pdfSource)
        val options = options(item, settings).apply {
            // The outline already measured the PDF orientation. Reuse it on every edit.
            if (item.mode == Mode.PDF_RASTER && !settings.pdf.split) {
                put("pdfAutoOrientation", false)
                put("pageWidth", size.first)
                put("pageHeight", size.second)
            }
        }.toString()
        PreviewLog.debug {
            "req=${run.id} target=${size.first}x${size.second} twoPages=$twoPages sourceLandscape=$sourceLandscape"
        }
        return when {
            item.mode == Mode.IMAGE_PDF -> image(path, size).let { first ->
                val nextPath = if (twoPages) item.paths.getOrNull(at.unit + 1) else null
                if (nextPath != null && File(nextPath).isFile) {
                    val second = runCatching { image(nextPath, size).bitmap }.onFailure { e ->
                        PreviewLog.failure(e) { "req=${run.id} image.companion unit=${at.unit + 2} fallback=single" }
                    }.getOrNull()
                    if (second != null) first.copy(secondBitmap = second, secondUnit = at.unit + 1, secondPage = 0, secondPages = 1)
                    else first
                } else {
                    if (nextPath != null) PreviewLog.warn { "req=${run.id} image.companion missing unit=${at.unit + 2} fallback=single" }
                    first
                }
            }
            images -> ComicImagePack.use(listOf(path), run.ticket.cancelled) { archive ->
                draw(archive.path, options, run, 0, at.page, size, twoPages)
            }
            isBilingual(item) -> bilingualSheet(item, settings, at, twoPages, run, size)
            else -> draw(item.source.path, options, run, at.unit, at.page, size, twoPages, unitCount,
                stepUnit = true, fraction = at.fraction).let { sheet ->
                val textless = sheet.pages == 0 && isPdf(item.source) && item.mode == Mode.REFLOW && !item.ocr
                if (textless) sheet.copy(note = Strings.t(if (STANDALONE) "no_pdf_text" else "preview_needs_ocr")) else sheet
            }
        }
    }

    private fun bilingualSheet(item: ConversionItem, settings: AppSettings, at: PreviewPosition, spread: Boolean,
                               run: Run, size: Pair<Int, Int>): PreviewSheet {
        val options = options(item, settings)
        val pdf = isPdf(item.source)
        val source = bilingual.source(item, options, at.unit, run.ticket)
        Dirs.checkActive(run.ticket.cancelled)
        val target = settings.translate.target.ifBlank { TranslatePrompt.defaultTarget(Strings.isZh) }
        val texts = bilingual.texts(source, at.unit, pdf, run.ticket.cancelled)
        if (pdf && !item.ocr && texts.none { it.isTranslatable() })
            return PreviewSheet(null, 0, note = Strings.t("preview_needs_ocr"))
        val memory = TranslationMemory(Dirs.cache(ctx, "translate-v2"), target, texts, run.ticket.cancelled)
        val (book, missing) = bilingual.chapter(source, at.unit, target, pdf) {
            Dirs.checkActive(run.ticket.cancelled)
            memory[it]
        }
        Dirs.checkActive(run.ticket.cancelled)
        val note = if (missing > 0) Strings.t("preview_untranslated") else null
        if (item.mode == Mode.BILINGUAL_TXT) return PreviewSheet(null, 1, BilingualText.format(book), note)
        if (!book.getJSONArray("blocks").let { it.length() > 0 }) {
            return PreviewSheet(null, 0, note = note)
        }
        // The core caches by file identity; a new name per content keeps a same-size rewrite from looking unchanged.
        val root = Dirs.cache(ctx, "preview/bilingual").apply { mkdirs() }
        // The bilingual parser resolves illustrations relative to its input JSON. Keep
        // preview manifests outside the formal cache, referring to the extracted files.
        val blocks = book.getJSONArray("blocks")
        for (i in 0 until blocks.length()) {
            Dirs.checkActive(run.ticket.cancelled)
            val block = blocks.getJSONObject(i)
            val image = block.optString("image")
            if (image.isNotBlank()) block.put("image", File(source.dir, image).relativeTo(root).path)
        }
        val text = book.toString()
        val file = File(root, "preview-${Integer.toHexString(text.hashCode())}.bilingual.json")
        root.listFiles { f -> f.name.endsWith(".bilingual.json") && f != file }.orEmpty().forEach { it.delete() }
        if (!file.isFile) file.writeText(text)
        return draw(file.path, options.toString(), run, 0, at.page, size, spread, fraction = at.fraction).let { sheet ->
            if (sheet.secondBitmap != null) sheet.copy(note = note, secondUnit = at.unit)
            else sheet.copy(note = note)
        }
    }

    /** One page from the core, or two consecutive pages when [spread] is true; [page] may be [PreviewPosition.LAST_PAGE]. */
    private fun draw(input: String, options: String, run: Run, unit: Int, page: Int,
                     size: Pair<Int, Int>, spread: Boolean = false, unitCount: Int = 0,
                     stepUnit: Boolean = false, fraction: Double? = null): PreviewSheet {
        // Exact end-of-unit jumps and clamping need the final page count.
        val json = JSONObject(options)
        var pageOptions = if (fraction == null && page != PreviewPosition.LAST_PAGE && json.optString("preset") == "note")
            json.put("previewNoteWindow", true).toString() else options
        // Native renders into a bounded buffer. Remove only the fitting bars
        // reported for this sheet, never white pixels belonging to the PDF.
        val dynamic = json.optBoolean("splitLandscape") && json.optString("pdfMode") == "raster"
        val fitted = intArrayOf(size.first, size.second)
        fun paper(buffer: Bitmap): Bitmap {
            if (!dynamic) return buffer
            val w = fitted[0].coerceIn(1, buffer.width)
            val h = fitted[1].coerceIn(1, buffer.height)
            if (w == buffer.width && h == buffer.height) return buffer
            return Bitmap.createBitmap(buffer, (buffer.width - w) / 2, (buffer.height - h) / 2, w, h)
                .also { if (it !== buffer) buffer.recycle() }
        }
        var bitmap = Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888)
        var second: Bitmap? = null
        try {
            fun renderRaw(targetUnit: Int, index: Int, out: Bitmap): Int = run.call { job ->
                val start = System.nanoTime()
                PreviewLog.debug { "req=${run.id} job=${job.take(8)} native.page unit=${targetUnit + 1} page=${index + 1}" }
                fitted[0] = out.width
                fitted[1] = out.height
                val result = native.page(input, pageOptions, job, targetUnit, index, out, fitted)
                PreviewLog.debug {
                    val status = if (result < 0) "status=${-result}" else "pages=$result"
                    "req=${run.id} job=${job.take(8)} native.result unit=${targetUnit + 1} page=${index + 1} $status ms=${(System.nanoTime() - start) / 1_000_000}"
                }
                result
            }
            fun render(targetUnit: Int, index: Int, out: Bitmap): Int {
                val code = renderRaw(targetUnit, index, out)
                if (code < 0) DocConverter.checkCode(-code)
                return code
            }
            var shown = if (page == PreviewPosition.LAST_PAGE) 0 else page.coerceAtLeast(0)
            var pages = renderRaw(unit, shown, bitmap)
            if (pages == -DocConverter.INK_ERR_INVALID_OPTIONS && shown > 0) {
                // Page index exceeded the current unit's page count (e.g. after layout/font change): clamp to last page.
                PreviewLog.debug { "req=${run.id} clamp page=${shown + 1}" }
                pageOptions = options
                val firstPages = render(unit, 0, bitmap)
                if (firstPages <= 0) {
                    bitmap.recycle()
                    return PreviewSheet(null, 0)
                }
                shown = (firstPages - 1).coerceAtLeast(0)
                pages = if (shown == 0) firstPages else render(unit, shown, bitmap)
            } else if (pages < 0) {
                DocConverter.checkCode(-pages)
            }
            if (fraction != null && pages > 1) {
                shown = (fraction * pages).toInt().coerceIn(0, pages - 1)
                if (shown > 0) pages = render(unit, shown, bitmap)
            }
            if (page == PreviewPosition.LAST_PAGE && pages > 1) {
                shown = pages - 1
                pages = render(unit, shown, bitmap)
            }
            if (pages == 0) {
                bitmap.recycle()
                return PreviewSheet(null, 0)
            }
            bitmap = paper(bitmap)
            var secondUnit = -1
            var secondPage = 0
            var secondPages = 0
            if (spread) {
                val nextTarget = when {
                    shown + 1 < pages -> unit to (shown + 1)
                    stepUnit && unit + 1 < unitCount -> (unit + 1) to 0
                    else -> null
                }
                if (nextTarget != null) {
                    val companion = Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888)
                    val companionPages = runCatching { render(nextTarget.first, nextTarget.second, companion) }
                        .onFailure { e -> PreviewLog.failure(e) {
                            "req=${run.id} companion unit=${nextTarget.first + 1} page=${nextTarget.second + 1} fallback=single"
                        } }.getOrDefault(0)
                    if (companionPages > 0) {
                        second = paper(companion)
                        secondUnit = nextTarget.first
                        secondPage = nextTarget.second
                        secondPages = companionPages
                    } else {
                        companion.recycle()
                    }
                }
            }
            return PreviewSheet(
                bitmap, pages, page = shown,
                secondBitmap = second, secondUnit = secondUnit, secondPage = secondPage, secondPages = secondPages,
            )
        } catch (e: Throwable) {
            bitmap.recycle()
            second?.recycle()
            throw e
        }
    }

    private fun image(path: String, size: Pair<Int, Int>): PreviewSheet {
        val (w, h) = size
        val source = ImagePdfConverter.decodeForPage(path, w, h) ?: run {
            PreviewLog.warn { "image.decode failed target=${w}x$h" }
            error(Strings.t("preview_source_missing"))
        }
        try {
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            ImagePdfConverter.drawCover(canvas, source, w, h)
            return PreviewSheet(bitmap, 1)
        } finally { source.recycle() }
    }

    /** The conversion's options plus the preview's caches. The source identity lets OCR find the conversion's
     *  recognized pages. */
    private fun options(item: ConversionItem, settings: AppSettings) = item.options(settings, device)
        .put("sourceIdentity", DocConverter.sourceIdentity(item.source))
        .put("ocrCacheDir", Dirs.cache(ctx, "ocr").absolutePath)
        .put("previewOcrCacheDir", Dirs.cache(ctx, "preview/ocr").absolutePath)

    private fun requireSource(file: File) {
        if (!file.isFile) {
            PreviewLog.warn { "source.missing" }
            error(Strings.t("preview_source_missing"))
        }
    }

    private fun isPdf(file: File) = file.extension.equals("pdf", ignoreCase = true)
    private fun isImage(file: File) = Modes.ext(file.name) in Modes.images
    private fun isBilingual(item: ConversionItem) = item.mode == Mode.BILINGUAL_PDF || item.mode == Mode.BILINGUAL_TXT

    /** One request. Stopping it cancels the native call in progress and any extraction it started. */
    private inner class Run {
        val ticket = ConversionSession.Ticket()
        val id get() = ticket.id.take(8)
        private var job: String? = null
        private var stopped = false

        @Synchronized fun stop() {
            stopped = true
            PreviewLog.debug { "req=$id cancel job=${job?.take(8) ?: "none"}" }
            job?.let(native::cancel)
            ticket.stop()
        }

        fun <T> call(block: (String) -> T): T {
            val id = synchronized(this) {
                if (stopped) throw CancellationException("preview replaced")
                UUID.randomUUID().toString().also { job = it }
            }
            try { return block(id) } finally { synchronized(this) { job = null } }
        }
    }
}
