package me.laumss.docucraft.settings

import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.convert.usesBookSpread
import kotlin.math.abs

import kotlin.math.roundToInt
enum class FineTuneItem(val labelKey: String) {
    MARGIN_H("margin_h"),
    MARGIN_V("margin_v"),
    LINE_HEIGHT("line_height"),
    PARAGRAPH("para_spacing"),
    INDENT("indent"),
    STROKE("stroke"),
    CONTRAST("contrast"),
    PICTURE("image_contrast"),
    REVERSE("reverse_pages"),
    NOTE_SIDE("note_side"),
    NOTE_SIZE("note_size"),
    SPREAD_GAP("spread_gap"),
    SPREAD_TOP("spread_top"),
    PDF_WEIGHT("pdf_darkening"),
    PDF_INK("pdf_contrast"),
    PDF_WATERMARK("pdf_watermark"),
    PDF_FILL("pdf_fill_tone"),
    PDF_PICTURE("image_contrast"),
    SCAN_CLARITY("scan_clarity"),
    SCAN_CLEAN("scan_clean"),
    PDF_SPACING("pdf_line_spacing"),
    PDF_MARGIN_H("margin_h"),
    PDF_MARGIN_V("margin_v"),
    COMIC_TONE("comic_tone"),
    COMIC_MARGIN("comic_margin"),
    COMIC_DITHER("comic_dither"),
}

object FineTune {
    internal fun marginRange(item: FineTuneItem): IntRange = when (item) {
        FineTuneItem.MARGIN_H, FineTuneItem.MARGIN_V -> 0..420
        FineTuneItem.PDF_MARGIN_H, FineTuneItem.PDF_MARGIN_V -> 0..500
        else -> error("Not a margin: $item")
    }

    internal fun marginTenths(item: FineTuneItem, s: AppSettings): Int {
        val raw = when (item) {
            FineTuneItem.MARGIN_H -> s.convert.marginH
            FineTuneItem.MARGIN_V -> s.convert.marginV
            FineTuneItem.PDF_MARGIN_H -> s.pdf.marginH
            FineTuneItem.PDF_MARGIN_V -> s.pdf.marginV
            else -> error("Not a margin: $item")
        }
        return (raw * 10).roundToInt().coerceIn(marginRange(item))
    }
    private val spreadItems = listOf(FineTuneItem.SPREAD_GAP, FineTuneItem.SPREAD_TOP)

    fun hasFonts(mode: Mode) = mode == Mode.REFLOW || mode == Mode.BILINGUAL_PDF

    fun items(mode: Mode, settings: AppSettings, a5: Boolean): List<FineTuneItem> = when (mode) {
        Mode.REFLOW, Mode.BILINGUAL_PDF -> buildList {
            val layout = settings.layoutFor(mode)
            addAll(reflow(layout.vertical))
            if (layout.isNote) {
                add(FineTuneItem.NOTE_SIDE)
                add(FineTuneItem.NOTE_SIZE)
            }
            if (settings.usesBookSpread(mode)) add(FineTuneItem.SPREAD_GAP)
        }
        Mode.PDF_RASTER -> buildList {
            add(FineTuneItem.PDF_WEIGHT)
            add(FineTuneItem.PDF_INK)
            add(FineTuneItem.SCAN_CLARITY)
            add(FineTuneItem.SCAN_CLEAN)
            add(FineTuneItem.PDF_WATERMARK)
            add(FineTuneItem.PDF_FILL)
            add(FineTuneItem.PDF_PICTURE)
            add(FineTuneItem.PDF_SPACING)
            add(FineTuneItem.PDF_MARGIN_H)
            add(FineTuneItem.PDF_MARGIN_V)
            if (settings.pdf.split) addAll(spreadItems)
        }
        Mode.COMIC -> listOf(FineTuneItem.COMIC_TONE, FineTuneItem.COMIC_MARGIN, FineTuneItem.COMIC_DITHER)
        Mode.IMAGE_PDF, Mode.BILINGUAL_TXT -> emptyList()
    }

    fun modified(mode: Mode, settings: AppSettings, a5: Boolean) = changedKeys(mode, settings, a5).size

    fun changedKeys(mode: Mode, settings: AppSettings, a5: Boolean): List<String> = buildList {
        val base = baseline(mode, settings)
        if (hasFonts(mode)) {
            val current = settings.convert
            if (current.fontSize != defaults.fontSize) add("font_size")
            if (current.fontPath != defaults.fontPath) add("main_font")
            if (current.sans != base.convert.sans) add("font_sans")
            if (current.kai != base.convert.kai) add("font_kai_mono")
        }
        val c = settings.convert
        if (hasFonts(mode) || mode == Mode.PDF_RASTER) {
            if (c.bookmarks != defaults.bookmarks) add("bookmarks")
        }
        if (hasFonts(mode)) {
            if (c.footer != defaults.footer) add("footer_progress")
            if (c.background.isNotEmpty()) add("page_background")
            if (c.white != defaults.white) add("white_text")
            if (c.zhConvert != defaults.zhConvert) add("zh_convert")
            if (c.ruling != defaults.ruling) add("ruling")
        }
        if (mode == Mode.PDF_RASTER && settings.pdf.white != base.pdf.white) add("white_text")
        if (mode == Mode.BILINGUAL_TXT) add("bi_output")
        for (item in items(mode, settings, a5)) {
            if (!same(value(item, settings, mode), value(item, base, mode))) add(item.labelKey)
        }
    }

