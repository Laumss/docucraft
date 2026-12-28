package me.laumss.docucraft

import me.laumss.docucraft.convert.*
import me.laumss.docucraft.settings.*
import org.junit.Assert.*
import org.junit.Test

class FineTuneTest {
    @Test fun narrowMarginsRemainEditableBelowPresetValues() {
        val base = AppSettings()
        assertEquals(0..420, FineTune.marginRange(FineTuneItem.MARGIN_H))
        assertEquals(0..500, FineTune.marginRange(FineTuneItem.PDF_MARGIN_V))
        val narrow = base.copy(convert = base.convert.copy(marginH = 3.5f, marginV = 1.5f))
        assertEquals(35, FineTune.marginTenths(FineTuneItem.MARGIN_H, narrow))
        assertEquals(15, FineTune.marginTenths(FineTuneItem.MARGIN_V, narrow))
        for (mode in listOf(Mode.REFLOW, Mode.BILINGUAL_PDF)) {
            assertTrue(FineTune.changedKeys(mode, narrow, false).containsAll(listOf("margin_h", "margin_v")))
        }
        for (split in listOf(false, true)) {
            val zero = base.copy(pdf = base.pdf.copy(split = split, marginH = 0f, marginV = 0f))
            assertEquals(0, FineTune.marginTenths(FineTuneItem.PDF_MARGIN_H, zero))
            assertEquals(0, FineTune.marginTenths(FineTuneItem.PDF_MARGIN_V, zero))
            assertTrue(FineTune.changedKeys(Mode.PDF_RASTER, zero, false).containsAll(listOf("margin_h", "margin_v")))
        }
    }
    @Test fun scanLevelsFollowPdfPresetsAndCustomStyles() {
        val pdf = PdfPrefs(scanClarity = 8, scanClean = 7).saveCustomStyle("Scan", id = "scan")
            .switchPreset(PdfPreset.DARKEN)
        assertEquals(3, pdf.scanClarity)
        assertEquals(1, pdf.scanClean)
        val restored = AppSettings.decode(AppSettings(pdf = pdf).encode()).pdf.switchPreset("scan")
        assertEquals(8, restored.scanClarity)
        assertEquals(7, restored.scanClean)
        val clear = restored.switchPreset(PdfPreset.CLEAR).resetActivePreset()
        assertEquals(6, clear.scanClarity)
        assertEquals(5, clear.scanClean)
    }

    @Test fun noteAndSpreadSurviveStyleEditingSwitchingAndRestart() {
        val note = ConvertPrefs().switchPreset("note").copy(noteSide = "left", notePercent = 33, noteGap = 2)
            .saveCustomStyle("Notes", id = "n").copy(indent = 5)
        val spread = note.editStyle("n", "Book", "", PresetEffect.SPREAD)
        assertEquals(5, spread.indent)
        assertTrue(spread.resetActivePreset().split)
        assertFalse(spread.isNote)
        val book = spread.copy(spreadGap = -10, spreadLeftOnTop = true).switchPreset("note")
        val settings = AppSettings.decode(AppSettings(convert = book).encode())
        val n = settings.options(Mode.REFLOW)
        assertEquals("left", n.getString("noteSide"))
        assertEquals(33, n.getInt("notePercent"))
        assertEquals(2, n.getInt("noteGap"))
        val restored = settings.convert.switchPreset("n")
        val b = AppSettings(convert = restored).options(Mode.REFLOW)
        assertEquals(-10, b.getInt("spreadGap"))
        assertFalse(b.has("spreadLeftOnTop"))
        assertFalse(b.has("noteSide"))
        val back = restored.editStyle("n", "Notes", "", PresetEffect.NOTE)
        assertEquals("note", AppSettings(convert = back).options(Mode.REFLOW).getString("preset"))
        assertEquals("left", back.noteSide)
        assertFalse(back.split)
    }

