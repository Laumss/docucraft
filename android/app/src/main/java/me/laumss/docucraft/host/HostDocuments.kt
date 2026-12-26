package me.laumss.docucraft.host

import android.util.SizeF
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReadableArray
import java.io.File
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.print.NoteLinkAreas
import me.laumss.docucraft.print.PageContourFrame
import me.laumss.docucraft.print.PdfAnnotationExporter
import me.laumss.docucraft.print.SupernoteInk

private const val TAG = "HostDocuments"

fun SupernoteSdkBridge.getPluginDirPath(callback: (String?, String?) -> Unit) {
    invokePromise("NativePluginManager", "getPluginDirPath", emptyList()) { value, error ->
        callback((value as? String)?.takeIf { it.isNotBlank() }, error)
    }
}

fun SupernoteSdkBridge.getCurrentDocument(
    callback: (path: String?, total: Int, currentPage: Int, error: String?) -> Unit,
) {
    getCurrentFilePath { path, pathError ->
        if (path == null) {
            callback(null, 0, 0, pathError ?: Strings.t("path_empty"))
            return@getCurrentFilePath
        }
        getCurrentDocumentDetails(path) { total, currentPage, detailError ->
            callback(path, total, currentPage, detailError)
        }
    }
}

fun SupernoteSdkBridge.getCurrentFilePath(callback: (String?, String?) -> Unit) {
    callHost("getCurrentFilePath", emptyList()) { pathValue, error ->
        callback((pathValue as? String)?.takeIf { it.isNotBlank() }, error)
    }
}

/** Background grid preloading must not wait for foreground access or retry denied requests. */
fun SupernoteSdkBridge.getCurrentFilePathQuiet(callback: (String?) -> Unit) {
    callHost("getCurrentFilePath", emptyList(), retryForeground = false) { pathValue, _ ->
        callback((pathValue as? String)?.takeIf { it.isNotBlank() })
    }
}

/** Zero-based PDF pages containing ink or shape annotations, for the grid and printing. */
fun SupernoteSdkBridge.getMarkPagesQuiet(pdfPath: String, callback: (Set<Int>?) -> Unit) {
    callHost("getMarkPages", listOf(pdfPath), retryForeground = false) { value, error ->
        if (error != null) AppLog.w(TAG, "getMarkPages(${File(pdfPath).name}): $error")
        callback(if (error == null) markPageIndex(value) else null)
    }
}

/** Render the annotation layer for zero-based [page] from the mark file at [width]. */
fun SupernoteSdkBridge.exportMarkLayer(markPath: String, page: Int, pngPath: String, width: Int, callback: (Boolean, String?) -> Unit) {
    File(pngPath).parentFile?.mkdirs()
    callHost("getPageSize", listOf(markPath, page), retryForeground = false) { sizeValue, _ ->
        val size = sizeValue as? SizeF
        val w = size?.width?.takeIf { it > 0f } ?: 1920f
        val h = size?.height?.takeIf { it > 0f } ?: 2560f
        callHost(
            "generateMarkThumbnails",
            listOf(markPath, page, pngPath, SizeF(width.toFloat(), width * h / w)),
            retryForeground = false,
        ) { value, error ->
            val ok = value == true && File(pngPath).isFile && File(pngPath).length() > 0L
            callback(ok, if (ok) null else error ?: "result=$value")
        }
    }
}

/** Render zero-based [page] of the PDF open in the reader, including text annotations. */
fun SupernoteSdkBridge.exportCurrentDocPage(
    pdfPath: String,
    page: Int,
    pngPath: String,
    width: Int,
    height: Int,
    callback: (Boolean, String?) -> Unit,
) {
    getCurrentFilePathQuiet { current ->
        if (current == null || !sameDocumentPath(current, pdfPath)) {
            callback(false, "current=${current ?: "<empty>"}")
            return@getCurrentFilePathQuiet
        }
        File(pngPath).parentFile?.mkdirs()
        runCatching { File(pngPath).delete() }
        callHost(
            "generateCurrentDocImage",
            listOf(page, pngPath, SizeF(width.toFloat(), height.toFloat()), 1),
            retryForeground = false,
        ) { value, error ->
            if (value != true || File(pngPath).length() <= 0L) {
                callback(false, error ?: "result=$value")
                return@callHost
            }
            getCurrentFilePathQuiet { after ->
                if (after == null || !sameDocumentPath(after, pdfPath)) {
                    runCatching { File(pngPath).delete() }
                    callback(false, "document changed to ${after ?: "<empty>"}")
                } else {
                    callback(true, null)
                }
            }
        }
    }
}

