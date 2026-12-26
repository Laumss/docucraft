package me.laumss.docucraft.print

import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.host.SupernoteSdkBridge
import me.laumss.docucraft.host.exportPdfPageWithAnnotations
import me.laumss.docucraft.host.exportPrecisePdf
import me.laumss.docucraft.host.exportRasterPage
import me.laumss.docucraft.host.noteLinkAreas
import me.laumss.docucraft.host.renderPlainPdf

/**
 * A session owns one in-flight job. Pages are zero-based and retain picker order.
 * Completion runs on main and returns a file for PDF output, or null for a submitted IPP job.
 */
class PrintSession internal constructor(
    private val sdkProvider: () -> SupernoteSdkBridge,
    private val post: (() -> Unit) -> Unit,
    private val prepare: (
        Options, IppPrintClient.PrinterConfig?, () -> Boolean, (Result<PrintTarget?>) -> Unit,
    ) -> Unit,
) {
    constructor(host: PanelSurfaceHost) : this(
        { host.sdkBridge },
        { action -> main.post(action) },
        { options, printer, stopped, ready -> host.preparePrint(options, printer, stopped, ready) },
    )

    data class Options(
        val pages: List<Pair<String, Int>>,
        val paper: String = "A4",
        val layout: String = "single",
        val landscape: Boolean = false,
        val marginMm: Int = PrintSheetLayout.DEFAULT_MARGIN_MM,
        val sides: String = "one-sided",
        val copies: Int = 1,
        val precise: Boolean = false,
        val ink: IntArray = IntArray(3),
        val noteText: Int = 0,
        val noteLink: Int = 0,
        val pdfText: Int = 0,
        val withoutAnnotations: Set<String> = emptySet(),
        val jobName: String = "Supernote",
    ) {
        internal val dpi get() = if (precise) PRINT_DPI_PRECISE else PRINT_DPI_FAST
        internal val rotateSheet get() = layout == "single" && landscape
        internal val mapped get() = InkColorRemap.isActive(ink) || noteText != 0 || noteLink != 0 || pdfText != 0

        internal fun snapshot(): Options {
            require(pages.isNotEmpty() && pages.all { (path, n) -> path.isNotBlank() && n >= 0 })
            require(ink.size == 3 && ink.all { it in 0..3 } && listOf(noteText, noteLink, pdfText).all { it in 0..3 })
            require(sides in setOf("one-sided", "two-sided-long-edge", "two-sided-short-edge"))
            PrintSheetLayout.sheetFor(paper, layout, rotateSheet, marginMm = marginMm)
            return copy(pages = expand(pages, copies), copies = 1, ink = ink.copyOf(),
                withoutAnnotations = withoutAnnotations.toSet())
        }
    }

    companion object {
        private val main by lazy { Handler(Looper.getMainLooper()) }
        const val VECTOR_TARGET_WIDTH = 2632
        const val VECTOR_PRECISE_WIDTH = 4000
        const val PDF_FAST_WIDTH = 1440
        const val PDF_PRECISE_WIDTH = 2400
        const val PRINT_DPI_FAST = 300
        const val PRINT_DPI_PRECISE = 600
        const val THUMBNAIL_TARGET_WIDTH = 720

        internal fun <T> expand(selection: List<T>, copies: Int): List<T> {
            require(copies in 1..99)
            return buildList { repeat(copies) { addAll(selection) } }
        }

        private fun targetColor(choice: Int) = InkColorRemap.TARGET_COLORS.getOrNull(choice)?.takeIf { it != 0 }
        private fun textMap(choice: Int) = if (choice in 1..3) IntArray(3) { choice } else null
    }

    private val sdk get() = sdkProvider()
    @Volatile private var active: Job? = null
    val isBusy get() = active != null

    /** Cancel before submission or between writes. No withdrawal is promised after printer receipt. */
    fun cancel() {
        val job = active ?: return
        job.cancelled.set(true)
        post { job.cancelPrompt() }
    }

    fun exportPdf(
        options: Options, output: File,
        status: (String) -> Unit = {}, done: (Result<File?>) -> Unit,
    ) = start(options, output, null, status, { _, answer -> answer(options.paper) }, done)

    /** A media mismatch asks the UI to pick a paper, or answer null to cancel. */
    fun print(
        options: Options, printer: IppPrintClient.PrinterConfig,
        status: (String) -> Unit = {},
        paperMismatch: (String, (String?) -> Unit) -> Unit = { _, answer -> answer(options.paper) },
        done: (Result<File?>) -> Unit,
    ) = start(options, null, printer, status, paperMismatch, done)

    @Synchronized private fun start(
        options: Options, output: File?, printer: IppPrintClient.PrinterConfig?,
        status: (String) -> Unit, paperMismatch: (String, (String?) -> Unit) -> Unit,
        done: (Result<File?>) -> Unit,
    ) {
        check(!isBusy)
        val job = Job(options.snapshot(), output, status, done)
        active = job
        post { job.begin(printer, paperMismatch) }
    }

    private inner class Job(
        private var options: Options,
        private val output: File?,
        private val status: (String) -> Unit,
        private val done: (Result<File?>) -> Unit,
    ) {
        val cancelled = AtomicBoolean()
        private val temporary = mutableListOf<File>()
        private var target: PrintTarget? = null
        private var notice = "sent_printer"
        private fun stopped() = cancelled.get() || active !== this
        private fun notifyStatus(text: String) { if (!stopped()) status(text) }

        private fun finish(result: Result<File?>) {
            if (active !== this) return
            active = null
            temporary.forEach { it.delete() }
            done(result)
        }

        private fun proceed(): Boolean {
            if (!stopped()) return true
            finish(Result.failure(CancellationException()))
            return false
        }

        private fun background(work: () -> Unit, next: () -> Unit) {
            Thread({
                PluginIdentity.claim()
                val result = runCatching {
                    Dirs.checkActive(::stopped)
                    work()
                }
                post { result.fold({ next() }, { finish(Result.failure(it)) }) }
            }, "DocuCraft-print").apply { isDaemon = true }.start()
        }

        // Only the main queue mutates prompt state. Once rendering has started,
        // cancellation waits for the worker to relinquish its files.
        private var waitingForPaper = false

        fun cancelPrompt() {
            if (!waitingForPaper) return
            waitingForPaper = false
            finish(Result.failure(CancellationException()))
        }

        fun begin(printer: IppPrintClient.PrinterConfig?, mismatch: (String, (String?) -> Unit) -> Unit) {
            if (!proceed()) return
            prepare(options, printer, ::stopped) { result ->
                post {
                    if (!proceed()) return@post
                    val device = result.getOrElse {
                        finish(Result.failure(it))
                        return@post
                    }
                    target = device
                    if (device != null && !device.color && options.mapped) {
                        notice = if (device.colorKnown) "sent_printer_mono" else "sent_printer_gray"
                        options = options.copy(ink = IntArray(3), noteText = 0, noteLink = 0, pdfText = 0)
                    }
                    val paper = device?.caps?.media?.let { mediaPaperName(it.keyword) }
                    if (paper == null || paper == options.paper) {
                        render()
                    } else {
                        waitingForPaper = true
                        mismatch(paper) { choice -> post { choosePaper(choice) } }
                    }
                }
            }
        }

        private fun choosePaper(choice: String?) {
            if (!waitingForPaper) return
            waitingForPaper = false
            if (choice == null) cancelled.set(true)
            else options = options.copy(paper = choice)
            render()
        }

        private fun temporaryFile(suffix: String) =
            Dirs.workFile("print_" + java.util.UUID.randomUUID() + suffix).also { temporary.add(it) }

        private fun render() {
            if (!proceed()) return
            val opts = options
            if (!opts.precise) {
                nextBitmap(mutableListOf(), mutableMapOf())
                return
            }
            val pdf = output ?: temporaryFile(".pdf")
            notifyStatus(Strings.t("layout_pdf_pages", opts.pages.size))
            sdk.exportPrecisePdf(
                opts.pages, opts.paper, opts.layout, pdf.path, opts.rotateSheet, opts.marginMm,
                opts.ink, targetColor(opts.noteText), targetColor(opts.noteLink), textMap(opts.pdfText),
                { it !in opts.withoutAnnotations }, ::stopped,
                { page, total -> notifyStatus(Strings.t("layout_pdf_pages", total) + " $page/$total") },
            ) { success, message ->
                when {
                    success && output != null -> finish(Result.success(output))
                    !proceed() -> Unit
                    !success -> finish(Result.failure(IllegalStateException(message)))
                    else -> deliver(emptyList(), pdf)
                }
            }
        }

        private fun nextBitmap(files: MutableList<String>, cache: MutableMap<Pair<String, Int>, String>) {
            if (!proceed()) return
            if (files.size == options.pages.size) {
                deliver(files, null)
                return
            }
            val key = options.pages[files.size]
            val (path, page) = key
            notifyStatus(Strings.t("export_page", File(path).nameWithoutExtension, page + 1, files.size + 1, options.pages.size))
            fun ready(rendered: String) {
                cache[key] = rendered
                files += rendered
                post { nextBitmap(files, cache) }
            }
            cache[key]?.let { ready(it); return }
            val png = temporaryFile(".png")
            fun rendered(ok: Boolean, message: String) {
                if (!proceed()) return
                if (!ok) {
                    finish(Result.failure(IllegalStateException(message)))
                    return
                }
                val links = textMap(options.noteLink)
                if (path.endsWith(".note", true) && (InkColorRemap.isActive(options.ink) || links != null)) {
                    sdk.noteLinkAreas(path, page) { areas ->
                        background({ InkColorRemap.remapFileSplit(png.path, options.ink, links, areas) }) { ready(png.path) }
                    }
                } else ready(png.path)
            }
            when {
                !path.endsWith(".pdf", true) -> sdk.exportRasterPage(path, page, png.path, ::rendered)
                path in options.withoutAnnotations -> background({
                    sdk.renderPlainPdf(path, page, png, PDF_FAST_WIDTH, textMap(options.pdfText))
                }) { ready(png.path) }
                else -> sdk.exportPdfPageWithAnnotations(path, page, png.path, ::rendered, VECTOR_TARGET_WIDTH,
                    options.ink, targetColor(options.pdfText), textMap(options.pdfText))
            }
        }

        private fun deliver(pngs: List<String>, pdf: File?) {
            if (!proceed()) return
            val device = target
            if (device == null) {
                background({
                    BitmapPdf.write(pngs, options.paper, options.layout, requireNotNull(output).path,
                        options.rotateSheet, options.marginMm, ::stopped)
                }) { finish(Result.success(output)) }
            } else {
                notifyStatus(Strings.t("raster_pages", options.pages.size, device.dpi(options.dpi)))
                background({
                    PrintDelivery(device, options, ::stopped, ::notifyStatus).send(pngs, pdf?.path)
                }) {
                    notifyStatus(Strings.t(notice, device.endpoint.host))
                    finish(Result.success(null))
                }
            }
        }
    }
}

private fun PanelSurfaceHost.preparePrint(
    options: PrintSession.Options,
    printer: IppPrintClient.PrinterConfig?,
    stopped: () -> Boolean,
    ready: (Result<PrintTarget?>) -> Unit,
) {
    ensureDocumentFilePermissions { canRead ->
        if (stopped()) {
            ready(Result.failure(CancellationException()))
        } else if (!canRead) {
            ready(Result.failure(SecurityException(Strings.t("perm_file_rw"))))
        } else if (printer == null) {
            ready(Result.success(null))
        } else ensureInternetPermission { granted ->
            if (stopped()) {
                ready(Result.failure(CancellationException()))
            } else if (!granted) {
                ready(Result.failure(SecurityException(Strings.t("perm_internet"))))
            } else IppPrintClient.queryPrinterCaps(printer) { caps, _ ->
                ready(runCatching {
                    printTargetFor(reactApplicationContext, printer, caps, options.dpi,
                        options.precise && !options.rotateSheet)
                })
            }
        }
    }
}