    @Test fun negativeGapNarrowsBothReflowPagesBeforePreview() {
        val book = ConvertPrefs(resolution = 1).withSpread()
        fun spread(gap: Int) = AppSettings(convert = book.copy(spreadGap = gap))
        for (mode in listOf(Mode.REFLOW, Mode.BILINGUAL_PDF)) {
            assertEquals(2563 to 1920, spread(-11).previewPageSize(mode))
            assertEquals(3024 to 1920, spread(10).previewPageSize(mode))
            assertFalse(FineTuneItem.SPREAD_TOP in FineTune.items(mode, spread(-11), true))
        }
    }

    @Test fun pdfSpreadRestoresGapAndOrderIndependently() {
        val pdf = PdfPrefs().switchPreset("spread").copy(spreadGap = -5, spreadLeftOnTop = true)
            .saveCustomStyle("Overlap", id = "p").switchPreset("clear")
        val saved = AppSettings.decode(AppSettings(pdf = pdf).encode())
        assertFalse(saved.options(Mode.PDF_RASTER).has("spreadGap"))
        val restored = saved.copy(pdf = saved.pdf.switchPreset("p"))
        assertTrue(FineTuneItem.SPREAD_TOP in FineTune.items(Mode.PDF_RASTER, restored, true))
        assertTrue(restored.options(Mode.PDF_RASTER).getBoolean("spreadLeftOnTop"))
        assertEquals(-5, restored.options(Mode.PDF_RASTER).getInt("spreadGap"))
        assertEquals(1462 to 1000, restored.previewPageSize(Mode.PDF_RASTER, 1000 to 1333))
    }

    @Test fun onlyCompactDefaultsToAutomaticHeaderAndFooter() {
        assertEquals(0 to 0, PdfPrefs().let { it.header to it.footer })
        assertEquals(6, PdfPreset.entries.size)
        for (preset in PdfPreset.entries) {
            val expected = if (preset.key == "compact") -1 else 0
            val pdf = preset.baseline()
            assertEquals(expected to expected, pdf.header to pdf.footer)
            assertEquals(pdf, PdfPrefs(header = 4, footer = 6).withPreset(preset))
            val options = AppSettings(pdf = pdf).options(Mode.PDF_RASTER)
            assertEquals(expected, options.getInt("pdfHeaderCutPercent"))
            assertEquals(expected, options.getInt("pdfFooterCutPercent"))
        }
        val compact = PdfPreset.of("compact").baseline()
        assertEquals(PdfPreset.CLEAR.baseline().copy(preset = "compact", header = -1, footer = -1), compact)
    }

    @Test fun pdfPresetsPinValues() {
        val clear = PdfPreset.CLEAR.baseline()
        val defaults = PdfPrefs()
        val neutral = defaults.copy(weight = 0, ink = 0, scanClarity = 0, scanClean = 0)
        assertEquals(listOf(2, 3, 6, 5, 0, 0, 0),
            listOf(clear.weight, clear.ink, clear.scanClarity, clear.scanClean, clear.fill, clear.picture, clear.watermark))
        assertEquals(listOf(defaults.weight, defaults.ink, defaults.scanClarity, defaults.scanClean, defaults.fill, defaults.picture, defaults.watermark),
            listOf(clear.weight, clear.ink, clear.scanClarity, clear.scanClean, clear.fill, clear.picture, clear.watermark))
        assertEquals(defaults.copy(weight = 5, ink = 6, scanClarity = 3, scanClean = 1, preset = "darken"), PdfPreset.DARKEN.baseline())
        val columns = PdfPreset.COLUMNS.baseline()
        assertTrue(columns.columns && !columns.trim && !columns.split)
        assertEquals(neutral.copy(columns = true, preset = "columns"), columns)
        val spread = PdfPreset.SPREAD.baseline()
        assertTrue(spread.split && !spread.trim && !spread.columns && !spread.landscape)
        assertEquals(neutral.copy(split = true, preset = "spread"), spread)
        assertEquals(neutral.copy(white = true, preset = "invert"), PdfPreset.INVERT.baseline())
        val custom = PdfPrefs(marginH = 20f, weight = 9).withPreset(PdfPreset.DARKEN)
        assertEquals(20f, custom.marginH)
        assertEquals(5, custom.weight)
        assertEquals(6, custom.ink)
        assertEquals(3, custom.scanClarity)
        assertEquals(1, custom.scanClean)
        assertEquals("darken", custom.preset)
        val toSpread = custom.switchPreset(PdfPreset.SPREAD)
        assertTrue(toSpread.split && !toSpread.columns)
        val backToClear = toSpread.switchPreset(PdfPreset.CLEAR)
        assertFalse(backToClear.split || backToClear.columns)
    }

