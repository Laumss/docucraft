package me.laumss.docucraft.ui.print

import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.facebook.react.bridge.ReactApplicationContext
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.companion.CompanionClient
import me.laumss.docucraft.host.*
import me.laumss.docucraft.mosaic.MosaicLink
import me.laumss.docucraft.print.IppPrintClient
import me.laumss.docucraft.print.PdfAnnotationExporter
import me.laumss.docucraft.print.PrintSession
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.outputFile
import me.laumss.docucraft.ui.convert.ConversionProgressDialog
import me.laumss.docucraft.ui.picker.HcFilePickerDialog
import me.laumss.docucraft.ui.picker.PickerFormats
import me.laumss.docucraft.ui.widgets.HcPanelBar
import me.laumss.docucraft.ui.widgets.HcWidgets
import org.json.JSONObject

/** Note print opens in the page picker. Document export opens on the current PDF. */
internal class PrintPanel(ctx: ReactApplicationContext, module: PanelSurfaceHost, host: PanelHost) :
    Panel(ctx, module, host) {
    override val workflow = PanelWorkflow.PRINTING
    override val entrySection get() = if (document) 2 else 0
    private val document get() = host == PanelHost.DOCUMENT
    private val sdk get() = module.sdkBridge
    private val sources = mutableListOf<PrintSource>()
    private var active: PrintSource? = null
    private var editing: PrintSource? = null
    private var pickingPages = false
    private var loading = false
    private var linkGeneration = 0
    private var startedLinkGeneration = -1
    private var permissionGeneration = 0
    private var session: PrintSession? = null
    private var sendingToPrinter = false
    private var ui: Screen? = null
    /**
     * Mosaic's PDF ([MosaicLink]), taken from the host when the print entry opens. While set, the panel
     * prints only this file: no host file, no linked files. Cleared when the panel closes.
     */
    var externalSource: MosaicLink.PrintRequest? = null
        private set
    /** The external PDF is in [sources]; later host file answers leave the job alone. */
    private var externalLoaded = false
    /** Page count of the external PDF. A field so unit tests can answer without PdfRenderer. */
    private var countExternalPages: (String, (Int) -> Unit) -> Unit = { path, done -> readTotal(path, done) }

    private inner class Screen {
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.WHITE)
            setOnKeyListener { _, key, event ->
                if (key != KeyEvent.KEYCODE_BACK) false
                else {
                    if (event.action == KeyEvent.ACTION_UP) back()
                    true
                }
            }
        }
        val picker = HcFilePickerDialog(ctx, root)
        val printer = PrinterSelectDialog(ctx, root)
        val thumbs = PrintThumbnails(module)
        private val status = label().apply {
            gravity = Gravity.START
            maxLines = 2
            textSize = sp(13f)
            setPadding(0, 0, 0, 0)
        }
        private val footer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(HcWidgets.divider(ctx))
        }
        val progress = ConversionProgressDialog(ctx, root)
        // Keep printer receipts in settings while still showing file errors in the picker.
        private var messageForPicker = false
        var message = ""
            set(value) {
                field = value
                messageForPicker = pickingPages
            }
        var paperPrompt: View? = null
        val bar = HcPanelBar.buildTabs(ctx,
            listOf(t("tab_doc_convert"), t("tab_doc_export")),
            onSelect = ::selectTab,
            onClose = ::back, onAction = ::submit, advancedCloseLabel = t("cancel"),
        )
        private val settings = AppSettings.load(ctx)
        val options = PrintOptionsSection(ctx, root, settings.print, document, settings.general.enableCompanion,
            ::showPages, ::pickFiles, ::exportPdf, ::refresh)
        val pages = PrintSourceSection(ctx, root, document, thumbs, ::showScope, ::refresh,
            sources, options.dockSides)
        val scope = PrintDocumentScopeSheet(ctx, root, ::pickFiles,
            onOpen = { path ->
                active = sources.first { it.path == path }
                pages.show(active)
            },
            onToggle = { path ->
                val source = sources.first { it.path == path }
                source.included = !source.included
                if (source.included && source.selected.isEmpty()) source.selected.add(source.cover)
                pages.refresh()
                refreshScope()
            },
            loadCover = { path, view, width ->
                sources.firstOrNull { it.path == path }?.let { thumbs.load(it, it.cover, view, width) }
            },
        )

        init {
            footer.addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(28), dp(12), dp(28), dp(12))
                addView(status, LinearLayout.LayoutParams(0, -2, 1f))
                addView(options.exportActions)
            })
            if (!document) options.attachPrinter(printer.buildEmbedded(
                { !busy }, { discover(rescan = true) }, ::refresh))
            root.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(bar.view)
                addView(pages.view, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(options.view, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(footer)
            }, 0, FrameLayout.LayoutParams(-1, -1))
        }

        private fun selectTab(index: Int) {
            bar.setActiveTab(1)
            if (!busy && index == 0) {
                saveSettings()
                module.switchPanel(1)
            }
        }

        fun refreshStatus() {
            status.text = when {
                busy || progress.isShowing -> ""
                message.isNotEmpty() && messageForPicker == pickingPages -> message
                pickingPages || active == null -> ""
                options.editable -> t("export_ink_objects")
                else -> t("ready")
            }
            options.exportActions.visibility = if (pickingPages || options.editable) View.GONE else View.VISIBLE
            footer.visibility = if (status.text.isEmpty() && options.exportActions.visibility == View.GONE) View.GONE else View.VISIBLE
        }

        fun destroy() {
            progress.destroy()
            picker.destroy()
            printer.destroy()
            scope.dismiss()
            pages.destroy()
            options.destroy()
            thumbs.invalidate()
        }
    }

    private fun label() = TextView(ctx).apply {
        textSize = sp(14f)
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        setPadding(dp(15), dp(6), dp(15), dp(6))
    }

    private var startDocumentPrint = false

    override fun prepareEntry(entrySection: Int?) {
        if (!busy) module.takeExternalPrint()?.let { request ->
            // A new request replaces the job. The host file is not bound, so switching notes does not close it.
            externalSource = request
            externalLoaded = false
            boundDocumentPath = ""
            linkGeneration++
        }
        startDocumentPrint = document && !busy && entrySection == PanelRoute.DOCUMENT_PRINT_SECTION
        if (startDocumentPrint && ui != null) {
            if (pickingPages) showOptions(commit = false)
            ui?.options?.selectMode(false)
        }
        if (!busy && (!document || startDocumentPrint)) ui?.options?.resetPrintJob()
    }

    override fun buildContent(): View {
        pickingPages = !document
        val screen = Screen()
        ui = screen
        if (startDocumentPrint) screen.options.selectMode(false)
        if (pickingPages) screen.pages.show(active) else refresh()
        return screen.root
    }

    override fun onContentMounted() {
        if (!document) HcFilePickerDialog.prewarm(emptySet(), PickerFormats.printable)
        if (pickingPages) ui?.pages?.show(active)
        status(t("reading_pages"))
    }

    override fun loadSettings() {
        ui?.options?.showCompanion(AppSettings.load(ctx).general.enableCompanion)
    }

    override fun saveSettings() {
        val prefs = ui?.options?.prefs ?: return
        val settings = AppSettings.load(ctx)
        // Job choices are temporary. Only persist paper, margins and rendering preferences.
        val saved = prefs.copy(
            perSheet = settings.print.perSheet, reverse = settings.print.reverse,
            copies = settings.print.copies, duplex = settings.print.duplex,
            noteBlank = false, noteLandscape = false, pdfLandscape = settings.print.pdfLandscape,
        )
        settings.copy(print = saved).save(ctx)
    }

    private fun refresh() {
        val screen = ui ?: return
        screen.pages.view.visibility = if (pickingPages) View.VISIBLE else View.GONE
        screen.options.view.visibility = if (pickingPages) View.GONE else View.VISIBLE
        screen.bar.setSingleTitle(when {
            !document -> t("tab_note_print")
            pickingPages -> t("pick_print_pages")
            else -> null
        })
        screen.bar.setAdvancedMode(document && pickingPages)
        screen.bar.setActiveTab(1)
        val enabled = when {
            busy || loading -> false
            pickingPages && document -> editing?.selected?.isNotEmpty() == true
            document && screen.options.editable -> active?.pdf == true
            !document && !pickingPages && screen.printer.selectedConfig == null -> false
            else -> sources.any { it.included && it.selected.isNotEmpty() }
        }
        val label = when {
            busy -> "processing"
            pickingPages -> "confirm"
            screen.options.editable -> "export_pdf"
            document -> "printer"
            else -> "print"
        }
        screen.bar.setAction(t(label), visible = true, enabled = enabled)
        if (!pickingPages) screen.options.summarize(sources)
        screen.refreshStatus()
    }

    private fun status(text: String) {
        val screen = ui ?: return
        screen.message = statusLabel(text)
        if (busy) screen.progress.setStatus(screen.message) else screen.refreshStatus()
    }

    private fun showPages() {
        val screen = ui ?: return
        if (busy || loading) return
        if (document && active == null) return pickFiles()
        permissionGeneration++
        screen.printer.dismiss()
        editing = if (document) active?.draft() else null
        pickingPages = true
        screen.pages.show(editing ?: active)
    }

    private fun showOptions(commit: Boolean) {
        if (document && commit) editing?.let {
            if (it.selected.isEmpty()) return
            sources.clear()
            sources.add(it)
            active = it
        }
        ui?.options?.finishPageSelection(commit)
        editing = null
        pickingPages = false
        ui?.pages?.pause()
        ui?.thumbs?.invalidate()
        refresh()
        if (!document) discover()
    }

    private fun showScope() {
        val screen = ui ?: return
        if (document || busy || loading) return
        screen.scope.show(sources.map { it.scopeItem() }, active?.path)
        // Ordinary page selection needs only host PNGs. Discover linked files on demand
        // when the scope opens, after its covers and the current page grid have settled.
        screen.root.post {
            if (ui === screen && screen.root.isShown && screen.scope.isShowing &&
                externalSource == null && startedLinkGeneration != linkGeneration
            ) sources.firstOrNull()?.let(::scanLinks)
        }
    }

    private fun refreshScope() {
        if (ui?.scope?.isShowing == true) ui?.scope?.update(sources.map { it.scopeItem() }, active?.path)
    }

    override fun onCurrentFilePath(requestId: Int, path: String) {
        if (requestId != currentFileRequestId || !isShowing || busy) return
        externalSource?.let { return showExternal(requestId, it) }
        val previous = boundDocumentPath
        boundDocumentPath = path
        if (previous == path && sources.isNotEmpty()) {
            loading = false
            refresh()
            return
        }
        if (previous.isNotEmpty() && previous != path) {
            sources.clear()
            active = null
            editing = null
            linkGeneration++
            ui?.pages?.show(null)
        }
        if (document && !isPdfPath(path) || !document && !isNotePath(path)) {
            return onCurrentFileError(requestId, t(if (document) "need_pdf" else "empty_sources"))
        }
        loading = true
        refresh()
        sdk.getCurrentDocumentDetails(path) { total, page, error ->
            if (requestId != currentFileRequestId || !isShowing) return@getCurrentDocumentDetails
            if (total <= 0 || error != null) {
                onCurrentFileError(requestId, error ?: t("read_pages_failed"))
                return@getCurrentDocumentDetails
            }
            loading = false
            val source = PrintSource(path, total, page)
            sources.clear()
            sources.add(source)
            active = source
            status("")
            if (pickingPages) ui?.pages?.show(source) else refresh()
        }
    }

    override fun onCurrentFileError(requestId: Int, msg: String, fromPicker: Boolean) {
        if (requestId != currentFileRequestId || !isShowing) return
        // The external PDF does not need the host file.
        val external = externalSource
        if (external != null && !externalLoaded) return showExternal(requestId, external)
        loading = false
        status(msg)
        refresh()
    }

    /** The external PDF is the whole job, every page selected. Once loaded, host file answers only refresh. */
    private fun showExternal(requestId: Int, request: MosaicLink.PrintRequest) {
        if (externalLoaded) {
            loading = false
            refresh()
            return
        }
        sources.clear()
        active = null
        editing = null
        linkGeneration++
        ui?.pages?.show(null)
        loading = true
        refresh()
        countExternalPages(request.input) count@{ total ->
            if (requestId != currentFileRequestId || !isShowing || externalSource !== request) return@count
            loading = false
            if (total <= 0) {
                status(t("read_pages_failed"))
                refresh()
                return@count
            }
            val source = PrintSource(request.input, total, 0, request.title, external = true).apply { preset("all") }
            sources.add(source)
            active = source
            externalLoaded = true
            status("")
            if (pickingPages) ui?.pages?.show(source) else refresh()
        }
    }

    private fun scanLinks(source: PrintSource) {
        val generation = ++linkGeneration
        startedLinkGeneration = generation
        var pending = 0
        fun current(id: Int) = id == linkGeneration && isShowing && isForegroundActive &&
            sources.size < PickerFormats.MAX_DOCUMENTS
        sdk.scanLinks(source.path, source.total, generation, ::current, onLink = { path, page ->
            if (current(generation) && sources.size + pending < PickerFormats.MAX_DOCUMENTS && PickerFormats.matches(path, PickerFormats.printable) &&
                sources.none { it.path == path } && File(path).isFile) {
                pending++
                readTotal(path) { total ->
                    pending--
                    if (current(generation) && total > 0 && sources.none { it.path == path }) {
                        sources.add(PrintSource(path, total, page).apply { included = false })
                        refreshScope()
                        if (!busy && !loading) status(t("found_link", baseName(path)))
                    }
                }
            }
        }, isPaused = {
            val screen = ui
            busy || loading || !pickingPages || screen == null || !screen.root.isShown || !screen.scope.isShowing ||
                screen.thumbs.hasVisibleWork || screen.picker.isShowing || sources.size + pending >= PickerFormats.MAX_DOCUMENTS
        })
    }

    private fun <T> readPdf(path: String, read: (PdfRenderer) -> T): T =
        ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use(read)
        }

    private fun readTotal(path: String, done: (Int) -> Unit) {
        if (isPdfPath(path)) {
            background({ readPdf(path) { it.pageCount } }) { done(it.getOrDefault(0)) }
        } else sdk.getNoteTotalPageNum(path) { count, _ -> done(count ?: 0) }
    }

    private fun pickFiles() {
        val screen = ui ?: return
        if (busy || loading) return
        val ticket = ++permissionGeneration
        module.ensureDocumentFilePermissions { granted ->
            if (ticket != permissionGeneration || ui !== screen || !isForegroundActive) return@ensureDocumentFilePermissions
            if (!granted) {
                status(t("perm_file_rw"))
                return@ensureDocumentFilePermissions
            }
            screen.picker.show(
                title = t(if (document) "doc_source" else "pick_note_title"),
                docExtensions = if (document) setOf("pdf") else PickerFormats.printable,
                allowDocMulti = !document, emptyHint = t(if (document) "need_pdf" else "pick_note_hint"),
                existingDocuments = if (document) emptySet() else sources
                    .filter { it === sources.first() || it.included }.mapTo(mutableSetOf()) { it.path },
                onCancel = { if (!document) showScope() },
            ) { paths -> addFiles(paths.distinct()) }
        }
    }

    /** Read metadata serially, preserving the order of the user's picks even with asynchronous SDK calls. */
    private fun addFiles(paths: List<String>) {
        val request = ++currentFileRequestId
        loading = true
        refresh()
        status(t("checking_file_perm"))
        module.invalidateDocumentFilePermissions()
        module.ensureDocumentFilePermissions { granted ->
            if (request != currentFileRequestId || !isShowing) return@ensureDocumentFilePermissions
            if (!granted) {
                onCurrentFileError(request, t("perm_file_rw"))
                return@ensureDocumentFilePermissions
            }
            status(t("reading_pages"))
            var first: PrintSource? = null
            val failed = mutableListOf<String>()
            var limited = false
            fun next(index: Int) {
                val path = paths.getOrNull(index)
                if (path == null) {
                    loading = false
                    first?.let { active = it }
                    status(when {
                        limited -> t("pick_max_docs", PickerFormats.MAX_DOCUMENTS)
                        failed.isNotEmpty() -> t("read_failed", failed.joinToString())
                        else -> ""
                    })
                    if (pickingPages) ui?.pages?.show(active) else refresh()
                    return
                }
                // Keep the host file and explicit picks ahead of unchecked link suggestions.
                val full = !document && sources.size >= PickerFormats.MAX_DOCUMENTS && sources.none { it.path == path }
                val replace = if (full) sources.drop(1).lastOrNull { !it.included && it.path !in paths } else null
                if (full && replace == null) {
                    limited = true
                    next(index + 1)
                    return
                }
                readTotal(path) { total ->
                    if (request != currentFileRequestId || !isShowing) return@readTotal
                    if (total <= 0) failed += File(path).name
                    else {
                        if (document) sources.clear()
                        if (replace != null) sources.remove(replace)
                        val indexInJob = sources.indexOfFirst { it.path == path }
                        val old = sources.getOrNull(indexInJob)
                        val source = old?.takeIf { it.total == total } ?: PrintSource(path, total, 0)
                        if (indexInJob < 0) sources.add(source) else sources[indexInJob] = source
                        source.included = true
                        if (source.selected.isEmpty()) source.selected.add(source.cover)
                        if (first == null) first = source
                    }
                    next(index + 1)
                }
            }
            next(0)
        }
    }

    private fun discover(rescan: Boolean = false) {
        val screen = ui ?: return
        if (pickingPages || busy || !isForegroundActive) return
        val ticket = ++permissionGeneration
        module.ensureInternetPermission { granted ->
            if (ticket != permissionGeneration || ui !== screen || !isForegroundActive || busy) return@ensureInternetPermission
            when {
                !granted -> status(t("no_net_printer"))
                document -> screen.printer.show(::print)
                else -> screen.printer.startEmbedded(rescan)
            }
        }
    }

    private fun submit() {
        val screen = ui ?: return
        if (busy || loading) return
        when {
            pickingPages -> showOptions(commit = true)
            screen.options.editable -> exportEditable()
            document -> discover()
            else -> screen.printer.selectedConfig?.let(::print) ?: discover(rescan = true)
        }
    }

    private fun print(printer: IppPrintClient.PrinterConfig) {
        val screen = ui ?: return
        if (busy || loading || !isForegroundActive) return
        val options = screen.options.prefs.options(sources, document)
        if (options.pages.isEmpty()) return status(t("no_pages"))
        sendingToPrinter = true
        val id = beginJob(document)
        status(t("checking_printer_paper"))
        session = PrintSession(module).also { task ->
            task.print(options, printer, { update(id, it) }, paperMismatch = { actual, reply ->
                if (live(id) && isForegroundActive) paperChoice(screen, actual, options.paper, reply)
                else reply(null)
            }) { result ->
                if (!live(id)) return@print
                session = null
                sendingToPrinter = false
                removePaperPrompt()
                result.exceptionOrNull()?.let { reportFailure(it, "print_failed") }
                endJob(id)
            }
        }
    }

    private fun paperChoice(screen: Screen, actual: String, requested: String, reply: (String?) -> Unit) {
        val dialog = FrameLayout(ctx)
        fun answer(choice: String?) {
            if (screen.paperPrompt !== dialog) return
            removePaperPrompt()
            if (choice != null) {
                screen.options.selectPaper(choice)
                screen.progress.show(screen.message, t("printing_title"), ::cancel)
            }
            reply(choice)
        }
        dialog.setOnClickListener { answer(null) }
        dialog.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            HcWidgets.applyPanelCard(this)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(label().apply { text = t("printer_paper_mismatch", actual, requested) })
            addView(HcWidgets.textLink(ctx, t("use_printer_paper")) { answer(actual) })
            addView(HcWidgets.textLink(ctx, t("keep_page_paper")) { answer(requested) })
            addView(HcWidgets.textLink(ctx, t("cancel")) { answer(null) })
        }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            marginStart = dp(42)
            marginEnd = dp(42)
        })
        screen.progress.dismiss()
        screen.paperPrompt = dialog
        screen.root.addView(dialog, FrameLayout.LayoutParams(-1, -1))
    }

    private fun removePaperPrompt() {
        val screen = ui ?: return
        screen.paperPrompt?.let { screen.root.removeView(it) }
        screen.paperPrompt = null
    }

    private fun pdfOutput(source: PrintSource) = AppSettings.load(ctx).general.outputFile(
        File(source.path), File(PanelSurfaceHost.OUT_DIR), "pdf", temporary = source.external,
    )
    private fun exportPdf(sendToPc: Boolean) {
        val screen = ui ?: return
        if (busy || loading) return
        val options = screen.options.prefs.options(sources, document).copy(copies = 1)
        if (options.pages.isEmpty()) return status(t("no_pages"))
        if (sendToPc && (!AppSettings.load(ctx).general.enableCompanion || CompanionClient.getBoundPeer(ctx) == null))
            return status(t("need_bind_pc"))
        val id = beginJob(document)
        val output = pdfOutput(sources.first { it.included && it.selected.isNotEmpty() })
        status(t("layout_pdf_pages", options.pages.size))
        session = PrintSession(module).also { task ->
            task.exportPdf(options, output, { update(id, it) }) { result ->
                if (!live(id)) return@exportPdf
                session = null
                result.fold({
                    if (sendToPc) send(id, output) else open(id, output, "pdf_ready")
                }, { fail(id, it, "export_failed") })
            }
        }
    }

    private fun send(id: Int, pdf: File) {
        status(t("uploading_pc"))
        module.ensureInternetPermission { granted ->
            if (!live(id)) return@ensureInternetPermission
            if (!granted) {
                fail(id, SecurityException(t("perm_internet")), "export_failed")
                return@ensureInternetPermission
            }
            background({
                check(AppSettings.load(ctx).general.enableCompanion)
                val peer = requireNotNull(CompanionClient.getBoundPeer(ctx))
                CompanionClient.submit(peer, pdf, null, "pdf", JSONObject(), emptyMap(), { !live(id) }) { _, percent ->
                    update(id, t("uploading_pc") + " $percent%")
                }
                peer.name
            }) { result ->
                if (!live(id)) return@background
                result.fold({ status(t("sent_to", it)) }, { reportFailure(it, "export_failed") })
                endJob(id)
            }
        }
    }

    /** The annotation writer has no cancellation hook. Publish its private result only for a live job. */
    private fun exportEditable() {
        val screen = ui ?: return
        val file = active?.takeIf { it.pdf } ?: return status(t("need_pdf"))
        val prefs = screen.options.prefs
        val id = beginJob(document = true)
        status(t("reading_annotations"))
        module.ensureDocumentFilePermissions { granted ->
            if (!live(id)) return@ensureDocumentFilePermissions
            if (!granted) {
                fail(id, SecurityException(t("perm_file_rw")), "annotation_export_failed")
                return@ensureDocumentFilePermissions
            }
            sdk.collectDocumentAnnotations(file.path) { pages, error ->
                if (!live(id)) return@collectDocumentAnnotations
                if (pages == null) {
                    fail(id, IllegalStateException(error ?: t("read_ann_failed")), "annotation_export_failed")
                    return@collectDocumentAnnotations
                }
                val cache = Dirs.cache(ctx, "annotations")
                val staged = File(cache, "${UUID.randomUUID()}.pdf")
                val output = pdfOutput(file)
                PdfAnnotationExporter.export(file.path, staged.path, cache, pages,
                    author = prefs.author, markerOpacity = prefs.opacity, inkMap = prefs.inkMap()) { ok, message ->
                    background({
                        try {
                            Dirs.checkActive { !live(id) }
                            check(ok) { message ?: t("ann_export_failed_short") }
                            Dirs.publish(output, { !live(id) }) { temp ->
                                staged.inputStream().use { input ->
                                    temp.outputStream().use { out -> Dirs.copy(input, out) { !live(id) } }
                                }
                            }
                        } finally {
                            staged.delete()
                        }
                    }) { result ->
                        if (!live(id)) return@background
                        result.fold({ open(id, output, "annotation_pdf_done") },
                            { fail(id, it, "annotation_export_failed") })
                    }
                }
            }
        }
    }

    private fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        Thread({
            PluginIdentity.claim()
            val result = runCatching(work)
            handler.post { done(result) }
        }, "DocuCraft-output").apply { isDaemon = true }.start()
    }

    private fun live(id: Int) = busy && isJobCurrent(id)

    private fun update(id: Int, text: String) = runOnMain { if (live(id)) status(text) }

    private fun open(id: Int, file: File, label: String) {
        status(t(label) + " · " + file.name)
        endJob(id)
        if (!isForegroundActive) return
        suspendForHostUi(HostUiReason.READER)
        module.openGeneratedFile(file.path, this)
    }

    private fun reportFailure(failure: Throwable, key: String) {
        if (failure is CancellationException) return status(t("bi_cancelled"))
        val screen = ui ?: return
        val detail = failure.message?.takeIf { it.isNotBlank() } ?: t("unknown_error")
        screen.message = "[!] ${t(key)} · $detail"
        screen.progress.setStatus(detail)
        screen.progress.markFailed(t(key), screen::refreshStatus)
    }

    private fun fail(id: Int, error: Throwable, key: String) {
        reportFailure(error, key)
        endJob(id)
    }

    override fun applyBusyChrome() {
        val screen = ui ?: return
        if (busy) {
            permissionGeneration++
            saveSettings()
            screen.progress.show("", t(if (sendingToPrinter) "printing_title" else "exporting_title"), ::cancel)
        } else {
            screen.progress.dismissIfRunning()
        }
        refresh()
    }

    private fun cancel() {
        if (!busy) return
        session?.cancel()
        session = null
        removePaperPrompt()
        cancelCurrentJob()
        status(t(if (sendingToPrinter) "print_cancel_requested" else "bi_cancelled"))
        sendingToPrinter = false
    }

    private fun back() {
        val screen = ui ?: return
        when {
            busy -> cancel()
            screen.progress.isShowing -> screen.progress.dismiss()
            screen.picker.isShowing -> screen.picker.handleBack()
            screen.printer.isManualInputShowing -> screen.printer.dismissManualInput()
            document && screen.printer.isShowing -> screen.printer.dismiss()
            screen.scope.isShowing -> screen.scope.dismiss()
            screen.options.dismissDialog() || screen.pages.dismissDialog() -> Unit
            document && pickingPages -> showOptions(commit = false)
            !document && !pickingPages -> showPages()
            else -> hide()
        }
    }

    override fun onTopPull() = back()

    override fun onForegroundChanged(active: Boolean) {
        ui?.picker?.onForegroundChanged(active)
        val screen = ui ?: return
        if (active) {
            loadSettings()
            if (pickingPages) screen.pages.show(editing ?: this.active)
            else if (!document && !busy) discover()
            if (screen.scope.isShowing && !document && externalSource == null) sources.firstOrNull()?.let(::scanLinks)
        } else {
            permissionGeneration++
            linkGeneration++
            if (screen.paperPrompt != null) cancel()
            screen.printer.dismiss()
            screen.pages.pause()
            screen.thumbs.invalidate()
            dismissPopups()
        }
    }

    override fun dismissPopups() = HcWidgets.dismissAllSelectPopups()
    override fun refreshActiveScrollThumb() { ui?.options?.refresh() }

    override fun clearContent(preserveDocumentSource: Boolean) {
        session?.cancel()
        session = null
        sendingToPrinter = false
        permissionGeneration++
        linkGeneration++
        loading = false
        editing = null
        ui?.destroy()
        ui = null
        sources.clear()
        active = null
        externalSource = null
        externalLoaded = false
    }
}
