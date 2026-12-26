package me.laumss.docucraft.host

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.facebook.react.bridge.ReactApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import me.laumss.docucraft.MainActivity
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Strings

/** Panel: shared native surface lifecycle and host integration. */
abstract class Panel(
    protected val ctx: ReactApplicationContext,
    protected val module: PanelSurfaceHost,
    host: PanelHost,
) {
    var host: PanelHost = host
        private set
    internal fun rebindHost(value: PanelHost) { host = value }
    protected open val retainJobsOnHide: Boolean get() = false
    protected enum class HostUiReason { NONE, GENERIC, NOTE_PICKER, DOC_PICKER, FONT_PICKER, BACKGROUND_PICKER, READER }

    protected val handler = Handler(Looper.getMainLooper())

    protected var rootView: View? = null

    protected var suspended = false

    protected var hostUiSuspended = false

    protected var hostUiReason = HostUiReason.NONE

    protected var hostUiPickerSeen = false

    protected var hostUiResultPending = false

    protected var pluginViewCloseDeferred = false

    private var foregroundActive = true

    protected var configCallback: ComponentCallbacks2? = null

    private val jobs by lazy { PanelJobLifetime(retainJobsOnHide) }

    val isShowing: Boolean get() = rootView != null

    val isSuspended: Boolean get() = suspended

    /** Waiting on a host dialog/reader the panel itself opened. */
    val isHostUiSuspended: Boolean get() = hostUiSuspended

    /** The host result dialog sits over the still-open plugin window. */
    val isUnderHostDialog: Boolean get() = hostUiSuspended && hostUiReason == HostUiReason.READER

    val isForegroundActive: Boolean get() = foregroundActive
    internal val hasActiveJob: Boolean get() = busy

    protected var currentFileRequestId = 0

    @Volatile protected var busy = false

    protected var documentBusy = false

    @Volatile protected var boundDocumentPath = ""

    protected fun t(key: String, vararg args: Any): String = Strings.t(key, *args)

    protected fun dp(v: Int) = HcScale.dp(ctx, v)

    protected fun sp(v: Float) = HcScale.sp(ctx, v)

    protected fun px(v: Int) = HcScale.px(ctx, v)

    protected fun nsp(v: Int) = HcScale.noteSp(ctx, v)

    protected val screenW get() = rootView?.width?.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels

    /** [currentFile] is available before the panel builds its UI. */
    fun show(entrySection: Int? = null, currentFile: String? = null) {
        runOnMain {
            prepareEntry(entrySection)
            if (rootView != null) {
                loadSettings()
                if (hostUiReason == HostUiReason.NONE) {
                    hostUiSuspended = false
                    applySuspensionState()
                    if (currentFile != null) onCurrentFilePath(++currentFileRequestId, currentFile)
                    else requestCurrentFile()
                    module.onPanelShown(this@Panel)
                }
                return@runOnMain
            }
            val surface = module.panelSurface() ?: return@runOnMain
            try {
                loadSettings()
                currentFileRequestId++
                val primed = currentFile != null && primeCurrentFile(currentFile)
                val root = buildContent()
                rootView = root
                suspended = false
                hostUiSuspended = false
                hostUiReason = HostUiReason.NONE
                foregroundActive = true
                surface.addView(root, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                root.isFocusableInTouchMode = true
                root.requestFocus()
                applyPanelOrientation(panelOrientation)
                surface.layoutContentNow()
                registerConfigCallback()
                onContentMounted()
                // Pass the known host file in the same message when switching panels.
                if (!primed) {
                    if (currentFile != null) onCurrentFilePath(++currentFileRequestId, currentFile)
                    else requestCurrentFile()
                }
                module.onPanelShown(this@Panel)
            } catch (error: Exception) {
                (rootView?.parent as? ViewGroup)?.removeView(rootView)
                rootView = null
                unregisterConfigCallback()
                module.onPanelClosed(this@Panel)
                throw error
            }
        }
    }

    fun hide(
        notifyHost: Boolean = true,
        preserveDocumentSource: Boolean = false,
        onHidden: (() -> Unit)? = null,
    ) {
        runOnMain {
            if (notifyHost) {
                module.requestPanelClose {
                    hide(false, preserveDocumentSource) {
                        module.onPanelClosed(this@Panel)
                        onHidden?.invoke()
                    }
                }
                return@runOnMain
            }
            if (rootView == null && !suspended) {
                onHidden?.invoke()
                return@runOnMain
            }
            saveSettings()
            jobs.hide()
            currentFileRequestId++
            dismissPopups()
            clearContent(preserveDocumentSource)
            (rootView?.parent as? ViewGroup)?.removeView(rootView)
            rootView = null
            suspended = false
            hostUiSuspended = false
            hostUiReason = HostUiReason.NONE
            hostUiPickerSeen = false
            hostUiResultPending = false
            pluginViewCloseDeferred = false
            foregroundActive = false
            boundDocumentPath = ""
            if (!retainJobsOnHide) {
                busy = false
                documentBusy = false
                module.invalidateDocumentFilePermissions()
            }
            unregisterConfigCallback()
            module.onPanelHidden(this@Panel)
            onHidden?.invoke()
        }
    }

    fun suspendVisibility() = suspendForHostUi()

    fun resumeVisibility() = resumeAfterHostUi()

    fun suspendForHostUi() = suspendForHostUi(HostUiReason.GENERIC)

    protected fun suspendForHostUi(reason: HostUiReason) {
        runOnMain {
            if (rootView == null) return@runOnMain
            // Preserve the native selector's specific failure reason through the JS fallback.
            if (hostUiReason == HostUiReason.NONE || reason != HostUiReason.GENERIC) {
                hostUiReason = reason
            }
            module.invalidateDocumentFilePermissions()
            hostUiSuspended = true
            applySuspensionState()
        }
    }

    fun resumeAfterHostUi() {
        runOnMain {
            if (rootView == null) return@runOnMain
            hostUiReason = HostUiReason.NONE
            hostUiSuspended = false
            applySuspensionState()
        }
    }

    protected fun resumeAfterHostUi(reason: HostUiReason) {
        runOnMain {
            if (rootView == null || hostUiReason != reason) return@runOnMain
            hostUiReason = HostUiReason.NONE
            hostUiSuspended = false
            applySuspensionState()
        }
    }

    protected fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post { block() }
    }

    protected fun applySuspensionState() {
        val root = rootView ?: return
        val shouldSuspend = hostUiSuspended || !foregroundActive
        if (shouldSuspend == suspended &&
            root.visibility == (if (shouldSuspend) View.GONE else View.VISIBLE)) return

        suspended = shouldSuspend
        if (!shouldSuspend) {
            applyPanelOrientation(panelOrientation)
        }
        root.visibility = if (shouldSuspend) View.GONE else View.VISIBLE
        if (!shouldSuspend) root.requestFocus()
        AppLog.i(
            TAG,
            "panel ${if (shouldSuspend) "suspended" else "resumed"}" +
                " (hostUi=$hostUiSuspended reason=$hostUiReason foreground=$foregroundActive host=$host)",
        )
        module.onPanelVisibilityChanged(this@Panel)
    }

    fun setForegroundActive(active: Boolean) {
        runOnMain {
            if (foregroundActive == active &&
                (rootView == null || suspended == (hostUiSuspended || !active))) return@runOnMain
            foregroundActive = active
            onForegroundChanged(active)
            applySuspensionState()
            if (active) {
                rootView?.bringToFront()
            }
        }
    }

    fun boundDocument(): String = boundDocumentPath

    protected fun onHostPickerResultArrived() {
        hostUiResultPending = false
        pluginViewCloseDeferred = false
    }

    protected fun beginJob(document: Boolean = false): Int {
        busy = true
        documentBusy = document
        applyBusyChrome()
        return jobs.start()
    }

    protected fun isJobCurrent(epoch: Int): Boolean = jobs.isCurrent(epoch, rootView != null)

    protected fun endJob(epoch: Int) {
        if (!isJobCurrent(epoch)) return
        busy = false
        documentBusy = false
        applyBusyChrome()
    }

    protected fun cancelCurrentJob() {
        jobs.cancel()
        busy = false
        documentBusy = false
        applyBusyChrome()
    }

    protected fun registerConfigCallback() {
        if (configCallback != null) return
        val cb = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) {
                handler.post { onOrientationOrDensityChanged() }
            }
            override fun onLowMemory() {}
            override fun onTrimMemory(level: Int) {}
        }
        configCallback = cb
        try { ctx.applicationContext.registerComponentCallbacks(cb) } catch (error: Exception) { AppLog.d("Panel", "Optional operation failed", error) }
    }

    protected fun unregisterConfigCallback() {
        val cb = configCallback ?: return
        configCallback = null
        try { ctx.applicationContext.unregisterComponentCallbacks(cb) } catch (error: Exception) { AppLog.d("Panel", "Optional operation failed", error) }
    }

    protected open fun onOrientationOrDensityChanged() {
        val root = rootView ?: return
        dismissPopups()
        root.requestLayout()
        refreshActiveScrollThumb()
        // Orientation changes may cause the host to overwrite pen exclusion areas after our last update.
        PenGuard.reassert()
    }

    protected fun applyPanelOrientation(orientation: Int) {
        ctx.currentActivity?.let { activity ->
            if (orientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED || activity is MainActivity) {
                if (activity.requestedOrientation != orientation) activity.requestedOrientation = orientation
            }
        }
        var current: View? = rootView
        while (current != null) {
            val windowView = current
            val params = windowView.layoutParams
            if (params is WindowManager.LayoutParams) {
                if (params.screenOrientation != orientation) {
                    params.screenOrientation = orientation
                    runCatching {
                        val manager = windowView.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                        manager.updateViewLayout(windowView, params)
                    }.onFailure { AppLog.w(TAG, "update host orientation failed", it) }
                }
                break
            }
            current = current.parent as? View
        }
    }

    protected fun statusLabel(s: String): String {
        val haystack = s.lowercase()
        val alert = listOf(
            "失败", "错误", "为空",
            "failed", "error", "empty", "denied", "invalid", "unable", "could not",
        ).any { it.lowercase() in haystack }
        return if (alert && !s.startsWith("[!]")) "[!] $s" else s
    }

    protected fun isNotePath(path: String): Boolean =
        path.matches(Regex(".*\\.(note|mark)$", RegexOption.IGNORE_CASE))

    protected fun isPdfPath(path: String): Boolean =
        path.matches(Regex(".*\\.pdf$", RegexOption.IGNORE_CASE))

    protected fun requestCurrentFile() {
        val requestId = ++currentFileRequestId
        module.requestCurrentDocument(requestId, owner = this@Panel)
    }

    protected fun baseName(p: String): String =
        (p.substringAfterLast('/')).replace(
            Regex("\\.(note|mark|pdf|epub|txt|docx|mobi|azw3|kf8|prc|md|markdown|cbz|zip|jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE),
            "",
        )

    protected fun nextDocumentOutput(
        sourcePath: String,
        extension: String,
        stem: String = baseName(sourcePath),
    ): File {
        val source = File(sourcePath)
        val directory = source.parentFile ?: File(PanelSurfaceHost.OUT_DIR)
        directory.mkdirs()
        val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        // Strip an existing date prefix before naming output from a previously converted file.
        val cleanStem = stem.replace(Regex("^(?:\\d{8}_)+"), "")
            .ifBlank { "document" }
        val prefix = "${date}_${cleanStem}"
        var candidate = File(directory, "$prefix.$extension")
        var index = 1
        while (candidate.exists()) {
            candidate = File(directory, "${prefix}_$index.$extension")
            index++
        }
        return candidate
    }

    /** Use <stem>.<extension> under EXPORT without a date prefix and handle filename collisions. */
    protected fun nextExportOutput(stem: String, extension: String): File {
        val directory = File(PanelSurfaceHost.OUT_DIR)
        var candidate = File(directory, "$stem.$extension")
        var index = 1
        while (candidate.exists()) {
            candidate = File(directory, "${stem}_$index.$extension")
            index++
        }
        return candidate
    }

    abstract val workflow: PanelWorkflow
    open val entrySection: Int get() = 1
    protected open val panelOrientation: Int get() = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    protected abstract fun buildContent(): View
    protected open fun loadSettings() = Unit
    protected open fun saveSettings() = Unit
    protected abstract fun clearContent(preserveDocumentSource: Boolean)
    protected open fun applyBusyChrome() = Unit
    protected open fun refreshActiveScrollThumb() = Unit
    internal open fun whenContentReady(action: () -> Unit) = action()
    protected open fun prepareEntry(entrySection: Int?) {}
    protected open fun onContentMounted() {}
    protected open fun onForegroundChanged(active: Boolean) {}
    abstract fun onCurrentFilePath(requestId: Int, path: String)
    /**
     * Apply the current file before [buildContent]. Returning false defers normal handling until
     * attachment.
     */
    protected open fun primeCurrentFile(path: String): Boolean = false
    abstract fun onCurrentFileError(requestId: Int, msg: String, fromPicker: Boolean = false)

    protected val TAG: String get() = javaClass.simpleName

    /** True while this panel takes the launcher's top pull for itself ([onTopPull]); otherwise the launcher
     *  handles it as usual. */
    open val interceptsTopPull: Boolean get() = false

    open fun onTopPull() = hide()
    open val isResultShowing: Boolean get() = false
    open val hasPendingOutput: Boolean get() = false
    open fun presentPendingOutput() = Unit
    protected open fun dismissPopups() = Unit
}
