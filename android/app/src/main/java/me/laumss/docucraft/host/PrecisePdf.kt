package me.laumss.docucraft.host

import android.util.SizeF
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.print.InkColorRemap
import me.laumss.docucraft.print.PageContourFrame
import me.laumss.docucraft.print.PrintSession
import me.laumss.docucraft.print.PrintSheetLayout
import me.laumss.docucraft.print.VectorPageRenderer

private const val TAG = "PrecisePdf"

internal data class PrecisePageAssets(
    val pageWidth: Int,
    val pageHeight: Int,
    val backgroundPath: String,
    val elements: List<Element>,
    val layerPreviews: Map<Int, String>,
    val finish: () -> Unit,
)

/**
 * Build the final note PDF while native Element data is still available.
 * Handwriting contours are sent directly to PdfDocument's page canvas;
 * templates, linked PDF bases and embedded pictures remain image layers.
 */
fun SupernoteSdkBridge.exportPrecisePdf(
    pages: List<Pair<String, Int>>,
    paper: String,
    layout: String,
    outputPath: String,
    landscape: Boolean,
    marginMm: Int = PrintSheetLayout.DEFAULT_MARGIN_MM,
    inkMap: IntArray? = null,
    textColor: Int? = null,
    linkColor: Int? = null,
    pdfTextRemap: IntArray? = null,
    includeAnnotations: (String) -> Boolean = { true },
    isCancelled: () -> Boolean = { false },
    onProgress: (Int, Int) -> Unit = { _, _ -> },
    callback: (Boolean, String) -> Unit,
) {
    if (pages.isEmpty()) {
        callback(false, Strings.t("pages_empty"))
        return
    }
    val pdf = android.graphics.pdf.PdfDocument()
    val completed = AtomicBoolean(false)
    val token = "${System.currentTimeMillis()}_${System.identityHashCode(pdf)}"
    var sourceIndex = 0
    var pdfPageNumber = 1
    var currentPage: android.graphics.pdf.PdfDocument.Page? = null
    var currentSheet: PrintSheetLayout.Sheet? = null
    var currentCell = 0

    fun closeOpenPage() {
        val page = currentPage ?: return
        val sheet = currentSheet
        if (sheet != null) {
            val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 0.5f
                color = android.graphics.Color.rgb(180, 180, 180)
            }
            sheet.dividers.forEach { divider ->
                page.canvas.drawLine(
                    divider[0], divider[1], divider[2], divider[3], linePaint,
                )
            }
        }
        pdf.finishPage(page)
        currentPage = null
        currentSheet = null
        currentCell = 0
        pdfPageNumber++
    }

    fun fail(message: String) {
        if (!completed.compareAndSet(false, true)) return
        renderExecutor.execute {
            runCatching { closeOpenPage() }
            runCatching { pdf.close() }
            postMain { callback(false, message) }
        }
    }

    fun succeed() {
        if (!completed.compareAndSet(false, true)) return
        renderExecutor.execute {
            var failure: String? = null
            try {
                closeOpenPage()
                val writeStart = System.currentTimeMillis()
                Dirs.publish(File(outputPath), isCancelled) { tmp -> FileOutputStream(tmp).use { pdf.writeTo(it) } }
                check(File(outputPath).isFile && File(outputPath).length() > 0L) {
                    Strings.t("vector_pdf_empty")
                }
                AppLog.i(TAG, "precise pdf written: ${pages.size} pages, " +
                    "${File(outputPath).length() / 1024}KB in ${System.currentTimeMillis() - writeStart}ms")
            } catch (error: Throwable) {
                failure = messageOf(error)
            } finally {
                runCatching { pdf.close() }
            }
            postMain {
                if (failure == null) callback(true, outputPath)
                else callback(false, failure!!)
            }
        }
    }

    lateinit var loadNext: () -> Unit
    loadNext = {
        if (completed.get()) {
            Unit
        } else if (closed || isCancelled()) {
            fail(Strings.t("vector_job_ended"))
        } else if (sourceIndex >= pages.size) {
            succeed()
        } else {
            val (path, pageIndex) = pages[sourceIndex]
            val assetStem = "precise_${token}_${sourceIndex + 1}"
            val pageNo = sourceIndex + 1
            val loadStart = System.currentTimeMillis()
            loadPrecisePageAssets(path, pageIndex, assetStem, pdfTextRemap, includeAnnotations(path)) { assets, error ->
                if (completed.get()) {
                    runCatching { assets?.finish?.invoke() }
                    return@loadPrecisePageAssets
                }
                if (assets == null) {
                    fail(error ?: Strings.t("vector_page_empty"))
                    return@loadPrecisePageAssets
                }
                renderExecutor.execute {
                    var renderError: String? = null
                    val drawStart = System.currentTimeMillis()
                    try {
                        if (currentPage == null) {
                            val sheet = PrintSheetLayout.sheetFor(
                                paper = paper,
                                layout = layout,
                                landscape = landscape,
                                sourceLandscape = assets.pageWidth > assets.pageHeight,
                                marginMm = marginMm,
                            )
                            currentSheet = sheet
                            val pageInfo = android.graphics.pdf.PdfDocument.PageInfo.Builder(
                                sheet.widthPoints,
                                sheet.heightPoints,
                                pdfPageNumber,
                            ).create()
                            currentPage = pdf.startPage(pageInfo)
                            currentCell = 0
                        }
                        val sheet = currentSheet ?: error(Strings.t("sheet_empty"))
                        val page = currentPage ?: error("PDF 页面为空")
                        val cell = sheet.cells[currentCell]
                        val matrix = PrintSheetLayout.pageToCellMatrix(
                            assets.pageWidth,
                            assets.pageHeight,
                            cell,
                            sheet.rotate90,
                            sheet.stretchContent,
                        )
                        val contourScale = PageContourFrame.resolve(
                            reactContext, assets.elements, assets.pageWidth, assets.pageHeight,
                            "precise ${File(path).name} p${pageIndex + 1}",
                        )
                        val canvas = page.canvas
                        val saveCount = canvas.save()
                        try {
                            canvas.concat(matrix)
                            VectorPageRenderer.drawVectorPage(
                                canvas = canvas,
                                elements = assets.elements,
                                pageW = assets.pageWidth,
                                pageH = assets.pageHeight,
                                templatePath = assets.backgroundPath,
                                inkMap = inkMap,
                                textColorOverride = textColor,
                                linkColorOverride = linkColor,
                                layerPreviews = assets.layerPreviews,
                                document = !path.endsWith(".note", true),
                                contourScale = contourScale,
                            )
                        } finally {
                            canvas.restoreToCount(saveCount)
                        }
                        sourceIndex++
                        currentCell++
                        if (currentCell >= sheet.cells.size || sourceIndex >= pages.size) {
                            closeOpenPage()
                        }
                    } catch (errorValue: Throwable) {
                        renderError = messageOf(errorValue)
                    } finally {
                        runCatching { assets.finish() }
                    }
                    AppLog.i(TAG, "precise page $pageNo/${pages.size}: assets ${drawStart - loadStart}ms " +
                        "draw ${System.currentTimeMillis() - drawStart}ms")
                    if (renderError != null) {
                        fail(renderError!!)
                    } else {
                        val progress = sourceIndex
                        postMain {
                            onProgress(progress, pages.size)
                            loadNext()
                        }
                    }
                }
            }
        }
    }
    loadNext()
}

