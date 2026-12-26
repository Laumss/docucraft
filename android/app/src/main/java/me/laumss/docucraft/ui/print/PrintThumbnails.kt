package me.laumss.docucraft.ui.print

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.grid.ThumbnailCodec
import me.laumss.docucraft.grid.ThumbnailStore
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.host.PendingWorkQueue
import me.laumss.docucraft.host.exportPdfPageWithAnnotations
import me.laumss.docucraft.host.exportThumbnailPage
import me.laumss.docucraft.host.renderPlainPdf

/** Only one host render in flight. Skip detached cells before opening files and again at delivery. */
internal class PrintThumbnails(
    private val module: PanelSurfaceHost,
    private val renderHost: (String, Int, String, Int, Boolean, (Boolean, String) -> Unit) -> Unit =
        { path, page, png, width, ann, done ->
            val sdk = module.sdkBridge
            if (ann) sdk.exportPdfPageWithAnnotations(path, page, png, done, width, thumbnail = true)
            else sdk.exportThumbnailPage(path, page, png, width, done)
        },
) {
    private companion object {
        const val HOST_TIMEOUT_MS = 12_000L
        val pdf = Executors.newSingleThreadExecutor { Thread(it, "DocuCraft-print-pdf").apply { isDaemon = true } }
        val io = Executors.newSingleThreadExecutor { Thread(it, "DocuCraft-print-thumb").apply { isDaemon = true } }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val store by lazy {
        ThumbnailStore(module.pluginDir ?: module.reactApplicationContext.cacheDir.path)
    }
    @Volatile private var version = 0
    private var active: Request? = null
    private val requests = PendingWorkQueue<Request>()
    private val outstanding = mutableSetOf<Request>()
    val hasVisibleWork: Boolean get() = outstanding.any { it.visible() }

    private inner class Request(
        val file: PrintSource,
        val page: Int,
        val view: ImageView,
        val width: Int,
        val priority: Boolean,
    ) {
        val ann = file.pdf && file.includeAnnotations
        val generation = version
        lateinit var target: File
        val timeout = Runnable {
            if (active === this) {
                outstanding.remove(this)
                AppLog.w("PrintThumb", "Host thumbnail timed out: ${file.name} p${page + 1}")
                active = null
                next()
            }
        }
        fun visible() = generation == version && view.tag === this && view.isShown
    }

    init {
        io.execute {
            PluginIdentity.claim()
            runCatching { store.cleanupExpired() }.onFailure { AppLog.w("PrintThumb", "Cleanup failed", it) }
        }
    }

    fun load(file: PrintSource, page: Int, view: ImageView, width: Int, priority: Boolean = false) {
        val request = Request(file, page, view, ThumbnailCodec.widthFor(width), priority)
        view.tag = request
        outstanding.add(request)
        // Scope cards are attached as a batch. Every visible cell gets a cache lookup,
        // even while the host is processing a different file.
        handler.post { if (request.visible()) lookup(request) else outstanding.remove(request) }
    }

    fun invalidate() {
        version++
        requests.clear()
        outstanding.clear()
        active?.let { handler.removeCallbacks(it.timeout) }
        active = null
    }

    private fun lookup(request: Request) = with(request) {
        io.execute {
            PluginIdentity.claim()
            runCatching {
                target = store.pageFile(file.path, page, ann, width)
                val cached = if (target.length() > 0) ThumbnailCodec.decodeForView(target.path, width) else null
                handler.post {
                    when {
                        cached != null -> deliver(request, cached)
                        !visible() -> outstanding.remove(request)
                        file.pdf -> localPdf(request)
                        else -> enqueueHost(request)
                    }
                }
            }.onFailure {
                failed(request, it)
                handler.post { outstanding.remove(request) }
            }
        }
    }

    // Store the provisional PDF only under the plain key. A failed annotation request
    // keeps that image on screen and leaves the annotated key available for a retry.
    private fun localPdf(request: Request) = with(request) {
        val sdk = module.sdkBridge
        pdf.execute {
            if (generation != version) return@execute
            PluginIdentity.claim()
            val bitmap = runCatching {
                val base = if (ann) store.pageFile(file.path, page, false, width) else target
                val cached = if (base.length() > 0) ThumbnailCodec.decodeForView(base.path, width) else null
                cached ?: run {
                    val png = Dirs.workFile("thumb-${UUID.randomUUID()}.png")
                    try {
                        sdk.renderPlainPdf(file.path, page, png, width)
                        decode(png, base, width)
                    } finally {
                        png.delete()
                    }
                }
            }.onFailure { failed(request, it) }.getOrNull()
            handler.post {
                if (ann && visible()) {
                    if (bitmap != null) view.setImageBitmap(bitmap)
                    enqueueHost(request)
                } else deliver(request, bitmap)
            }
        }
    }

    private fun enqueueHost(request: Request) {
        requests.add(request, request.priority) {
            request.visible().also { if (!it) outstanding.remove(request) }
        }
        next()
    }

    private fun next() {
        if (active != null) return
        val request = requests.poll() ?: return
        active = request
        handler.postDelayed(request.timeout, HOST_TIMEOUT_MS)
        val png = Dirs.workFile("thumb-${UUID.randomUUID()}.png")
        fun rendered(ok: Boolean, message: String) {
            handler.post {
                if (active !== request) {
                    io.execute { PluginIdentity.claim(); png.delete() }
                    return@post
                }
                handler.removeCallbacks(request.timeout)
                active = null
                io.execute {
                    PluginIdentity.claim()
                    try {
                        check(ok) { message }
                        val bitmap = decode(png, request.target, request.width)
                        handler.post { deliver(request, bitmap) }
                    } catch (error: Exception) {
                        failed(request, error)
                        handler.post { outstanding.remove(request) }
                    } finally {
                        png.delete()
                    }
                }
                next()
            }
        }
        with(request) {
            try {
                renderHost(file.path, page, png.path, width, ann, ::rendered)
            } catch (error: Exception) {
                rendered(false, error.message.orEmpty())
            }
        }
    }

    private fun decode(png: File, target: File, width: Int): Bitmap {
        ThumbnailCodec.transcode(png.path, target, width)
        store.markCreated(target)
        return checkNotNull(ThumbnailCodec.decodeForView(target.path, width))
    }

    private fun failed(request: Request, error: Throwable) {
        AppLog.w("PrintThumb", "Thumbnail unavailable: ${request.file.name} p${request.page + 1}", error)
    }

    private fun deliver(request: Request, bitmap: Bitmap?) {
        outstanding.remove(request)
        if (bitmap == null) return
        if (request.visible()) request.view.setImageBitmap(bitmap) else bitmap.recycle()
    }
}