    private val defaults = ConvertPrefs()

    fun reset(mode: Mode, settings: AppSettings, a5: Boolean): AppSettings = when (mode) {
        Mode.REFLOW, Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT -> {
            val layout = if (mode == Mode.BILINGUAL_TXT) settings.convert else settings.convert.resetActivePreset()
                .copy(fontSize = defaults.fontSize, fontPath = defaults.fontPath)
            settings.copy(
                convert = layout.copy(
                    bookmarks = defaults.bookmarks, footer = defaults.footer, white = defaults.white,
                    background = defaults.background, backgroundName = defaults.backgroundName,
                    zhConvert = defaults.zhConvert, ruling = defaults.ruling,
                ),
            )
        }
        Mode.PDF_RASTER -> settings.copy(
            pdf = settings.pdf.resetActivePreset().copy(landscape = settings.pdf.landscape),
            convert = settings.convert.copy(bookmarks = defaults.bookmarks),
        )
        Mode.COMIC -> settings.copy(comic = settings.comic.copy(tone = 0, dither = 0, margin = 0))
        Mode.IMAGE_PDF -> settings
    }

    private fun reflow(vertical: Boolean) = buildList {
        add(FineTuneItem.MARGIN_H)
        add(FineTuneItem.MARGIN_V)
        add(FineTuneItem.LINE_HEIGHT)
        if (!vertical) add(FineTuneItem.PARAGRAPH)
        add(FineTuneItem.INDENT)
        add(FineTuneItem.STROKE)
        add(FineTuneItem.CONTRAST)
        add(FineTuneItem.PICTURE)
        if (vertical) add(FineTuneItem.REVERSE)
    }

    private fun baseline(mode: Mode, s: AppSettings) = when (mode) {
        Mode.REFLOW, Mode.BILINGUAL_PDF -> s.copy(convert = s.convert.presetBaseline())
        Mode.PDF_RASTER -> s.copy(pdf = s.pdf.presetBaseline())
        Mode.COMIC -> s.copy(comic = ComicPrefs())
        Mode.IMAGE_PDF, Mode.BILINGUAL_TXT -> s
    }

    private fun same(a: Any, b: Any) =
        if (a is Float && b is Float) abs(a - b) < 1e-4f else a == b

    private fun value(item: FineTuneItem, s: AppSettings, mode: Mode): Any = when (item) {
        FineTuneItem.NOTE_SIDE -> s.convert.noteSide
        FineTuneItem.NOTE_SIZE -> s.convert.notePercent to s.convert.noteGap
        FineTuneItem.SPREAD_GAP -> if (mode == Mode.PDF_RASTER) s.pdf.spreadGap else s.convert.spreadGap
        FineTuneItem.SPREAD_TOP -> s.pdf.spreadLeftOnTop
        FineTuneItem.MARGIN_H, FineTuneItem.MARGIN_V,
        FineTuneItem.PDF_MARGIN_H, FineTuneItem.PDF_MARGIN_V -> marginTenths(item, s)
        FineTuneItem.LINE_HEIGHT -> with(s.convert) { if (vertical) verticalSpacing to paragraph else lineHeight }
        FineTuneItem.PARAGRAPH -> s.convert.paragraph
        FineTuneItem.INDENT -> s.convert.indent
        FineTuneItem.STROKE -> s.convert.stroke
        FineTuneItem.CONTRAST -> s.convert.contrast
        FineTuneItem.PICTURE -> s.convert.picture
        FineTuneItem.REVERSE -> s.convert.reverse
        FineTuneItem.SCAN_CLARITY -> s.pdf.scanClarity
        FineTuneItem.SCAN_CLEAN -> s.pdf.scanClean
        FineTuneItem.PDF_WEIGHT -> s.pdf.weight
        FineTuneItem.PDF_INK -> s.pdf.ink
        FineTuneItem.PDF_FILL -> s.pdf.fill
        FineTuneItem.PDF_PICTURE -> s.pdf.picture
        FineTuneItem.PDF_WATERMARK -> s.pdf.watermark
        FineTuneItem.PDF_SPACING -> s.pdf.spacing
        FineTuneItem.COMIC_TONE -> s.comic.tone
        FineTuneItem.COMIC_DITHER -> s.comic.dither
        FineTuneItem.COMIC_MARGIN -> s.comic.margin
    }
}
