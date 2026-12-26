package me.laumss.docucraft.ui.picker

import android.content.Context
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.os.FileObserver
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.ArrayDeque
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.HcDevice
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.convert.systemFontPaths
import me.laumss.docucraft.ui.widgets.HcInkScrollView
import me.laumss.docucraft.ui.widgets.HcPanelBar
import me.laumss.docucraft.ui.widgets.HcWidgets

/** Full-screen file picker with custom breadcrumbs and grid. */
class HcFilePickerDialog(
    private val ctx: Context,
    private val parent: FrameLayout,
) {
    companion object {
        const val ROOT = "/storage/emulated/0"
        private const val LIMIT_HINT_MS = 2500L
        /** Supernote top-level folders shown as cards on the home page. */
        val HOME_FOLDERS = listOf("Document", "Export", "MyStyle", "Note", "SCREENSHOT", "INBOX")

        fun pathForChip(key: String): String = when (key) {
            "Export" -> "$ROOT/EXPORT"
            else -> "$ROOT/$key"
        }

        fun chipForPath(path: String): String? =
            HOME_FOLDERS.firstOrNull { pathForChip(it) == path }

        /** Bound thumbnail decoding concurrency instead of starting a thread per card. */
        private val thumbnailExecutor = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
            Thread(r, "HcPickerThumb").apply { isDaemon = true }
        }

        /** Serialize note cover requests because the host renders a full page for each. */
        private val noteCoverExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "HcPickerNote").apply { isDaemon = true }
        }

        /** Build offscreen rows in small batches, yielding between batches. */
        private const val LATER_ROWS_PER_BATCH = 4

        // Process-wide directory listing cache

        private class CachedListing(val items: List<Item>, val directories: Set<String>,
                                    val scannedAt: Long = SystemClock.elapsedRealtime())

        private val listingCache = object : LinkedHashMap<String, CachedListing>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedListing>?) = size > 8
        }
        private val inflight = HashMap<String, MutableList<(CachedListing) -> Unit>>()

        private fun cacheKey(path: String, filter: ListingFilter) =
            "$path|${filter.allowedTypes.sorted()}|${filter.imageTypes.sorted()}"

        private fun cachedListing(key: String): CachedListing? = synchronized(listingCache) { listingCache[key] }

        // Share one background scan across prewarming, navigation and live updates.
        private fun scan(path: String, filter: ListingFilter, done: ((CachedListing) -> Unit)?) {
            val key = cacheKey(path, filter)
            synchronized(inflight) {
                inflight[key]?.let { waiters ->
                    if (done != null) waiters += done
                    return
                }
                inflight[key] = ArrayList<(CachedListing) -> Unit>().also { if (done != null) it += done }
            }
            Thread({
                PluginIdentity.claim()
                val started = SystemClock.elapsedRealtime()
                val directories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
                if (File(path).isDirectory) directories.add(path)
                val items = try {
                    if (path == ROOT) homeFolders() + collectHomeFiles(filter, directories)
                    else loadTraditional(path, filter).also { list ->
                        list.filter { it.isDir }.forEach { directories.add(it.path) }
                    }
                } catch (error: Exception) {
                    AppLog.w("HcFilePicker", "Directory unavailable", error)
                    emptyList()
                }
                val result = CachedListing(items, directories)
                synchronized(listingCache) { listingCache[key] = result }
                AppLog.i("HcFilePicker", "scan $path items=${items.size} ms=${SystemClock.elapsedRealtime() - started}")
                val waiters = synchronized(inflight) { inflight.remove(key) }.orEmpty()
                waiters.forEach { it(result) }
            }, "HcPickerDirectory").apply { isDaemon = true }.start()
        }

        /** Preload the initial listing in the background with the same extension filter as [show]. */
        fun prewarm(imageExtensions: Set<String>, docExtensions: Set<String>) {
            val images = imageExtensions.map { it.lowercase() }.toSet()
            val types = images + docExtensions.map { it.lowercase() }
            val filter = ListingFilter(images, PickerFormats.scanTypes(types, true, emptySet()))
            // Avoid rescanning on every foreground transition.
            val cached = cachedListing(cacheKey(ROOT, filter))
            if (cached != null && SystemClock.elapsedRealtime() - cached.scannedAt < 30_000L) return
            scan(ROOT, filter, null)
        }

        /** Home folder cards need only a name, so skip listing their children. */
        private fun homeFolders(): List<Item> =
            HOME_FOLDERS.mapNotNull { key ->
                val folder = File(pathForChip(key))
                val isDir = try { folder.isDirectory } catch (_: SecurityException) { false }
                if (!isDir) return@mapNotNull null
                Item(
                    name = key,
                    path = folder.absolutePath,
                    isDir = true,
                    isImage = false,
                    size = 0L,
                    childCount = 0,
                )
            }

        /** Scan top-level folders concurrently for home screen files. */
        private fun collectHomeFiles(filter: ListingFilter, directories: MutableSet<String>): List<Item> {
            val roots = HOME_FOLDERS.map { File(pathForChip(it)) }.filter { it.isDirectory }
            val parts = arrayOfNulls<List<File>>(roots.size)
            val workers = roots.mapIndexed { index, root ->
                Thread({
                    PluginIdentity.claim()
                    val files = ArrayList<File>()
                    val pending = ArrayDeque<File>()
                    val visited = HashSet<String>()
                    pending.add(root)
                    while (pending.isNotEmpty()) {
                        val folder = pending.removeFirst()
                        val canonical = runCatching { folder.canonicalPath }.getOrNull() ?: continue
                        if (!canonical.startsWith("$ROOT/") || !visited.add(canonical)) continue
                        directories.add(folder.absolutePath)
                        visibleChildren(folder).forEach { child ->
                            if (child.isDirectory) {
                                pending.addLast(child)
                            } else if (matchesExtension(child.name, filter)) {
                                files.add(child)
                            }
                        }
                    }
                    parts[index] = files
                }, "HcPickerScan").apply { isDaemon = true; start() }
            }
            workers.forEach { it.join() }
            val seen = HashSet<String>()
            // Reuse the modification time recorded by fileItem when sorting.
            return parts.asSequence().filterNotNull().flatten()
                .filter { seen.add(it.absolutePath) }
                .map { fileItem(it, filter) }
                .sortedWith(
                    compareByDescending<Item> { it.modifiedAt }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )
                .toList()
        }

        private fun loadTraditional(path: String, filter: ListingFilter): List<Item> {
            val dir = File(path)
            val children = try {
                dir.listFiles() ?: emptyArray()
            } catch (_: SecurityException) {
                return emptyList()
            }
            return children.asSequence()
                .filter { !it.name.startsWith(".") }
                .mapNotNull { f ->
                    val isDir = try { f.isDirectory } catch (_: SecurityException) { false }
                    if (isDir) {
                        val kids = visibleChildren(f)
                        val previews = kids.asSequence()
                            .filter { it.isFile && HcPickerCells.isPreviewImage(it.name) }
                            .take(4)
                            .map { it.absolutePath }
                            .toList()
                        Item(
                            f.name, f.absolutePath, isDir = true, isImage = false, 0L, kids.size,
                            previews, try { f.lastModified() } catch (_: SecurityException) { 0L },
                        )
                    } else {
                        if (!matchesExtension(f.name, filter)) return@mapNotNull null
                        fileItem(f, filter)
                    }
                }
                .sortedWith(
                    compareByDescending<Item> { it.isDir }
                        .thenByDescending { it.modifiedAt }
                        .thenBy { it.name.lowercase() },
                )
                .toList()
        }

        private fun visibleChildren(directory: File): List<File> = try {
            directory.listFiles()?.filter { it.name.isNotBlank() && !it.name.startsWith('.') }.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        }

        private fun fileItem(file: File, filter: ListingFilter) = Item(
            name = file.name,
            path = file.absolutePath,
            isDir = false,
            isImage = extensionOf(file.name) in filter.imageTypes,
            size = try { file.length() } catch (_: SecurityException) { 0L },
            childCount = 0,
            modifiedAt = try { file.lastModified() } catch (_: SecurityException) { 0L },
        )

        private fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

        private fun matchesExtension(name: String, filter: ListingFilter) =
            PickerFormats.matches(name, filter.allowedTypes)
    }

    /** Keep card dimensions stable as additional rows arrive. */
    private class CellMetrics(val colW: Int, val coverW: Int, val coverH: Int, val gap: Int)

    private data class Item(
        val name: String,
        val path: String,
        val isDir: Boolean,
        val isImage: Boolean,
        val size: Long,
        val childCount: Int,
        val previewPaths: List<String> = emptyList(),
        val modifiedAt: Long = 0L,
    )

    /** Each background directory scan uses the filters from its own navigation. */
    private data class ListingFilter(
        val imageTypes: Set<String>,
        val allowedTypes: Set<String>,
    )

    private var overlay: View? = null
    private var breadcrumbHost: LinearLayout? = null
    private var chips: HcWidgets.FormatChips? = null
    private var topHost: FrameLayout? = null
    private var gridContainer: LinearLayout? = null
    private var gridScroll: HcInkScrollView? = null
    private var bottomTray: HcPanelBar.BottomTrayHandle? = null
    /** Briefly show a message above the tray when the selection limit is reached. */
    private var limitHint: TextView? = null
    private val hideLimitHint = Runnable { limitHint?.visibility = View.GONE }

    private var imageExtensions: Set<String> = emptySet()
    private var docExtensions: Set<String> = emptySet()
    private var filterExtensions: Set<String> = emptySet()
    private var filterChipKeys: List<String> = emptyList()
    private var allowImageMulti = false
    /** In multi-select mode, tapping a document toggles its selection in the tray. */
    private var allowDocMulti = false
    private var keepOpenAfterPick = false
    private var pickOnTap = false
    private var maxImages = 30
    private var emptyHint = ""
    private var onPicked: ((List<String>) -> Unit)? = null
    private var onCancel: (() -> Unit)? = null

    private var currentPath = ROOT
    private var items: List<Item> = emptyList()
    private lateinit var selection: PickerSelection
    private val fileCards = mutableMapOf<String, HcPickerCells.FileCardView>()
    private val selectedFilters = LinkedHashSet<String>()
    @Volatile private var generation = 0
    private var gridRevision = 0
    private var listingPending = false
    private var nestedSuspended = false
    /** Show folders immediately while files are still being listed. */
    private var homeFilesPending = false
    /** Register thumbnails during card construction and defer decoding until after drawing. */
    private class PendingThumb(val view: View, val task: Runnable)
    private val pendingThumbs = ArrayList<PendingThumb>()
    private var thumbFlushScheduled = false
    /** Keep folder and file rows together for screen-by-screen paging. */
    private val gridRows = ArrayList<View>()

    /** Retain the most recent unfiltered listing to change format filters in memory. */
    private class Listing(val path: String, val imageTypes: Set<String>, val allowedTypes: Set<String>,
                          val items: List<Item>)
    private var listing: Listing? = null

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val watches = mutableMapOf<String, FileObserver>()
    private var foreground = true
    private var navigation = 0
    private var scanning = false
    private val refreshFiles = Runnable {
        if (foreground && onPicked != null && !nestedSuspended) {
            if (scanning) scheduleRefresh() else readDirectory(resetScroll = false)
        }
    }

    private fun scheduleRefresh() {
        handler.removeCallbacks(refreshFiles)
        handler.postDelayed(refreshFiles, 650L)
    }

    fun onForegroundChanged(active: Boolean) {
        foreground = active
        if (!active) stopWatching()
        else if (onPicked != null) scheduleRefresh()
    }

    private fun stopWatching() {
        handler.removeCallbacks(refreshFiles)
        watches.values.forEach { it.stopWatching() }
        watches.clear()
    }

    @Suppress("DEPRECATION") // The plugin also supports Android 8.
    private fun watch(directories: Set<String>) {
        if (!foreground || nestedSuspended) return
        for (dir in watches.keys - directories) watches.remove(dir)?.stopWatching()
        val mask = FileObserver.CREATE or FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or
            FileObserver.MOVED_FROM or FileObserver.DELETE or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
        for (dir in directories) {
            if (dir in watches) continue
            val observer = object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (dir == ROOT && path != null && HOME_FOLDERS.none { pathForChip(it) == "$ROOT/$path" }) return
                    handler.post {
                        if (watches[dir] !== this) return@post
                        if (event and (DELETE_SELF or MOVE_SELF) != 0) watches.remove(dir)?.stopWatching()
                        scheduleRefresh()
                    }
                }
            }
            try {
                observer.startWatching()
                watches[dir] = observer
            } catch (error: Exception) {
                // The directory can disappear between listing and registration.
                AppLog.w("HcFilePicker", "Cannot watch directory", error)
            }
        }
    }

    private fun dp(v: Int) = HcScale.dp(ctx, v)

    val isShowing: Boolean get() = overlay?.visibility == View.VISIBLE

    fun suspendForNested() {
        stopWatching()
        nestedSuspended = true
        overlay?.visibility = View.INVISIBLE
    }

    fun resumeAfterNested() {
        scheduleRefresh()
        nestedSuspended = false
        if (listingPending) return
        overlay?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }
    }

    internal fun showFonts(current: String, select: (String) -> Unit) {
        val pinned = pinnedFonts(ctx, current, systemFontPaths(), thumbnailExecutor) { path ->
            dismiss(cancelled = false)
            select(path)
        }
        show(Strings.t("fonts"), docExtensions = PickerFormats.fonts, pickOnTap = true,
            emptyHint = Strings.t("pick_font_hint"), topContent = pinned) { paths ->
            paths.firstOrNull()?.let(select)
        }
    }

    fun show(
        title: String,
        imageExtensions: Set<String> = emptySet(),
        docExtensions: Set<String> = emptySet(),
        allowImageMulti: Boolean = false,
        allowDocMulti: Boolean = false,
        keepOpenAfterPick: Boolean = false,
        pickOnTap: Boolean = false,
        maxImages: Int = 30,
        existingDocuments: Set<String> = emptySet(),
        startDir: String = ROOT,
        emptyHint: String = Strings.t("pick_file_default"),
        topContent: View? = null,
        onCancel: (() -> Unit)? = null,
        onPicked: (List<String>) -> Unit,
    ) {
        // The same picker instance serves the regular file flows and the
        // Add-note/document flow. Rebuild its shell so the top tabs/actions
        // always match the active entry mode.
        if (overlay != null) destroy()
        nestedSuspended = false
        this.keepOpenAfterPick = keepOpenAfterPick
        this.pickOnTap = pickOnTap
        attach()
        overlay?.contentDescription = title
        this.imageExtensions = imageExtensions.map { it.lowercase() }.toSet()
        this.docExtensions = docExtensions.map { it.lowercase() }.toSet()
        this.filterExtensions = (this.imageExtensions + this.docExtensions).toSet()
        filterChipKeys = PickerFormats.keys(filterExtensions)
        this.allowImageMulti = allowImageMulti
        this.allowDocMulti = allowDocMulti
        this.maxImages = maxImages.coerceAtLeast(1)
        this.emptyHint = emptyHint
        setTopContent(topContent)
        this.onPicked = onPicked
        this.onCancel = onCancel

        selection = PickerSelection(allowImageMulti, allowDocMulti, this.maxImages, existingDocuments)
        selectedFilters.clear()
        chips?.setKeys(filterChipKeys)
        chips?.clearSelection()
        currentPath = runCatching { File(startDir).canonicalFile }.getOrNull()
            ?.takeIf { it.path.startsWith("$ROOT/") && it.isDirectory }?.path ?: ROOT
        refreshSelectionChrome()
        navigateTo(currentPath)
    }

    fun handleBack() {
        if (currentPath != ROOT) navigateUp() else dismiss()
    }

    fun dismiss(cancelled: Boolean = true) {
        navigation++
        stopWatching()

        generation++
        gridRevision++
        listing = null
        items = emptyList()
        gridRows.clear()
        listingPending = false
        homeFilesPending = false
        pendingThumbs.clear()
        nestedSuspended = false
        overlay?.visibility = View.INVISIBLE
        handler.removeCallbacks(hideLimitHint)
        limitHint?.visibility = View.GONE
        fileCards.clear()
        gridContainer?.removeAllViews()
        val cancel = onCancel
        onPicked = null
        onCancel = null
        if (cancelled) cancel?.invoke()
    }

    fun destroy() {
        dismiss(cancelled = false)
        overlay?.let { parent.removeView(it) }
        overlay = null
        breadcrumbHost = null
        chips = null
        topHost = null
        gridContainer = null
        gridScroll = null
        bottomTray = null
        limitHint = null
    }

    private fun attach() {
        if (overlay != null) return
        val page = FrameLayout(ctx).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
            visibility = View.INVISIBLE
            isClickable = true
        }

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }

        breadcrumbHost = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                HcScale.px(ctx, 86f),
            )
        }
        body.addView(breadcrumbHost)
        chips = HcWidgets.FormatChips(ctx, emptyList()) { formats ->
            selectedFilters.clear()
            selectedFilters.addAll(formats)
            applyFilterChange()
            refreshSelectionChrome()
        }
        body.addView(chips!!.createView())

        topHost = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        body.addView(topHost)

        // Page by screen using the controls on the right.
        val scroll = HcInkScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            pageItems = { gridRows }
            onScrolled = { scheduleThumbFlush() }
            addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                val w = right - left
                if (w > 0 && w != oldRight - oldLeft && isShowing) {
                    post {
                        val c = gridContainer ?: return@post
                        if (isShowing && c.width > 0 &&
                            (c.width != lastBuiltGridWidth || pickerColumns() != lastBuiltColumns)) {
                            rebuildGrid(resetScroll = false)
                        }
                    }
                }
            }
        }
        gridScroll = scroll
        gridContainer = scroll.content.apply {
            setPadding(dp(16), dp(10), maxOf(dp(16), HcInkScrollView.inkHubPx(ctx, HcInkScrollView.LANE)), dp(14))
        }
        body.addView(scroll)

        page.addView(body)
        bottomTray = HcPanelBar.buildBottomBackTray(ctx, { handleBack() }, { confirm() })
        val trayMargin = dp(40)
        page.addView(bottomTray!!.view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = trayMargin })
        // Match the tray's white background and three-unit black border.
        val hint = TextView(ctx).apply {
            textSize = HcScale.sp(ctx, 14f)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(HcScale.px(ctx, 3), Color.BLACK)
                cornerRadius = HcScale.px(ctx, 60).toFloat()
            }
            visibility = View.GONE
        }
        limitHint = hint
        page.addView(hint, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = trayMargin + dp(72) })
        // Let the tray float above a full-height grid and reserve space at the end of the content.
        bottomTray!!.view.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
            val content = scroll.content
            val want = v.height + trayMargin * 2
            if (content.paddingBottom != want) scroll.post {
                content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight, want)
            }
            (hint.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                val above = trayMargin + v.height + dp(12)
                if (lp.bottomMargin != above) scroll.post {
                    lp.bottomMargin = above
                    hint.layoutParams = lp
                }
            }
        }

        bottomTray?.setAction(Strings.t("select"), visible = false)

        overlay = page
        parent.addView(page)
    }

    /** Replace the optional source tabs/carousel shown above the file manager. */
    fun setTopContent(content: View?) {
        val host = topHost ?: return
        host.removeAllViews()
        content ?: return
        host.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
    }

    private fun navigateUp() {
        if (currentPath == ROOT) return
        val parentDir = File(currentPath).parent ?: ROOT
        navigateTo(if (parentDir.length < ROOT.length) ROOT else parentDir)
    }

    private fun listingFilter(path: String) = ListingFilter(
        imageExtensions, PickerFormats.scanTypes(filterExtensions, path == ROOT, selectedFilters),
    )

    private fun navigateTo(path: String) {
        navigation++
        generation++
        stopWatching()
        listingPending = true
        val fromPath = currentPath
        currentPath = path
        val filter = listingFilter(path)
        val cached = cachedListing(cacheKey(path, filter))
        val shellFirst = cached == null && path == ROOT && (!isShowing || fromPath != ROOT)
        homeFilesPending = shellFirst
        if (cached != null) {
            showListing(path, filter, cached.items, resetScroll = true)
            watch(cached.directories)
        } else if (shellFirst) {
            items = homeFolders()
            rebuildGrid(resetScroll = true)
        }
        readDirectory(resetScroll = cached == null && !shellFirst)
    }

    private fun readDirectory(resetScroll: Boolean) {
        val token = navigation
        val path = currentPath
        val filter = listingFilter(path)
        scanning = true
        scan(path, filter) { result ->
            handler.post {
                if (navigation != token) return@post
                scanning = false
                watch(result.directories)
                val previous = listing
                val needsLayout = listingPending || homeFilesPending || previous?.path != path
                homeFilesPending = false
                if (needsLayout || previous?.items != result.items) {
                    showListing(path, filter, result.items, resetScroll)
                }
            }
        }
    }

    private fun showListing(path: String, filter: ListingFilter, all: List<Item>, resetScroll: Boolean) {
        listing = Listing(path, filter.imageTypes, filter.allowedTypes, all)
        items = filteredItems(path, all)
        rebuildGrid(resetScroll)
    }

    /** Always show folders. Show all files until a format is selected. */
    private fun filteredItems(path: String, all: List<Item>): List<Item> {
        val keys = selectedFilters.toSet()
        val imageChosen = PickerFormats.hasImages(imageExtensions, keys)
        val hideImages = path == ROOT && !imageChosen && docExtensions.isNotEmpty()
        if (keys.isEmpty() && !hideImages) return all
        return all.filter { item ->
            item.isDir || ((!hideImages || !item.isImage) &&
                PickerFormats.matches(item.name, filterExtensions, keys))
        }
    }

    /** Refilter the current directory in memory if it has already been listed. */
    private fun applyFilterChange() {
        val cached = listing?.takeIf {
            it.path == currentPath && !listingPending && !homeFilesPending &&
                it.imageTypes == imageExtensions && it.allowedTypes == listingFilter(currentPath).allowedTypes
        }
        if (cached == null) {
            navigateTo(currentPath)
            return
        }
        val gen = ++generation
        pendingThumbs.clear()
        android.view.Choreographer.getInstance().postFrameCallback {
            handler.post {
                if (gen != generation) return@post
                items = filteredItems(cached.path, listing?.items ?: cached.items)

                rebuildGrid(resetScroll = true)
            }
        }
    }

    private fun refreshBreadcrumb() {
        val host = breadcrumbHost ?: return
        host.removeAllViews()
        host.addView(
            HcPickerCells.breadcrumb(ctx, ROOT, currentPath) { navigateTo(it) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
            HcScale.px(ctx, 86f),
            ),
        )
    }

    private var lastBuiltGridWidth = 0
    private var lastBuiltColumns = 0

    private fun pickerColumns(): Int {
        val landscape = if (parent.width > 0 && parent.height > 0) {
            parent.width > parent.height
        } else {
            ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        return if (landscape) 6 else HcDevice.profile(ctx).pickerGridColumns
    }

    private fun rebuildGrid(resetScroll: Boolean = false) {
        val container = gridContainer ?: return
        val gen = generation
        val revision = ++gridRevision
        pendingThumbs.clear()
        if (container.width <= 0) {
            container.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, left: Int, top: Int, right: Int, bottom: Int,
                                            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) {
                    if (right <= left) return
                    v.removeOnLayoutChangeListener(this)
                    handler.post {
                        if (gen == generation && revision == gridRevision) rebuildGrid(resetScroll)
                    }
                }
            })
            return
        }
        val columns = pickerColumns()
        lastBuiltGridWidth = container.width
        lastBuiltColumns = columns
        val nextCards = mutableMapOf<String, HcPickerCells.FileCardView>()
        val nextGrid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val atRoot = currentPath == ROOT
        val dirs = if (atRoot) items.filter { it.isDir } else emptyList()
        val gridItems = if (atRoot) items.filter { !it.isDir } else items
        val nextRows = ArrayList<View>()
        if (dirs.isNotEmpty()) nextGrid.addView(buildHomeFolderRow(dirs, columns, nextRows))
        var metrics: CellMetrics? = null
        var laterRows: List<List<Item>> = emptyList()
        var firstRows = 0
        when {
            gridItems.isNotEmpty() -> {
                val m = cellMetrics(container, columns)
                val rows = gridItems.chunked(columns)
                // Display the first screen immediately and defer subsequent rows.
                firstRows = firstScreenRows(m).coerceAtMost(rows.size)
                rows.take(firstRows).forEach {
                    val row = buildGridRow(it, m, nextCards)
                    nextRows += row
                    nextGrid.addView(row)
                }
                laterRows = rows.drop(firstRows)
                metrics = m
            }
            homeFilesPending -> nextGrid.addView(hintView(Strings.t("pick_loading_files")))
            items.isEmpty() -> nextGrid.addView(hintView(emptyHint.ifBlank { Strings.t("pick_empty_folder") }))
        }
        if (gen != generation || revision != gridRevision) return
        // Swap the first screen in one step. Breadcrumb, list and scroll
        // position are committed in this same main-thread callback.
        container.removeAllViews()
        container.addView(nextGrid, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        fileCards.clear()
        fileCards.putAll(nextCards)
        gridRows.clear()
        gridRows.addAll(nextRows)
        listingPending = false
        refreshBreadcrumb()
        refreshSelectionChrome()
        val page = overlay ?: return
        if (parent.width > 0 && parent.height > 0) {
            page.measure(
                View.MeasureSpec.makeMeasureSpec(parent.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(parent.height, View.MeasureSpec.EXACTLY),
            )
            page.layout(0, 0, parent.width, parent.height)
        }
        if (resetScroll) gridScroll?.scrollToOffset(0)
        scheduleThumbFlush()
        if (!nestedSuspended) {
            page.visibility = View.VISIBLE
            page.bringToFront()
        }

        val m = metrics
        if (m != null && laterRows.isNotEmpty()) appendRowsLater(nextGrid, laterRows, m, gen, revision)
    }

    /** Build offscreen rows in a detached container. */
    private fun appendRowsLater(grid: LinearLayout, rows: List<List<Item>>, m: CellMetrics,
                                gen: Int, revision: Int) {
        val tail = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var next = 0
        handler.post(object : Runnable {
            override fun run() {
                if (gen != generation || revision != gridRevision) return
                val end = minOf(rows.size, next + LATER_ROWS_PER_BATCH)
                while (next < end) {
                    val row = buildGridRow(rows[next++], m, fileCards)
                    gridRows += row
                    tail.addView(row)
                }
                if (next < rows.size) {
                    handler.post(this)
                    return
                }
                grid.addView(tail, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            }
        })
    }

    private fun hintView(message: String) = TextView(ctx).apply {
        text = message
        textSize = HcScale.sp(ctx, 13.5f)
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        setPadding(0, dp(60), 0, dp(60))
    }

    private fun buildHomeFolderRow(dirs: List<Item>, columns: Int, rowsOut: MutableList<View>): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        dirs.chunked(columns).forEach { chunk ->
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            chunk.forEach { item ->
                line.addView(
                    HcPickerCells.homeFolderCell(ctx, item.name) { navigateTo(item.path) },
                    LinearLayout.LayoutParams(0, HcScale.px(ctx, 126f), 1f),
                )
            }
            repeat(columns - chunk.size) {
                line.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }
            row.addView(line)
            rowsOut += line
        }
        return row
    }

    private fun cellMetrics(container: View, columns: Int): CellMetrics {
        val gap = dp(12)
        val colW = ((container.width - container.paddingLeft - container.paddingRight -
            gap * (columns - 1)) / columns).coerceAtLeast(dp(80))
        val coverW = (colW * 0.92f).toInt()
        val coverH = (coverW * HcPickerCells.COVER_ASPECT).toInt()
        return CellMetrics(colW, coverW, coverH, gap)
    }

    /** Estimate the first batch from card height, including the text below the cover. */
    private fun firstScreenRows(m: CellMetrics): Int {
        val viewport = gridScroll?.viewportHeight?.takeIf { it > 0 } ?: parent.height
        return (viewport / (m.coverH + m.gap) + 2).coerceAtLeast(3)
    }

    private fun buildGridRow(rowItems: List<Item>, m: CellMetrics,
                             cards: MutableMap<String, HcPickerCells.FileCardView>): View {
        val line = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, m.gap)
        }
        rowItems.forEachIndexed { index, item ->
            val cell = if (item.isDir) {
                HcPickerCells.folderCell(
                    ctx, item.name, item.childCount, m.coverW, m.coverH, item.previewPaths,
                    ::loadThumbnail,
                ) { navigateTo(item.path) }
            } else {
                val (view, card) = HcPickerCells.fileCell(
                    ctx, item.name, PickerFormats.detail(item.name, item.size), item.path, m.coverW, m.coverH,
                    isSelectedPath(item.path), ::loadThumbnail,
                ) { onCellTap(item) }
                card.selectionOrder = selectionOrderOf(item.path)
                cards[item.path] = card
                view
            }
            line.addView(cell, LinearLayout.LayoutParams(m.colW, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (index != 0) marginStart = m.gap
            })
        }
        return line
    }

    /** Register cards now and wait until the batch has drawn before loading thumbnails. */
    private fun loadThumbnail(path: String, view: ImageView, reqW: Int, reqH: Int) {
        val gen = generation
        pendingThumbs.add(PendingThumb(view, Runnable { decodeThumbnail(path, view, reqW, reqH, gen) }))
        scheduleThumbFlush()
    }

    private fun scheduleThumbFlush() {
        if (thumbFlushScheduled || pendingThumbs.isEmpty()) return
        thumbFlushScheduled = true
        android.view.Choreographer.getInstance().postFrameCallback {
            // Frame callbacks run before drawing. Post again to run after that draw.
            handler.post {
                thumbFlushScheduled = false
                flushVisibleThumbs()
            }
        }
    }

    /** Decode only the current screen and the next one. */
    private fun flushVisibleThumbs() {
        val scroll = gridScroll ?: return
        val viewport = scroll.viewportHeight
        if (viewport <= 0) return
        val top = scroll.scrollOffset
        val bottom = top + 2 * viewport
        val it = pendingThumbs.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val y = scroll.topInContent(p.view) ?: continue
            if (p.view.height == 0 && !p.view.isLaidOut) continue
            if (y + p.view.height >= top && y <= bottom) {
                thumbnailExecutor.execute(p.task)
                it.remove()
            }
        }
    }

    private fun decodeThumbnail(path: String, view: ImageView, reqW: Int, reqH: Int, gen: Int) {
        // Discard queued work after navigation or dismissal.
        if (gen != generation) return
        PluginIdentity.claim()
        if (path.endsWith(".note", ignoreCase = true)) {
            noteCoverExecutor.execute {
                if (gen == generation) decodeDocumentCover(path, view, reqW, reqH, gen)
            }
            return
        }
        if (HcPickerCells.hasDocumentCover(path)) {
            decodeDocumentCover(path, view, reqW, reqH, gen)
            return
        }
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= reqW ||
                bounds.outHeight / (sample * 2) >= reqH) sample *= 2
            if (gen != generation) return
            val bmp = BitmapFactory.decodeFile(
                path, BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return
            handler.post {
                if (gen == generation) view.setImageBitmap(bmp) else bmp.recycle()
            }
        } catch (error: Exception) { AppLog.d("HcFilePicker", "Thumbnail unavailable", error) }
    }

    /** See [PickerCovers] for document and font previews. Cached bitmaps may be shared. */
    private fun decodeDocumentCover(path: String, view: ImageView, reqW: Int, reqH: Int, gen: Int) {
        // Restore the plugin identity before host file permission checks on this thread.
        PluginIdentity.claim()
        val bmp = try {
            PickerCovers.load(ctx, path, reqW, reqH)
        } catch (_: Throwable) {
            null
        } ?: return
        handler.post {
            if (gen != generation) return@post
            view.setBackgroundColor(Color.WHITE)
            view.setImageBitmap(bmp)
            (view.parent as? HcPickerCells.FileCardView)?.setShowingCover(true)
        }
    }

    private fun isSelectedPath(path: String) = path in selection
    private fun selectionOrderOf(path: String) = selection.order(path)

    private fun showLimitHint(message: String) {
        val hint = limitHint ?: return
        hint.text = message
        hint.visibility = View.VISIBLE
        hint.bringToFront()
        handler.removeCallbacks(hideLimitHint)
        handler.postDelayed(hideLimitHint, LIMIT_HINT_MS)
    }

    private fun onCellTap(item: Item) {
        if (listingPending) return
        if (item.isDir) {
            navigateTo(item.path)
            return
        }
        val immediate = if (item.isImage) !allowImageMulti && pickOnTap else !allowDocMulti
        if (immediate) selection.clear()
        if (!selection.select(item.path, item.isImage)) {
            showLimitHint(if (item.isImage) Strings.t("pick_max_images", maxImages)
                else Strings.t("pick_max_docs", PickerFormats.MAX_DOCUMENTS))
            return
        }
        if (immediate) confirm() else refreshSelectionChrome()
    }

    private fun refreshSelectionChrome() {
        fileCards.forEach { (path, card) ->
            card.setCardSelected(path in selection)
            card.selectionOrder = selection.order(path)
        }
        val count = selection.paths.size
        bottomTray?.setAction(Strings.t("confirm"), visible = count > 0, enabled = count > 0, count = count)
    }

    private fun confirm() {
        if (listingPending) return
        val result = selection.paths
        if (result.isEmpty()) return
        val done = onPicked
        if (keepOpenAfterPick) {
            selection.clear()
            refreshSelectionChrome()
        } else dismiss(cancelled = false)
        done?.invoke(result)
    }
}