/** Quietly request the current zero-based page as in [getCurrentFilePathQuiet]. */
fun SupernoteSdkBridge.getCurrentPageNumQuiet(callback: (Int?) -> Unit) {
    callHost("getCurrentPageNum", emptyList(), retryForeground = false) { pageValue, _ ->
        callback(when (pageValue) {
            is Number -> pageValue.toInt()
            is String -> pageValue.trim().toIntOrNull()
            else -> null
        }?.takeIf { it >= 0 })
    }
}

/** Verify the global reader position against the file that opened conversion. */
internal fun SupernoteSdkBridge.readPreviewPosition(path: String, done: (Int?, Int?) -> Unit) {
    getCurrentPageNumQuiet { page ->
        if (page == null) return@getCurrentPageNumQuiet done(null, null)
        fun verify(total: Int?) {
            getCurrentFilePathQuiet { active ->
                if (active != null && sameDocumentPath(active, path)) done(page, total)
                else done(null, null)
            }
        }
        if (path.endsWith(".pdf", true) || path.endsWith(".cbz", true) || path.endsWith(".zip", true))
            verify(null)
        else callHost("getCurrentTotalPages", emptyList(), retryForeground = false) { value, _ ->
            verify((value as? Number)?.toInt()?.takeIf { it > 0 })
        }
    }
}

/** Ask the host for the page count of the current document [path]. */
fun SupernoteSdkBridge.getCurrentTotalPagesQuiet(path: String, callback: (Int?) -> Unit) {
    getCurrentFilePathQuiet { current ->
        if (current == null || !sameDocumentPath(current, path)) {
            callback(null)
            return@getCurrentFilePathQuiet
        }
        callHost("getCurrentTotalPages", emptyList(), retryForeground = false) { value, error ->
            val total = (value as? Number)?.toInt()?.takeIf { it > 0 }
            if (total == null) {
                AppLog.w(TAG, "getCurrentTotalPages(${File(path).name}): ${error ?: "result=$value"}")
                callback(null)
                return@callHost
            }
            getCurrentFilePathQuiet { after ->
                callback(if (after != null && sameDocumentPath(after, path)) total else null)
            }
        }
    }
}

fun SupernoteSdkBridge.getCurrentDocumentDetails(
    path: String,
    callback: (total: Int, currentPage: Int, error: String?) -> Unit,
) {
    val totalMethod = if (isNotePath(path)) "getNoteTotalPageNum" else "getCurrentTotalPages"
    val totalArgs = if (isNotePath(path)) listOf(path) else emptyList()
    callHost(totalMethod, totalArgs) { totalValue, totalError ->
        val total = (totalValue as? Number)?.toInt()
        if (total == null) {
            callback(0, 0, totalError ?: Strings.t("page_count_empty"))
            return@callHost
        }
        callHost("getCurrentPageNum", emptyList()) { pageValue, _ ->
            val page = (pageValue as? Number)?.toInt() ?: 0
            // getCurrentTotalPages/getCurrentPageNum are host-global calls. Re-read
            // the current path before pairing their result with the path captured
            // at panel open; a file switch during IPC must not mix page metadata
            // from the new document with the old source.
            getCurrentFilePath { currentPath, currentError ->
                if (currentPath == null) {
                    callback(0, 0, currentError ?: Strings.t("current_file_empty"))
                } else if (!sameDocumentPath(currentPath, path)) {
                    callback(0, 0, Strings.t("current_document_changed"))
                } else {
                    callback(total, page, null)
                }
            }
        }
    }
}

