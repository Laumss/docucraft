package me.laumss.docucraft.grid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.floor
import kotlin.math.roundToInt
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.HcDevice
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.print.SupernoteTextMarks
import me.laumss.docucraft.settings.AppSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Process-wide thumbnail cache and decode queue. [warm] preloads the current screen and its
 * neighbors. [ensureScreen] swaps in complete screens and discards stale scrub requests. Decode at
 * full size even during scrubbing because A2 darkens blurred edges. Two workers prioritize visible
 * pages over neighbors and background work. Calls and callbacks run on the main thread.
 */
object PageGridCache {
    private const val TAG = "PageGridCache"
    private const val MAX_ROWS = 8

    /** Grid dimensions. Set [rows] to zero to choose the row count from the thumbnail size via [autoRows]. */
    data class Layout(val columns: Int, val rows: Int)

    /** Default 3×3 layout except on A6 devices. */
    val NINE = Layout(3, 3)

    /** Default 2×2 layout on A6 devices. */
    val FOUR = Layout(2, 2)

    /** Lock portrait documents to four columns and two rows in landscape. Pinch zoom is disabled. */
    val LANDSCAPE_4X2 = Layout(4, 2)

    /**
     * Layouts run from most to fewest columns. Pinch to move earlier and spread to move later. A6
     * devices omit the four-column layout.
     */
    private val LAYOUTS = listOf(Layout(4, 0), NINE, FOUR)
    private val LAYOUTS_A6 = listOf(NINE, FOUR)

    @Volatile private var a6Series: Boolean? = null

    private fun isA6Series(ctx: Context): Boolean = a6Series ?: HcDevice.profile(ctx).let { profile ->
        profile.a6Series.also {
            a6Series = it
            AppLog.i(TAG, "layouts device=${profile.type} a6=$it")
        }
    }

    /** Available layouts in descending column count. */
    fun layouts(ctx: Context): List<Layout> = if (isA6Series(ctx)) LAYOUTS_A6 else LAYOUTS

    /** Use the initial layout for preloading too. A6 devices start at 2×2, others at 3×3. */
    fun defaultLayout(ctx: Context): Layout = if (isA6Series(ctx)) FOUR else NINE

    /** Lock portrait documents to a 4×2 grid in landscape and disable pinch zoom. */
    fun isFixedLandscapeGrid(width: Int, height: Int, doc: Doc): Boolean =
        width > height && doc.aspect > 0f && doc.aspect <= 1.0f

    /** Use [LANDSCAPE_4X2] for portrait documents in landscape. Otherwise honor [requested]. */
    fun layoutFor(ctx: Context, width: Int, height: Int, doc: Doc, requested: Layout = defaultLayout(ctx)): Layout =
        if (isFixedLandscapeGrid(width, height, doc)) LANDSCAPE_4X2 else requested

    const val PRIORITY_SCREEN = 0
    const val PRIORITY_NEIGHBOR = 1
    const val PRIORITY_WARM = 2

    private const val PREFS = AppSettings.NAME
    private const val CROP_FILE = "grid_crop.json"
    private const val HISTORY_MAX = 5

    /**
     * [source] provides page count, aspect ratio and thumbnails. [stamp] tracks file size and
     * modification time. Include the sidecar [markStamp] in keys for pages with ink or shapes
     * ([markPages]) or highlights and underlines ([textMarkPages]) so edits invalidate their
     * composites.
     */
    class Doc(
        val path: String,
        val stamp: String,
        val source: PageSource,
        val markStamp: String = "",
        val markPages: Set<Int> = emptySet(),
        val textMarkPages: Set<Int> = emptySet(),
    ) {
        val id: String get() = source.id
        val pageCount: Int get() = source.pageCount
        val aspect: Float get() = source.aspect
        val outline: List<PageImages.Chapter> get() = source.outline
        val reversed: Boolean get() = source.reversed

        /**
         * Map a zero-based display index to a physical index. In reverse order the first page maps
         * to the last physical page.
         */
        fun physicalPage(displayPage: Int): Int =
            if (reversed && pageCount > 0) (pageCount - 1 - displayPage).coerceIn(0, pageCount - 1) else displayPage

        /** Map a zero-based physical index to a zero-based display index. */
        fun displayPage(physicalPage: Int): Int = physicalPage(physicalPage)

        fun withMarks(stamp: String, pages: Set<Int>, textPages: Set<Int>) =
            Doc(path, this.stamp, source, stamp, pages, textPages)

        fun annotated(page: Int) = page in markPages || page in textMarkPages

        fun screenCount(per: Int): Int = ((pageCount + per - 1) / per).coerceAtLeast(1)
        fun screenOf(page0: Int, per: Int): Int = page0.coerceIn(0, (pageCount - 1).coerceAtLeast(0)) / per
        fun pagesOf(screen: Int, per: Int): IntRange =
            if (screen < 0 || screen * per >= pageCount) IntRange.EMPTY
            else screen * per until minOf((screen + 1) * per, pageCount)
    }

