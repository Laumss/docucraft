package me.laumss.docucraft.host

import android.util.SizeF
import java.io.File
import java.io.FileOutputStream
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.DocConverter
import me.laumss.docucraft.print.InkColorRemap
import me.laumss.docucraft.print.PageContourFrame
import me.laumss.docucraft.print.PrintSession
import me.laumss.docucraft.print.SupernoteTextMarks
import me.laumss.docucraft.print.VectorPageRenderer

private const val TAG = "PageRendering"

fun SupernoteSdkBridge.exportVectorPage(
    path: String,
    page: Int,
    pngPath: String,
    callback: (Boolean, String) -> Unit,
    targetWidth: Int = PrintSession.VECTOR_TARGET_WIDTH,
    inkMap: IntArray? = null,
    textColor: Int? = null,
    linkColor: Int? = null,
    onRendered: (() -> Unit)? = null,
) {
    loadNotePreciseAssets(path, page, "vector_${System.nanoTime()}") { assets, error ->
        if (assets == null) {
            callback(false, error ?: Strings.t("elements_empty"))
            return@loadNotePreciseAssets
        }
        val pageW = assets.pageWidth
        val pageH = assets.pageHeight
        val elements = assets.elements
        renderExecutor.execute {
            var bitmap: android.graphics.Bitmap? = null
            var failure: String? = null
            val renderStart = System.currentTimeMillis()
            try {
                val contourScale = PageContourFrame.resolve(
                    reactContext, elements, pageW, pageH,
                    "vector ${File(path).name} p${page + 1}",
                )
                bitmap = VectorPageRenderer.render(
                    elements,
                    pageW,
                    pageH,
                    assets.backgroundPath,
                    targetWidth,
                    inkMap = inkMap,
                    textColorOverride = textColor,
                    linkColorOverride = linkColor,
                    layerPreviews = assets.layerPreviews,
                    document = !path.endsWith(".note", true),
                    contourScale = contourScale,
                )
            } catch (errorValue: Throwable) {
                AppLog.e(TAG, "vector render", errorValue)
                failure = errorValue.message ?: Strings.t("vector_aborted")
            } finally {
                // The bitmap is all that is needed from here on:
                // hand the elements back to the host now so the next
                // page's getElements runs while this page's PNG encodes.
                assets.finish()
            }
            val renderMs = System.currentTimeMillis() - renderStart
            val rendered = bitmap
            if (failure != null || rendered == null) {
                try { rendered?.recycle() } catch (error: Throwable) { AppLog.d("PageRendering", "Optional operation failed", error) }
                val message = failure ?: Strings.t("vector_aborted")
                postMain { callback(false, message) }
                return@execute
            }
            postMain { onRendered?.invoke() }
            compressExecutor.execute {
                var encodeFailure: String? = null
                val encodeStart = System.currentTimeMillis()
                try {
                    File(pngPath).parentFile?.mkdirs()
                    val compressed = FileOutputStream(pngPath).use { output ->
                        rendered.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                    }
                    check(compressed && File(pngPath).length() > 0L) {
                        "PNG 编码返回空结果"
                    }
                } catch (errorValue: Throwable) {
                    AppLog.e(TAG, "vector png encode", errorValue)
                    encodeFailure = errorValue.message ?: Strings.t("vector_aborted")
                } finally {
                    try { rendered.recycle() } catch (error: Throwable) { AppLog.d("PageRendering", "Optional operation failed", error) }
                }
                AppLog.i(TAG, "vector page p${page + 1}: render ${renderMs}ms " +
                    "png ${System.currentTimeMillis() - encodeStart}ms")
                postMain {
                    if (encodeFailure == null) callback(true, pngPath)
                    else callback(false, encodeFailure!!)
                }
            }
        }
    }
}

/**
 * Render a PDF page for printing while keeping both host text-selection
 * styles and Supernote sidecar handwriting visible. The host compositor is
 * used only when the requested PDF is currently open in Reader; all other
 * sources fall back to deterministic local-PDF + Element rendering.
 */
