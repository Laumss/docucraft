package me.laumss.docucraft.print

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import me.laumss.docucraft.common.AppLog

/**
 * Encodes Android Bitmaps into driverless IPP raster streams:
 * - PWG Raster (`image/pwg-raster`, PWG 5102.4-2012): `sgray_8`, `srgb_8`, and `black_1` fallback.
 * - Apple Raster / URF (`image/urf`, UNIRAST): `W8` (8-bit sGray) and `SRGB24` (24-bit sRGB).
 *
 * Both formats share the exact same per-row line-repeat + PackBits RLE payload,
 * differing only in their stream magic and per-page header layout.
 */
object PwgRasterEncoder {

    private const val TAG = "PwgRasterEncoder"
    private const val PWG_SYNC_WORD = 0x52615332 // "RaS2"
    private const val PWG_HEADER_SIZE = 1796
    private const val URF_PAGE_HEADER_SIZE = 32
    private val URF_MAGIC = byteArrayOf(
        'U'.code.toByte(), 'N'.code.toByte(), 'I'.code.toByte(), 'R'.code.toByte(),
        'A'.code.toByte(), 'S'.code.toByte(), 'T'.code.toByte(), 0,
    )

    /**
     * Rows per raster strip. A 600 DPI A4 strip of 1024 rows is a 20 MB
     * ARGB_8888 bitmap; PdfRenderer re-walks the whole page content for every
     * strip, so taller strips mean fewer passes over a page full of strokes.
     */
    const val DEFAULT_STRIP_ROWS = 1024

    enum class RasterFormat(val mimeType: String, val ext: String) {
        PWG("image/pwg-raster", "pwg"),
        URF("image/urf", "urf"),
    }

    enum class PixelMode {
        /** 8-bit calibrated grayscale (`sgray_8` in PWG, `W8` in URF). */
        SGRAY_8,
        /** 24-bit chunky sRGB (`srgb_8` in PWG, `SRGB24` in URF). */
        SRGB_8,
        /** 1-bit bi-level black (`black_1` in PWG, for legacy mono laser printers). */
        BLACK_1,
    }

    /** Back-side coordinate requirement for duplex raster printers (PWG 5102.4 / URF DM1-4). */
    enum class SheetBack {
        NORMAL,
        FLIPPED,
        ROTATED,
        MANUAL_TUMBLE,
    }

    data class BackTransform(
        val flipX: Boolean = false,
        val flipY: Boolean = false,
    ) {
        val isIdentity: Boolean get() = !flipX && !flipY
        val crossFeedTransform: Int get() = if (flipX) -1 else 1
        val feedTransform: Int get() = if (flipY) -1 else 1
    }

    // libdocucraft_jni carries the line encoder (cpp/hardcopy/print/pwg.cpp,
    // byte-identical output); the Kotlin loop further down is the fallback.
    private val nativeReady: Boolean by lazy {
        try {
            System.loadLibrary("docucraft_jni")
            true
        } catch (t: Throwable) {
            AppLog.w(TAG, "native PWG encoder unavailable, using Kotlin loop", t)
            false
        }
    }

    @JvmStatic
    private external fun nativeEncodeStrip(bitmap: Bitmap, color: Boolean): ByteArray?

    data class PageSetup(
        val widthPx: Int,
        val heightPx: Int,
        val dpi: Int,
        val pageSizePtsW: Int,
        val pageSizePtsH: Int,
        val pageSizeName: String = "",
        val color: Boolean = false,
        val format: RasterFormat = RasterFormat.PWG,
        val pixelMode: PixelMode = if (color) PixelMode.SRGB_8 else PixelMode.SGRAY_8,
        val sides: String = "one-sided",
        val sheetBack: SheetBack = SheetBack.NORMAL,
        val totalPages: Int = 0,
    ) {
        val isDuplex: Boolean
            get() = sides == "two-sided-long-edge" || sides == "two-sided-short-edge"
        val isTumble: Boolean
            get() = sides == "two-sided-short-edge"

        /** Back-side transform for 0-based [sheetIndex] according to PWG 5102.4 Table 4 / URF DM1-4. */
        fun backTransformForSheet(sheetIndex: Int): BackTransform {
            if (!isDuplex || sheetIndex % 2 == 0) return BackTransform()
            return when (sheetBack) {
                SheetBack.NORMAL -> BackTransform()
                SheetBack.FLIPPED -> if (isTumble) {
                    BackTransform(flipX = true, flipY = false)
                } else {
                    BackTransform(flipX = false, flipY = true)
                }
                SheetBack.ROTATED -> if (!isTumble) {
                    BackTransform(flipX = true, flipY = true)
                } else {
                    BackTransform()
                }
                SheetBack.MANUAL_TUMBLE -> if (isTumble) {
                    BackTransform(flipX = true, flipY = true)
                } else {
                    BackTransform()
                }
            }
        }
    }