/** Apply [pdfTextRemap] only to text in PDF pages. */
private fun SupernoteSdkBridge.loadPrecisePageAssets(
    path: String,
    page: Int,
    stem: String,
    pdfTextRemap: IntArray?,
    includeAnnotations: Boolean,
    callback: (PrecisePageAssets?, String?) -> Unit,
) {
    when {
        path.endsWith(".note", ignoreCase = true) ||
            path.endsWith(".mark", ignoreCase = true) -> {
            loadNotePreciseAssets(path, page, stem, callback)
        }
        path.endsWith(".pdf", ignoreCase = true) -> {
            if (includeAnnotations) loadPdfPreciseAssets(path, page, stem, pdfTextRemap, callback)
            else {
                val file = Dirs.workFile("$stem.png")
                renderExecutor.execute {
                    val result = runCatching {
                        val size = renderPlainPdf(path, page, file, PrintSession.PDF_PRECISE_WIDTH, pdfTextRemap)
                        PrecisePageAssets(size.first, size.second, file.path, emptyList(), emptyMap(), { file.delete() })
                    }
                    postMain { callback(result.getOrNull(), result.exceptionOrNull()?.let(::messageOf)) }
                }
            }
        }
        else -> loadRasterPreciseAssets(path, page, stem, callback)
    }
}