fun SupernoteSdkBridge.exportPdfPageWithAnnotations(
    path: String,
    page: Int,
    pngPath: String,
    callback: (Boolean, String) -> Unit,
    targetWidth: Int = PrintSession.VECTOR_TARGET_WIDTH,
    inkMap: IntArray? = null,
    textColor: Int? = null,
    textRemap: IntArray? = null,
    thumbnail: Boolean = false,
) {
    if (!path.endsWith(".pdf", ignoreCase = true) || !File(path).isFile) {
        callback(false, "PDF 文件不存在")
        return
    }
    File(pngPath).parentFile?.mkdirs()
    getMarkPagesQuiet(path) { markPages ->
        if (!shouldReadPdfElements(page, markPages)) {
            callHost("getPageSize", listOf(pdfAnnotationPath(path), page), retryForeground = !thumbnail) { sizeValue, _ ->
                val hostSize = sizeValue as? SizeF
                val pageW = hostSize?.width?.toInt()?.takeIf { it > 0 }
                    ?: reactContext.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                val pageH = hostSize?.height?.toInt()?.takeIf { it > 0 }
                    ?: reactContext.resources.displayMetrics.heightPixels.coerceAtLeast(1)
                renderPdfBasePngWithTextMarks(
                    path, page, pngPath, pageW, pageH, targetWidth,
                ) { failure ->
                    if (failure != null) {
                        callback(false, failure)
                        return@renderPdfBasePngWithTextMarks
                    }
                    renderExecutor.execute {
                        if (InkColorRemap.isActive(textRemap)) remapPdfText(path, page, pngPath, textRemap!!)
                        postMain { callback(true, pngPath) }
                    }
                }
            }
            return@getMarkPagesQuiet
        }

        callHost("getPageSize", listOf(pdfAnnotationPath(path), page), retryForeground = !thumbnail) { sizeValue, _ ->
            val hostSize = sizeValue as? SizeF
            val pageW = hostSize?.width?.toInt()?.takeIf { it > 0 }
                ?: reactContext.resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val pageH = hostSize?.height?.toInt()?.takeIf { it > 0 }
                ?: reactContext.resources.displayMetrics.heightPixels.coerceAtLeast(1)
            AppLog.i(TAG, "PDF marked page ${page + 1} -> element overlay (${pageW}x$pageH)")
            renderPdfPageWithElements(
                path, page, pngPath, pageW, pageH, callback, targetWidth, inkMap,
                textColor, textRemap, thumbnail,
            )
        }
    }
}

