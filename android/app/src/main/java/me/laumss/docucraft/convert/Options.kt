package me.laumss.docucraft.convert

import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.BILINGUAL_COLUMNS
import me.laumss.docucraft.settings.isNote
import me.laumss.docucraft.settings.layoutFor
import me.laumss.docucraft.settings.layoutPresets
import me.laumss.docucraft.settings.presetBaseline
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

private fun font(vararg names: String) = names.asSequence().map { "/system/fonts/$it" }
    .firstOrNull { File(it).canRead() }.orEmpty()

fun defaultFont() = font("NotoSansCJK-Regular.ttc", "NotoSerifCJK-Regular.ttc",
    "NotoSansCJKsc-Regular.otf", "DroidSansFallbackFull.ttf", "DroidSansFallback.ttf", "Roboto-Regular.ttf")

private fun boldFont() = font("NotoSansCJK-Bold.ttc", "NotoSansCJKsc-Bold.otf", "NotoSerifCJK-Bold.ttc")
private fun italicFont() = font("Roboto-Italic.ttf", "NotoSerif-Italic.ttf", "NotoSans-Italic.ttf")
private fun kaiFont() = font("NotoSerifCJK-Regular.ttc")

/** Only the files actually resolved on this device, in addition to automatic selection. */
internal fun systemFontPaths() = listOf(defaultFont(), kaiFont(), boldFont(), italicFont())
    .filter(String::isNotBlank).distinct()

val resolutions = listOf(1440 to 1920, 1920 to 2560, 2400 to 3200)
val qualitySteps = listOf(85, 90, 95, 100)

/** The [resolutions] entry closest to the device's width; the middle one without a device. */
fun deviceResolution(device: Pair<Int, Int>?): Int =
    device?.let { d -> resolutions.indices.minBy { abs(resolutions[it].first - d.first) } } ?: 1

/** Next quality step in [qualitySteps] (85 -> 90 -> 95 -> 100 -> 85). */
fun nextQualityStep(current: Int): Int {
    val idx = qualitySteps.indexOf(current)
    return qualitySteps[(idx + 1) % qualitySteps.size]
}

/** Exact output dimensions used for both conversion and exact-aspect preview thumbnails. */
fun AppSettings.pageSize(mode: Mode, device: Pair<Int, Int>? = null, pdfSource: Boolean = false): Pair<Int, Int> {
    val (w, h) = when (mode) {
        Mode.PDF_RASTER -> device ?: resolutions[deviceResolution(null)]
        Mode.COMIC -> resolutions[deviceResolution(device)]
        else -> resolutions[convert.resolution.coerceIn(0, resolutions.lastIndex)]
    }
    val textLandscape = !pdfSource && convert.textLandscape && !usesBookSpread(mode)
    val rotate = when (mode) {
        Mode.REFLOW -> textLandscape
        Mode.BILINGUAL_PDF -> if (translate.columns) translate.landscape else textLandscape
        Mode.PDF_RASTER -> pdf.landscape
        Mode.IMAGE_PDF -> convert.landscape
        else -> false
    }
    return if (rotate) h to w else w to h
}

/** Whether horizontal two-leaf book spread (`splitLandscape`) applies in [mode]. */
fun AppSettings.usesBookSpread(mode: Mode): Boolean = when (mode) {
    Mode.REFLOW -> !convert.vertical && convert.split
    Mode.BILINGUAL_PDF -> !translate.columns && convert.split
    Mode.PDF_RASTER -> pdf.split
    else -> false
}

/**
 * Exact bitmap pixel dimensions rendered by preview. Matches [pageSize], except:
 * - when [usesBookSpread] is active, where the core previews a whole sheet: two portrait pages side by side,
 *   `(2 × portW + gap) × portH`. The bitmap has the size a landscape reader shows it at, the sheet height fitted to the
 *   short side `portW`, so it holds about as many pixels as one page;
 * - when [mode] is [Mode.PDF_RASTER] and [sourceLandscape] is true, where the core's `pdfAutoOrientation` swaps portrait
 *   output to landscape so landscape PDFs fill a landscape sheet without letterboxing.
 */
fun AppSettings.previewPageSize(
    mode: Mode,
    device: Pair<Int, Int>? = null,
    sourceLandscape: Boolean = false,
    pdfSource: Boolean = false,
): Pair<Int, Int> {
    val (w, h) = pageSize(mode, device, pdfSource)
    if (usesBookSpread(mode)) {
        val portW = minOf(w, h).coerceAtLeast(1)
        val portH = maxOf(w, h).coerceAtLeast(1)
        val gap = if (mode == Mode.PDF_RASTER) pdf.spreadGap else layoutFor(mode).spreadGap
        val gapPx = (portW * gap + if (gap < 0) -50 else 50) / 100
        return ((2L * portW + gapPx) * portW / portH).toInt().coerceAtLeast(1) to portW
    }
    if (mode == Mode.PDF_RASTER && sourceLandscape && w < h) return h to w
    return w to h
}

/** Sample rendering and conversion use the same complete page description.
 * Only actual jobs add the source identity, cache and output directories. */