    @Test fun comicLayoutRoundTrips() {
        for (rtl in listOf(true, false)) for (handling in SpreadHandling.entries) {
            val comic = ComicPrefs().withLayout(rtl, handling)
            assertEquals(handling, comic.handling())
            assertEquals(rtl, comic.rtl)
        }
        ComicPrefs().withLayout(true, SpreadHandling.KEEP).let { assertEquals(0 to 0, it.spread to it.split) }
        assertEquals(2, ComicPrefs().withLayout(true, SpreadHandling.MERGE).spread)
        assertEquals(1, ComicPrefs().withLayout(true, SpreadHandling.SPLIT).split)
        assertEquals(1, ComicPrefs().withLayout(false, SpreadHandling.MERGE).spread)
        assertEquals(2, ComicPrefs().withLayout(false, SpreadHandling.SPLIT).split)
    }

    @Test fun fineTuneCountsAgainstPreset() {
        val web = AppSettings(convert = ConvertPrefs(fontSize = 60).withPreset("web"))
        assertEquals(1, FineTune.modified(Mode.REFLOW, web, a5 = false))
        val tuned = web.copy(convert = web.convert.copy(marginH = 15f))
        assertEquals(2, FineTune.modified(Mode.REFLOW, tuned, a5 = false))
        val reset = FineTune.reset(Mode.REFLOW, tuned, a5 = false).convert
        assertEquals(layoutPresets.getValue("web").side, reset.marginH)
        assertEquals("web", reset.preset)
        assertEquals(ConvertPrefs().fontSize, reset.fontSize)
    }

    @Test fun resetClearsExportOptionsWhileKeepingResolutionQualityAndTranslationTarget() {
        val changed = AppSettings(
            convert = ConvertPrefs(quality = 100, resolution = 2, bookmarks = false, white = true,
                footer = true, background = "grid.png", ruling = "dotted", zhConvert = "t2s"),
            translate = TranslatePrefs(columns = true, target = "en", landscape = true)
        )
        for (mode in listOf(Mode.REFLOW, Mode.BILINGUAL_PDF)) {
            val reset = FineTune.reset(mode, changed, false)
            val c = reset.convert
            assertTrue(c.bookmarks)
            assertFalse(c.white || c.footer)
            assertEquals("", c.background)
            assertEquals("none", c.zhConvert)
            assertEquals("none", c.ruling)
            assertEquals(100, c.quality)
            assertEquals(2, c.resolution)
            assertEquals("en", reset.translate.target)
            assertTrue(reset.translate.columns)
        }
    }

    @Test fun resettingTypeIncludesEverySlotButKeepsQuality() {
        val prefs = ConvertPrefs(fontPath = "main", sans = "sans", kai = "kai", fontSize = 50, quality = 100)
        val settings = AppSettings(convert = prefs)
        for (mode in listOf(Mode.REFLOW, Mode.BILINGUAL_PDF)) {
            assertEquals(4, FineTune.modified(mode, settings, false))
            val reset = FineTune.reset(mode, settings, false)
            assertEquals(0, FineTune.modified(mode, reset, false))
            assertEquals(100, reset.convert.quality)
            assertEquals(listOf("", "", ""), listOf(reset.convert.fontPath, reset.convert.sans, reset.convert.kai))
        }
        assertEquals(prefs, FineTune.reset(Mode.PDF_RASTER, settings, false).convert)
    }

