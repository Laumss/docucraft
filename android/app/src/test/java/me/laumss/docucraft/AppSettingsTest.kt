package me.laumss.docucraft

import me.laumss.docucraft.settings.*
import me.laumss.docucraft.convert.*
import org.junit.Assert.*
import org.junit.Test

class AppSettingsTest {
    @Test fun cleanInstallAndRoundtrip() {
        assertEquals("docucraft_prefs_v2", AppSettings.NAME)
        val fresh = AppSettings.decode("broken")
        val old = AppSettings.decode("""{"general":{"enablePrintEntry":false,"enableCompanion":true}}""")
        assertTrue(old.general.enableCompanion)
        assertFalse(old.encode().contains("enablePrintEntry"))
        assertFalse(fresh.general.enableCompanion)
        val changed = fresh.copy(
            general = GeneralPrefs(enableCompanion = true),
            convert = ConvertPrefs(vertical = true, fontSize = 51, fontPath = "书\"😀.ttf"),
            translate = TranslatePrefs(columns = true),
            pdf = PdfPrefs(weight = 6, ink = -2, fill = 3, picture = 7)
        )
        assertEquals(changed, AppSettings.decode(changed.encode()))
        val page = changed.options(Mode.PDF_RASTER)
        assertEquals(2.4, page.getDouble("pdfGamma"), .001)
        assertEquals(.06, page.getDouble("pdfStroke"), .001)
        assertEquals(.8, page.getDouble("pdfContrast"), .001)
        assertEquals(.3, page.getDouble("pdfFillTone"), .001)
        assertEquals(.35, page.getDouble("pdfImageContrast"), .001)
        val text = changed.options(Mode.REFLOW)
        val bilingual = changed.options(Mode.BILINGUAL_PDF)
        assertEquals("vertical-rtl", text.getString("orientation"))
        assertEquals("horizontal", bilingual.getString("orientation"))
        assertEquals("columns", bilingual.getString("bilingualLayout"))
        assertEquals(text.getInt("fontSize"), bilingual.getInt("fontSize"))
        assertEquals(text.getString("fontPath"), bilingual.getString("fontPath"))
        assertFalse(changed.options(Mode.REFLOW).getBoolean("comicMode"))
        assertTrue(changed.options(Mode.COMIC).getBoolean("comicMode"))
    }

    @Test fun restartDropsSourceRecognitionEvenIfPreviouslyWritten() {
        val saved = AppSettings.decode("""{"pdf":{"weight":4,"ocr":true,"ignoreText":true}}""")
        assertEquals(4, saved.pdf.weight)
        assertFalse(saved.options(Mode.PDF_RASTER).getBoolean("pdfOcr"))
        assertFalse(saved.options(Mode.REFLOW).getBoolean("pdfIgnoreText"))
        val serialized = org.json.JSONObject(saved.encode()).getJSONObject("pdf")
        assertFalse(serialized.has("ocr") || serialized.has("ignoreText"))
    }

    @Test fun restoredOptionsReachCore() {
        val s = AppSettings(
            convert = ConvertPrefs(
                sans = "/x.ttf", kai = "/y.ttf", quality = 95, background = "/bg.png",
                zhConvert = "s2t", ruling = "dotted", footer = true, resolution = 2, landscape = true
            ),
            pdf = PdfPrefs(header = 10, footer = 12, standardTrim = false),
            comic = ComicPrefs(quality = 100)
        )
        val d = 1404 to 1872
        val reflow = s.options(Mode.REFLOW, d)
        assertEquals("/bg.png", reflow.getString("backgroundPath"))
        assertEquals("s2t", reflow.getString("zhConvert"))
        assertTrue(reflow.getBoolean("drawRuling"))
        assertEquals("dotted", reflow.getString("rulingStyle"))
        assertTrue(reflow.getBoolean("footerProgress"))
        assertEquals("/x.ttf", reflow.getString("fontPathSans"))
        assertEquals("/y.ttf", reflow.getString("fontPathKai"))
        assertEquals("/y.ttf", reflow.getString("fontPathMono"))
        assertEquals(95, reflow.getInt("jpegQuality"))
        val raster = s.options(Mode.PDF_RASTER, d)
        assertFalse(raster.getBoolean("pdfTrim"))
        assertEquals(10, raster.getInt("pdfHeaderCutPercent"))
        assertEquals(12, raster.getInt("pdfFooterCutPercent"))
        assertEquals(100, s.options(Mode.COMIC, d).getInt("jpegQuality"))
        assertEquals(resolutions[2], s.pageSize(Mode.REFLOW, d))
        assertEquals(resolutions[2].second to resolutions[2].first, s.pageSize(Mode.IMAGE_PDF))
        assertEquals(d, s.pageSize(Mode.PDF_RASTER, d))
    }

    @Test fun onlyCompactTrimsByDefaultAndKeepsItsOwnChoice() {
        assertFalse(AppSettings().options(Mode.PDF_RASTER).getBoolean("pdfTrim"))
        val old = AppSettings.decode("""{"pdf":{"trim":true,"weight":3}}""")
        assertFalse(old.pdf.trim)
        assertEquals(3, old.pdf.weight)
        for (preset in PdfPreset.entries) {
            assertEquals(preset == PdfPreset.COMPACT, old.pdf.switchPreset(preset).trim)
            val enabled = old.copy(pdf = old.pdf.withTrim(true).switchPreset(preset))
            assertTrue(AppSettings.decode(enabled.encode()).options(Mode.PDF_RASTER).getBoolean("pdfTrim"))
        }
    }