/** Returns an error message, or null after writing the base PDF page PNG. */
private fun SupernoteSdkBridge.renderPdfBasePng(
    path: String,
    page: Int,
    outputPath: String,
    forcedPageAspect: Pair<Int, Int>?,
    targetWidth: Int = PrintSession.VECTOR_TARGET_WIDTH,
): String? = try {
    val targetW = targetWidth
    val textMarks = SupernoteTextMarks.read(File("$path.mark")).marks.filter { it.page == page }
    android.os.ParcelFileDescriptor.open(
        File(path), android.os.ParcelFileDescriptor.MODE_READ_ONLY,
    ).use { fd ->
        android.graphics.pdf.PdfRenderer(fd).use { renderer ->
            require(page in 0 until renderer.pageCount) { "PDF 页码越界" }
            renderer.openPage(page).use { pdfPage ->
                val targetH = forcedPageAspect?.let { (w, h) ->
                    Math.round(targetW * (h.toFloat() / w.coerceAtLeast(1))).coerceAtLeast(1)
                } ?: Math.round(
                    targetW * (pdfPage.height.toFloat() / pdfPage.width.coerceAtLeast(1)),
                ).coerceAtLeast(1)
                val bitmap = android.graphics.Bitmap.createBitmap(
                    targetW, targetH, android.graphics.Bitmap.Config.ARGB_8888,
                )
                try {
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    pdfPage.render(
                        bitmap, null, null,
                        android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                    )
                    if (textMarks.isNotEmpty()) {
                        val canvas = android.graphics.Canvas(bitmap)
                        canvas.scale(targetW.toFloat() / pdfPage.width, targetH.toFloat() / pdfPage.height)
                        SupernoteTextMarks.draw(canvas, textMarks)
                        AppLog.i(TAG, "PDF local text marks: page=${page + 1} count=${textMarks.size} width=$targetW")
                    }
                    FileOutputStream(outputPath).use { out ->
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) {
                            "PDF 基础页 PNG 编码失败"
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
    null
} catch (t: Throwable) {
    messageOf(t)
}

/**
 * Render the PDF base with the host's text-selection layer when possible.
 * generateCurrentDocImage has no path parameter, so only use it after
 * confirming that the requested PDF is the currently open document. The
 * local PdfRenderer fallback combines the original PDF with sidecar text
 * marks when the host compositor is unavailable or another PDF is selected.
 */
internal fun SupernoteSdkBridge.renderPdfBasePngWithTextMarks(
    path: String,
    page: Int,
    outputPath: String,
    pageW: Int,
    pageH: Int,
    targetWidth: Int,
    callback: (String?) -> Unit,
) {
    val outputWidth = targetWidth.coerceIn(1, 5120)
    val outputHeight = Math.round(
        outputWidth * (pageH.toFloat() / pageW.coerceAtLeast(1)),
    ).coerceIn(1, 5120)

    fun fallback(reason: String) {
        AppLog.i(TAG, "PDF text-mark compositor fallback: $reason")
        renderExecutor.execute {
            val failure = renderPdfBasePng(
                path,
                page,
                outputPath,
                pageW to pageH,
                outputWidth,
            )
            postMain { callback(failure) }
        }
    }

    getCurrentFilePath { currentPath, currentError ->
        val sameDocument = currentPath != null && sameDocumentPath(currentPath, path)
        if (!sameDocument) {
            fallback(
                "requested=${File(path).name} current=${currentPath ?: "<empty>"}" +
                    (currentError?.let { " error=$it" } ?: ""),
            )
            return@getCurrentFilePath
        }

        runCatching { File(outputPath).delete() }
        callHost(
            "generateCurrentDocImage",
            listOf(
                page,
                outputPath,
                SizeF(outputWidth.toFloat(), outputHeight.toFloat()),
                1,
            ),
            retryForeground = true,
        ) { value, error ->
            val output = File(outputPath)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (value == true && output.isFile && output.length() > 0L) {
                android.graphics.BitmapFactory.decodeFile(outputPath, bounds)
            }
            if (value != true || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                fallback(
                    "requested=${File(path).name} page=${page + 1}" +
                        (error?.let { " error=$it" } ?: " result=$value"),
                )
                return@callHost
            }

            getCurrentFilePath { finalPath, finalError ->
                if (finalPath == null || !sameDocumentPath(finalPath, path)) {
                    runCatching { output.delete() }
                    fallback(
                        "document changed to ${finalPath ?: "<empty>"}" +
                            (finalError?.let { " error=$it" } ?: ""),
                    )
                } else {
                    AppLog.i(
                        TAG,
                        "PDF text-mark compositor used: page=${page + 1} " +
                            "size=${bounds.outWidth}x${bounds.outHeight}",
                    )
                    postMain { callback(null) }
                }
            }
        }
    }
}

/** [pngPath] holds the full image for [page] of [path] before document text recoloring. */
internal fun SupernoteSdkBridge.remapPdfText(path: String, page: Int, pngPath: String, map: IntArray) {
    runCatching {
        val boxes = DocConverter.pdfTextBoxes(path, page)
        InkColorRemap.remapFileInBoxes(pngPath, map, boxes)
        AppLog.d(TAG, "pdf text remap ${File(pngPath).name} p${page + 1}: ${boxes.size / 4} lines")
    }.onFailure { AppLog.w(TAG, "pdf text remap failed", it) }
}

private fun SupernoteSdkBridge.renderPdfPageWithElements(
    path: String,
    page: Int,
    pngPath: String,
    pageW: Int,
    pageH: Int,
    callback: (Boolean, String) -> Unit,
    targetWidth: Int = PrintSession.VECTOR_TARGET_WIDTH,
    inkMap: IntArray? = null,
    textColor: Int? = null,
    textRemap: IntArray? = null,
    thumbnail: Boolean = false,
) {
    val templatePath = pngPath.replace(Regex("\\.png$", RegexOption.IGNORE_CASE), "_pdfbase.png")
    // Recolor the body before compositing annotations to preserve black strokes in their original color.
    renderPdfBasePngWithTextMarks(path, page, templatePath, pageW, pageH, targetWidth) { baseFailure ->
        fun continueOnMain() = postMain {
            if (baseFailure != null) {
                callback(false, baseFailure)
                return@postMain
            }
            enqueueElements(pdfAnnotationPath(path), page, highPriority = true, preview = thumbnail) { elements, error, release ->
                if (elements == null) {
                    release()
                    try { File(templatePath).delete() } catch (error: Throwable) { AppLog.d("PageRendering", "Optional operation failed", error) }
                    callback(false, error ?: Strings.t("doc_ann_empty"))
                    return@enqueueElements
                }
                // Use generateLayerPreviewImage for annotations containing pasted images, as for
                // note pages.
                val hasPictures = elements.any { it.type == Element.TRAIL_TYPE_PICTURE }
                val layerPreviewPath = pngPath.replace(
                    Regex("\\.png$", RegexOption.IGNORE_CASE), "_layer0.png",
                )
                fun renderWith(previewPath: String) {
                    renderExecutor.execute {
                        var bitmap: android.graphics.Bitmap? = null
                        var failure: String? = null
                        try {
                            val contourScale = PageContourFrame.resolve(
                                reactContext, elements, pageW, pageH,
                                "pdf-ann ${File(path).name} p${page + 1}",
                            )
                            bitmap = VectorPageRenderer.render(
                                elements,
                                pageW,
                                pageH,
                                templatePath,
                                targetWidth,
                                contourScale = contourScale,
                                inkMap = inkMap,
                                textColorOverride = textColor,
                                layerPreviews = mapOf(0 to previewPath),
                                document = true,
                            )
                            FileOutputStream(pngPath).use { output ->
                                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) {
                                    "PDF 批注页 PNG 编码失败"
                                }
                            }
                        } catch (t: Throwable) {
                            AppLog.e(TAG, "PDF annotation page render", t)
                            failure = messageOf(t)
                        } finally {
                            try { bitmap?.recycle() } catch (error: Throwable) { AppLog.d("PageRendering", "Optional operation failed", error) }
                            release()
                            try { File(templatePath).delete() } catch (error: Throwable) { AppLog.d("PageRendering", "Optional operation failed", error) }
                            if (previewPath.isNotEmpty()) {
                                try { File(previewPath).delete() } catch (error: Throwable) { AppLog.d("PageRendering", "Optional operation failed", error) }
                            }
                        }
                        postMain {
                            if (failure == null && File(pngPath).isFile && File(pngPath).length() > 0L) {
                                callback(true, pngPath)
                            } else {
                                callback(false, failure ?: "PDF 批注页渲染结果为空")
                            }
                        }
                    }
                }
                if (!hasPictures) {
                    renderWith("")
                } else {
                    AppLog.i(TAG, "PDF marked page has pictures, requesting layer preview")
                    callHost(
                        "generateLayerPreviewImage",
                        listOf(path, page, 0, layerPreviewPath),
                    ) { v0, _ ->
                        if (v0 == true && File(layerPreviewPath).isFile) {
                            renderWith(layerPreviewPath)
                        } else {
                            callHost(
                                "generateLayerPreviewImage",
                                listOf(path, page, -1, layerPreviewPath),
                            ) { v1, e1 ->
                                if (v1 == true && File(layerPreviewPath).isFile) {
                                    renderWith(layerPreviewPath)
                                } else {
                                    AppLog.w(TAG, "layer preview unavailable: $e1, pictures skipped")
                                    renderWith("")
                                }
                            }
                        }
                    }
                }
            }
        }
        // Decode, recolor and encode the full PNG on the render thread before returning to the main thread.
        val remap = textRemap?.takeIf { baseFailure == null && InkColorRemap.isActive(it) }
        if (remap != null) {
            renderExecutor.execute {
                remapPdfText(path, page, templatePath, remap)
                continueOnMain()
            }
        } else {
            continueOnMain()
        }
    }
}

/** Local PDF base for pages where sidecar annotations are explicitly disabled. */
internal fun SupernoteSdkBridge.renderPlainPdf(
    path: String, page: Int, output: File, width: Int, remap: IntArray? = null,
): Pair<Int, Int> {
    val size = android.os.ParcelFileDescriptor.open(File(path), android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        android.graphics.pdf.PdfRenderer(fd).use { reader ->
            require(page in 0 until reader.pageCount)
            reader.openPage(page).use { source ->
                val height = (width.toLong() * source.height / source.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    source.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    output.outputStream().use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                    width to height
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
    if (remap != null) remapPdfText(path, page, output.path, remap)
    return size
}