internal fun SupernoteSdkBridge.loadNotePreciseAssets(
    path: String,
    page: Int,
    stem: String,
    callback: (PrecisePageAssets?, String?) -> Unit,
) {
    callHost("getPageSize", listOf(path, page)) { sizeValue, sizeError ->
        val size = sizeValue as? SizeF
        if (size == null) {
            callback(null, sizeError ?: Strings.t("page_size_empty"))
            return@callHost
        }
        val pageW = size.width.toInt().coerceAtLeast(1)
        val pageH = size.height.toInt().coerceAtLeast(1)
        loadNoteLayers(path, page) { layers, layerError ->
            if (layerError != null) {
                callback(null, layerError)
                return@loadNoteLayers
            }
            fun withBackground(background: String) {
                enqueueElements(path, page, highPriority = true) { elements, elementError, release ->
                    if (elements == null) {
                        release()
                        if (background.isNotEmpty()) runCatching { File(background).delete() }
                        callback(null, elementError ?: Strings.t("page_elements_empty"))
                        return@enqueueElements
                    }
                    preparePicturePreview(
                        path, page, stem, pageW, pageH, background,
                        layers?.visibleElements(elements) ?: elements, release, callback,
                    )
                }
            }
            if (layers?.templateVisible == false) {
                withBackground("")
            } else {
                val template = Dirs.workFile("${stem}_template.png")
                callHost("generateNoteTemplatePng", listOf(path, page, template.path)) { ok, _ ->
                    if (ok == true && template.length() > 0L) {
                        withBackground(template.path)
                    } else {
                        runCatching { template.delete() }
                        withBackground("")
                    }
                }
            }
        }
    }
}