    /** The grid accepts PDFs with saved page images, CBZ and ZIP archives. */
    fun supports(path: String): Boolean = isPdf(path) || isArchive(path)

    private fun extOf(path: String) = File(path).name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
    private fun isPdf(path: String) = extOf(path) == "pdf"
    private fun isArchive(path: String) = extOf(path) == "cbz" || extOf(path) == "zip"

    /**
     * Divide the panel evenly, assigning spare pixels to the last row and column. Fit thumbnails to
     * cell height minus the grid line, scaling down to width if needed.
     */
    data class Spec(
        val layout: Layout,
        val columns: Int,
        val rows: Int,
        val innerW: Int,
        val innerH: Int,
        val baseW: Int,
        val baseH: Int,
        val boxW: Int,
        val boxH: Int,
        val lineWidth: Int,
    ) {
        val perScreen: Int get() = columns * rows
        fun colWidth(c: Int) = baseW + if (c == columns - 1) innerW % columns else 0
        fun rowHeight(r: Int) = baseH + if (r == rows - 1) innerH % rows else 0
    }

    /**
     * [PrintLayoutModule] registers the host interface. Callbacks can run on any thread. Without it,
     * skip annotation overlays and CBZ page count checks.
     */
    interface Host {
        val cacheDir: File
        fun markPages(path: String, done: (Set<Int>?) -> Unit)
        fun renderMark(markPath: String, page: Int, pngPath: String, width: Int, done: (Boolean) -> Unit)

        /**
         * Render the current PDF page with selection highlights and underlines via
         * generateCurrentDocImage (type 1).
         */
        fun renderPage(path: String, page: Int, pngPath: String, width: Int, height: Int, done: (Boolean) -> Unit)

        /** Ask getCurrentTotalPages for [path]. Return null for another document or a rejected request. */
        fun totalPages(path: String, done: (Int?) -> Unit)
    }

    @Volatile var host: Host? = null
    private const val MARK_DIR = "page-grid-marks"
    private const val MARK_DIR_LIMIT = 24L shl 20
    private const val HOST_TIMEOUT_MS = 8_000L

    // Serialize host renders because generateCurrentDocImage has no path argument and its
    // concurrency behavior is unspecified.
    private val hostRenderLock = Any()

    private val main = Handler(Looper.getMainLooper())
    private val order = AtomicLong()

    private class Task(val priority: Int, val block: () -> Unit) : Runnable, Comparable<Task> {
        val seq = order.incrementAndGet()
        override fun run() = block()
        override fun compareTo(other: Task): Int =
            if (priority != other.priority) priority.compareTo(other.priority) else seq.compareTo(other.seq)
    }

    // Workers created on first submission may inherit a different plugin ID. Restore DocuCraft's ID
    // before reading images.
    private val executor = ThreadPoolExecutor(
        2, 2, 30, TimeUnit.SECONDS, PriorityBlockingQueue<Runnable>(),
    ) { r -> Thread({ PluginIdentity.claim(); r.run() }, "hc-page-grid").apply { isDaemon = true } }

    private val lock = Any()
    private val docs = HashMap<String, Doc>()            // Reuse a completed conversion only while its stamp matches.
    private val docWaiters = HashMap<String, MutableList<(Doc?) -> Unit>>()
    private val docPriority = HashMap<String, Int>()
    private val crops = ConcurrentHashMap<String, FloatArray>()