    @Test fun bilingualCountsAgainstActivePreset() {
        val web = AppSettings(convert = ConvertPrefs().withPreset("web"))
        assertEquals(0, FineTune.modified(Mode.BILINGUAL_PDF, web, a5 = false))
        val tuned = web.copy(convert = web.convert.copy(lineHeight = 2.2f))
        assertEquals(1, FineTune.modified(Mode.BILINGUAL_PDF, tuned, a5 = false))
        val reset = FineTune.reset(Mode.BILINGUAL_PDF, tuned, a5 = false)
        assertEquals(0, FineTune.modified(Mode.BILINGUAL_PDF, reset, a5 = false))
        assertEquals("web", reset.convert.preset)
    }

    @Test fun imageAndTxtHaveNoFineTune() {
        assertTrue(FineTune.items(Mode.IMAGE_PDF, AppSettings(), a5 = true).isEmpty())
        assertTrue(FineTune.items(Mode.BILINGUAL_TXT, AppSettings(), a5 = true).isEmpty())
    }

    @Test fun itemsFollowDirectionAndPresetRules() {
        val horizontal = FineTune.items(Mode.REFLOW, AppSettings(), a5 = true)
        assertTrue(FineTuneItem.PARAGRAPH in horizontal)
        assertFalse(FineTuneItem.REVERSE in horizontal)
        val vertical = FineTune.items(Mode.REFLOW, AppSettings(convert = ConvertPrefs().withVertical()), a5 = true)
        assertTrue(FineTuneItem.REVERSE in vertical)
        assertFalse(FineTuneItem.PARAGRAPH in vertical)
        assertEquals(8, horizontal.size)
        assertEquals(8, vertical.size)
        val spread = AppSettings(convert = ConvertPrefs().withSpread())
        assertEquals("spread", spread.convert.activePresetKey())
        assertTrue(spread.usesBookSpread(Mode.REFLOW))
        assertEquals("publish", spread.options(Mode.REFLOW).getString("preset"))
        assertTrue(spread.options(Mode.REFLOW).getBoolean("splitLandscape"))
        assertEquals(0, FineTune.modified(Mode.REFLOW, spread, a5 = true))
        val pdfSpread = AppSettings(pdf = PdfPrefs().withPreset(PdfPreset.SPREAD))
        assertTrue(pdfSpread.usesBookSpread(Mode.PDF_RASTER))
        val wide = AppSettings(pdf = PdfPrefs(landscape = true))
        assertEquals(0, FineTune.modified(Mode.PDF_RASTER, wide, a5 = true))
        assertTrue(FineTune.reset(Mode.PDF_RASTER, wide, a5 = true).pdf.landscape)
        assertEquals(listOf(FineTuneItem.COMIC_TONE, FineTuneItem.COMIC_MARGIN, FineTuneItem.COMIC_DITHER),
            FineTune.items(Mode.COMIC, AppSettings(), a5 = true))
    }

    @Test fun pdfFineTuneCountsAgainstPresetAndResetKeepsIt() {
        val darken = AppSettings(pdf = PdfPrefs().withPreset(PdfPreset.DARKEN))
        assertEquals(0, FineTune.modified(Mode.PDF_RASTER, darken, a5 = false))
        val tuned = darken.copy(pdf = darken.pdf.copy(ink = 7, weight = 8))
        assertEquals(2, FineTune.modified(Mode.PDF_RASTER, tuned, a5 = false))
        val reset = FineTune.reset(Mode.PDF_RASTER, tuned, a5 = false).pdf
        assertEquals(PdfPreset.DARKEN.baseline(), reset)
    }