private fun SupernoteSdkBridge.loadPdfPreciseAssets(
    path: String,
    page: Int,
    stem: String,
    textRemap: IntArray?,
    callback: (PrecisePageAssets?, String?) -> Unit,
) {
    if (!File(path).isFile) {
        callback(null, "PDF 文件路径为空")
        return
    }
    getMarkPagesQuiet(path) { markPages ->
        val readElements = shouldReadPdfElements(page, markPages)
        callHost("getPageSize", listOf(pdfAnnotationPath(path), page)) { sizeValue, _ ->
            val hostSize = sizeValue as? SizeF
            val pageW = hostSize?.width?.toInt()?.takeIf { it > 0 }
                ?: reactContext.resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val pageH = hostSize?.height?.toInt()?.takeIf { it > 0 }
                ?: reactContext.resources.displayMetrics.heightPixels.coerceAtLeast(1)
            val background = Dirs.workFile("${stem}_pdf.png").absolutePath
            // Text-selection marks are not Elements. Always try the host
            // type=1 base for the current PDF, then check for handwriting separately.
            renderPdfBasePngWithTextMarks(
                path,
                page,
                background,
                pageW,
                pageH,
                PrintSession.PDF_PRECISE_WIDTH,
            ) { failure ->
                if (failure != null) {
                    runCatching { File(background).delete() }
                    callback(null, failure)
                    return@renderPdfBasePngWithTextMarks
                }
                val proceed: () -> Unit = proceed@{
                    if (!readElements) {
                        callback(
                            PrecisePageAssets(
                                pageW,
                                pageH,
                                background,
                                emptyList(),
                                emptyMap(),
                                onceFinish(emptyList(), listOf(background)),
                            ),
                            null,
                        )
                        return@proceed
                    }
                    enqueueElements(pdfAnnotationPath(path), page, highPriority = true) { elements, elementError, release ->
                        if (elements == null) {
                            release()
                            runCatching { File(background).delete() }
                            callback(null, elementError ?: "PDF 批注元素为空")
                            return@enqueueElements
                        }
                        preparePicturePreview(
                            path, page, stem, pageW, pageH, background, elements, release, callback,
                        )
                    }
                }
                // Recolor page text before overlaying annotations so their colors remain unchanged.
                val remap = textRemap?.takeIf { InkColorRemap.isActive(it) }
                if (remap != null) {
                    renderExecutor.execute {
                        remapPdfText(path, page, background, remap)
                        postMain { proceed() }
                    }
                } else {
                    proceed()
                }
            }
        }
    }
}

private fun SupernoteSdkBridge.loadRasterPreciseAssets(
    path: String,
    page: Int,
    stem: String,
    callback: (PrecisePageAssets?, String?) -> Unit,
) {
    val background = Dirs.workFile("${stem}_raster.png").absolutePath
    exportRasterPage(path, page, background) { success, result ->
        if (!success) {
            callback(null, result)
            return@exportRasterPage
        }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(background, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            runCatching { File(background).delete() }
            callback(null, Strings.t("page_bitmap_empty"))
            return@exportRasterPage
        }
        callback(
            PrecisePageAssets(
                bounds.outWidth,
                bounds.outHeight,
                background,
                emptyList(),
                emptyMap(),
                onceFinish(emptyList(), listOf(background)),
            ),
            null,
        )
    }
}

private fun SupernoteSdkBridge.preparePicturePreview(
    path: String,
    page: Int,
    stem: String,
    pageW: Int,
    pageH: Int,
    backgroundPath: String,
    elements: List<Element>,
    release: () -> Unit,
    callback: (PrecisePageAssets?, String?) -> Unit,
) {
    val files = mutableListOf<String>()
    if (backgroundPath.isNotEmpty()) files.add(backgroundPath)
    val note = path.endsWith(".note", true)
    val layers = elements.filter { it.type == Element.TRAIL_TYPE_PICTURE }
        .map { if (note) it.layerNum else 0 }.distinct().iterator()
    val previews = mutableMapOf<Int, String>()
    fun next() {
        if (!layers.hasNext()) {
            callback(PrecisePageAssets(
                pageW, pageH, backgroundPath, elements, previews, onceFinish(listOf(release), files),
            ), null)
            return
        }
        val layer = layers.next()
        val preview = Dirs.workFile("${stem}_layer$layer.png")
        files.add(preview.path)
        fun request(id: Int) {
            callHost("generateLayerPreviewImage", listOf(path, page, id, preview.path)) { ok, _ ->
                if (ok == true && preview.length() > 0L) {
                    previews[layer] = preview.path
                } else if (!note && id == 0) {
                    request(-1)
                    return@callHost
                }
                next()
            }
        }
        request(layer)
    }
    next()
}

private fun SupernoteSdkBridge.onceFinish(actions: List<() -> Unit>, files: List<String>): () -> Unit {
    val finished = AtomicBoolean(false)
    return {
        if (finished.compareAndSet(false, true)) {
            actions.forEach { action -> runCatching { action() } }
            files.forEach { path -> runCatching { File(path).delete() } }
        }
    }
}