    fun parseSheetBack(pwgSheetBack: String?, urfTokens: List<String>): SheetBack {
        for (token in urfTokens) {
            when (token.trim().uppercase()) {
                "DM1" -> return SheetBack.NORMAL
                "DM2" -> return SheetBack.FLIPPED
                "DM3" -> return SheetBack.ROTATED
                "DM4" -> return SheetBack.MANUAL_TUMBLE
            }
        }
        return when (pwgSheetBack?.trim()?.lowercase()) {
            "flipped" -> SheetBack.FLIPPED
            "rotated" -> SheetBack.ROTATED
            "manual-tumble" -> SheetBack.MANUAL_TUMBLE
            else -> SheetBack.NORMAL
        }
    }

    /** Keep the sheet dimensions in portrait order and rotate the content for landscape printing. */
    fun paperToSetup(
        paper: String,
        dpi: Int = 300,
        color: Boolean = false,
        format: RasterFormat = RasterFormat.PWG,
        pixelMode: PixelMode? = null,
        sides: String = "one-sided",
        sheetBack: SheetBack = SheetBack.NORMAL,
        totalPages: Int = 0,
    ): PageSetup {
        val (ptsW, ptsH) = when (paper.uppercase()) {
            "A4" -> 595 to 842
            "A5" -> 420 to 595
            "A6" -> 298 to 420
            "B4" -> 709 to 1001
            "B5" -> 499 to 709
            "B4J" -> 729 to 1032
            "B5J" -> 516 to 729
            else -> 595 to 842
        }
        val w = ptsW * dpi / 72
        val h = ptsH * dpi / 72
        val name = when (paper.uppercase()) {
            "A4" -> "iso_a4_210x297mm"
            "A5" -> "iso_a5_148x210mm"
            "A6" -> "iso_a6_105x148mm"
            "B4" -> "iso_b4_250x353mm"
            "B5" -> "iso_b5_176x250mm"
            "B4J" -> "jis_b4_257x364mm"
            "B5J" -> "jis_b5_182x257mm"
            else -> ""
        }
        // URF does not support 1-bit K; coerce BLACK_1 to 8-bit W8 if URF is selected.
        val resolvedMode = when {
            pixelMode == PixelMode.BLACK_1 && format == RasterFormat.URF -> PixelMode.SGRAY_8
            pixelMode != null -> pixelMode
            color -> PixelMode.SRGB_8
            else -> PixelMode.SGRAY_8
        }
        return PageSetup(
            widthPx = w,
            heightPx = h,
            dpi = dpi,
            pageSizePtsW = ptsW,
            pageSizePtsH = ptsH,
            pageSizeName = name,
            color = resolvedMode == PixelMode.SRGB_8,
            format = format,
            pixelMode = resolvedMode,
            sides = sides,
            sheetBack = sheetBack,
            totalPages = totalPages,
        )
    }

