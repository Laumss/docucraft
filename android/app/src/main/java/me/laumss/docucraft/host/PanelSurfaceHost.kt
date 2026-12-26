package me.laumss.docucraft.host

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.facebook.react.bridge.Callback
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.PromiseImpl
import com.facebook.react.bridge.ReactApplicationContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import me.laumss.docucraft.HardcopySurfaceView
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.ResultDelivery
import me.laumss.docucraft.grid.PageGridCache
import me.laumss.docucraft.grid.PageGridPanel
import me.laumss.docucraft.grid.PageImages
import me.laumss.docucraft.mosaic.MosaicLink
import me.laumss.docucraft.print.IppPrinterDiscovery
import me.laumss.docucraft.print.PdfAnnotationExporter
import me.laumss.docucraft.settings.AppSettings

/** Implemented by the RN module. Keeps the View independent of concrete workflow classes. */
interface SurfaceOwner {
    val panelHost: PanelSurfaceHost
}

class PanelSurfaceHost(
    val reactApplicationContext: ReactApplicationContext,
    private val onPageButton: (Boolean) -> Unit,
    private val onDocumentPrintButton: (Boolean) -> Unit = {},
    private val onPanelReady: (Panel) -> Unit = {},
    private val createPanel: (PanelWorkflow, PanelHost, PanelSurfaceHost) -> Panel,
) : PluginPermissions(reactApplicationContext), LifecycleEventListener {
    companion object {
        private const val TAG = "PrintLayout"
        // Save generated files with no source location directly under EXPORT.
        const val OUT_DIR = "/storage/emulated/0/EXPORT"
        const val MYSTYLE_DIR = "/storage/emulated/0/MyStyle"
        // Poll the host for the current file and page at this interval to preload grid thumbnails.
        private const val PAGE_GRID_WARM_MS = 3000L
        private const val OPEN_CURRENT_FILE_TIMEOUT_MS = 800L
        // Allow more time for initial host detection when only the current file identifies the host.
        private const val OPEN_HOST_TIMEOUT_MS = 3000L
        // Limit how long a Mosaic request can wait for the print panel to take it.
        private const val EXTERNAL_PRINT_TTL_MS = 10_000L

    }

    val folderResults: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
    val sdkBridge = SupernoteSdkBridge(reactApplicationContext)
    private val authorizeWrite = Dirs.PublicWriteAccess(::verifyPublicWrite)
    val currentPanel: Panel? get() = activePanel
    val conversion: Panel? get() = conversionPanel
    var pluginDir: String? = null
        private set
    @Volatile private var destroyed = false
    private data class PanelKey(val host: PanelHost, val workflow: PanelWorkflow)
    private val panels = mutableMapOf<PanelKey, Panel>()
    private var activeWorkflow = PanelWorkflow.CONVERSION
    /**
     * Section to restore when the surface comes back without a button event.
     * Only kept while a panel was waiting on host UI or running a job at
     * unmount; a panel the user simply left must not hijack the next entry.
     */
    private var resumeEntrySection: Int? = null
    private var activePanel: Panel? = null
    @Volatile private var conversionPanel: Panel? = null
    private val resultDelivery = ResultDelivery()
    private var activeHost: PanelHost? = null
    /** Track the current host file so a file switch can close the active panel. */
    private var hostDocument: String? = null
    /** Last recognized Note/Document host; retained through the brief PluginHost/transition state. */
    private var lastKnownHost: PanelHost? = null
    /** Avoid overlapping host IPC while checking the document identity binding. */
    private val documentBindingCheckInFlight = AtomicBoolean(false)
    // Coalesce concurrent showPanel calls from RN attachment and sidebar taps during permission prompts.
    private var panelOpening = false
    private var surface: HardcopySurfaceView? = null
    private var surfaceGeneration = 0
    private var closeRequestGeneration = 0
    private var panelClosing = false
    private var hostResumed = true
    private var requestedEntrySection: Int? = null
    /** The print panel consumes the pending Mosaic request via [takeExternalPrint]. */
    private var externalPrint: MosaicLink.PrintRequest? = null
    /** Clear the associated entry on expiry only if it still belongs to [externalPrint]. */
    private var externalEntry: Int? = null
    /** Notify Mosaic before closing a panel with an active print request. */
    private var activeExternalPrintId: String? = null
    private val pendingPanelPromises = mutableListOf<Promise>()
    private val handler = Handler(Looper.getMainLooper())
    private var lifecycleRegistered = false
    private var screenReceiverRegistered = false
    private val screenParkedHosts = mutableSetOf<PanelKey>()
    /** The host was asked to hide the plugin on sleep. Clear this state when the UI returns. */
    private var viewClosedForSleep = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> handler.post { parkPanelsForSleep(); stopPageGridWarmup() }
                Intent.ACTION_SCREEN_ON -> handler.post { restorePanelsAfterSleep(); startPageGridWarmup() }
            }
        }
    }

    init {
        // Keep intermediate files in private host storage until the plugin directory becomes available.
        Dirs.attach(reactApplicationContext)
        Dirs.publicWriteAccessRef.set(authorizeWrite)
        // Keep page images in the host's private plugin directory.
        PageImages.rootDir(reactApplicationContext)
        // Connect grid requests for annotation pages, layers and highlighted page renders to the host.
        PageGridCache.host = object : PageGridCache.Host {
            override val cacheDir: File get() = Dirs.cacheRoot(reactApplicationContext)
            override fun markPages(path: String, done: (Set<Int>?) -> Unit) =
                sdkBridge.getMarkPagesQuiet(path, done)
            override fun renderMark(markPath: String, page: Int, pngPath: String, width: Int, done: (Boolean) -> Unit) =
                sdkBridge.exportMarkLayer(markPath, page, pngPath, width) { ok, error ->
                    if (!ok) AppLog.w(TAG, "mark layer ${File(markPath).name} p${page + 1}: $error")
                    done(ok)
                }
            override fun renderPage(path: String, page: Int, pngPath: String, width: Int, height: Int, done: (Boolean) -> Unit) =
                sdkBridge.exportCurrentDocPage(path, page, pngPath, width, height) { ok, error ->
                    if (!ok) AppLog.w(TAG, "text-mark page ${File(path).name} p${page + 1}: $error")
                    done(ok)
                }
            override fun totalPages(path: String, done: (Int?) -> Unit) =
                sdkBridge.getCurrentTotalPagesQuiet(path, done)
        }
        // Release native panels and the pen guard when Catalyst shuts down.
        try {
            reactApplicationContext.addLifecycleEventListener(this)
            lifecycleRegistered = true
        } catch (e: Exception) {
            AppLog.w(TAG, "addLifecycleEventListener failed: ${e.message}")
        }
        try {
            reactApplicationContext.registerReceiver(
                screenReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                },
            )
            screenReceiverRegistered = true
        } catch (e: Exception) {
            AppLog.w(TAG, "register screen receiver failed: ${e.message}")
        }

    }
    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        try {
            reactApplicationContext.unregisterReceiver(screenReceiver)
        } catch (error: Exception) { AppLog.d("PanelSurfaceHost", "Optional operation failed", error) }
        screenReceiverRegistered = false
    }

    /** Release the interactive panel on sleep and restore it on the current Surface after wake. */
    private fun parkPanelsForSleep() {
        screenParkedHosts.clear()
        panels.forEach { (host, panel) ->
            if (panel.isShowing && panel.isForegroundActive) {
                screenParkedHosts += host
                panel.hide(notifyHost = false, preserveDocumentSource = true)
            }
        }
        if (screenParkedHosts.isEmpty()) return
        AppLog.i(TAG, "screen off → parked $screenParkedHosts")
        viewClosedForSleep = true
        PenGuard.release()
        sdkBridge.closePluginView()
    }

    private fun restorePanelsAfterSleep() {
        val parked = screenParkedHosts.toList()
        screenParkedHosts.clear()
        if (parked.isEmpty()) return
        AppLog.i(TAG, "screen on → restore $parked")
        parked.forEach { host -> panels[host]?.show() }
        updatePanelVisibility(activeHost ?: lastKnownHost)
        checkDocumentBinding("screen on")
    }

    override fun onHostResume() {
        handler.post { hostResumed = true; updatePenGuard(); checkDocumentBinding("host resumed") }
    }

    override fun onHostPause() {
        handler.post { hostResumed = false; invalidateDocumentFilePermissions(); updatePenGuard() }
    }

    override fun onHostDestroy() {
        unregisterScreenReceiver()
        handler.post {
            val keepBlock = settingsHoldsPen()
            surface?.let(::unmountSurface)
            closeRequestGeneration++
            panels.values.toList().forEach { it.hide(notifyHost = false) }
            panels.clear()
            activePanel = null
            activeHost = null
            lastKnownHost = null
            stopPageGridWarmup()
            IppPrinterDiscovery.stop()
            releasePenGuard(keepBlock)
        }
    }

    fun invalidate() {
        destroyed = true
        Dirs.publicWriteAccessRef.compareAndSet(authorizeWrite, null)
        onHostDestroy()
        PageGridCache.host = null
        unregisterScreenReceiver()
        try {
            if (lifecycleRegistered) {
                reactApplicationContext.removeLifecycleEventListener(this)
                lifecycleRegistered = false
            }
        } catch (error: Exception) { AppLog.d("PanelSurfaceHost", "Optional operation failed", error) }
        sdkBridge.shutdown()

    }

    /** Shows a native host Ratta confirmation dialog; invokes [onResult] with true when confirmed. */
    fun showConfirmDialog(
        message: String,
        cancelLabel: String,
        confirmLabel: String,
        onResult: (Boolean) -> Unit,
    ) = sdkBridge.showConfirmDialog(message, cancelLabel, confirmLabel, onResult)

    fun showPanel(promise: Promise) = openPanel(0, promise)
    fun showDocumentConversion(promise: Promise) = openPanel(1, promise)
    /** Open the current document's page grid from the reader sidebar. */
    fun showPageGrid(promise: Promise) {
        handler.post { viewClosedForSleep = false }
        openPanel(PanelRoute.PAGE_GRID_SECTION, promise)
    }

    /** Open SettingsPanel from the gear in the host plugin manager. */
    fun showSettings(promise: Promise) {
        handler.post {
            viewClosedForSleep = false
            requestedEntrySection = PanelRoute.SETTINGS_SECTION
            if (panelSurface() != null) {
                openPanel(PanelRoute.SETTINGS_SECTION, promise)
            } else {
                sdkBridge.showPluginView { success ->
                    if (success) openPanel(PanelRoute.SETTINGS_SECTION, promise)
                    else {
                        AppLog.w(TAG, "settings: host did not show the plugin view")
                        promise.resolve(false)
                    }
                }
            }
        }
    }

    /** Route [MosaicLink] print requests according to the active host. */
    internal fun openExternalPrint(request: MosaicLink.PrintRequest) {
        handler.post {
            if (destroyed) return@post
            fun openFor(host: PanelHost) {
                if (destroyed) return
                val entry = if (host == PanelHost.NOTE) 0 else PanelRoute.DOCUMENT_PRINT_SECTION
                AppLog.i(TAG, "external print ${request.id} host=$host entry=$entry")
                holdExternalPrint(request, entry)
                viewClosedForSleep = false
                if (panelSurface() != null) openPanel(entry)
                else sdkBridge.showPluginView { shown ->
                    if (shown && !destroyed) openPanel(entry)
                    else if (externalPrint === request) dropExternalPrint("host did not show the plugin view")
                }
            }
            liveHost()?.let(::openFor) ?: currentFileForOpen { path ->
                openFor(path?.let { hostForFile(it) } ?: activeHost ?: lastKnownHost ?: PanelHost.NOTE)
            }
        }
    }

    private fun holdExternalPrint(request: MosaicLink.PrintRequest, entry: Int) {
        externalPrint = request; externalEntry = entry; requestedEntrySection = entry
        handler.postDelayed({ if (externalPrint === request && !panelOpening) dropExternalPrint("expired") }, EXTERNAL_PRINT_TTL_MS)
    }

    private fun dropExternalPrint(reason: String) {
        val request = externalPrint ?: return
        AppLog.w(TAG, "external print ${request.id} dropped: $reason")
        externalPrint = null
        if (requestedEntrySection == externalEntry) requestedEntrySection = null
        externalEntry = null
    }

    internal fun takeExternalPrint(): MosaicLink.PrintRequest? = externalPrint.also {
        activeExternalPrintId = it?.id; externalPrint = null; externalEntry = null
    }

    /** Notify JS when the setting for saving page images changes so it can update the sidebar. */
    fun onPageImagesSettingChanged(enabled: Boolean) {
        handler.post {
            pageImagesEnabled = enabled
            warmToken++
            pageGridWarmInFlight = false
            if (!enabled) setPageGridButtonVisible(false, "setting off")
            if (pageGridWarmRunning) pageGridWarmTick()
        }
    }

    /** Recheck the current document immediately after deleting saved page images. */
    fun onPageImagesDeleted() {
        handler.post {
            lastPageGridWarm = null
            warmToken++
            if (pageGridWarmRunning) {
                handler.removeCallbacks(pageGridWarmRunnable)
                pageGridWarmInFlight = false
                pageGridWarmTick()
            } else {
                setPageGridButtonVisible(false, "images deleted")
            }
        }
    }

    // Registration state of the Pages button. Null while startup detection is pending.
    private var pageGridButtonShown: Boolean? = null

    /** Notify JS only when the sidebar button's registration must change. */

    private fun setPageGridButtonVisible(enabled: Boolean, reason: String) {
        if (pageGridButtonShown == enabled) return
        try {
            onPageButton(enabled)
            pageGridButtonShown = enabled
            AppLog.i(TAG, "page grid button=$enabled reason=$reason")
        } catch (error: Exception) {
            AppLog.w(TAG, "grid button event failed", error)
        }
    }

    private var warmToken = 0L
    // Background grid preloading
    private var pageImagesEnabled = false
    private var documentPrintShown: Boolean? = null
    private var pageGridWarmRunning = false
    private var pageGridWarmInFlight = false
    private var pageGridWarmStartedAt = 0L
    private var lastPageGridWarm: String? = null
    private val pageGridWarmRunnable = Runnable { pageGridWarmTick() }

    init {
        // Initialize preload state first. Module construction may happen off the main thread.
        handler.post { startPageGridWarmup() }
    }

    private fun startPageGridWarmup() {
        if (destroyed || pageGridWarmRunning) return
        // PDF printing shares the current-file lookup even when page caching is disabled.
        pageImagesEnabled = AppSettings.load(reactApplicationContext).general.pageImages
        pageGridWarmRunning = true
        handler.removeCallbacks(pageGridWarmRunnable)
        handler.postDelayed(pageGridWarmRunnable, PAGE_GRID_WARM_MS)
    }

    private fun stopPageGridWarmup() {
        pageGridWarmRunning = false
        pageGridWarmInFlight = false
        warmToken++
        handler.removeCallbacks(pageGridWarmRunnable)
    }

    private fun pageGridWarmTick() {
        if (!pageGridWarmRunning) return
        // Schedule the next poll before requesting data so a missing callback cannot stall the loop.
        handler.removeCallbacks(pageGridWarmRunnable)
        handler.postDelayed(pageGridWarmRunnable, PAGE_GRID_WARM_MS)
        val now = SystemClock.elapsedRealtime()
        if (pageGridWarmInFlight && now - pageGridWarmStartedAt < 15_000L) return
        val gridShowing = panels.any { it.key.workflow == PanelWorkflow.PAGE_GRID && it.value.isShowing }
        pageGridWarmInFlight = true
        pageGridWarmStartedAt = now
        val token = ++warmToken
        fun valid() = token == warmToken && pageGridWarmRunning && !destroyed
        fun finish() { if (valid()) pageGridWarmInFlight = false }
        sdkBridge.getCurrentFilePathQuiet { path ->
            handler.post {
                if (!valid()) return@post
                val pdf = path?.endsWith(".pdf", ignoreCase = true) == true
                if (documentPrintShown != pdf) {
                    onDocumentPrintButton(pdf)
                    documentPrintShown = pdf
                }
                if (!pageImagesEnabled || gridShowing || conversionPanel?.hasActiveJob == true) {
                    finish()
                    return@post
                }
                if (path == null) {
                    setPageGridButtonVisible(false, "no current document")
                    finish()
                    return@post
                }
                if (!PageGridCache.supports(path)) {
                    setPageGridButtonVisible(false, File(path).name)
                    finish()
                    return@post
                }
                PageGridCache.doc(path, PageGridCache.PRIORITY_WARM) { doc ->
                    if (!valid()) return@doc
                    // Show the Pages button only for documents that the grid can display.
                    setPageGridButtonVisible(doc != null, File(path).name)
                    if (doc == null) {
                        finish()
                        return@doc
                    }
                    sdkBridge.getCurrentPageNumQuiet { page ->
                        handler.post {
                            if (page != null && valid()) {
                                val layout = PageGridCache.defaultLayout(reactApplicationContext)
                                val per = layout.columns * layout.rows
                                val key = "${doc.id}#${doc.screenOf(page, per)}"
                                if (key != lastPageGridWarm) {
                                    lastPageGridWarm = key
                                    AppLog.i(TAG, "page grid warm ${File(path).name} p${page + 1} " +
                                        "screen ${doc.screenOf(page, per) + 1}/${doc.screenCount(per)}")
                                }
                                PageGridCache.warm(reactApplicationContext, doc, page)
                            }
                            finish()
                        }
                    }
                }
            }
        }
    }
    fun switchPanel(section: Int) {
        openPanel(section, PromiseImpl(null, null))
    }

    fun closeFromLauncherPull() {
        activePanel?.onTopPull() ?: requestPanelClose {}
    }

    internal fun requestConversionResult() {
        handler.post {
            if (destroyed || viewClosedForSleep) return@post
            val panel = conversionPanel ?: return@post
            val ready = activePanel === panel && panel.isShowing && panel.isForegroundActive &&
                !panel.isSuspended && hostResumed && panelSurface() != null
            when (resultDelivery.next(panel.hasPendingOutput, panelOpening, ready)) {
                ResultDelivery.Action.PRESENT -> panel.presentPendingOutput()
                ResultDelivery.Action.REVEAL -> {
                    val token = resultDelivery.generation
                    requestedEntrySection = 1
                    AppLog.i(TAG, "conversion result waking panel token=$token")
                    sdkBridge.showPluginView { success ->
                        if (token != resultDelivery.generation) return@showPluginView
                        if (success) {
                            openPanel(1, PromiseImpl(
                                Callback {
                                    requestConversionResult()
                                },
                                Callback {
                                    resultDelivery.revealFailed(token)
                                    AppLog.w(TAG, "conversion result panel open failed")
                                },
                            ))
                        } else {
                            resultDelivery.revealFailed(token)
                            AppLog.w(TAG, "conversion result host reveal failed")
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    /** Reassert the active panel's guard at each host plugin lifecycle edge. */
    fun onPluginLifeState(state: Int) {
        handler.post {
            AppLog.i(TAG, "plugin life state=$state")
            hostResumed = state == 2
            if (state == 2) viewClosedForSleep = false
            if (state == 3) {
                resultDelivery.hostClosed()
                invalidateDocumentFilePermissions()
            }
            updatePenGuard()
            requestConversionResult()
            if (state == 2) checkDocumentBinding("plugin life 2")
        }
    }

    /** A cold host launch mounts the UI even when the button event preceded JS startup. */
    fun mountSurface(view: HardcopySurfaceView) {
        if (destroyed || surface === view) return
        surface?.let { unmountSurface(it) }
        closeRequestGeneration++
        if (panelClosing) resultDelivery.closeFinished(false)
        panelClosing = false
        surface = view
        view.visibility = android.view.View.VISIBLE
        hostResumed = true
        viewClosedForSleep = false
        AppLog.i(TAG, "mount surface ${view.width}x${view.height}")
        // Mounting selects no entry because the host window and button events may arrive in either
        // order.
        AppLog.i(TAG, "mount surface requested=$requestedEntrySection resume=$resumeEntrySection")
        openPanel(null, PromiseImpl(null, null))
    }

    fun unmountSurface(view: HardcopySurfaceView) {
        if (surface !== view) return
        view.setLauncherPullEnabled(false)
        resumeEntrySection = activePanel
            ?.takeIf { it.isShowing && (it.isHostUiSuspended || it.hasActiveJob) }
            ?.entrySection
        AppLog.i(TAG, "unmount surface resume=$resumeEntrySection")
        // Check whether settings are open before detaching the panel below.
        val keepBlock = settingsHoldsPen()
        invalidateDocumentFilePermissions()
        hostDocument = null
        surface = null
        surfaceGeneration++
        panelOpening = false
        pendingPanelPromises.forEach { it.resolve(false) }
        pendingPanelPromises.clear()
        // Detaching during startup makes openFresh return before normal cleanup.
        dropExternalPrint("surface unmounted")
        activeExternalPrintId = null
        panels.values.toList().forEach { it.hide(notifyHost = false, preserveDocumentSource = true) }
        activePanel = null
        releasePenGuard(keepBlock)
    }

    internal fun panelSurface(): HardcopySurfaceView? = surface?.takeIf { it.isAttachedToWindow }

    fun openPanel(entrySection: Int?, promise: Promise = PromiseImpl(null, null)) {
        handler.post {
            if (destroyed) {
                promise.resolve(false)
                return@post
            }
            if (entrySection != null) viewClosedForSleep = false
            // Only mountSurface passes a null entrySection. Preserve any explicit entry.
            requestedEntrySection = entrySection ?: requestedEntrySection ?: resumeEntrySection
            AppLog.i(TAG, "open panel entry=$entrySection requested=$requestedEntrySection opening=$panelOpening")
            pendingPanelPromises.add(promise)
            if (panelOpening || panelSurface() == null) return@post
            panelOpening = true
            // Keep the plugin window guarded while permissions, file lookup and UI construction are pending.
            updatePenGuard()
            val generation = surfaceGeneration
            val live = liveHost()
            if (live != null) {
                // Reuse the host, directory and current file when switching between visible panels.
                requestFileAccess({ generation == surfaceGeneration && panelSurface() != null }) { denied ->
                    if (denied != null) finishPanelOpen(false, denied)
                    else showRoutedPanel(live, hostDocument)
                }
                return@post
            }
            openFresh(generation)
        }
    }

    private fun openFresh(generation: Int) {
        fun current() = generation == surfaceGeneration && panelSurface() != null && !destroyed
        // Output PDFs also use shared storage. Obtain both read and write access first.
        requestFileAccess({ current() }) { denied ->
            if (denied != null) return@requestFileAccess finishPanelOpen(false, denied)
            fun withDir() {
                trimPageImagesIfAllowed()
                val entry = hostForEntry(requestedEntrySection)
                if (entry != null) {
                    AppLog.i(TAG, "open host=$entry from entry=$requestedEntrySection")
                    return showRoutedPanel(entry, null)
                }
                currentFileForOpen { path ->
                    if (!current()) return@currentFileForOpen
                    val fromFile = path?.let { hostForFile(it) }
                    val host = fromFile ?: activeHost ?: lastKnownHost ?: PanelHost.NOTE
                    AppLog.i(TAG, "open host=$host from ${if (fromFile != null) "file" else "fallback"}")
                    showRoutedPanel(host, path)
                }
            }
            // The plugin directory is stable after installation. Query it once per process.
            if (pluginDir != null) withDir()
            else sdkBridge.getPluginDirPath { dir, dirError ->
                if (!current()) return@getPluginDirPath
                if (dir == null) AppLog.w(TAG, "getPluginDirPath: $dirError, using private working directory")
                Dirs.init(dir)
                pluginDir = dir
                withDir()
            }
        }
    }

    /** Identify the active host as Notes or Documents. */
    private fun hostForEntry(section: Int?): PanelHost? = when (section) {
        0 -> PanelHost.NOTE
        2, PanelRoute.DOCUMENT_PRINT_SECTION, PanelRoute.PAGE_GRID_SECTION -> PanelHost.DOCUMENT
        PanelRoute.SETTINGS_SECTION -> activeHost ?: lastKnownHost ?: PanelHost.NOTE
        else -> null
    }

    private fun hostForFile(path: String): PanelHost =
        if (path.endsWith(".note", ignoreCase = true)) PanelHost.NOTE else PanelHost.DOCUMENT

    /** Fetch the current file before building the UI so the panel can identify its host and input. */
    private fun currentFileForOpen(callback: (String?) -> Unit) {
        val wait = if ((activeHost ?: lastKnownHost) != null) OPEN_CURRENT_FILE_TIMEOUT_MS else OPEN_HOST_TIMEOUT_MS
        val started = SystemClock.elapsedRealtime()
        var settled = false
        val timeout = Runnable {
            if (settled) return@Runnable
            settled = true
            AppLog.w(TAG, "open: current file not ready after ${wait}ms, mounting without it")
            callback(null)
        }
        handler.postDelayed(timeout, wait)
        sdkBridge.getCurrentFilePath { path, error ->
            handler.removeCallbacks(timeout)
            if (settled) {
                // A late response can correct the host selected from cached state after a timeout.
                AppLog.w(TAG, "open: current file arrived late after ${SystemClock.elapsedRealtime() - started}ms " +
                    "path=$path host=${path?.let { hostForFile(it) }} opened=$activeHost")
                return@getCurrentFilePath
            }
            settled = true
            AppLog.i(TAG, "open: current file ${SystemClock.elapsedRealtime() - started}ms path=$path error=$error")
            if (path != null) hostDocument = path
            callback(path)
        }
    }

    private fun showRoutedPanel(host: PanelHost, currentFile: String?) {
        try {
            val route = PanelRoute.resolve(requestedEntrySection, host)
            AppLog.i(TAG, "panel route host=$host requested=$requestedEntrySection -> ${route.workflow}/${route.section}")
            val key = PanelKey(host, route.workflow)
            if (route.workflow == PanelWorkflow.CONVERSION) {
                panels.entries.removeAll { it.key != key && it.value === conversionPanel }
            }
            // The newly mounted conversion frame is transparent until the preview or an error arrives.
            val export = activePanel?.takeIf {
                host == PanelHost.DOCUMENT && route.workflow == PanelWorkflow.CONVERSION &&
                    it.host == host && it.workflow == PanelWorkflow.PRINTING && it.isShowing && !it.isSuspended
            }
            panels.filterKeys { it != key }.values.toList().forEach {
                if (it !== export) it.setForegroundActive(false)
            }
            activeWorkflow = route.workflow
            resumeEntrySection = null

            val p = panels.getOrPut(key) {
                when (route.workflow) {
                    PanelWorkflow.CONVERSION -> conversionPanel ?: createPanel(route.workflow, host, this)
                        .also { conversionPanel = it }
                    PanelWorkflow.PAGE_GRID -> PageGridPanel(reactApplicationContext, this, host)
                    else -> createPanel(route.workflow, host, this)
                }
            }
            p.rebindHost(host)
            lastKnownHost = host
            activeHost = host
            activePanel = p
            p.show(route.section, currentFile)
            requestedEntrySection = null
            onPanelReady(p)
            if (export == null) updatePanelVisibility(host)
            else {
                p.setForegroundActive(true)
                p.whenContentReady {
                    if (activePanel === p && p.isShowing) updatePanelVisibility(host)
                }
            }
            finishPanelOpen(true)
        } catch (e: Exception) {
            finishPanelOpen(false, e.message ?: Strings.t("panel_load_failed"), e)
        }
    }

    /** Reuse the visible foreground panel's host when opening another panel. */
    private fun liveHost(): PanelHost? {
        val panel = activePanel ?: return null
        if (!panel.isShowing || panel.isSuspended || !panel.isForegroundActive) return null
        return activeHost
    }

    private fun updatePanelVisibility(host: PanelHost?) {
        if (host != null) lastKnownHost = host
        if (host != activeHost) hostDocument = null
        activeHost = host
        panels.forEach { (panelHost, panel) ->
            panel.setForegroundActive(panelHost.host == host && panelHost.workflow == activeWorkflow)
        }
        activePanel = host?.let { panels[PanelKey(it, activeWorkflow)] }?.takeIf { it.isShowing }
        updatePenGuard()
    }

    /** Recheck the document binding when returning from the host UI. */
    private fun checkDocumentBinding(reason: String) {
        val panel = activePanel ?: return
        if (!panel.isShowing || panel.isSuspended || !panel.isForegroundActive) return
        val boundPath = panel.boundDocument()
        if (boundPath.isBlank() || !documentBindingCheckInFlight.compareAndSet(false, true)) return
        sdkBridge.getCurrentFilePath { currentPath, error ->
            handler.post {
                documentBindingCheckInFlight.set(false)
                // Discard results if the panel closed or was suspended while the request was pending.
                if (activePanel !== panel || !panel.isShowing || panel.isSuspended || !panel.isForegroundActive) {
                    return@post
                }
                if (currentPath == null) {
                    AppLog.w(TAG, "document binding ($reason) unavailable for ${File(boundPath).name}: $error")
                    return@post
                }
                hostDocument = currentPath
                if (sameDocumentPath(currentPath, boundPath)) {
                    AppLog.i(TAG, "document binding ($reason) ok: ${File(boundPath).name}")
                    return@post
                }
                AppLog.i(TAG, "document changed ($reason): bound=${File(boundPath).name} " +
                    "current=${File(currentPath).name}; closing panel")
                panel.hide(notifyHost = true)
            }
        }
    }

    private fun sameDocumentPath(first: String, second: String): Boolean {
        fun canonical(path: String): String = runCatching { File(path).canonicalPath }
            .getOrElse { File(path).absolutePath }
        return canonical(first) == canonical(second)
    }

    /** A panel's [Panel.interceptsTopPull] changed. */
    internal fun refreshTopPull() = updatePenGuard()

    /** Keep drawAPP's global pen block aligned with the actually interactive panel. */
    private fun updatePenGuard() {
        val live = !destroyed && !viewClosedForSleep && !panelClosing && hostResumed && panelSurface() != null
        val interactive = live && (panelOpening || panels.values.any {
            it.isShowing && it.isForegroundActive && !it.isSuspended
        })
        // Keep pen input disabled while the result dialog covers the open plugin window.
        val guarded = interactive || (live && panels.values.any {
            it.isShowing && it.isForegroundActive && it.isUnderHostDialog
        })
        // Only a panel that asks for it takes the pull; everything else keeps the launcher's own pull-down.
        surface?.setLauncherPullEnabled(interactive && panels.values.any {
            it.isShowing && it.isForegroundActive && it.interceptsTopPull
        })
        if (guarded) {
            // Panel switches and host lifecycle events can recreate the drawing surface.
            if (PenGuard.isActive()) {
                PenGuard.reassert()
            } else {
                PenGuard.activate(reactApplicationContext)
            }
        } else {
            releasePenGuard(settingsHoldsPen())
        }
    }

    /** Stop the settings guard without prematurely restoring pen input. */
    private fun settingsHoldsPen(): Boolean =
        activeWorkflow == PanelWorkflow.SETTINGS &&
            panels.any { it.key.workflow == PanelWorkflow.SETTINGS && it.value.isShowing }

    /** Settings opened from the host plugin manager return there on exit. */
    private fun releasePenGuard(keepBlock: Boolean, onReleased: (() -> Unit)? = null) {
        if (keepBlock) {
            if (PenGuard.isActive()) AppLog.i(TAG, "pen guard handoff: settings closing, keep global block")
            PenGuard.handOff(onReleased)
        } else {
            PenGuard.release(onReleased)
        }
    }

    private fun finishPanelOpen(success: Boolean, message: String? = null, error: Throwable? = null) {
        panelOpening = false
        // Handle Mosaic requests that the print panel failed to consume during opening.
        dropExternalPrint("not taken by a print panel")
        val promises = pendingPanelPromises.toList()
        pendingPanelPromises.clear()
        promises.forEach { pending ->
            if (success) pending.resolve(true)
            else pending.reject("E_PANEL", message, error)
        }
        if (!success) {
            AppLog.w(TAG, "finishPanelOpen failed: $message — closing plugin view")
            // Release the pen guard acquired by openPanel if no panel can be displayed.
            updatePenGuard()
            sdkBridge.closePluginView()
        }
        if (success) requestConversionResult()
    }

    // Panel lifecycle and Supernote SDK

    fun onPanelShown(owner: Panel) {
        AppLog.i(TAG, "panel shown: host=${owner.host} showing=${owner.isShowing} fg=${owner.isForegroundActive}")
        if (activePanel == null) activePanel = owner
        updatePenGuard()
    }

    fun onPanelHidden(owner: Panel) {
        AppLog.i(TAG, "panel hidden: host=${owner.host} showing=${owner.isShowing}")
        updatePenGuard()
    }

    /** Called when a panel changes between visible and host-UI-suspended states. */
    fun onPanelVisibilityChanged(owner: Panel) {
        updatePenGuard()
        // Opening and switching already use a freshly fetched file. Recheck only on return.
        if (owner === activePanel && !owner.isSuspended && !panelOpening) checkDocumentBinding("panel resumed")
    }

    /** Close the shared host even when the other Note/Document panel is cached. */
    fun requestPanelClose(onClosed: () -> Unit) {
        if (panelClosing) return
        panelClosing = true
        resultDelivery.beginClose()
        val request = ++closeRequestGeneration
        val closingSurface = surface
        val externalId = activeExternalPrintId
        activeExternalPrintId = null
        releasePenGuard(settingsHoldsPen()) {
            handler.post {
                if (request != closeRequestGeneration || !panelClosing) return@post
                AppLog.i(TAG, "pen guard released before host close request=$request external=$externalId")
                fun closeHost() {
                    sdkBridge.closePluginView { success ->
                        if (request != closeRequestGeneration) return@closePluginView
                        panelClosing = false
                        resultDelivery.closeFinished(success)
                        if (!success) {
                            AppLog.w(TAG, "host close rejected; keeping panel content for retry")
                            updatePenGuard()
                            requestConversionResult()
                            return@closePluginView
                        }
                        onClosed()
                        if (closingSurface != null && surface === closingSurface) {
                            // Retire the surface after the host accepts the close.
                            closingSurface.visibility = android.view.View.GONE
                            unmountSurface(closingSurface)
                        }
                        requestConversionResult()
                    }
                }
                if (externalId != null) {
                    MosaicLink.notifyPrintClosing(reactApplicationContext, externalId)
                    handler.postDelayed({
                        if (request != closeRequestGeneration || !panelClosing) return@postDelayed
                        if (closingSurface != null && surface === closingSurface && closingSurface.isAttachedToWindow) {
                            closeHost()
                        } else {
                            panelClosing = false; resultDelivery.closeFinished(true); onClosed(); requestConversionResult()
                        }
                    }, 250L)
                } else closeHost()
            }
        }
    }

    fun onPanelClosed(owner: Panel) {
        val host = panels.entries.firstOrNull { it.value === owner }?.key
        if (host != null) panels.remove(host)
        AppLog.i(TAG, "panel closed: host=${host ?: owner.host} remaining=${panels.keys}")
        if (activePanel === owner) {
            activePanel = null
            activeHost = null
            activeWorkflow = PanelWorkflow.CONVERSION
            resumeEntrySection = null
        }
        updatePenGuard()
    }

    fun closePluginView() {
        sdkBridge.closePluginView()
    }

    fun requestCurrentDocument(requestId: Int, owner: Panel? = activePanel) {
        val target = owner ?: return
        sdkBridge.getCurrentFilePath { path, error ->
            if (path != null) {
                if (target === activePanel || activePanel == null) hostDocument = path
                target.onCurrentFilePath(requestId, path)
            } else {
                target.onCurrentFileError(requestId, error ?: Strings.t("current_file_empty"))
            }
        }
    }

    fun requestCurrentPageForPicker(path: String, callback: (Int?) -> Unit) {
        sdkBridge.getCurrentDocumentDetails(path) { _, page, error ->
            handler.post { callback(if (error == null) page else null) }
        }
    }

    fun exportEditableAnnotationPdf(
        inputPdf: String,
        outputPdf: String,
        inkMap: IntArray? = null,
        callback: (Boolean, String?) -> Unit,
    ) {
        sdkBridge.collectDocumentAnnotations(inputPdf) { pages, error ->
            if (pages == null) {
                callback(false, error ?: Strings.t("read_ann_failed"))
                return@collectDocumentAnnotations
            }
            PdfAnnotationExporter.export(
                inputPdf = inputPdf,
                outputPdf = outputPdf,
                workDir = Dirs.cache(reactApplicationContext, "annotations"),
                pages = pages,
                inkMap = inkMap,
                onDone = callback,
            )
        }
    }

    private var pageImagesTrimmed = false

    /** Automatic image cleanup requires FILE:DELETE permission. */
    private fun trimPageImagesIfAllowed() {
        if (pageImagesTrimmed) return
        hasDeletePermission { granted ->
            if (!granted) {
                AppLog.i(TAG, "page images trim skipped: no FILE:DELETE")
                return@hasDeletePermission
            }
            if (pageImagesTrimmed) return@hasDeletePermission
            pageImagesTrimmed = true
            Thread({
                PluginIdentity.claim()
                runCatching { PageImages.trim(reactApplicationContext) }
                    .onFailure { AppLog.w(TAG, "page images trim: ${it.message}") }
            }, "hc-page-images-trim").apply { isDaemon = true }.start()
        }
    }

}