    @Test fun perPresetRetentionCustomStylesAndQualitySteps() {
        var c = ConvertPrefs().withPreset("publish").copy(marginH = 16f)
        c = c.switchPreset("web").copy(lineHeight = 2.1f)
        c = c.switchPreset("publish")
        assertEquals(16f, c.marginH, 1e-4f)
        c = c.resetActivePreset()
        assertEquals(layoutPresets.getValue("publish").side, c.marginH, 1e-4f)
        c = c.switchPreset("web")
        assertEquals(2.1f, c.lineHeight, 1e-4f)
        c = c.saveCustomStyle("自定义 1", desc = "夜间阅读", id = "c1")
            .saveCustomStyle("自定义 2", id = "c2")
            .saveCustomStyle("自定义 3", id = "c3")
            .saveCustomStyle("自定义 4", id = "c4")
            .saveCustomStyle("自定义 5", id = "c5")
            .saveCustomStyle("自定义 6", id = "c6")
        assertEquals(5, c.customStyles.size)
        assertEquals("夜间阅读", c.customStyles.first().desc)
        assertEquals("c5", c.preset)
        c = c.deleteCustomStyle("c5")
        assertEquals(4, c.customStyles.size)
        assertEquals("publish", c.preset)
        var p = PdfPrefs().switchPreset(PdfPreset.DARKEN).copy(marginH = 18f)
        p = p.saveCustomStyle("深度扫描", desc = "旧书专用", id = "p1")
        assertEquals("p1", p.activePresetKey())
        assertEquals("旧书专用", p.customStyles.single().desc)
        assertEquals(5, p.weight)
        assertEquals(18f, p.marginH, 1e-4f)
        assertEquals(0, FineTune.modified(Mode.PDF_RASTER, AppSettings(pdf = p), a5 = true))
        val pEdited = p.copy(weight = 7)
        assertEquals(1, FineTune.modified(Mode.PDF_RASTER, AppSettings(pdf = pEdited), a5 = true))
        assertEquals(5, FineTune.reset(Mode.PDF_RASTER, AppSettings(pdf = pEdited), a5 = true).pdf.weight)
        val full = pEdited
            .saveCustomStyle("专栏 2", id = "p2")
            .saveCustomStyle("专栏 3", id = "p3")
            .saveCustomStyle("专栏 4", id = "p4")
            .saveCustomStyle("专栏 5", id = "p5")
        assertEquals(5, full.customStyles.size)
        assertEquals(full, full.saveCustomStyle("额外", id = "p6"))
        p = pEdited.deleteCustomStyle("p1")
        assertTrue(p.customStyles.isEmpty())
        assertEquals("clear", p.activePresetKey())
        assertEquals(90, nextQualityStep(85))
        assertEquals(95, nextQualityStep(90))
        assertEquals(100, nextQualityStep(95))
        assertEquals(85, nextQualityStep(100))
    }

    @Test fun comicResetKeepsLayout() {
        val comic = AppSettings(comic = ComicPrefs(tone = 2, margin = 3).withLayout(false, SpreadHandling.MERGE))
        assertEquals(2, FineTune.modified(Mode.COMIC, comic, a5 = false))
        val reset = FineTune.reset(Mode.COMIC, comic, a5 = false).comic
        assertEquals(0 to 0, reset.tone to reset.margin)
        assertEquals(SpreadHandling.MERGE, reset.handling())
        assertFalse(reset.rtl)
    }

    @Test fun deviceResolutionPicksNearestWidth() {
        assertEquals(0, deviceResolution(1404 to 1872))
        assertEquals(1, deviceResolution(1920 to 2560))
        assertEquals(1, deviceResolution(null))
    }

    @Test fun fineTunedLayoutReachesTheCore() {
        val web = AppSettings(convert = ConvertPrefs().withPreset("web"))
        val plain = web.options(Mode.REFLOW, 1404 to 1872)
        assertEquals("web", plain.getString("preset"))
        assertFalse(plain.has("marginLeftU") || plain.has("lineHeightMul") || plain.has("firstLineIndentChars"))
        val tuned = web.copy(convert = web.convert.copy(marginH = 15f, indent = 0)).options(Mode.REFLOW, 1404 to 1872)
        assertEquals("web", tuned.getString("preset"))
        assertEquals(15.0, tuned.getDouble("marginLeftU"), 1e-6)
        assertEquals(15.0, tuned.getDouble("marginRightU"), 1e-6)
        assertFalse(tuned.has("marginTopU"))
        assertEquals(0, tuned.getInt("firstLineIndentChars"))
        val custom = AppSettings(convert = ConvertPrefs(preset = "")).options(Mode.REFLOW, 1404 to 1872)
        assertTrue(custom.has("marginLeftU") && custom.has("marginTopU") && custom.has("lineHeightMul"))
    }
}