    /**
     * Flip [bitmap] in place horizontally and/or vertically for duplex back-side strips.
     * Doing this at the pixel buffer level avoids negative-determinant matrices in PdfRenderer.
     */
    fun applyBackTransformInPlace(bitmap: Bitmap, transform: BackTransform) {
        if (transform.isIdentity) return
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return
        val rowA = IntArray(w)
        val rowB = IntArray(w)

        fun reverseHorizontal(row: IntArray) {
            var l = 0
            var r = w - 1
            while (l < r) {
                val tmp = row[l]
                row[l] = row[r]
                row[r] = tmp
                l++
                r--
            }
        }

        if (transform.flipY) {
            var top = 0
            var bot = h - 1
            while (top < bot) {
                bitmap.getPixels(rowA, 0, w, 0, top, w, 1)
                bitmap.getPixels(rowB, 0, w, 0, bot, w, 1)
                if (transform.flipX) {
                    reverseHorizontal(rowA)
                    reverseHorizontal(rowB)
                }
                bitmap.setPixels(rowB, 0, w, 0, top, w, 1)
                bitmap.setPixels(rowA, 0, w, 0, bot, w, 1)
                top++
                bot--
            }
            if (top == bot && transform.flipX) {
                bitmap.getPixels(rowA, 0, w, 0, top, w, 1)
                reverseHorizontal(rowA)
                bitmap.setPixels(rowA, 0, w, 0, top, w, 1)
            }
        } else if (transform.flipX) {
            for (y in 0 until h) {
                bitmap.getPixels(rowA, 0, w, 0, y, w, 1)
                reverseHorizontal(rowA)
                bitmap.setPixels(rowA, 0, w, 0, y, w, 1)
            }
        }
    }

    // ── Fast color content detection ───────────────────────