fun SupernoteSdkBridge.getNoteTotalPageNum(path: String, callback: (Int?, String?) -> Unit) {
    callHost("getNoteTotalPageNum", listOf(path)) { value, error ->
        callback((value as? Number)?.toInt(), error)
    }
}

/** Use getPageSize to determine note orientation. Width greater than height means landscape. */
fun SupernoteSdkBridge.getPageLandscape(path: String, page: Int, callback: (Boolean?, String?) -> Unit) {
    callHost("getPageSize", listOf(path, page)) { value, error ->
        val size = value as? android.util.SizeF
        if (size != null) {
            AppLog.i(TAG, "getPageSize($path, $page) = ${size.width} x ${size.height} " +
                    "→ landscape=${size.width > size.height}")
            callback(size.width > size.height, null)
        } else {
            callback(null, error ?: Strings.t("page_size_failed"))
        }
    }
}

fun SupernoteSdkBridge.exportRasterPage(
    path: String,
    page: Int,
    pngPath: String,
    callback: (Boolean, String) -> Unit,
) {
    File(pngPath).parentFile?.mkdirs()
    if (path.endsWith(".note", ignoreCase = true)) {
        val params = Arguments.createMap().apply {
            putString("notePath", path)
            putInt("page", page)
            putInt("times", 1)
            putString("pngPath", pngPath)
            putInt("type", 1)
        }
        callHost("generateNotePng", listOf(params)) { value, error ->
            val success = value == true && File(pngPath).exists()
            callback(success, if (success) pngPath else error ?: Strings.t("note_export_empty"))
        }
    } else if (path.endsWith(".mark", ignoreCase = true)) {
        exportMarkPage(path, page, pngPath, null, callback)
    } else {
        callHost(
            "generateCurrentDocImage",
            listOf(page, pngPath, SizeF(1920f, 2560f), 0),
        ) { value, error ->
            val success = value == true && File(pngPath).exists()
            callback(success, if (success) pngPath else error ?: Strings.t("doc_export_empty"))
        }
    }
}

/**
 * Host-rendered page for a picker thumbnail. .mark renders at [width];
 * generateNotePng has no size parameter, so .note pages come out full size
 * and the caller scales them down.
 */
fun SupernoteSdkBridge.exportThumbnailPage(
    path: String,
    page: Int,
    pngPath: String,
    width: Int,
    callback: (Boolean, String) -> Unit,
) {
    if (path.endsWith(".mark", ignoreCase = true)) {
        exportMarkPage(path, page, pngPath, width, callback)
    } else {
        exportRasterPage(path, page, pngPath, callback)
    }
}

private fun SupernoteSdkBridge.exportMarkPage(
    path: String,
    page: Int,
    pngPath: String,
    targetWidth: Int?,
    callback: (Boolean, String) -> Unit,
) {
    File(pngPath).parentFile?.mkdirs()
    callHost("getPageSize", listOf(path, page)) { sizeValue, _ ->
        val pageSize = sizeValue as? SizeF
        val sourceW = pageSize?.width?.takeIf { it > 0f } ?: 1920f
        val sourceH = pageSize?.height?.takeIf { it > 0f } ?: 2560f
        val outputSize = if (targetWidth != null) {
            SizeF(targetWidth.toFloat(), targetWidth * sourceH / sourceW)
        } else {
            SizeF(sourceW, sourceH)
        }
        callHost(
            "generateMarkThumbnails",
            listOf(path, page, pngPath, outputSize),
        ) { value, error ->
            val success = value == true && File(pngPath).isFile && File(pngPath).length() > 0L
            callback(success, if (success) pngPath else error ?: Strings.t("ann_export_empty"))
        }
    }
}

internal fun shouldReadPdfElements(page: Int, markPages: Set<Int>?): Boolean =
    markPages == null || page in markPages

