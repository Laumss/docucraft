package me.laumss.docucraft.ui.convert

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.*
import android.widget.*
import me.laumss.docucraft.common.*
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.host.*
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.translate.*
import me.laumss.docucraft.ui.picker.*
import me.laumss.docucraft.ui.widgets.*
import java.io.File

internal class ConversionPanel(ctx: PanelContext, module: PanelSurfaceHost, host: PanelHost) :
    Panel(ctx, module, host) {
    override val workflow = PanelWorkflow.CONVERSION
    override val retainJobsOnHide = true
    private val session = ConversionSession()
    private val selection = WorkQueue("DocuCraft-source")
    private val worker = ConversionWorker(module, handler)
    private var storedPrefs = AppSettings.load(ctx)
    private val prefs: AppSettings
        get() {
            val layout = storedPrefs.layoutFor(current?.mode ?: preview.sampleMode)
            return if (layout === storedPrefs.convert) storedPrefs else storedPrefs.copy(convert = layout)
        }
    private val history = SourceHistory(ctx)
    private var items = emptyList<ConversionItem>()
    private var index = 0
    private val current get() = items.getOrNull(index)
    private val device: Pair<Int, Int>
        get() {
            val dm = ctx.resources.displayMetrics
            return minOf(dm.widthPixels, dm.heightPixels) to maxOf(dm.widthPixels, dm.heightPixels)
        }
    private var translation = false
    private var takeCurrent = true
    private var remote = false
    private var detailMode = false
    private var zoomMode = PreviewZoomMode.NORMAL
    private var surfaceLandscape: Boolean? = null
    private var selectedFineItem: FineTuneItem? = null
    private var previewPreserved = false
    private var hiddenWhileBusy = false
    private var savedLoupeCenter: Pair<Float, Float>? = null
    private var loading = false
    private var status = ""
    private var service = ""
    private var pending: ConversionBatch.PendingOutput? = null
    private var last: File? = null
    private var dialogVisible = false
    private var retry: Retry? = null
    private var previous: SourceHistory.Source? = null
    private var picker: HcFilePickerDialog? = null
    private var progress: ConversionProgressDialog? = null
    private var bar: HcPanelBar.Handle? = null
    private var body: HcScrollHost? = null
    private var layout: ConversionLayout? = null
    private var chapters: ScopeSelection? = null
    private var fontModal: FontAdjustDialog? = null
    private var savePresetDialog: SavePresetDialog? = null
    private var exportSheet: ExportOptionsSheet? = null
    private var fullscreen: FullscreenPreviewOverlay? = null
    private var bgEditor: BackgroundImageEditor? = null
    private var bgEditorView: View? = null
    private val notices = SourceNotices(
        current = { current?.takeIf { isShowing && isForegroundActive && !isSuspended && !session.isBusy &&
            !loading && !dialogVisible && exportSheet == null && savePresetDialog == null &&
            fontModal == null && chapters == null && picker?.isShowing != true } },
        confirm = module::showConfirmDialog, enableOcr = ::enableOcr,
        switchComic = { selectTab(Tab.COMIC) }, changeFile = ::pick,
    )
    private fun enableOcr(item: ConversionItem) = change(ConversionItem(item.paths, item.mode, item.scope, true, item.ignoreText))
    private val preview = ConversionPreviewController(
        ctx, handler,
        currentItem = { current },
        readSettings = { prefs },
        deviceSize = { device },
        isDetailMode = { detailMode },
        isLandscape = { landscape() },
        isLoupeMode = { zoomMode.isLoupe },
        isFullscreen = { fullscreen != null },
        isRemote = { remote },
        boundDocPath = { boundDocumentPath },
        hostFrame = { frame },
        onShowChapters = { chapters = it },
        onEnableOcr = ::enableOcr, notices = notices,
        onComicOutlined = ::onComicOutlined,
        onSheetChanged = { revealDocument(); syncFullscreen() },
    )
    private val drag = DragA2(ctx) { rootView }
    private val loupeAuto = DragFullAuto.onMain(ctx, "preview-loupe")
    private val frame get() = rootView as? ConversionFrame
    private data class Retry(val count: Int, val message: String, val answer: (Boolean) -> Unit)

    override fun loadSettings() {
        storedPrefs = AppSettings.load(ctx)
        if (!prefs.general.enableCompanion) remote = false
        if (isShowing) redraw()
    }

    // Other panels may have changed their settings while this task was in the background.
    private fun commit(value: AppSettings) {
        storedPrefs = PanelActions.persistParameters(AppSettings.load(ctx), value).also { it.save(ctx) }
    }

    override fun saveSettings() = Unit
    override fun whenContentReady(action: () -> Unit) = frame?.whenReady(action) ?: action()
    override fun buildContent(): View {
        val root = ConversionFrame(ctx, back = {
            if (picker?.isShowing == true) picker?.handleBack()
            else if (!closeOverlay()) hide()
        }) { wide ->
            surfaceLandscape = wide
            if (layout?.isLandscapeLayout != wide) handler.post {
                if (layout != null && layout?.isLandscapeLayout != wide) {
                    layout?.orient(wide)
                    layout?.footer?.minimumHeight = 0
                    redraw()
                    if (!awaitingSource && !session.isBusy) preview.rerenderCurrent()
                    syncFullscreen()
                    module.panelSurface()?.layoutContentNow() ?: rootView?.requestLayout()
                }
            }
        }
        val restored = previewPreserved && (session.isBusy || preview.hasContent())
        if (!session.isBusy && !restored && (awaitingSource || current != null)) awaitPreview(root, false)
        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val header = HcPanelBar.buildTabs(
            ctx, listOf(t("tab_doc_convert"), t("tab_doc_export")),
            { page -> if (page == 1 && !session.isBusy) module.switchPanel(2) else bar?.setActiveTab(0) },
            { hide() }, { openExportOptions() },
            actionLabel = t("output"), actionVisible = true
        )
        bar = header
        column.addView(header.view)
        val split = ConversionLayout(
            ctx,
            onLoupeDrag = ::setLoupeAutoRefresh,
            onPrevPage = { preview.stepPrevious(twoPageStep = preview.isShowingTwoPages()) },
            onNextPage = { preview.stepNext(twoPageStep = preview.isShowingTwoPages()) },
        ).apply {
            orient(landscape())
            loupeButton.setOnClickListener {
                val controller = this@ConversionPanel.preview
                val paired = controller.wantsTwoPages()
                zoomMode = zoomMode.next()
                redraw()
                if (paired != controller.wantsTwoPages()) controller.refresh()
            }
            fullscreenButton.setOnClickListener { openFullscreen() }
            fontButton.setOnClickListener { openFontModal() }
        }
        layout = split
        body = split.controls
        column.addView(split.view, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        picker = HcFilePickerDialog(ctx, root)
        progress = ConversionProgressDialog(ctx, root)
        preview.attach(split)
        redraw(false)
        if (restored && zoomMode.isLoupe) savedLoupeCenter?.let { (cx, cy) -> split.loupe.setCenter(cx, cy) }
        if (!awaitingSource && !session.isBusy && !restored) preview.refresh()
        return root
    }

    private val awaitingSource get() = loading || (takeCurrent && host == PanelHost.DOCUMENT && current == null)

    // A pending frame consumes every tap. Limit that hold to the preview's
    // loading-indicator delay, including while waiting for a host page number.
    private val releasePreviewHold = Runnable {
        if (frame?.holding == true) preview.discardPreviousSource()
        revealDocument()
    }

    private fun awaitPreview(target: ConversionFrame, keep: Boolean) {
        target.awaitPreview(keep)
        handler.removeCallbacks(releasePreviewHold)
        handler.postDelayed(releasePreviewHold, 400)
    }

    private fun revealDocument() {
        handler.removeCallbacks(releasePreviewHold)
        if (frame?.reveal() == true) {
            redraw(false)
            module.panelSurface()?.layoutContentNow()
        }
    }

    private fun landscape(): Boolean {
        surfaceLandscape?.let { return it }
        val r = rootView
        if (r != null && r.width > 0 && r.height > 0) return r.width > r.height
        val surface = module.panelSurface()
        if (surface != null && surface.width > 0 && surface.height > 0) return surface.width > surface.height
        return configLandscape(ctx, rootView)
    }

    override fun onOrientationOrDensityChanged() {
        surfaceLandscape = configLandscape(ctx, rootView)
        layout?.orient(landscape())
        layout?.footer?.minimumHeight = 0
        super.onOrientationOrDensityChanged()
        redraw()
        if (!awaitingSource && !session.isBusy) preview.rerenderCurrent()
        syncFullscreen()
        module.panelSurface()?.layoutContentNow()
    }

    override fun onContentMounted() {
        val surface = module.panelSurface()
        if (surface != null && surface.width > 0 && surface.height > 0) {
            surfaceLandscape = surface.width > surface.height
        }
        layout?.orient(landscape())
        val restored = previewPreserved && (session.isBusy || preview.hasContent())
        previewPreserved = false
        hiddenWhileBusy = false
        savedLoupeCenter = null
        if (session.isBusy) showBusy()
        if (hasPendingOutput) module.requestConversionResult()
        HcFilePickerDialog.prewarm(PickerFormats.images, PickerFormats.documents)
        if (previous == null) previous = history.previous(boundDocumentPath)
        redraw()
        if (!awaitingSource && !session.isBusy && !restored) preview.refresh()
    }

    override fun onForegroundChanged(active: Boolean) {
        picker?.onForegroundChanged(active)
        if (!active) {
            endDrag()
            bgEditor?.pause()
        }
        if (active && isShowing) {
            loadSettings()
            if (session.isBusy) showBusy()
            if (hasPendingOutput) module.requestConversionResult()
        }
    }

    /** Hand the refresh back to the host; the next change renders the preview again. */
    private fun endDrag() {
        drag.set(false)
        layout?.loupe?.cancelDrag()
        loupeAuto.endNow()
        preview.dragging = false
    }

    private fun setLoupeAutoRefresh(active: Boolean) {
        if (active) loupeAuto.begin() else loupeAuto.end()
    }

    override fun clearContent(preserveDocumentSource: Boolean) {
        extraction?.let { it.stop(); selection.invalidate(); loading = false }
        extraction = null
        closeBgEditor()
        closeFullscreen()
        closeFontModal()
        closeSavePreset()
        closeExportSheet()
        chapters = null
        val preserve = preserveDocumentSource || session.isBusy
        savedLoupeCenter = if (preserve && zoomMode.isLoupe) layout?.loupe?.viewportCenter() else null
        if (!preserve) {
            detailMode = false
            zoomMode = PreviewZoomMode.NORMAL
            selectedFineItem = null
        }
        endDrag()
        handler.removeCallbacks(releasePreviewHold)
        preview.detach(preserveState = preserve)
        previewPreserved = preserve
        hiddenWhileBusy = session.isBusy
        layout = null
        picker?.destroy()
        picker = null
        progress?.destroy()
        progress = null
        bar = null
        body = null
        if (!preserve) {
            selection.invalidate()
            loading = false
            items = emptyList()
            translation = false
            takeCurrent = true
        }
    }

    override fun refreshActiveScrollThumb() { body?.refreshThumb() }

    override fun applyBusyChrome() {
        val label = when {
            session.isBusy -> t("converting")
            items.size > 1 -> t("convert_n", items.size)
            current?.mode == Mode.COMIC -> t("generate_cbz")
            current?.mode == Mode.BILINGUAL_PDF || current?.mode == Mode.BILINGUAL_TXT -> t("gen_action_bilingual")
            else -> t("generate_pdf")
        }
        bar?.setAction(label, true, items.isNotEmpty() && !session.isBusy && !loading)
    }

    /** A replacement owns the selection even if the host or format probe later fails. */
    private fun resetSource(bilingual: Boolean, useCurrent: Boolean) {
        currentFileRequestId++
        selection.invalidate()
        extraction?.stop()
        extraction = null
        progress?.dismiss()
        closeBgEditor()
        closeFullscreen()
        closeFontModal()
        closeSavePreset()
        closeExportSheet()
        chapters?.let { frame?.removeView(it.view) }
        chapters = null
        picker?.dismiss()
        detailMode = false
        zoomMode = PreviewZoomMode.NORMAL
        selectedFineItem = null
        // A visible document still owns its header while its first page loads.
        // Only a cold open should expose the host behind the panel.
        val keep = preview.hasContent() || (current != null && frame?.alpha == 1f)
        frame?.let { awaitPreview(it, keep) }
        preview.reset(keep)
        dismissPopups()
        items = emptyList()
        index = 0
        loading = false
        status = ""
        service = ""
        translation = bilingual
        takeCurrent = useCurrent
    }

    fun selectCurrentOnOpen() {
        if (session.isBusy || hiddenWhileBusy) return
        previewPreserved = false
        savedLoupeCenter = null
        resetSource(bilingual = false, useCurrent = true)
        if (host == PanelHost.NOTE) {
            frame?.reveal()
            preview.refresh()
        }
        redraw(false)
    }

    override fun primeCurrentFile(path: String): Boolean {
        onCurrentFilePath(currentFileRequestId, path)
        return true
    }

    override fun onCurrentFilePath(requestId: Int, path: String) {
        if (requestId != currentFileRequestId || session.isBusy || dialogVisible) return
        boundDocumentPath = path
        if (takeCurrent && host == PanelHost.DOCUMENT) {
            previous = history.previous(path)
            if (Modes.ext(path) in Modes.supported) select(listOf(path), false)
            else {
                resetSource(bilingual = false, useCurrent = false)
                frame?.reveal()
                preview.reset()
                status = t("need_doc_or_image")
                redraw(false)
            }
        }
    }

    override fun onCurrentFileError(requestId: Int, msg: String, fromPicker: Boolean) {
        if (requestId != currentFileRequestId) return
        if (takeCurrent && host == PanelHost.DOCUMENT && current == null) {
            takeCurrent = false
            frame?.reveal()
            preview.reset()
            redraw(false)
            preview.refresh()
        }
        if (fromPicker) showError(msg)
    }

    private fun select(paths: List<String>, bilingual: Boolean, restore: Mode? = null) {
        if (paths.isEmpty() || session.isBusy) return
        resetSource(bilingual, useCurrent = false)
        paths.singleOrNull()?.takeIf { ctx.canCaptureReader() }?.let { path ->
            preview.captureReader(path) { done -> module.sdkBridge.readPreviewPosition(path, done) }
        }
        loading = true
        status = t("reading")
        redraw()
        selection.submit(0, {
            runCatching {
                if (paths.any { !File(it).isFile }) error(t("previous_source_missing"))
                val chosen = PanelActions.select(paths, bilingual)
                check(chosen.isNotEmpty()) { t("need_doc_or_image") }
                if (restore != null && chosen.size == 1 && restore in Modes.choices(paths.first(), bilingual))
                    listOf(ConversionItem(paths, restore)) else chosen
            }
        }) { result ->
            loading = false
            result.onSuccess {
                items = it
                status = ""
                if (bilingual) probe()
                redraw(false)
                preview.refresh()
            }.onFailure {
                PreviewLog.failure(it) { "ui.select failed files=${paths.size} preferred=$restore" }
                frame?.reveal()
                preview.reset()
                showError(it.message)
            }
        }
    }

    private fun pick() {
        if (session.isBusy) return
        val multi = !translation && prefs.general.multiDocument
        picker?.show(
            t("pick_doc_title"),
            imageExtensions = if (translation) emptySet() else PickerFormats.images,
            docExtensions = if (translation) PickerFormats.documents - setOf("zip", "cbz") else PickerFormats.documents,
            allowImageMulti = true,
            allowDocMulti = multi,
            emptyHint = t(when {
                translation -> "pick_file_default"
                multi -> "pick_doc_hint"
                else -> "pick_doc_single"
            })
        ) { paths ->
            val request = currentFileRequestId
            module.invalidateDocumentFilePermissions()
            module.ensureDocumentFilePermissions {
                if (request != currentFileRequestId || !isShowing) return@ensureDocumentFilePermissions
                val preferComic = if (current == null && preview.sampleMode == Mode.COMIC) Mode.COMIC else null
                if (it) select(paths, bilingual = translation, restore = preferComic) else showError(t("need_rw_perm"))
            }
        }
    }

    private fun pickFont(slot: FontSlot = FontSlot.MAIN) {
        picker?.showFonts(slot.path(prefs.convert)) { path ->
            commit(prefs.copy(convert = slot.select(prefs.convert, path)))
            fontModal?.refresh(prefs.convert)
            redraw()
            preview.refresh()
        }
    }

    private fun pickBackground() {
        picker?.show(
            t("pick_bg_title"), imageExtensions = PickerFormats.images, docExtensions = emptySet(),
            pickOnTap = true, emptyHint = t("pick_bg_hint")
        ) { paths ->
            val path = paths.firstOrNull() ?: return@show
            val parent = frame ?: return@show
            val mode = current?.mode ?: preview.sampleMode
            closeBgEditor()
            val editor = BackgroundImageEditor(
                ctx, handler, path, File(Dirs.files(ctx), "backgrounds"),
                current?.options(prefs, device) ?: prefs.options(mode, device),
                onSaved = { edit ->
                    closeBgEditor()
                    edit.saveSettings(ctx)
                    commit(prefs.copy(convert = prefs.convert.copy(background = edit.file.path, backgroundName = File(path).name)))
                    exportSheet?.refresh()
                    redraw()
                    preview.refresh()
                },
                onCancel = { closeBgEditor() },
                onFailed = { msg -> closeBgEditor(); showError(msg) }
            )
            bgEditor = editor
            bgEditorView = editor.build().also { parent.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        }
    }

    private fun closeBgEditor() {
        bgEditorView?.let { frame?.removeView(it) }; bgEditor?.release(); bgEditor = null; bgEditorView = null
    }
    private fun closeFontModal() { fontModal?.let { frame?.removeView(it.view) }; fontModal = null }
    private fun closeSavePreset() { savePresetDialog?.let { frame?.removeView(it.view) }; savePresetDialog = null }
    private fun closeFullscreen() {
        fullscreen?.let { frame?.removeView(it.view); fullscreen = null; preview.bind() }
    }
    private fun closeExportSheet() { exportSheet?.let { frame?.removeView(it.view) }; exportSheet = null }

    private fun openSavePreset(mode: Mode, slot: Int) {
        val parent = frame ?: return
        closeSavePreset()
        val isPdf = mode == Mode.PDF_RASTER
        val names = if (isPdf) prefs.pdf.customStyles.map { it.name } else prefs.convert.customStyles.map { it.name }
        val suggested = t("preset_custom_n", slot + 1)
        val nameHint = if (suggested in names) SavePresetDialog.defaultName(names) else suggested
        val dialog = SavePresetDialog(ctx, activePresetLabel(mode), nameHint,
            onConfirm = { name, desc ->
                closeSavePreset()
                val next = if (isPdf) prefs.copy(pdf = prefs.pdf.saveCustomStyle(name, desc, slot = slot))
                else prefs.copy(convert = prefs.convert.saveCustomStyle(name, desc))
                commit(next); redraw()
            }, onClose = ::closeSavePreset)
        savePresetDialog = dialog
        parent.addView(dialog.view, FrameLayout.LayoutParams(-1, -1))
        module.panelSurface()?.layoutContentNow()
    }

    private fun openEditPreset(mode: Mode, id: String) {
        val parent = frame ?: return
        closeSavePreset()
        val pdf = mode == Mode.PDF_RASTER
        val name: String
        val desc: String
        val choices: List<PresetEffect>
        var effect: PresetEffect
        if (pdf) {
            val style = prefs.pdf.customStyles.firstOrNull { it.id == id } ?: return
            name = style.name
            desc = style.desc
            effect = style.current.effect()
            choices = listOf(PresetEffect.PLAIN, PresetEffect.COLUMNS, PresetEffect.SPREAD)
        } else {
            val style = prefs.convert.customStyles.firstOrNull { it.id == id } ?: return
            name = style.name
            desc = style.desc
            effect = if (style.bilingualColumns) PresetEffect.BILINGUAL else style.current.effect()
            choices = buildList {
                add(PresetEffect.PLAIN)
                if (mode == Mode.REFLOW || effect == PresetEffect.VERTICAL) add(PresetEffect.VERTICAL)
                if (mode == Mode.BILINGUAL_PDF || style.bilingualColumns) add(PresetEffect.BILINGUAL)
                add(PresetEffect.NOTE)
                add(PresetEffect.SPREAD)
            }
        }
        val dialog = SavePresetDialog(ctx, "", name, initialDesc = desc,
            effects = choices.map { t(it.label) }, selectedEffect = choices.indexOf(effect),
            onEffect = { effect = choices[it] },
            onDelete = { confirmDeleteCustom(mode, id, name) },
            onConfirm = { title, description ->
                closeSavePreset()
                val next = if (pdf) prefs.copy(pdf = prefs.pdf.editStyle(id, title, description, effect))
                else prefs.copy(
                    convert = prefs.convert.editStyle(id, title, description, effect),
                    translate = if (mode == Mode.BILINGUAL_PDF && prefs.convert.preset == id)
                        prefs.translate.copy(columns = effect == PresetEffect.BILINGUAL) else prefs.translate,
                )
                commit(next)
                redraw()
                preview.refresh()
            }, onClose = ::closeSavePreset)
        savePresetDialog = dialog
        parent.addView(dialog.view, FrameLayout.LayoutParams(-1, -1))
        module.panelSurface()?.layoutContentNow()
    }

    private fun confirmDeleteCustom(mode: Mode, id: String, name: String) {
        module.showConfirmDialog(t("preset_delete_confirm", name), t("cancel"), t("delete")) { ok ->
            if (!ok) return@showConfirmDialog
            handler.post {
                closeSavePreset()
                val next = if (mode == Mode.PDF_RASTER) prefs.copy(pdf = prefs.pdf.deleteCustomStyle(id))
                else prefs.copy(
                    convert = prefs.convert.deleteCustomStyle(id),
                    translate = if (mode == Mode.BILINGUAL_PDF && prefs.convert.preset == id)
                        prefs.translate.copy(columns = false) else prefs.translate,
                )
                commit(next); redraw(); preview.refresh()
            }
        }
    }

    private fun openFontModal() {
        val parent = frame ?: return
        closeFontModal()
        fontModal = FontAdjustDialog(ctx, prefs.convert, ::pickFont, ::closeFontModal).also {
            parent.addView(it.view, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun openFullscreen() {
        val parent = frame ?: return
        closeFullscreen()
        val overlay = FullscreenPreviewOverlay(
            ctx,
            onPrevUnit = { preview.stepPrevUnit() },
            onPrevPage = { preview.stepPrevious(twoPageStep = preview.isShowingTwoPages()) },
            onNextPage = { preview.stepNext(twoPageStep = preview.isShowingTwoPages()) },
            onNextUnit = { preview.stepNextUnit() },
            onClose = ::closeFullscreen,
        )
        fullscreen = overlay
        PreviewLog.debug { "ui.fullscreen open landscape=${landscape()} bitmap=${preview.currentBitmap() != null}" }
        syncFullscreen()
        parent.addView(overlay.view, FrameLayout.LayoutParams(-1, -1))
        module.panelSurface()?.layoutContentNow()
        if (landscape() && preview.currentSecondBitmap() == null) {
            preview.rerenderCurrent()
        }
    }

    private fun syncFullscreen() {
        fullscreen?.bind(
            preview.currentBitmap(),
            preview.currentSecondBitmap(),
            preview.currentText(),
            preview.fullscreenNavState(),
            showTwoPages = landscape(),
            statusMessage = preview.currentStatusMessage(),
        )
    }

    private fun openExportOptions() {
        if (session.isBusy || items.isEmpty() || loading) return
        val item = current ?: return
        if (item.mode == Mode.COMIC || item.mode == Mode.IMAGE_PDF) { start(); return }
        val parent = frame ?: return
        closeExportSheet()
        exportSheet = ExportOptionsSheet(
            ctx, item.mode, item, { prefs },
            onUpdateSettings = { next -> commit(next); redraw(); preview.refresh() },
            onChangeItem = ::change,
            onPickBackground = ::pickBackground,
            onCancel = ::closeExportSheet,
            onConfirm = { closeExportSheet(); start() },
        ).also { parent.addView(it.view, FrameLayout.LayoutParams(-1, -1)) }
    }

    private fun exitDetailMode() {
        if (!detailMode) return
        endDrag()
        detailMode = false
        selectedFineItem = null
        redraw(false)
        preview.refresh()
    }

    private fun closeOverlay(): Boolean {
        when {
            picker?.isShowing == true -> picker?.dismiss()
            bgEditor != null -> bgEditor?.cancel()
            fullscreen != null -> closeFullscreen()
            savePresetDialog != null -> closeSavePreset()
            fontModal != null -> closeFontModal()
            exportSheet != null -> closeExportSheet()
            chapters != null -> { frame?.removeView(chapters?.view); chapters = null }
            progress?.isShowing == true && !session.isBusy -> progress?.dismiss()
            detailMode -> exitDetailMode()
            else -> return false
        }
        return true
    }

    /** Only a running conversion takes the launcher's top pull: it hides the panel and keeps converting. */
    override val interceptsTopPull get() = session.isBusy

    override fun onTopPull() {
        if (session.isBusy) hide(preserveDocumentSource = true)
    }

    private fun change(item: ConversionItem, slot: Int = index) {
        items = items.toMutableList().also { it[slot] = item }
        redraw()
        if (slot == index) preview.refresh()
    }

    private fun activePresetLabel(mode: Mode) = PresetColumn.activeLabel(mode, prefs)

    private fun redraw(keepPosition: Boolean = true) {
        if (frame?.holding == true) return
        val split = layout ?: return
        val scroll = body ?: return
        val offset = if (keepPosition) scroll.scrollOffset else 0
        val item = current
        val mode = item?.mode ?: preview.sampleMode
        val a5 = HcDevice.profile(ctx).supportsA5BookFeatures

        // Top panel bar: hidden in Level 2, preserved identically in Level 1.
        val showDocTabs = host == PanelHost.DOCUMENT && Modes.ext(boundDocumentPath) == "pdf"
        bar?.apply {
            view.visibility = if (detailMode) View.GONE else View.VISIBLE
            setSingleTitle(if (showDocTabs) null else t("tab_doc_convert"))
            setActiveTab(0)
        }

        val isLand = landscape()
        val showPresets = !loading && mode != Mode.IMAGE_PDF && mode != Mode.BILINGUAL_TXT
        split.orient(isLand)
        split.setZoomMode(zoomMode)
        split.setMode(detail = detailMode, showPresets = showPresets)
        split.fontButton.visibility = if (FineTune.hasFonts(mode)) View.VISIBLE else View.GONE

        // Mode tabs and file actions share the full width above the preview.
        split.topChrome.removeAllViews()
        split.fileHeaderHost.removeAllViews()
        if (!detailMode) {
            buildTopChrome(split, item, mode)
        } else {
            val detailLabel = if (item == null) t("demo_mode")
            else if (item.paths.size == 1) item.source.name
            else t("images_named", item.paths.size, item.source.name)
            split.setDetailTitle(detailLabel)
        }

        fun buildPresetView(): View? = PresetColumn.build(
            ctx, mode, prefs, isLand,
            onSelectReflow = { commit(prefs.selectLayout(mode, it)); redraw(); preview.refresh() },
            onSaveCustom = { openSavePreset(mode, it) },
            onEditCustom = { openEditPreset(mode, it) },
            onSelectPdf = { commit(prefs.copy(pdf = prefs.pdf.switchPreset(it))); redraw(); preview.refresh() },
            onComicDirection = { commit(prefs.copy(comic = prefs.comic.withLayout(it, prefs.comic.handling()))); redraw(); preview.refresh() },
            onComicHandling = { commit(prefs.copy(comic = prefs.comic.withLayout(prefs.comic.rtl, it))); redraw(); preview.refresh() },
        )

        // The preset rail scrolls independently of the file, page tools and primary controls.
        split.presetHost.removeAllViews()
        if (!detailMode && showPresets) {
            buildPresetView()?.let { split.presetHost.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        }

        split.primaryTools.removeAllViews()
        val content = scroll.content
        content.removeAllViews()
        split.rightFooterHost.removeAllViews()
        split.rightFooterHost.visibility = View.GONE
        fun applyEdit(value: AppSettings, rebuild: Boolean) {
            commit(value)
            if (rebuild) redraw() else {
                val changes = PanelActions.changes(mode, prefs, a5, current)
                if (split.bottomBarHost.tag != changes) buildBottomBar(split.bottomBarHost, mode, a5)
            }
            preview.refresh()
        }
        if (!loading) {
            if (!detailMode) {
                content.setPadding(dp(16), 0, dp(16), 0)
                val form = ParameterForm(ctx, content, { prefs }, ::applyEdit) { dragging ->
                    drag.set(dragging)
                    preview.dragging = dragging
                    if (!dragging) preview.refresh()
                }
                val actions = PrimaryActions(
                    pickFont = { pickFont(FontSlot.MAIN) },
                    openScope = ::openScope,
                    probe = ::probe,
                    changeItem = { change(it) },
                    service = service,
                )
                form.primary(mode, item, actions, split.primaryTools, isLand)
            } else {
                content.setPadding(0, 0, 0, 0)
                val matrix = FineTuneMatrix.build(
                    ctx, mode, a5, selectedFineItem,
                    readSettings = { prefs },
                    edit = { rebuild, apply -> applyEdit(prefs.apply(), rebuild) },
                    onSelectItem = { next ->
                        selectedFineItem = next
                        redraw()
                    },
                    onTracking = { dragging ->
                        drag.set(dragging)
                        preview.dragging = dragging
                        if (!dragging) preview.refresh()
                    },
                    columns = when { isLand -> 1; mode == Mode.COMIC -> 3; else -> 2 },
                    sharedHost = if (isLand) split.rightFooterHost else null,
                )
                content.addView(matrix, LinearLayout.LayoutParams(-1, -2))
            }
        }

        buildBottomBar(split.bottomBarHost, mode, a5)

        scroll.restoreScrollOffset(offset)
        applyBusyChrome()
        preview.bind()
    }

    private fun buildTopChrome(split: ConversionLayout, item: ConversionItem?, mode: Mode) {
        if (!loading) {
            val tabs = ModeTabs.tabs(item?.paths.orEmpty())
            if (tabs.size >= 2) {
                split.topChrome.addView(
                    modeTabStrip(ctx, tabs.map { t(it.label) }, tabs.indexOf(ModeTabs.tabOf(mode))) { i ->
                        selectTab(tabs[i])
                    },
                    LinearLayout.LayoutParams(-1, -2)
                )
            }
        }
        val name = item?.let { selected ->
            if (selected.paths.size == 1) selected.source.name
            else t("images_named", selected.paths.size, selected.source.name)
        }
        // Give the filename only the space left after navigation and source actions.
        val fileBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(2), dp(10), dp(2))
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (item != null) {
                val ext = if (item.mode == Mode.IMAGE_PDF) "IMG"
                else Modes.ext(item.source.path).uppercase().ifBlank { "DOC" }
                addView(TextView(ctx).apply {
                    text = ext
                    textSize = HcScale.sp(ctx, 12f)
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.BLACK)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            }
            addView(TextView(ctx).apply {
                text = name ?: t("no_doc_yet")
                textSize = HcScale.sp(ctx, 15.5f)
                setTextColor(Color.BLACK)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (name != null) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        if (!session.isBusy) {
            fun sourceAction(label: String, outlined: Boolean = false, description: String = label, action: () -> Unit) {
                val link = if (outlined) HcWidgets.textLink(ctx, label, action)
                    else HcWidgets.underlinedTextLink(ctx, label, action)
                row.addView(link.apply {
                    contentDescription = description
                    if (outlined) background = android.graphics.drawable.GradientDrawable().apply {
                        setStroke(HcScale.px(ctx, 2).coerceAtLeast(1), Color.BLACK)
                        cornerRadius = dp(4).toFloat()
                    }
                    textSize = HcScale.sp(ctx, 14f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(dp(8), 0, dp(8), dp(3))
                }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(8) })
            }
            if (items.size > 1) {
                ParameterForm(ctx, row, { prefs }, { _, _ -> }).batchNavigation(items.size, index) { target ->
                    if (!session.isBusy && current === item && target in items.indices) {
                        index = target
                        preview.discardPreviousSource()
                        redraw(false)
                        preview.refresh()
                    }
                }
                sourceAction(t("remove_doc"), description = t("remove_current_doc")) {
                    if (!session.isBusy && current === item && items.size > 1) {
                        items = items.toMutableList().apply { removeAt(index) }
                        index = index.coerceAtMost(items.lastIndex)
                        preview.discardPreviousSource()
                        redraw(false)
                        preview.refresh()
                    }
                }
            }
            val earlier = previous
            if (earlier != null && earlier.paths != item?.paths && (!STANDALONE || earlier.available())) {
                sourceAction(t("use_previous_conversion_source")) {
                    select(earlier.paths, earlier.mode == Mode.BILINGUAL_TXT || earlier.mode == Mode.BILINGUAL_PDF)
                }
            }
            sourceAction(t(if (name == null) "pick_doc_or_image" else "change_file"), outlined = true, action = ::pick)
        }
        fileBox.addView(row)
        if (prefs.general.enableCompanion && items.any { !it.localOnly }) {
            ParameterForm(ctx, fileBox, { prefs }, { _, _ -> })
                .select("processing_location", listOf(t("local"), t("remote_pc")), if (remote) 1 else 0) {
                    remote = it == 1; redraw(); preview.bind()
                }
        }
        if (status.isNotBlank()) {
            fileBox.addView(TextView(ctx).apply {
                text = status; textSize = HcScale.sp(ctx, 13.5f); setTextColor(Color.DKGRAY); setPadding(0, dp(2), 0, 0)
            })
        }
        split.fileHeaderHost.addView(fileBox, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildBottomBar(hostView: FrameLayout, mode: Mode, a5: Boolean) {
        hostView.removeAllViews()
        val hasFine = !loading && FineTune.items(mode, prefs, a5).isNotEmpty()
        if (!hasFine && !detailMode && (loading || mode != Mode.BILINGUAL_TXT)) {
            hostView.visibility = View.GONE
            return
        }
        hostView.visibility = View.VISIBLE
        val changes = PanelActions.changes(mode, prefs, a5, current)
        hostView.tag = changes
        fun reset() {
            commit(FineTune.reset(mode, prefs, a5))
            val next = current?.let(PanelActions::resetExport)
            if (next != null && next !== current) return change(next)
            redraw()
            preview.refresh()
        }
        fun open() {
            detailMode = true
            zoomMode = PreviewZoomMode.NORMAL
            selectedFineItem = null
            redraw(false)
            // Reparenting a populated pair or narrowing a wide pair to its first page keeps the same bitmap.
            if (!preview.hasContent() || (preview.wantsTwoPages() && !preview.isShowingTwoPages())) preview.refresh()
        }
        hostView.addView(if (detailMode)
            fineTuneDetailBar(ctx, activePresetLabel(mode), changes, ::exitDetailMode, ::reset)
        else fineTuneEntryBar(ctx, changes, ::reset, if (hasFine) ::open else null))
    }

    private fun onComicOutlined(item: ConversionItem, hasPages: Boolean) {
        if (session.isBusy || current !== item) return
        if (hasPages) {
            if (!translation) history.rememberMode(item.source.path, Mode.COMIC)
            return
        }
        resetSource(bilingual = false, useCurrent = false)
        preview.sampleMode = Mode.COMIC
        frame?.reveal()
        preview.reset()
        status = t("comic_no_images")
        redraw(false)
        preview.refresh()
    }

    /** Reapply the selection when entering or leaving bilingual mode. */
    private fun selectTab(tab: Tab) {
        if (session.isBusy || loading) return
        val item = current
        if (item != null && tab != ModeTabs.tabOf(item.mode)) notices.reset()
        PreviewLog.debug { "ui.tab tab=$tab sample=${item == null}" }
        if (item == null) {
            status = ""
            preview.sampleMode = ModeTabs.modeFor(tab, false)
            redraw()
            preview.refresh()
            return
        }
        when {
            tab == Tab.BILINGUAL && !translation -> select(item.paths, true)
            tab != Tab.BILINGUAL && translation -> select(item.paths, false, ModeTabs.modeFor(tab, false))
            else -> {
                val mode = ModeTabs.modeFor(tab, item.mode == Mode.BILINGUAL_TXT)
                if (!translation && mode != Mode.COMIC) history.rememberMode(item.source.path, mode)
                items = items.toMutableList().also {
                    it[index] = ConversionItem(item.paths, mode, item.scope, item.ocr, item.ignoreText)
                }
                redraw()
                preview.refresh()
            }
        }
    }

    override fun dismissPopups() = HcWidgets.dismissAllSelectPopups()

    private fun probe() {
        service = t("bi_notipal_checking")
        NotipalTranslate.ping(ctx) { response ->
            if (!translation || !isShowing || session.isBusy) return@ping
            service = when {
                response.ok && response.serial -> t("bi_notipal_ready_serial", response.model.ifEmpty { "Anastrym" })
                response.ok -> t("bi_notipal_ready", response.model)
                response.error == "phone_outdated" -> t("bi_phone_outdated")
                PluginProbe.installed(ctx, PluginProbe.NOTIPAL) == false -> t("bi_notipal_missing")
                else -> response.message.ifBlank { t("bi_notipal_not_loaded") }
            }
            redraw()
        }
    }

    private var extraction: ConversionSession.Ticket? = null
    private fun openScope(pages: Boolean) {
        val item = current ?: return
        if (loading || session.isBusy || (pages && !item.pdfSource)) return
        val ticket = ConversionSession.Ticket()
        extraction = ticket
        val opts = item.options(prefs, device).put("ocrCacheDir", Dirs.cache(ctx, "ocr").absolutePath)
        progress?.show(t(if (Modes.ext(item.source.path) == "epub") "bi_indexing" else "bi_extracting")) {
            ticket.stop()
            selection.invalidate()
            extraction = null
            loading = false
            redraw()
        }
        loading = true
        selection.submit(0, {
            runCatching { readTranslationScope(ctx, item, opts, pages, ticket) }
        }) { result ->
            loading = false
            progress?.dismiss()
            extraction = null
            val parent = frame ?: return@submit
            if (item !== current) return@submit
            result.onSuccess { (tree, count) ->
                val grid = if (pages && count > 0) scopeGrid(ctx,module,item.source.path,count) else null
                val sheet = ScopeSelection(ctx, tree, count, pages, item.scope, grid = grid) { scope ->
                    parent.removeView(chapters?.view)
                    chapters = null
                    if (scope != null) change(ConversionItem(item.paths, item.mode, scope, item.ocr, item.ignoreText))
                }
                chapters = sheet
                parent.addView(sheet.view, FrameLayout.LayoutParams(-1, -1))
            }.onFailure { showError(it.message) }
        }
    }

    private fun showError(msg: String?) {
        status = msg ?: t("unknown_error")
        redraw(false)
        if (isShowing && isForegroundActive) module.sdkBridge.showErrorTip(status)
    }

    private fun start() {
        if (session.isBusy || items.isEmpty() || loading) return
        val ticket = session.start()
        module.refreshTopPull()
        val epoch = beginJob(document = true)
        status = t("checking_file_perm")
        showBusy()
        worker.start(items.toList(), prefs, ticket, remote, device,
            report = { text ->
                if (session.owns(ticket) && !ticket.cancelled() && retry == null) {
                    status = text
                    progress?.setStatus(status)
                }
            },
            retry = { count, reason, answer ->
                if (session.owns(ticket) && !ticket.cancelled()) {
                    retry = Retry(count, t("untranslated", count, reason), answer)
                    showBusy()
                }
            },
            done = { complete(ticket, epoch, it) },
        )
    }

    private fun showBusy() {
        progress?.show(status) {
            retry = null
            session.cancel()
            status = t("cancelled_doc")
            redraw(false)
        }
        retry?.let { prompt ->
            progress?.ask(prompt.message, t("bi_retry_failed", prompt.count), t("bi_keep_source")) { value ->
                if (retry === prompt) {
                    retry = null
                    prompt.answer(value)
                }
            }
        }
    }

    private fun complete(ticket: ConversionSession.Ticket, epoch: Int, result: ConversionBatch.Outcome) {
        if (!session.finish(ticket, result.errors.firstOrNull())) return
        module.refreshTopPull()
        endJob(epoch)
        retry = null
        status = when {
            result.errors.isNotEmpty() -> result.errors.joinToString("\n")
            result.cancelled -> t("cancelled_doc")
            result.untranslated > 0 -> t("bi_done_untranslated", result.untranslated)
            else -> ""
        }
        if (result.emptyTranslation && !result.cancelled) {
            progress?.dismiss()
            current?.let(notices::emptyTranslation)
        } else if (result.errors.isNotEmpty()) {
            progress?.setStatus(status)
            progress?.markFailed()
        } else progress?.dismiss()
        previous = history.previous("")
        result.files.lastOrNull()?.let { file ->
            last = file
            result.pendingOutput()?.let { out ->
                pending = out
                module.requestConversionResult()
            }
        }
        redraw(false)
    }

    override val hasPendingOutput get() = pending != null
    override val isResultShowing get() = dialogVisible
    override fun presentPendingOutput() {
        if (!isShowing || !isForegroundActive || isSuspended || dialogVisible) return
        val out = pending ?: return
        pending = null
        if (out.immediate) { module.openResultFile(out.file.path, this, page = out.openPage); return }
        dialogVisible = true
        if (out.folderOnly) module.folderResults.add(out.file.path)
        module.openGeneratedFile(out.file.path, this) { dialogVisible = false }
    }

    fun dispose() {
        extraction?.stop()
        session.cancel()
        worker.shutdown()
        selection.close()
        closeBgEditor()
        handler.removeCallbacks(releasePreviewHold)
        preview.detach()
    }
}