    /**
     * Checks whether [bitmap] contains actual chromatic (colored) pixels rather than
     * pure neutral black/gray/white. Near-white background and transparent pixels are
     * skipped, and a small minimum count guards against isolated compression artifacts.
     */
    fun bitmapHasColor(
        bitmap: Bitmap,
        chromaThreshold: Int = 22,
        minColoredPixels: Int = 8,
    ): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false
        val chunkRows = minOf(64, h)
        val pixels = IntArray(w * chunkRows)
        var hits = 0
        var y = 0
        while (y < h) {
            val rows = minOf(chunkRows, h - y)
            bitmap.getPixels(pixels, 0, w, 0, y, w, rows)
            val limit = w * rows
            for (i in 0 until limit) {
                val c = pixels[i]
                val a = c ushr 24
                if (a < 0x20) continue
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 246 && g > 246 && b > 246) continue
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                if (maxC - minC >= chromaThreshold) {
                    if (++hits >= minColoredPixels) return true
                }
            }
            y += rows
        }
        return false
    }

    /** Inspects exported page PNGs (downsampled 2x) and stops as soon as any page has color. */
    fun pngFilesHaveColor(paths: List<String>): Boolean {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = 2
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        for (path in paths.distinct()) {
            val bmp = runCatching { BitmapFactory.decodeFile(path, opts) }.getOrNull() ?: continue
            try {
                if (bitmapHasColor(bmp)) return true
            } finally {
                bmp.recycle()
            }
        }
        return false
    }

    /** Renders a low-resolution preview of each PDF page and stops as soon as color is found. */
    fun pdfFileHasColor(pdfPath: String, previewWidth: Int = 420): Boolean {
        return runCatching {
            ParcelFileDescriptor.open(File(pdfPath), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                android.graphics.pdf.PdfRenderer(fd).use { renderer ->
                    for (i in 0 until renderer.pageCount) {
                        renderer.openPage(i).use { page ->
                            val w = previewWidth.coerceAtLeast(64)
                            val h = (w.toFloat() * page.height / page.width.coerceAtLeast(1))
                                .toInt().coerceAtLeast(64)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            try {
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(
                                    bmp,
                                    null,
                                    null,
                                    android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_PRINT,
                                )
                                if (bitmapHasColor(bmp)) return true
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                }
            }
            false
        }.getOrDefault(false)
    }

    /**
     * Render a source bitmap into a page-sized bitmap, centered and scaled to fit within margins.
     */
    fun renderPage(source: Bitmap, setup: PageSetup, marginPx: Int = 0): Bitmap {
        val page = Bitmap.createBitmap(setup.widthPx, setup.heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(source, null, scaledDstRect(source, setup, marginPx), FIT_PAINT)
        return page
    }

    private val FIT_PAINT by lazy { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }

    private fun scaledDstRect(source: Bitmap, setup: PageSetup, marginPx: Int): RectF {
        val availW = setup.widthPx - 2 * marginPx
        val availH = setup.heightPx - 2 * marginPx
        val scale = minOf(availW.toFloat() / source.width, availH.toFloat() / source.height)
        val dw = source.width * scale
        val dh = source.height * scale
        val left = marginPx + (availW - dw) / 2f
        val top = marginPx + (availH - dh) / 2f
        return RectF(left, top, left + dw, top + dh)
    }

    /**
     * Streaming raster writer: writes the format header once (`RaS2` or `UNIRAST\0` + pageCount),
     * then emits each page as page header + compressed strips.
     */
    class StreamWriter(
        out: OutputStream,
        val setup: PageSetup,
    ) {
        private val counter = CountingStream(out)
        private val out: OutputStream = counter
        private val starts = ArrayList<Long>()
        private var pageIndex = 0

        init {
            when (setup.format) {
                RasterFormat.PWG -> writeIntBE(this.out, PWG_SYNC_WORD)
                RasterFormat.URF -> {
                    this.out.write(URF_MAGIC)
                    writeIntBE(this.out, setup.totalPages.coerceAtLeast(0))
                }
            }
        }

        /** Count all written bytes including the header. The final count is the raster file size. */
        val bytesWritten: Long get() = counter.count

        /** The first page ends where the second page header begins, or at EOF for a single page. */
        val firstPageEnd: Long get() = starts.getOrNull(1) ?: counter.count

        /** Emit one page header; follow with [writeRows] strips covering the page. */
        fun beginPage() {
            val currentIndex = pageIndex++
            starts.add(counter.count)
            val backTransform = setup.backTransformForSheet(currentIndex)
            when (setup.format) {
                RasterFormat.PWG -> writePwgPageHeader(out, setup, backTransform)
                RasterFormat.URF -> writeUrfPageHeader(out, setup)
            }
        }

        /** Encode every row of [bitmap] (width must match the page width). */
        fun writeRows(bitmap: Bitmap) {
            require(bitmap.width == setup.widthPx) {
                "Row strip ${bitmap.width}x${bitmap.height} != page width ${setup.widthPx}"
            }
            encodeRows(out, bitmap, setup.pixelMode)
        }

        /** Encode a complete page-sized bitmap (header + rows). */
        fun writePage(page: Bitmap) {
            require(page.width == setup.widthPx && page.height == setup.heightPx) {
                "Page bitmap ${page.width}x${page.height} != setup ${setup.widthPx}x${setup.heightPx}"
            }
            val transform = setup.backTransformForSheet(pageIndex)
            beginPage()
            if (transform.isIdentity) {
                writeRows(page)
            } else {
                val copy = page.copy(Bitmap.Config.ARGB_8888, true)
                try {
                    applyBackTransformInPlace(copy, transform)
                    writeRows(copy)
                } finally {
                    copy.recycle()
                }
            }
        }
    }

    private class CountingStream(out: OutputStream) : java.io.FilterOutputStream(out) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            // Write the buffer directly because FilterOutputStream forwards bytes individually.
            out.write(b, off, len)
            count += len
        }
    }

    /**
     * Scale/center [source] into the page (same math as [renderPage]) and stream
     * it through [writer] in horizontal strips, keeping peak memory at one strip
     * plus the source bitmap.
     */
    fun writeScaledPage(
        writer: StreamWriter,
        source: Bitmap,
        marginPx: Int = 0,
        stripHeight: Int = DEFAULT_STRIP_ROWS,
        sheetIndex: Int = 0,
    ) {
        val setup = writer.setup
        val backTransform = setup.backTransformForSheet(sheetIndex)
        val dst = scaledDstRect(source, setup, marginPx)
        writer.beginPage()
        var y = 0
        while (y < setup.heightPx) {
            val rows = minOf(stripHeight, setup.heightPx - y)
            val pageY = if (backTransform.flipY) setup.heightPx - y - rows else y
            val strip = Bitmap.createBitmap(setup.widthPx, rows, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(strip)
                canvas.drawColor(android.graphics.Color.WHITE)
                canvas.translate(0f, -pageY.toFloat())
                canvas.drawBitmap(source, null, dst, FIT_PAINT)
                applyBackTransformInPlace(strip, backTransform)
                writer.writeRows(strip)
            } finally {
                strip.recycle()
            }
            y += rows
        }
    }

    /** Timing of one composed sheet, for the print log. */
    data class SheetStats(val composeMs: Long, val encodeMs: Long)

    /**
     * Compose one paper sheet directly from decoded page bitmaps and stream it
     * through [writer] in strips.
     */
    fun writeComposedSheet(
        writer: StreamWriter,
        sheet: PrintSheetLayout.Sheet,
        pages: List<Bitmap>,
        rotateSheet: Boolean,
        stripHeight: Int = DEFAULT_STRIP_ROWS,
        dividers: Boolean = true,
        sheetIndex: Int = 0,
    ): SheetStats {
        require(pages.size <= sheet.cells.size) {
            "${pages.size} pages for ${sheet.cells.size} cells"
        }
        val setup = writer.setup
        val backTransform = setup.backTransformForSheet(sheetIndex)
        val sheetToRaster = Matrix()
        if (rotateSheet) {
            val s = setup.widthPx.toFloat() / sheet.heightPoints
            sheetToRaster.setValues(floatArrayOf(
                0f, -s, sheet.heightPoints * s,
                s, 0f, 0f,
                0f, 0f, 1f,
            ))
        } else {
            sheetToRaster.setScale(
                setup.widthPx.toFloat() / sheet.widthPoints,
                setup.heightPx.toFloat() / sheet.heightPoints,
            )
        }
        val cellMatrices = pages.mapIndexed { index, bitmap ->
            PrintSheetLayout.pageToCellMatrix(
                bitmap.width, bitmap.height, sheet.cells[index],
                sheet.rotate90, sheet.stretchContent,
            )
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.5f
            color = android.graphics.Color.rgb(180, 180, 180)
        }
        var composeMs = 0L
        var encodeMs = 0L
        writer.beginPage()
        var y = 0
        while (y < setup.heightPx) {
            val rows = minOf(stripHeight, setup.heightPx - y)
            val pageY = if (backTransform.flipY) setup.heightPx - y - rows else y
            val strip = Bitmap.createBitmap(setup.widthPx, rows, Bitmap.Config.ARGB_8888)
            try {
                val t0 = System.currentTimeMillis()
                val canvas = Canvas(strip)
                canvas.drawColor(android.graphics.Color.WHITE)
                canvas.translate(0f, -pageY.toFloat())
                canvas.concat(sheetToRaster)
                for (index in pages.indices) {
                    val save = canvas.save()
                    canvas.concat(cellMatrices[index])
                    canvas.drawBitmap(pages[index], 0f, 0f, FIT_PAINT)
                    canvas.restoreToCount(save)
                }
                if (dividers) {
                    for (d in sheet.dividers) canvas.drawLine(d[0], d[1], d[2], d[3], linePaint)
                }
                applyBackTransformInPlace(strip, backTransform)
                val t1 = System.currentTimeMillis()
                writer.writeRows(strip)
                composeMs += t1 - t0
                encodeMs += System.currentTimeMillis() - t1
            } finally {
                strip.recycle()
            }
            y += rows
        }
        return SheetStats(composeMs, encodeMs)
    }

    /**
     * Write a complete PWG/URF Raster stream for one or more pages.
     * Each page bitmap is consumed (recycled) after encoding.
     */
    fun encode(pages: List<Bitmap>, setup: PageSetup, out: OutputStream) {
        val effectiveSetup = if (setup.totalPages > 0) setup else setup.copy(totalPages = pages.size)
        val writer = StreamWriter(out, effectiveSetup)
        for (page in pages) {
            writer.writePage(page)
            page.recycle()
        }
    }

    /**
     * Encode directly to a byte array (convenience for IPP / tests).
     */
    fun encodeToBytes(pages: List<Bitmap>, setup: PageSetup): ByteArray {
        val bos = ByteArrayOutputStream()
        encode(pages, setup, bos)
        return bos.toByteArray()
    }

    // ── Page headers (PWG 1796B & Apple URF 32B) ───────────

    private fun writePwgPageHeader(out: OutputStream, s: PageSetup, backTransform: BackTransform) {
        val hdr = ByteArray(PWG_HEADER_SIZE)

        // Offset 0: PwgRaster (64-byte CString)
        writeCString(hdr, 0, "PwgRaster")

        // Offset 268: CutMedia = 0 (Never)
        // Offset 272: Duplex = 1 (true) / 0 (false)
        writeIntAt(hdr, 272, if (s.isDuplex) 1 else 0)

        // Offset 276: HWResolution[0] (cross-feed DPI)
        writeIntAt(hdr, 276, s.dpi)
        // Offset 280: HWResolution[1] (feed DPI)
        writeIntAt(hdr, 280, s.dpi)

        // Offset 308: LeadingEdge = 0 (ShortEdgeFirst)
        // Offset 324: MediaPosition = 0 (Auto)
        // Offset 340: NumCopies = 1
        writeIntAt(hdr, 340, 1)
        // Offset 344: Orientation = 0 (Portrait)

        // Offset 352: PageSize[0] (width in points)
        writeIntAt(hdr, 352, s.pageSizePtsW)
        // Offset 356: PageSize[1] (height in points)
        writeIntAt(hdr, 356, s.pageSizePtsH)

        // Offset 368: Tumble = 1 (short-edge) / 0 (long-edge or simplex)
        writeIntAt(hdr, 368, if (s.isTumble) 1 else 0)

        // Offset 372: Width (pixels)
        writeIntAt(hdr, 372, s.widthPx)
        // Offset 376: Height (pixels)
        writeIntAt(hdr, 376, s.heightPx)

        when (s.pixelMode) {
            PixelMode.SRGB_8 -> {
                writeIntAt(hdr, 384, 8)              // BitsPerColor
                writeIntAt(hdr, 388, 24)             // BitsPerPixel
                writeIntAt(hdr, 392, s.widthPx * 3)  // BytesPerLine
                writeIntAt(hdr, 400, 19)             // ColorSpace = Srgb
                writeIntAt(hdr, 420, 3)              // NumColors
            }
            PixelMode.SGRAY_8 -> {
                writeIntAt(hdr, 384, 8)              // BitsPerColor
                writeIntAt(hdr, 388, 8)              // BitsPerPixel
                writeIntAt(hdr, 392, s.widthPx)      // BytesPerLine
                writeIntAt(hdr, 400, 18)             // ColorSpace = Sgray
                writeIntAt(hdr, 420, 1)              // NumColors
            }
            PixelMode.BLACK_1 -> {
                writeIntAt(hdr, 384, 1)                     // BitsPerColor
                writeIntAt(hdr, 388, 1)                     // BitsPerPixel
                writeIntAt(hdr, 392, (s.widthPx + 7) / 8)   // BytesPerLine
                writeIntAt(hdr, 400, 3)                     // ColorSpace = Black (K)
                writeIntAt(hdr, 420, 1)                     // NumColors
            }
        }
        // Offset 396: ColorOrder = 0 (Chunky)

        // Offset 452: TotalPageCount (0 = unknown)
        writeIntAt(hdr, 452, s.totalPages.coerceAtLeast(0))
        // Offset 456: CrossFeedTransform (1 or -1)
        writeIntAt(hdr, 456, backTransform.crossFeedTransform)
        // Offset 460: FeedTransform (1 or -1)
        writeIntAt(hdr, 460, backTransform.feedTransform)

        // Offset 464-479: ImageBox (full page)
        writeIntAt(hdr, 464, 0)          // Left
        writeIntAt(hdr, 468, 0)          // Top
        writeIntAt(hdr, 472, s.widthPx)  // Right
        writeIntAt(hdr, 476, s.heightPx) // Bottom

        // Offset 480: AlternatePrimary = 0x00FFFFFF (white)
        writeIntAt(hdr, 480, 0x00FFFFFF)
        // Offset 484: PrintQuality = 4 (Normal)
        writeIntAt(hdr, 484, 4)

        // Offset 1732: PageSizeName (64-byte CString)
        if (s.pageSizeName.isNotEmpty()) {
            writeCString(hdr, 1732, s.pageSizeName)
        }

        out.write(hdr)
    }

    /**
     * Apple Raster (`UNIRAST` / `image/urf`) 32-byte per-page header, matching
     * OpenPrinting CUPS `_cupsRasterWriteHeader(CUPS_RASTER_WRITE_APPLE)`.
     */
    private fun writeUrfPageHeader(out: OutputStream, s: PageSetup) {
        val hdr = ByteArray(URF_PAGE_HEADER_SIZE)
        val isColor = s.pixelMode == PixelMode.SRGB_8
        // Byte 0: BitsPerPixel (8 for W8/sGray, 24 for SRGB24)
        hdr[0] = (if (isColor) 24 else 8).toByte()
        // Byte 1: ColorSpace (0 = sGray / W8, 1 = sRGB / SRGB24)
        hdr[1] = (if (isColor) 1 else 0).toByte()
        // Byte 2: Duplex (1 = NoDuplex, 2 = DuplexTumble / short-edge, 3 = DuplexNoTumble / long-edge)
        hdr[2] = when {
            !s.isDuplex -> 1
            s.isTumble -> 2
            else -> 3
        }.toByte()
        // Byte 3: PrintQuality (4 = Normal)
        hdr[3] = 4
        // Byte 4: MediaType (0 = auto), Byte 5: MediaPosition (0 = auto)
        // Bytes 12..15: Width (pixels, big-endian)
        writeIntAt(hdr, 12, s.widthPx)
        // Bytes 16..19: Height (pixels, big-endian)
        writeIntAt(hdr, 16, s.heightPx)
        // Bytes 20..23: Resolution in DPI (big-endian)
        writeIntAt(hdr, 20, s.dpi)
        out.write(hdr)
    }

    // ── Bitmap encoding (PackBits compression) ─────────────

    /** Encode every row of [bitmap] as PackBits with line repeats. */
    private fun encodeRows(out: OutputStream, bitmap: Bitmap, pixelMode: PixelMode) {
        if (pixelMode != PixelMode.BLACK_1 && nativeReady && bitmap.config == Bitmap.Config.ARGB_8888) {
            val encoded = try {
                nativeEncodeStrip(bitmap, pixelMode == PixelMode.SRGB_8)
            } catch (t: Throwable) {
                AppLog.w(TAG, "native PWG encode failed, using Kotlin loop", t)
                null
            }
            if (encoded != null) {
                out.write(encoded)
                return
            }
        }
        encodeRowsKotlin(out, bitmap, pixelMode)
    }

    /** Pure-Kotlin line encoder: one row at a time through getPixels. */
    private fun encodeRowsKotlin(out: OutputStream, bitmap: Bitmap, pixelMode: PixelMode) {
        val w = bitmap.width
        val h = bitmap.height
        val unit = if (pixelMode == PixelMode.SRGB_8) 3 else 1
        val widthUnits = if (pixelMode == PixelMode.BLACK_1) (w + 7) / 8 else w
        val rowBytes = widthUnits * unit
        val pixelRow = IntArray(w)
        val dataRow = ByteArray(rowBytes)

        var y = 0
        while (y < h) {
            bitmap.getPixels(pixelRow, 0, w, 0, y, w, 1)
            fillRow(pixelRow, dataRow, w, y, pixelMode)

            var repeatCount = 1
            val currentCopy = dataRow.copyOf()
            val nextRow = IntArray(w)
            val nextData = ByteArray(rowBytes)
            while (repeatCount < 256 && y + repeatCount < h) {
                bitmap.getPixels(nextRow, 0, w, 0, y + repeatCount, w, 1)
                fillRow(nextRow, nextData, w, y + repeatCount, pixelMode)
                if (!nextData.contentEquals(currentCopy)) break
                repeatCount++
            }

            // Emit line repeat count
            out.write(repeatCount - 1)

            // PackBits encode the line
            packBitsEncodeLine(out, currentCopy, widthUnits, unit)

            y += repeatCount
        }
    }

    private fun fillRow(pixelRow: IntArray, dataRow: ByteArray, w: Int, y: Int, pixelMode: PixelMode) {
        when (pixelMode) {
            PixelMode.SRGB_8 -> rgbRowFromArgb(pixelRow, dataRow, w)
            PixelMode.SGRAY_8 -> grayRowFromArgb(pixelRow, dataRow, w)
            PixelMode.BLACK_1 -> black1RowFromArgb(pixelRow, dataRow, w, y)
        }
    }

    private fun grayRowFromArgb(pixelRow: IntArray, grayRow: ByteArray, w: Int) {
        for (x in 0 until w) {
            val argb = pixelRow[x]
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            // sRGB luminance
            grayRow[x] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
        }
    }

    /** Interleaved RGB uses three bytes per pixel in R, G, B order. */
    private fun rgbRowFromArgb(pixelRow: IntArray, rgbRow: ByteArray, w: Int) {
        for (x in 0 until w) {
            val argb = pixelRow[x]
            rgbRow[x * 3] = ((argb shr 16) and 0xFF).toByte()
            rgbRow[x * 3 + 1] = ((argb shr 8) and 0xFF).toByte()
            rgbRow[x * 3 + 2] = (argb and 0xFF).toByte()
        }
    }

    /**
     * PWG `black_1` (ColorSpace=3, Black): MSB-first 8 pixels per byte,
     * bit 1 = black ink, bit 0 = white paper. Uses luminance threshold with
     * 4x4 Bayer ordered dithering on mid-tones so gray strokes/templates remain legible!
     */
    private val BAYER_4X4 = intArrayOf(
        15, 135, 45, 165,
        195, 75, 225, 105,
        60, 180, 30, 150,
        240, 120, 210, 90,
    )

    private fun black1RowFromArgb(pixelRow: IntArray, bitRow: ByteArray, w: Int, y: Int) {
        bitRow.fill(0)
        val rowOffset = (y and 3) shl 2
        for (x in 0 until w) {
            val argb = pixelRow[x]
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            val threshold = BAYER_4X4[rowOffset or (x and 3)]
            if (lum < threshold) {
                val byteIdx = x ushr 3
                val bitMask = 0x80 ushr (x and 7)
                bitRow[byteIdx] = (bitRow[byteIdx].toInt() or bitMask).toByte()
            }
        }
    }

    private fun unitsEqual(line: ByteArray, a: Int, b: Int, unit: Int): Boolean {
        for (i in 0 until unit) {
            if (line[a * unit + i] != line[b * unit + i]) return false
        }
        return true
    }

    /** Encode one raster row with PackBits-style runs. [widthUnits] counts pixel units. */
    private fun packBitsEncodeLine(out: OutputStream, line: ByteArray, widthUnits: Int, unit: Int) {
        var pos = 0
        while (pos < widthUnits) {
            var runLen = 1
            while (pos + runLen < widthUnits && runLen < 128 &&
                unitsEqual(line, pos + runLen, pos, unit)) {
                runLen++
            }

            if (runLen >= 2) {
                out.write(runLen - 1) // 0x00..0x7F
                out.write(line, pos * unit, unit)
                pos += runLen
            } else {
                val start = pos
                var litLen = 1
                pos++
                while (pos < widthUnits && litLen < 128) {
                    if (pos + 1 < widthUnits && unitsEqual(line, pos, pos + 1, unit)) break
                    litLen++
                    pos++
                }
                out.write(257 - litLen) // 0xFF..0x82
                out.write(line, start * unit, litLen * unit)
            }
        }
    }

    // ── Helpers ─────────────────────────────────────────────

    private fun writeIntAt(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value shr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value shr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value shr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }

    private fun writeCString(buf: ByteArray, offset: Int, s: String) {
        val bytes = s.toByteArray(Charsets.US_ASCII)
        val len = minOf(bytes.size, 63)
        System.arraycopy(bytes, 0, buf, offset, len)
    }

    private fun writeIntBE(out: OutputStream, value: Int) {
        out.write((value shr 24) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write(value and 0xFF)
    }
}