internal fun markPageIndex(value: Any?): Set<Int>? {
    val entries = when (value) {
        is IntArray -> value.asList()
        is Array<*> -> value.asList()
        is List<*> -> value
        is ReadableArray -> value.toArrayList()
        else -> return null
    }
    return entries.mapTo(mutableSetOf()) { entry ->
        val number = entry as? Number ?: return null
        val page = number.toInt()
        if (page < 0 || page.toDouble() != number.toDouble()) return null
        page
    }
}

internal fun SupernoteSdkBridge.sameDocumentPath(first: String, second: String): Boolean {
    fun canonical(path: String): String = runCatching {
        File(path).canonicalPath
    }.getOrElse {
        File(path).absolutePath
    }
    return canonical(first) == canonical(second)
}

internal fun SupernoteSdkBridge.pdfAnnotationPath(path: String): String =
    File("$path.mark").takeIf { it.isFile }?.absolutePath ?: path

private fun SupernoteSdkBridge.enqueueLinkElements(
    path: String,
    page: Int,
    highPriority: Boolean,
    isCurrent: () -> Boolean = { true },
    callback: (List<Element>?, String?, () -> Unit) -> Unit,
) {
    loadNoteLayers(path, page) { layers, error ->
        if (!isCurrent()) return@loadNoteLayers
        if (error != null) {
            callback(null, error) {}
            return@loadNoteLayers
        }
        enqueueElements(path, page, highPriority, isCurrent, preview = !highPriority) { elements, failure, release ->
            val visible = if (layers != null && elements != null) layers.visibleElements(elements) else elements
            callback(visible, failure, release)
        }
    }
}

/** Keep link areas for note page [page] so fast rendering can preserve their colors. */
fun SupernoteSdkBridge.noteLinkAreas(path: String, page: Int, callback: (List<android.graphics.RectF>) -> Unit) {
    NoteLinkAreas.get(path, page)?.let {
        callback(it)
        return
    }
    enqueueLinkElements(path, page, highPriority = true) { elements, error, release ->
        val areas = elements?.let { NoteLinkAreas.fromElements(it) }
        if (areas != null) NoteLinkAreas.put(path, page, areas)
        else AppLog.w(TAG, "link areas ${File(path).name} p${page + 1}: $error")
        release()
        postMain { callback(areas ?: emptyList()) }
    }
}

fun SupernoteSdkBridge.scanLinks(
    path: String,
    total: Int,
    generation: Int,
    isCurrent: (Int) -> Boolean,
    onLink: (String, Int) -> Unit,
    isPaused: () -> Boolean = { false },
) {
    val seen = HashSet<String>()
    var pausedAt = -1
    fun scan(page: Int, cacheRetries: Int = 0) {
        if (closed || page >= total || !isCurrent(generation)) return
        // Pause during printing and conversion. Fetching elements may require the host to process
        // thousands of strokes per page.
        if (isPaused()) {
            if (pausedAt != page) {
                pausedAt = page
                AppLog.i(TAG, "link scan paused at page ${page + 1}/$total")
            }
            mainHandler.postDelayed({ scan(page, cacheRetries) }, 1_000L)
            return
        }
        if (pausedAt >= 0) {
            AppLog.i(TAG, "link scan resumed at page ${page + 1}/$total")
            pausedAt = -1
        }
        enqueueLinkElements(path, page, highPriority = false, isCurrent = { isCurrent(generation) }) { elements, error, release ->
            // Give interactive jobs the queue between attempts, retaining the original page during cache pressure.
            if (elements == null && error == Strings.t("elements_releasing") && cacheRetries < 7) {
                release()
                mainHandler.postDelayed({ scan(page, cacheRetries + 1) }, 1_000L)
                return@enqueueLinkElements
            }
            // Cache link bounds here to avoid fetching elements again when recoloring.
            if (elements != null) NoteLinkAreas.put(path, page, NoteLinkAreas.fromElements(elements))
            if (elements != null && isCurrent(generation)) {
                elements.forEach { element ->
                    if (element.type != Element.TRAIL_TYPE_LINK) return@forEach
                    val link = element.link ?: return@forEach
                    val destination = link.destFilePath.orEmpty()
                    if (destination.isEmpty() || link.linkType !in 1..2 || !seen.add(destination)) {
                        return@forEach
                    }
                    onLink(destination, link.destPageNum.coerceAtLeast(0))
                }
            }
            release()
            mainHandler.postDelayed({ scan(page + 1) }, 150L)
        }
    }
    scan(0)
}