    private val bitmaps = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 4).coerceAtMost(48L shl 20).toInt(),
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    // Screen requested during scrubbing. Written on the main thread and read by workers.
    @Volatile private var scrubWanted: Set<String> = emptySet()
    // Skip a scrub-only page once it leaves scrubWanted. Keep it if another request also needs it.
    private val cancellable: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val thumbWaiters = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val queuedPriority = HashMap<String, Int>()
    private val decoding: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val transientKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // Decode only the active document. Switching documents invalidates queued work.
    @Volatile private var activeId: String? = null

    /**
     * Run [block] on a worker for one-off decodes such as long-press zoom. Deliver the result on the
     * main thread.
     */
    fun <T> submit(priority: Int, block: () -> T?, done: (T?) -> Unit) {
        executor.execute(Task(priority) {
            val value = runCatching { block() }.onFailure { AppLog.w(TAG, "task: ${it.message}") }.getOrNull()
            main.post { done(value) }
        })
    }

    /**
     * Return null for PDFs without saved page images, unreadable archives or page counts that
     * disagree with the reader.
     */
    fun doc(path: String, priority: Int, callback: (Doc?) -> Unit) {
        docWaiters.getOrPut(path) { mutableListOf() }.add(callback)
        // Join pending work at equal or higher priority. Otherwise enqueue a higher-priority read
        // ahead of background preloading.
        val queued = docPriority[path]
        if (queued != null && queued <= priority) return
        docPriority[path] = priority
        executor.execute(Task(priority) {
            val doc = runCatching { loadDoc(path) }
                .onFailure { AppLog.w(TAG, "doc ${File(path).name}: ${it.message}") }
                .getOrNull()
            main.post {
                docPriority.remove(path)
                docWaiters.remove(path)?.forEach { it(doc) }
            }
        })
    }

    /**
     * Evict the document, thumbnails, annotation layers and negative lookup for deleted image set
     * [id].
     */
    fun forget(id: String) {
        synchronized(lock) {
            docs.entries.removeAll { it.value.id.equals(id, ignoreCase = true) }
        }
        if (activeId.equals(id, ignoreCase = true)) activeId = null
        bitmaps.snapshot().keys.filter { it.startsWith("$id#", ignoreCase = true) }.forEach { bitmaps.remove(it) }
        latestByBase.keys.removeAll { it.startsWith("$id#", ignoreCase = true) }
        host?.cacheDir?.let { File(it, MARK_DIR) }?.listFiles { f -> f.name.startsWith("${id}_", ignoreCase = true) }
            ?.forEach { it.delete() }
        AppLog.i(TAG, "forget $id")
    }

    /** Restrict subsequent decoding to [doc]. */
    fun focus(doc: Doc) {
        activeId = doc.id
    }

    fun spec(ctx: Context, innerW: Int, innerH: Int, doc: Doc, layout: Layout): Spec? {
        val columns = layout.columns
        if (innerW < columns * 4 || innerH < MAX_ROWS * 4) return null
        val line = HcScale.px(ctx, 2).coerceAtLeast(1)
        val minPad = HcScale.dp(ctx, 6)
        val baseW = innerW / columns
        val aspect = doc.aspect.takeIf { it > 0f } ?: 0.75f
        val maxW = (baseW - line - minPad * 2).coerceAtLeast(1)
        val rows = if (layout.rows > 0) layout.rows else autoRows(innerH, line, maxW / aspect)
        val baseH = innerH / rows
        var boxH = (baseH - line).coerceAtLeast(1)
        var boxW = (boxH * aspect).roundToInt()
        if (boxW > maxW) {
            boxW = maxW
            boxH = (boxW / aspect).roundToInt().coerceIn(1, (baseH - line).coerceAtLeast(1))
        }
        // Use an even width so both halves of a horizontally split page are equally wide.
        if (doc.source.leavesPerSheet == 2 && boxW > 1) boxW -= boxW % 2
        return Spec(layout, columns, rows, innerW, innerH, baseW, baseH, boxW, boxH, line)
    }

    /**
     * Compare the two integer row counts around the number of full-width thumbnails that fit. Choose
     * the greater total image area. Four columns on Manta normally give four rows.
     */
    private fun autoRows(innerH: Int, line: Int, fullH: Float): Int {
        val fewer = floor(innerH / (fullH + line)).toInt().coerceIn(1, MAX_ROWS)
        val more = (fewer + 1).coerceAtMost(MAX_ROWS)
        // At a fixed aspect ratio, thumbnail area per column scales with row count times height squared.
        fun area(rows: Int): Float {
            val h = minOf(innerH / rows - line.toFloat(), fullH)
            return rows * h * h
        }
        return if (area(more) >= area(fewer)) more else fewer
    }

    /** Preload using the measured grid area, falling back to screen dimensions until the panel first opens. */
    fun rememberViewport(ctx: Context, width: Int, height: Int) {
        val prefs = ctx.getSharedPreferences(PREFS, 0)
        if (prefs.getInt("w", 0) == width && prefs.getInt("h", 0) == height) return
        prefs.edit().putInt("w", width).putInt("h", height).apply()
    }

    private fun expectedViewport(ctx: Context): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        val prefs = ctx.getSharedPreferences(PREFS, 0)
        val w = prefs.getInt("w", 0)
        val h = prefs.getInt("h", 0)
        if (w > 0 && h > 0) {
            val dmLand = dm.widthPixels > dm.heightPixels
            return if ((w > h) == dmLand) w to h else h to w
        }
        return dm.widthPixels to dm.heightPixels
    }

    private fun baseKey(doc: Doc, page: Int, spec: Spec) = "${doc.id}#${doc.stamp}#$page@${spec.boxW}x${spec.boxH}"

    private fun key(doc: Doc, page: Int, spec: Spec): String {
        val base = baseKey(doc, page, spec)
        return if (doc.annotated(page)) "$base|m${doc.markStamp}" else base
    }

    // Keep the last cached key per cell so an older image can stand in while updated annotations render.
    private val latestByBase = ConcurrentHashMap<String, String>()

    private fun stale(doc: Doc, page: Int, spec: Spec): Bitmap? {
        val latest = latestByBase[baseKey(doc, page, spec)] ?: return null
        return if (latest != key(doc, page, spec)) bitmaps.get(latest) else null
    }

    fun cached(doc: Doc, page: Int, spec: Spec): Bitmap? = bitmaps.get(key(doc, page, spec))

    /**
     * Return a cached thumbnail synchronously. Coalesce pending reads and prioritize urgent
     * requests. Drop stale [scrub] work only when no other caller needs it.
     */
    fun thumb(doc: Doc, page: Int, spec: Spec, priority: Int, scrub: Boolean = false, callback: (Bitmap?) -> Unit) {
        val k = key(doc, page, spec)
        bitmaps.get(k)?.let { callback(it); return }
        val waiters = thumbWaiters.getOrPut(k) { mutableListOf() }
        val first = waiters.isEmpty()
        waiters.add(callback)
        if (!scrub) cancellable.remove(k) else if (first) cancellable.add(k)
        val queued = queuedPriority[k]
        if (queued != null && queued <= priority) return
        queuedPriority[k] = priority
        val id = doc.id
        executor.execute(Task(priority) {
            var bmp: Bitmap? = bitmaps.get(k)
            var deliver = true
            val skipped = bmp == null && k in cancellable && k !in scrubWanted
            if (bmp == null && activeId == id && !skipped) {
                if (decoding.add(k)) {
                    try {
                        val decoded = runCatching { decodeWithMarks(doc, page, spec) }
                            .onFailure { AppLog.w(TAG, "thumb p${page + 1}: ${it.message}") }
                            .getOrNull()
                        bmp = decoded?.first
                        // Deliver the image even if the host rejects or times out rendering
                        // annotations. Leave it uncached so the next request retries.
                        if (decoded != null && !decoded.second) transientKeys.add(k)
                    } finally {
                        decoding.remove(k)
                    }
                } else {
                    deliver = false  // The worker already decoding this page will deliver it.
                }
            }
            if (deliver) {
                val result = bmp
                main.post {
                    if (result != null && !transientKeys.remove(k)) {
                        bitmaps.put(k, result)
                        latestByBase[baseKey(doc, page, spec)] = k
                    }
                    queuedPriority.remove(k)
                    val waiting = thumbWaiters.remove(k)
                    val onlyScrub = cancellable.remove(k)
                    when {
                        !skipped -> waiting?.forEach { it(result) }
                        // If demand returned after cancellation, requeue the page instead of returning null.
                        !onlyScrub || k in scrubWanted ->
                            waiting?.forEach { thumb(doc, page, spec, priority, onlyScrub, it) }
                        else -> waiting?.forEach { it(null) }
                    }
                }
            }
        })
    }

    /**
     * Call [done] once all pages are ready, using null for unreadable pages. Cached screens complete
     * synchronously. A new [scrub] request supersedes earlier scrub-only work.
     */
    fun ensureScreen(
        doc: Doc,
        spec: Spec,
        screen: Int,
        priority: Int,
        scrub: Boolean = false,
        onFresh: ((Int, Bitmap?) -> Unit)? = null,
        done: ((Map<Int, Bitmap?>) -> Unit)? = null,
    ) {
        val pages = doc.pagesOf(screen, spec.perScreen)
        if (scrub) scrubWanted = pages.map { key(doc, doc.physicalPage(it), spec) }.toSet()
        if (pages.isEmpty()) {
            done?.invoke(emptyMap())
            return
        }
        val got = HashMap<Int, Bitmap?>()
        var left = pages.count()
        var finished = false
        fun arrived() {
            left--
            if (left == 0) {
                finished = true
                done?.invoke(got)
            }
        }
        for (displayPage in pages) {
            val physicalPage = doc.physicalPage(displayPage)
            // With [onFresh], use stale thumbnails to complete the screen immediately and deliver
            // updated composites individually.
            val old = if (onFresh != null && cached(doc, physicalPage, spec) == null) stale(doc, physicalPage, spec) else null
            if (old != null) {
                got[displayPage] = old
                thumb(doc, physicalPage, spec, priority, scrub) { bmp ->
                    if (bmp == null) return@thumb
                    if (finished) onFresh?.invoke(displayPage, bmp) else got[displayPage] = bmp
                }
                arrived()
                continue
            }
            thumb(doc, physicalPage, spec, priority, scrub) { bmp ->
                got[displayPage] = bmp
                arrived()
            }
        }
    }

    /** Scrubbing stopped. Cancel all remaining scrub-only requests. */
    fun dropScrubRequests() {
        scrubWanted = emptySet()
    }

    /** Store up to [HISTORY_MAX] zero-based jump origins per document, newest first. */
    fun history(ctx: Context, doc: Doc): List<Int> {
        val raw = ctx.getSharedPreferences(PREFS, 0).getString("history_${doc.id}", null) ?: return emptyList()
        return raw.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 0 until doc.pageCount }
    }

    /** Record a grid jump from [from] to [to]. */
    fun rememberJump(ctx: Context, doc: Doc, from: Int?, to: Int) {
        if (from == null || from == to) return
        val list = (listOf(from) + history(ctx, doc).filter { it != from && it != to }).take(HISTORY_MAX)
        ctx.getSharedPreferences(PREFS, 0).edit().putString("history_${doc.id}", list.joinToString(",")).apply()
    }

    /**
     * Preload the screen containing [page0] before its neighbors. Use the initial layout or
     * [LANDSCAPE_4X2] for portrait documents in landscape.
     */
    fun warm(ctx: Context, doc: Doc, page0: Int) {
        val (w, h) = expectedViewport(ctx)
        val spec = spec(ctx, w, h, doc, layoutFor(ctx, w, h, doc)) ?: return
        focus(doc)
        val screen = doc.screenOf(doc.displayPage(page0), spec.perScreen)
        ensureScreen(doc, spec, screen, PRIORITY_NEIGHBOR)
        ensureScreen(doc, spec, screen + 1, PRIORITY_WARM)
        ensureScreen(doc, spec, screen - 1, PRIORITY_WARM)
    }

    // Worker thread

    /**
     * Read saved page images for PDFs and archive entries for CBZ and ZIP, including converted
     * comics.
     */
    private fun loadDoc(path: String): Doc? {
        val file = File(path)
        if (!file.isFile || !supports(path)) return null
        val stamp = "${file.lastModified()}|${file.length()}"
        val cached = synchronized(lock) {
            // Look up the image directory again if it was deleted in settings.
            docs[path]?.takeIf { d ->
                d.stamp == stamp && (d.source as? ImagesSource)?.folder?.dir?.isDirectory != false
            }
        }
        if (cached != null) {
            // Never hold the cache monitor during a host IPC.
            val archive = cached.source as? ArchiveSource
            if (archive != null && !archive.matchesReader(readerTotal(file))) return null
            return withCurrentMarks(cached)
        }
        val source: PageSource? = if (isPdf(path)) {
            PageImages.find(file)?.takeIf { it.pageCount > 0 }?.let { folder ->
                // Fit variable-size pages individually without applying a shared crop.
                val crop = if (folder.leafSizesVary || folder.spreadGap != 0) null else cropFor(folder)
                ImagesSource(folder, crop, sheetAspect(folder, crop))
            }
        } else {
            archiveSource(file, stamp)
        }
        if (source == null) {
            return null
        }
        val doc = withCurrentMarks(Doc(path, stamp, source))
        // Page counts may change during conversion. Skip caching until it completes.
        if (source.complete) synchronized(lock) { docs[path] = doc }
        return doc
    }

    /**
     * Follow the reader's archive order. Reject page count mismatches to prevent wrong jumps. Use
     * the archive count if the reader supplies none.
     */
    private fun readerTotal(file: File): Int? =
        host?.let { h -> waitHost<Int> { done -> h.totalPages(file.absolutePath, done) } }

    private fun archiveSource(file: File, stamp: String): ArchiveSource? {
        val archive = runCatching { ArchiveSource.open(file, stamp) }
            .onFailure { AppLog.w(TAG, "open ${file.name}: ${it.message}") }
            .getOrNull()
        if (archive == null) {
            AppLog.i(TAG, "${file.name}: no pages in archive")
            return null
        }
        val total = readerTotal(file)
        if (!archive.matchesReader(total)) {
            AppLog.w(TAG, "${file.name}: archive has ${archive.pageCount} pages, reader $total")
            return null
        }
        AppLog.i(TAG, "${file.name}: archive pages=${archive.pageCount} reader=$total " +
            "aspect=${"%.3f".format(java.util.Locale.US, archive.aspect)}")
        return archive
    }

    /**
     * Render one PDF page at a time into [png]. Return true on success, false on rejection or error,
     * and null after [HOST_TIMEOUT_MS].
     */
    private fun renderReaderPage(path: String, page: Int, png: File, width: Int, height: Int): Boolean? {
        val h = host ?: return false
        synchronized(hostRenderLock) {
            val started = android.os.SystemClock.elapsedRealtime()
            val result = waitHost<Boolean> { done ->
                h.renderPage(path, page, png.absolutePath, width, height) { done(it) }
            }
            AppLog.i(TAG, "text-mark page ${File(path).name} p${page + 1} ${width}x$height " +
                "${if (result == null) "timeout" else "ok=$result"} ${android.os.SystemClock.elapsedRealtime() - started}ms")
            return result
        }
    }

    // Annotation layer

    private fun markStampOf(path: String): String {
        val mark = File("$path.mark")
        return if (mark.isFile) "${mark.lastModified()}-${mark.length()}" else ""
    }

    /**
     * When the .mark file changes, refresh the annotated page list. Keep the old document and retry
     * if the host fails to respond. Background preloading checks every three seconds.
     */
    private fun withCurrentMarks(doc: Doc): Doc {
        val stamp = markStampOf(doc.path)
        if (stamp == doc.markStamp) return doc
        val pages = if (stamp.isEmpty()) emptySet() else waitHost<Set<Int>> { done ->
            host?.markPages(doc.path, done) ?: done(null)
        } ?: return doc
        // Read highlights and underlines from .mark because the host omits them from its page list.
        // CBZ has no selectable text.
        val textPages = if (stamp.isEmpty() || doc.source is ArchiveSource) emptySet() else runCatching {
            SupernoteTextMarks.read(File("${doc.path}.mark")).marks.map { it.page }.toSet()
        }.onFailure { AppLog.w(TAG, "text marks ${File(doc.path).name}: ${it.message}") }.getOrDefault(emptySet())
        val updated = doc.withMarks(stamp, pages, textPages)
        AppLog.i(TAG, "marks ${File(doc.path).name} stamp=$stamp pages=${pages.sorted().map { it + 1 }} " +
            "text=${textPages.sorted().map { it + 1 }}")
        if (doc.source.complete) synchronized(lock) {
            if (docs[doc.path]?.stamp == doc.stamp) docs[doc.path] = updated
        }
        return updated
    }

    /** Wait up to [HOST_TIMEOUT_MS] for the host callback on a worker. */
    private fun <T> waitHost(call: ((T?) -> Unit) -> Unit): T? {
        val latch = java.util.concurrent.CountDownLatch(1)
        var value: T? = null
        call { v ->
            value = v
            latch.countDown()
        }
        return if (latch.await(HOST_TIMEOUT_MS, TimeUnit.MILLISECONDS)) value else null
    }

    /**
     * For PDFs, use host-rendered pages for highlights and underlines, then overlay ink and shapes.
     * See [decodeFitted] for CBZ. A false second value means the host layer was unavailable and the
     * result must stay uncached.
     */
    private fun decodeWithMarks(doc: Doc, page: Int, spec: Spec): Pair<Bitmap?, Boolean> {
        val source = doc.source
        if (source !is ImagesSource || source.folder.leafSizesVary) return decodeFitted(doc, page, spec)
        if (!doc.annotated(page)) return PageImages.decodeSheet(source.folder, page, source.crop, spec.boxW, spec.boxH) to true
        var complete = true
        val renderW = fullRenderWidth(source, spec)
        var out: Bitmap? = null
        if (page in doc.textMarkPages) {
            val full = hostPage(doc, source, page, renderW)
            if (full != null) {
                out = Bitmap.createBitmap(spec.boxW, spec.boxH, Bitmap.Config.RGB_565).also {
                    val canvas = Canvas(it)
                    canvas.drawColor(Color.WHITE)
                    drawCropped(canvas, full, source, spec, Paint(Paint.FILTER_BITMAP_FLAG))
                }
                full.recycle()
            } else {
                complete = false
            }
        }
        if (out == null) {
            val base = PageImages.decodeSheet(source.folder, page, source.crop, spec.boxW, spec.boxH) ?: return null to true
            out = if (base.isMutable) base else base.copy(Bitmap.Config.RGB_565, true).also { base.recycle() }
        }
        val result = out ?: return null to true
        if (page in doc.markPages) {
            val layer = markLayer(doc, page, renderW)
            if (layer != null) {
                // Multiply the white-backed annotation layer over the page so white pixels leave the page unchanged.
                drawCropped(Canvas(result), layer, source, spec, multiplyPaint())
                layer.recycle()
            } else {
                complete = false
            }
        }
        return result to complete
    }

    /**
     * Fit each CBZ or variable-size PDF page into [Thumb.content]. Align ink and shape overlays to
     * the fitted page.
     */
    private fun decodeFitted(doc: Doc, page: Int, spec: Spec): Pair<Bitmap?, Boolean> {
        val thumb = doc.source.decode(page, spec.boxW, spec.boxH) ?: return null to true
        val content = thumb.content
        if (page !in doc.markPages || content == null) return thumb.bitmap to true
        val layer = markLayer(doc, page, content.width().coerceIn(64, 2400)) ?: return thumb.bitmap to false
        val out = if (thumb.bitmap.isMutable) thumb.bitmap
            else thumb.bitmap.copy(Bitmap.Config.RGB_565, true).also { thumb.bitmap.recycle() }
        Canvas(out).drawBitmap(layer, null, content, multiplyPaint())
        layer.recycle()
        return out to true
    }

    private fun multiplyPaint() =
        Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY) }

    /**
     * Render wide enough for the cropped area to fill a cell. Horizontal splits place two images
     * side by side.
     */
    private fun fullRenderWidth(source: ImagesSource, spec: Spec): Int {
        val n = source.leavesPerSheet.coerceAtLeast(1)
        val c = source.crop ?: RectF(0f, 0f, 1f, 1f)
        return kotlin.math.ceil(spec.boxW / n * n / (c.right - c.left).coerceAtLeast(0.05f)).toInt().coerceIn(64, 2400)
    }

    /**
     * Draw [full] onto the cell-sized [canvas] using the crop and leaf positions from
     * [PageImages.decodeSheet].
     */
    private fun drawCropped(canvas: Canvas, full: Bitmap, source: ImagesSource, spec: Spec, paint: Paint) {
        val n = source.leavesPerSheet.coerceAtLeast(1)
        val c = source.crop ?: RectF(0f, 0f, 1f, 1f)
        val partW = spec.boxW / n
        val ow = full.width.toFloat()
        val oh = full.height.toFloat()
        for (i in 0 until n) {
            val src = Rect(
                ((i + c.left) / n * ow).toInt(), (c.top * oh).toInt(),
                kotlin.math.ceil((i + c.right) / n * ow).toInt(), kotlin.math.ceil(c.bottom * oh).toInt(),
            )
            val dst = Rect(i * partW, 0, if (i == n - 1) spec.boxW else (i + 1) * partW, spec.boxH)
            canvas.drawBitmap(full, src, dst, paint)
        }
    }

    /**
     * Cache the host-rendered page with highlights and underlines at [width], preserving aspect
     * ratio. The reader can render only the currently open PDF.
     */
    private fun hostPage(doc: Doc, source: ImagesSource, page: Int, width: Int): Bitmap? {
        val h = host ?: return null
        val leaf = source.folder.leaves(page).firstOrNull { it.isFile } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(leaf.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sheetW = (bounds.outWidth * source.folder.sheetFactor + .5f).toInt()
        val height = (width.toLong() * bounds.outHeight / sheetW).toInt().coerceAtLeast(1)
        val dir = File(h.cacheDir, MARK_DIR).apply { mkdirs() }
        val prefix = "${doc.id}_t${page}_"
        val file = File(dir, "$prefix${doc.stamp.hashCode()}_${doc.markStamp}_$width.png")
        if (file.length() <= 0L) {
            if (!loadLayer(file) { temp -> renderReaderPage(doc.path, page, temp, width, height) == true }) return null
        }
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }

    /**
     * Cache the white-backed annotation layer by document, page, mark timestamp and width. Remove
     * stale versions and ask the host to render on a miss.
     */
    private fun markLayer(doc: Doc, page: Int, width: Int): Bitmap? {
        val h = host ?: return null
        val dir = File(h.cacheDir, MARK_DIR).apply { mkdirs() }
        val prefix = "${doc.id}_p${page}_"
        val file = File(dir, "$prefix${doc.stamp.hashCode()}_${doc.markStamp}_$width.png")
        if (file.length() <= 0L) {
            val started = android.os.SystemClock.elapsedRealtime()
            val ok = loadLayer(file) { temp ->
                waitHost<Boolean> { done ->
                    h.renderMark("${doc.path}.mark", page, temp.absolutePath, width) { done(it) }
                } == true
            }
            AppLog.i(TAG, "mark layer p${page + 1} w=$width ok=$ok ${android.os.SystemClock.elapsedRealtime() - started}ms")
            if (!ok) return null
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        val flat = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.RGB_565)
        Canvas(flat).apply {
            drawColor(Color.WHITE)
            drawBitmap(raw, 0f, 0f, null)
        }
        raw.recycle()
        return flat
    }

    /** A timed-out host render must never publish a partial or stale cache entry. */
    private fun loadLayer(file: File, render: (File) -> Boolean): Boolean {
        val dir = requireNotNull(file.parentFile)
        val temp = File(dir, ".render-" + java.util.UUID.randomUUID() + ".png")
        try {
            if (!render(temp) || temp.length() == 0L) return false
            if (!temp.renameTo(file)) return false
            trimDir(dir, MARK_DIR_LIMIT)
            return true
        } finally {
            temp.delete()
        }
    }

    /** Check memory, then [CROP_FILE], then sample pages. Persist the result when possible. */
    private fun cropFor(f: PageImages.Folder): RectF? {
        val key = "${f.id}|${f.status}"
        crops[key]?.let { return toRect(it) }
        val file = File(f.dir, CROP_FILE)
        if (f.complete && file.isFile) {
            val saved = runCatching {
                val arr = JSONObject(file.readText()).getJSONArray("crop")
                FloatArray(arr.length()) { arr.getDouble(it).toFloat() }
            }.getOrNull()
            if (saved != null && (saved.isEmpty() || saved.size == 4)) {
                crops[key] = saved
                return toRect(saved)
            }
        }
        val crop = PageImages.contentCrop(f)
        val box = crop?.let { floatArrayOf(it.left, it.top, it.right, it.bottom) } ?: FloatArray(0)
        crops[key] = box
        if (f.complete) {
            runCatching {
                val json = JSONObject().put("crop", JSONArray().apply { box.forEach { put(it.toDouble()) } })
                val tmp = File(f.dir, "$CROP_FILE.tmp")
                tmp.writeText(json.toString())
                if (!tmp.renameTo(file)) tmp.delete()
            }.onFailure { AppLog.i(TAG, "save $CROP_FILE: ${it.message}") }
        }
        return crop
    }

    private fun toRect(box: FloatArray): RectF? = if (box.size == 4) RectF(box[0], box[1], box[2], box[3]) else null

    /** Derive the thumbnail aspect ratio from the manifest image dimensions and crop. */
    private fun sheetAspect(f: PageImages.Folder, crop: RectF?): Float {
        val w = f.leafWidth
        val h = f.leafHeight
        if (w <= 0 || h <= 0) return 0.75f * f.sheetFactor
        val c = crop ?: RectF(0f, 0f, 1f, 1f)
        return (c.width() * w * f.sheetFactor) / (c.height() * h)
    }
}