fun AppSettings.options(mode: Mode, device: Pair<Int, Int>? = null, pdfSource: Boolean = false): JSONObject {
    val (w, h) = pageSize(mode, device, pdfSource)
    val text = mode == Mode.REFLOW || mode == Mode.BILINGUAL_PDF
    val raster = mode == Mode.PDF_RASTER
    val vertical = mode == Mode.REFLOW && convert.vertical
    val columns = mode == Mode.BILINGUAL_PDF && translate.columns
    val fontSize = convert.fontSize.toDouble()
    return JSONObject().apply {
        put("pageWidth", w)
        put("pageHeight", h)
        put("jpegQuality", when (mode) {
            Mode.COMIC -> comic.quality.coerceIn(75, 100)
            Mode.PDF_RASTER -> 95
            else -> convert.quality.coerceIn(75, 100)
        })
        put("orientation", if (vertical) "vertical-rtl" else "horizontal")
        put("bilingual", mode == Mode.BILINGUAL_PDF)
        put("bilingualLayout", if (columns) "columns" else "stacked")
        put("comicMode", mode == Mode.COMIC)
        put("pdfMode", if (raster) "raster" else "reflow")
        put("pdfOcr", false)
        put("pdfIgnoreText", false)
        put("pdfHeaderCutPercent", pdf.header)
        put("pdfFooterCutPercent", pdf.footer)
        put("embedTextLayer", true)
        put("embedBookmarks", convert.bookmarks)
        put("epubEngine", "auto")
        fun margins(horizontal: Float, vertical: Float) {
            put("marginLeftU", horizontal.toDouble())
            put("marginRightU", horizontal.toDouble())
            put("marginTopU", vertical.toDouble())
            put("marginBottomU", vertical.toDouble())
        }
        if (usesBookSpread(mode)) {
            put("spreadGap", if (raster) pdf.spreadGap else layoutFor(mode).spreadGap)
            put("spreadLeftOnTop", if (raster) pdf.spreadLeftOnTop else layoutFor(mode).spreadLeftOnTop)
        }
        if (text) with(layoutFor(mode)) {
            put("fontPath", fontPath.ifBlank { defaultFont() })
            put("fontPathBold", boldFont())
            put("fontPathItalic", italicFont())
            put("fontPathFallback", defaultFont())
            put("fontPathSans", sans)
            put("fontPathKai", kai.ifBlank { kaiFont() })
            put("fontPathMono", kai)
            put("fontSize", fontSize)
            val corePreset = if (isNote) "note" else when (preset) {
                "vertical", "spread", BILINGUAL_COLUMNS -> "publish"
                in layoutPresets -> preset
                else -> ""
            }
            put("preset", corePreset)
            val base = presetBaseline()
            if (isNote) {
                put("noteSide", noteSide)
                put("notePercent", notePercent)
                put("noteGap", noteGap)
            }
            val custom = customStyles.any { it.id == preset } || corePreset.isEmpty()
            fun changed(a: Float, b: Float) = custom || abs(a - b) > 1e-4f
            if (changed(marginH, base.marginH)) {
                put("marginLeftU", marginH.toDouble())
                put("marginRightU", marginH.toDouble())
            }
            if (changed(marginV, base.marginV)) {
                put("marginTopU", marginV.toDouble())
                put("marginBottomU", marginV.toDouble())
            }
            val line = if (vertical) verticalSpacing else lineHeight
            val baseLine = if (vertical) base.verticalSpacing else base.lineHeight
            val lineChanged = changed(line, baseLine) || vertical && changed(paragraph, base.paragraph)
            if (lineChanged) put("lineHeightMul", line.toDouble())
            if (!vertical && ruling != "none") {
                put("paragraphSpacing", 0.0)
            } else if (lineChanged && vertical || !vertical && changed(paragraph, base.paragraph)) {
                put("paragraphSpacing", paragraph * fontSize)
            }
            if (custom || indent != base.indent) put("firstLineIndentChars", indent)
            put("whiteText", white)
            put("syntheticBold", true)
            put("reversePages", vertical && reverse)
            put("splitLandscape", !vertical && !columns && split)
            put("contrastBoost", contrast.toDouble())
            put("imageContrastBoost", picture.toDouble())
            put("strokeExpand", stroke.toDouble())
            put("drawRuling", ruling != "none")
            put("rulingStyle", ruling)
            put("zhConvert", zhConvert)
            put("footerProgress", footer)
            if (background.isNotEmpty()) put("backgroundPath", background)
        }
        if (raster) with(pdf) {
            put("preset", "")
            margins(marginH, marginV)
            put("pdfTrim", trim)
            put("pdfScanClarity", scanClarity.coerceIn(0, 10))
            put("pdfScanClean", scanClean.coerceIn(0, 10))
            put("pdfAutoCuts", header < 0 || footer < 0)
            put("pdfGamma", 1.5 + .15 * weight.coerceIn(0, 10))
            put("pdfStroke", .01 * weight.coerceIn(0, 10))
            put("pdfContrast", 1.0 + ink.coerceIn(-5, 16) / 10.0)
            put("pdfFillTone", fill.coerceIn(-10, 10) / 10.0)
            put("pdfImageContrast", picture.coerceIn(-10, 20) / 20.0)
            put("pdfWatermarkThreshold", watermark)
            put("pdfColumns", if (this@options.pdf.columns) 1 else 0)
            put("pdfLandscape", landscape)
            put("pdfPreset", spacing)
            put("whiteText", white)
            put("splitLandscape", split)
        }
        if (mode == Mode.COMIC) with(comic) {
            put("reversePages", rtl)
            put("ditherAlgo", dither)
            put("ditherLevels", 16)
            put("comicResizeW", width)
            put("comicResizeH", height)
            put("comicTone", tone)
            put("comicSkipBlank", true)
            put("comicMarginPercent", margin)
            put("comicSpread", spread)
            put("comicSplitSpread", if (spread > 0) 0 else split)
        }
    }
}