/**
 * Collect document handwriting into lightweight page-pixel data before
 * releasing the Host trail cache. Read the companion mark directly when
 * available so annotation pages use mark metadata rather than the document
 * reader's current pagination cache.
 */
fun SupernoteSdkBridge.collectDocumentAnnotations(
    documentPath: String,
    callback: (List<PdfAnnotationExporter.Page>?, String?) -> Unit,
) {
    if (!documentPath.endsWith(".pdf", ignoreCase = true)) {
        callback(null, Strings.t("ann_pdf_only"))
        return
    }
    callHost("getMarkPages", listOf(documentPath)) { value, error ->
        if (error != null) {
            callback(null, error)
            return@callHost
        }
        val markPages = markPageIndex(value).orEmpty().sorted()

        val annotationPath = File("$documentPath.mark").takeIf { it.isFile }?.absolutePath
            ?: documentPath
        AppLog.i(TAG, "collectDocumentAnnotations: ${File(documentPath).name} markPages=$markPages source=${File(annotationPath).name}")
        if (markPages.isEmpty()) {
            callback(emptyList(), null)
            return@callHost
        }

        val result = ArrayList<PdfAnnotationExporter.Page>(markPages.size)
        fun collectAt(index: Int) {
            if (closed) return
            if (index >= markPages.size) {
                callback(result, null)
                return
            }
            val page = markPages[index]
            callHost("getPageSize", listOf(annotationPath, page)) { sizeValue, sizeError ->
                if (sizeError != null) AppLog.w(TAG, "collectDocumentAnnotations: page=$page size fallback: $sizeError")
                val hostSize = sizeValue as? SizeF
                val fallbackW = reactContext.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                val fallbackH = reactContext.resources.displayMetrics.heightPixels.coerceAtLeast(1)
                val pageW = hostSize?.width?.toInt()?.takeIf { it > 0 } ?: fallbackW
                val pageH = hostSize?.height?.toInt()?.takeIf { it > 0 } ?: fallbackH

                enqueueElements(annotationPath, page, highPriority = true) { elements, elementsError, release ->
                    if (elements == null) {
                        AppLog.e(TAG, "collectDocumentAnnotations: page=$page failed: $elementsError")
                        release()
                        callback(null, elementsError ?: Strings.t("doc_ann_empty"))
                        return@enqueueElements
                    }
                    val strokes = try {
                        val contourScale = PageContourFrame.resolve(
                            reactContext, elements, pageW, pageH,
                            "doc-ann ${File(annotationPath).name} p${page + 1}",
                        )
                        elements.mapIndexedNotNull { elementIndex, element ->
                            SupernoteInk.copyAnnotation(element, pageW, pageH, page, elementIndex, contourScale)
                        }
                    } catch (t: Throwable) {
                        release()
                        callback(null, messageOf(t))
                        return@enqueueElements
                    }
                    release()
                    val contourStrokes = strokes.count { it.contours.isNotEmpty() }
                    AppLog.i(
                        TAG,
                        "collectDocumentAnnotations: page=$page strokes=${strokes.size} " +
                            "nativeContours=$contourStrokes contourOnly=${strokes.count { it.segments.isEmpty() && it.contours.isNotEmpty() }} " +
                            "coordinateSpace=note-page-px size=${pageW}x$pageH",
                    )
                    result.add(PdfAnnotationExporter.Page(page, pageW, pageH, strokes))
                    mainHandler.post { collectAt(index + 1) }
                }
            }
        }
        collectAt(0)
    }
}
