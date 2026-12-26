package me.laumss.docucraft.print

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import java.io.File
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.Strings

/** Driverless job. The caller owns the source PNGs/PDF. All encoded payloads are private. */
internal class PrintDelivery(
    private val target: PrintTarget,
    private val options: PrintSession.Options,
    private val cancelled: () -> Boolean,
    private val updateStatus: (String) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val TAG = "PrintDelivery"
    private fun t(key: String, vararg args: Any) = Strings.t(key, *args)

    fun send(expanded: List<String>, preparedPdfPath: String?) {
        val paper = options.paper
        val arrangement = options.layout
        val sides = options.sides
        val dpi = options.dpi
        val landscape = options.landscape
        val marginMm = options.marginMm
        val jobName = options.jobName
        val inkChoices = options.ink
        val textChoice = maxOf(options.noteText, options.pdfText)
        val linkChoice = options.noteLink
        val sheetLandscape = options.rotateSheet
        val rotateSheet = sheetLandscape
        val jobStart = System.currentTimeMillis()
        val transientPdfFile = preparedPdfPath?.let(::File)
        val tempFiles = ArrayList<File>()
        try {
            Dirs.checkActive(cancelled)
            // Automatic color detection
            // Treat enabled ink, text or link color mapping as color output.
            // If the printer supports color, also sample source pixels.
            val explicitColorRemap = InkColorRemap.isActive(inkChoices) || textChoice != 0 || linkChoice != 0
            val printerMaySupportColor = target.color ||
                (target.caps?.colorSupported != false &&
                    target.caps?.candidateFormats(target.hints).orEmpty().any { target.acceptsColor(it) })
            val contentHasColor = when {
                explicitColorRemap -> true
                !printerMaySupportColor -> false
                preparedPdfPath != null ->
                    PwgRasterEncoder.pdfFileHasColor(preparedPdfPath)
                else -> PwgRasterEncoder.pngFilesHaveColor(expanded)
            }
            val mediaName = PwgRasterEncoder.paperToSetup(paper).pageSizeName
            val endpointConfig = target.endpoint
            val allowPdfPromotion = dpi > PrintSession.PRINT_DPI_FAST && !rotateSheet
            val plan = IppPrintClient.negotiateJobPlan(
                config = endpointConfig,
                caps = target.caps,
                hints = target.hints,
                jobName = jobName,
                media = mediaName,
                sides = sides,
                useColor = contentHasColor && (target.color),
                requestedDpi = dpi,
                allowPdfPromotion = allowPdfPromotion,
            )
            val formatsToTry = listOf(plan.format) + plan.fallbackFormats
            for ((attemptIdx, currentFormat) in formatsToTry.withIndex()) {
                if (cancelled()) throw java.util.concurrent.CancellationException()
                if (attemptIdx > 0) {
                    handler.post {
                        if (!cancelled()) {
                            updateStatus(t("switching_print_format", currentFormat.mimeType))
                        }
                    }
                }
                val formatDpi = target.dpiFor(currentFormat, dpi)
                if (formatDpi != dpi) {
                    AppLog.i(
                        TAG,
                        "printer raster cap for ${currentFormat.mimeType}: " +
                            "clamping requested ${dpi}dpi -> ${formatDpi}dpi " +
                            "(supported=${target.caps?.resolutionsFor(currentFormat, target.hints)})",
                    )
                }
                val useColor = contentHasColor && target.acceptsColor(currentFormat)
                val renderStart = System.currentTimeMillis()
                val payloadFile: File
                var firstPageEnd = 0L
                if (currentFormat == IppPrintClient.PrintDocFormat.PDF) {
                    payloadFile = preparePdfPrintPayload(
                        expandedPngs = expanded,
                        paper = paper,
                        arrangement = arrangement,
                        sheetLandscape = sheetLandscape,
                        marginMm = marginMm,
                        preparedPdfPath = preparedPdfPath,
                        tempFiles = tempFiles,
                        updateStatus = updateStatus,
                    ) ?: throw java.util.concurrent.CancellationException()
                } else {
                    val rasterFormat = if (currentFormat == IppPrintClient.PrintDocFormat.APPLE_URF) {
                        PwgRasterEncoder.RasterFormat.URF
                    } else {
                        PwgRasterEncoder.RasterFormat.PWG
                    }
                    val pixelMode = target.pixelMode(currentFormat, useColor)
                    val sheetBack = target.sheetBack
                    val outRaster = Dirs.workFile(
                        "docucraft_print_${System.nanoTime()}.${rasterFormat.ext}",
                    ).also { tempFiles += it }
                    val totalSheets = countOutputSheets(
                        preparedPdfPath, expanded.size, paper, arrangement, sheetLandscape, marginMm,
                    )
                    val setup = PwgRasterEncoder.paperToSetup(
                        paper = paper,
                        dpi = formatDpi,
                        color = pixelMode == PwgRasterEncoder.PixelMode.SRGB_8,
                        format = rasterFormat,
                        pixelMode = pixelMode,
                        sides = sides,
                        sheetBack = sheetBack,
                        totalPages = totalSheets,
                    )
                    AppLog.i(
                        TAG,
                        "print setup: format=${rasterFormat.mimeType} pixelMode=$pixelMode " +
                            "$paper ${formatDpi}dpi contentColor=$contentHasColor useColor=$useColor " +
                            "landscape=$landscape rotateSheet=$rotateSheet sides=$sides back=$sheetBack " +
                            "sheets=$totalSheets page=${setup.widthPx}x${setup.heightPx}px",
                    )
                    outRaster.outputStream().buffered(256 * 1024).use { stream ->
                        val writer = PwgRasterEncoder.StreamWriter(stream, setup)
                        val stripRows = PwgRasterEncoder.DEFAULT_STRIP_ROWS
                        if (preparedPdfPath != null) {
                            AppLog.i(TAG, "precise vector PDF ready: ${File(preparedPdfPath).length() / 1024}KB")
                            val fd = android.os.ParcelFileDescriptor.open(
                                File(preparedPdfPath), android.os.ParcelFileDescriptor.MODE_READ_ONLY,
                            )
                            val renderer = android.graphics.pdf.PdfRenderer(fd)
                            val pageCount = renderer.pageCount
                            try {
                                AppLog.i(TAG, "rasterize pdf pages=${renderer.pageCount}")
                                for (i in 0 until renderer.pageCount) {
                                    if (cancelled()) throw java.util.concurrent.CancellationException()
                                    val shownPage = i + 1
                                    handler.post {
                                        if (!cancelled()) {
                                            updateStatus(t("raster_page_n", shownPage, pageCount, formatDpi))
                                        }
                                    }
                                    val pageStart = System.currentTimeMillis()
                                    var renderMs = 0L
                                    var encodeMs = 0L
                                    val backTransform = setup.backTransformForSheet(i)
                                    val pdfPage = renderer.openPage(i)
                                    try {
                                        val scaleX = setup.widthPx.toFloat() / pdfPage.width
                                        val scaleY = setup.heightPx.toFloat() / pdfPage.height
                                        val rotateScale = setup.widthPx.toFloat() / pdfPage.height
                                        writer.beginPage()
                                        var y = 0
                                        while (y < setup.heightPx) {
                                            Dirs.checkActive(cancelled)
                                            val rows = minOf(stripRows, setup.heightPx - y)
                                            val pageY = if (backTransform.flipY) setup.heightPx - y - rows else y
                                            val strip = Bitmap.createBitmap(
                                                setup.widthPx, rows, Bitmap.Config.ARGB_8888,
                                            )
                                            try {
                                                val t0 = System.currentTimeMillis()
                                                strip.eraseColor(Color.WHITE)
                                                val matrix = android.graphics.Matrix()
                                                if (rotateSheet) {
                                                    matrix.setValues(floatArrayOf(
                                                        0f, -rotateScale, pdfPage.height * rotateScale,
                                                        rotateScale, 0f, 0f,
                                                        0f, 0f, 1f,
                                                    ))
                                                } else {
                                                    matrix.setScale(scaleX, scaleY)
                                                }
                                                matrix.postTranslate(0f, -pageY.toFloat())
                                                pdfPage.render(
                                                    strip,
                                                    android.graphics.Rect(0, 0, setup.widthPx, rows),
                                                    matrix,
                                                    android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_PRINT,
                                                )
                                                PwgRasterEncoder.applyBackTransformInPlace(strip, backTransform)
                                                val t1 = System.currentTimeMillis()
                                                writer.writeRows(strip)
                                                renderMs += t1 - t0
                                                encodeMs += System.currentTimeMillis() - t1
                                            } finally {
                                                strip.recycle()
                                            }
                                            y += rows
                                        }
                                    } finally {
                                        pdfPage.close()
                                    }
                                    AppLog.i(TAG, "rasterize pdf page ${i + 1}/${renderer.pageCount}: " +
                                            "render ${renderMs}ms encode ${encodeMs}ms " +
                                            "total ${System.currentTimeMillis() - pageStart}ms")
                                }
                            } finally {
                                renderer.close()
                                fd.close()
                            }
                        } else {
                            val template = PrintSheetLayout.sheetFor(
                                paper, arrangement, sheetLandscape, marginMm = marginMm,
                            )
                            val perSheet = template.cells.size
                            var idx = 0
                            var sheetNo = 0
                            while (idx < expanded.size) {
                                if (cancelled()) throw java.util.concurrent.CancellationException()
                                sheetNo++
                                val group = expanded.subList(idx, minOf(idx + perSheet, expanded.size))
                                val shownSheet = sheetNo
                                handler.post {
                                    if (!cancelled()) {
                                        updateStatus(t("raster_page_n", shownSheet, totalSheets, formatDpi))
                                    }
                                }
                                val t0 = System.currentTimeMillis()
                                val bitmaps = ArrayList<Bitmap>(group.size)
                                try {
                                    for (png in group) {
                                        bitmaps.add(BitmapFactory.decodeFile(png)
                                            ?: throw RuntimeException(t("read_failed", png)))
                                    }
                                    val sheet = PrintSheetLayout.sheetFor(
                                        paper, arrangement, sheetLandscape,
                                        sourceLandscape = bitmaps[0].width > bitmaps[0].height,
                                        marginMm = marginMm,
                                    )
                                    val t1 = System.currentTimeMillis()
                                    val stats = PwgRasterEncoder.writeComposedSheet(
                                        writer = writer,
                                        sheet = sheet,
                                        pages = bitmaps,
                                        rotateSheet = rotateSheet,
                                        stripHeight = stripRows,
                                        sheetIndex = sheetNo - 1,
                                    )
                                    AppLog.i(TAG, "compose sheet $sheetNo/$totalSheets: ${group.size} pages " +
                                            "decode ${t1 - t0}ms compose ${stats.composeMs}ms " +
                                            "encode ${stats.encodeMs}ms")
                                } finally {
                                    bitmaps.forEach { it.recycle() }
                                }
                                idx += group.size
                            }
                        }
                        firstPageEnd = writer.firstPageEnd
                    }
                    payloadFile = outRaster
                }
                val encodeElapsed = System.currentTimeMillis() - renderStart
                AppLog.i(
                    TAG,
                    "payload ready (${currentFormat.mimeType}): ${payloadFile.length() / 1024}KB " +
                        "in ${encodeElapsed}ms (page1=$firstPageEnd B), sending over IPP",
                )
                if (cancelled()) throw java.util.concurrent.CancellationException()
                handler.post {
                    if (!cancelled()) {
                        updateStatus(t("send_printer_kb", payloadFile.length() / 1024))
                    }
                }
                val sendStart = System.currentTimeMillis()
                try {
                    IppPrintClient.printDocumentFile(
                        config = plan.endpoint,
                        docFile = payloadFile,
                        format = currentFormat,
                        jobName = jobName,
                        media = mediaName,
                        sides = sides,
                        useColor = useColor,
                        caps = target.caps,
                        minimalAttributes = if (attemptIdx == 0) plan.minimalAttributes else false,
                        ippVersion = plan.ippVersion,
                        firstPageBytes = firstPageEnd,
                        cancelled = cancelled,
                        onStatus = { message ->
                            handler.post { if (!cancelled()) updateStatus(message) }
                        },
                    )
                    AppLog.i(
                        TAG,
                        "print job succeeded (${currentFormat.mimeType}): encode ${encodeElapsed}ms " +
                            "ipp ${System.currentTimeMillis() - sendStart}ms " +
                            "total ${System.currentTimeMillis() - jobStart}ms",
                    )
                    return
                } catch (e: IppPrintClient.UnsupportedDocumentFormatException) {
                    if (attemptIdx + 1 < formatsToTry.size) {
                        AppLog.w(TAG, "${currentFormat.mimeType} rejected at Print-Job (0x40A), falling back to ${formatsToTry[attemptIdx + 1].mimeType}")
                        runCatching { if (payloadFile != transientPdfFile) payloadFile.delete() }
                        continue
                    }
                    throw e
                }
            }
        } finally {
            tempFiles.forEach { runCatching { it.delete() } }
        }

        error("Printer accepted no format")
    }

    private fun countOutputSheets(
        preparedPdfPath: String?,
        expandedPngCount: Int,
        paper: String,
        arrangement: String,
        sheetLandscape: Boolean,
        marginMm: Int,
    ): Int {
        if (preparedPdfPath != null) {
            return runCatching {
                android.os.ParcelFileDescriptor.open(
                    File(preparedPdfPath), android.os.ParcelFileDescriptor.MODE_READ_ONLY,
                ).use { fd ->
                    android.graphics.pdf.PdfRenderer(fd).use { it.pageCount }
                }
            }.getOrDefault(1).coerceAtLeast(1)
        }
        val perSheet = PrintSheetLayout.sheetFor(
            paper, arrangement, sheetLandscape, marginMm = marginMm,
        ).cells.size.coerceAtLeast(1)
        return ((expandedPngCount + perSheet - 1) / perSheet).coerceAtLeast(1)
    }

    private fun preparePdfPrintPayload(
        expandedPngs: List<String>,
        paper: String,
        arrangement: String,
        sheetLandscape: Boolean,
        marginMm: Int,
        preparedPdfPath: String?,
        tempFiles: MutableList<File>,
        updateStatus: (String) -> Unit,
    ): File? {
        if (cancelled()) return null
        if (preparedPdfPath != null) return File(preparedPdfPath)

        handler.post {
            if (!cancelled()) updateStatus(t("layout_pdf_pages", expandedPngs.size))
        }
        val outPdf = Dirs.workFile(
            "docucraft_print_${System.nanoTime()}.pdf",
        ).also { tempFiles += it }
        BitmapPdf.write(
            isCancelled = cancelled,
            paths = expandedPngs,
            paper = paper,
            layout = arrangement,
            outputPath = outPdf.absolutePath,
            landscape = sheetLandscape,
            marginMm = marginMm,
        )
        return outPdf
    }

}