    @Test fun compactTrimSurvivesRestartAndLeavesOtherPresetsAlone() {
        val compact = AppSettings.decode("""{"pdf":{"preset":"compact","autoTrim":false}}""")
        assertTrue(compact.options(Mode.PDF_RASTER).getBoolean("pdfTrim"))
        assertFalse(compact.pdf.switchPreset("clear").trim)
        val changed = compact.pdf.withTrim(false).switchPreset("clear").withTrim(true)
        val restored = AppSettings.decode(AppSettings(pdf = changed).encode()).pdf
        assertTrue(restored.trim)
        assertFalse(restored.switchPreset("compact").trim)
    }

    @Test fun pdfCutsBelongToEachPresetAndSurviveRestart() {
        fun cuts(p: PdfPrefs) = p.header to p.footer
        val compact = PdfPrefs(header = 3, footer = 5).switchPreset("compact")
        assertTrue(AppSettings(pdf = compact).options(Mode.PDF_RASTER).getBoolean("pdfAutoCuts"))
        assertEquals(-1 to -1, cuts(compact))
        val custom = compact.copy(footer = 7).saveCustomStyle("Crop", id = "saved")
        val clear = custom.copy(header = 8).switchPreset("clear")
        val restored = AppSettings.decode(AppSettings(pdf = clear).encode()).pdf
        assertEquals(3 to 5, cuts(restored))
        assertEquals(-1 to 7, cuts(restored.switchPreset("compact")))
        assertEquals(8 to 7, cuts(restored.switchPreset("saved")))
        assertEquals(-1 to 7, cuts(restored.switchPreset("saved").resetActivePreset()))
        assertEquals(0 to 0, cuts(restored.resetActivePreset()))
        assertEquals(-1 to -1, cuts(restored.switchPreset("compact").resetActivePreset()))
    }

    @Test fun oldPdfAutoDefaultsBecomeZeroAndNewManualChoicesPersist() {
        val old = AppSettings.decode("""{"pdf":{"preset":"darken","header":-1,"footer":-1,"weight":4}}""")
        assertEquals(0 to 0, old.pdf.header to old.pdf.footer)
        assertEquals(4, old.pdf.weight)
        val manual = old.copy(pdf = old.pdf.copy(header = -1, footer = -1))
        assertEquals(manual, AppSettings.decode(manual.encode()))
        val mixed = AppSettings.decode("""{"pdf":{"header":-1,"footer":5}}""").pdf
        assertEquals(-1 to 5, mixed.header to mixed.footer)
    }

    @Test fun presetOverridesAndCustomStylesRoundtrip() {
        val edited = ConvertPrefs()
            .copy(marginH = 16.5f)
            .switchPreset("web")
            .copy(lineHeight = 1.9f)
            .saveCustomStyle("自定义 1", id = "custom_1")
        val pdfEdited = PdfPrefs().copy(weight = 4).switchPreset(PdfPreset.DARKEN).copy(ink = 6)
        val settings = AppSettings(convert = edited, pdf = pdfEdited)
        assertEquals(settings, AppSettings.decode(settings.encode()))
    }

    @Test fun previewPageSizeHonorsBookSpreadAndFontSizeMin28() {
        val manta = 1920 to 2560
        val spread = AppSettings(convert = ConvertPrefs(resolution = 1, split = true))
        assertTrue(spread.usesBookSpread(Mode.REFLOW))
        // A spread previews the whole 3840x2560 sheet as a landscape reader shows it: 1920 high.
        assertEquals(2880 to 1920, spread.previewPageSize(Mode.REFLOW, manta))
        // Vertical reflow ignores splitLandscape -> full portrait size.
        val vertical = AppSettings(convert = ConvertPrefs(resolution = 1, vertical = true, split = true))
        assertFalse(vertical.usesBookSpread(Mode.REFLOW))
        assertEquals(1920 to 2560, vertical.previewPageSize(Mode.REFLOW, manta))
        // PDF raster split previews the same sheet.
        val pdfSpread = AppSettings(pdf = PdfPrefs(split = true))
        assertEquals(2880 to 1920, pdfSpread.previewPageSize(Mode.PDF_RASTER, manta))
        // Saved fontSize below 28 clamps up to 28.
        val tiny = AppSettings.decode("""{"convert":{"fontSize":20}}""")
        assertEquals(28, tiny.convert.fontSize)
    }

    @Test fun prefsRoundTripNewFields() {
        val fresh = AppSettings()
        assertEquals("clear", fresh.pdf.preset)
        assertTrue(fresh.comic.rtl)
        val changed = fresh.copy(pdf = PdfPrefs(preset = "darken"), comic = ComicPrefs(rtl = false))
        assertEquals(changed, AppSettings.decode(changed.encode()))
    }

    @Test fun savedSpreadsImplyReadingOrder() {
        assertFalse(AppSettings.decode("""{"comic":{"spread":1}}""").comic.rtl)
        assertTrue(AppSettings.decode("""{"comic":{"spread":2}}""").comic.rtl)
        assertFalse(AppSettings.decode("""{"comic":{"split":2}}""").comic.rtl)
        assertTrue(AppSettings.decode("""{"comic":{}}""").comic.rtl)
        assertFalse(AppSettings.decode("""{"comic":{"spread":2,"rtl":false}}""").comic.rtl)
    }
}
