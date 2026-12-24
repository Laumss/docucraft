package me.laumss.docucraft

import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.PrintPrefs
import me.laumss.docucraft.ui.print.*
import org.junit.Assert.*
import org.junit.Test

class PrintUiTest {
    @Test fun printerAddressKeepsTlsPathAndRejectsMistypedPort() {
        assertEquals("ipps://desk.local:443/queue/x", parseManualAddress(" https://desk.local/queue/x ")?.printerUri)
        assertEquals("ipp://desk.local:631/ipp/print", parseManualAddress("desk.local")?.printerUri)
        assertEquals("ipps://printer:8443/queue", parseManualAddress("ipps://printer:8443/queue")?.printerUri)
        for (bad in listOf("", "desk:77777", "desk:0", "desk:word", "ipp://user@desk", "a b", "ftp://desk"))
            assertNull(bad, parseManualAddress(bad))
    }

    @Test fun pageCopiesAreConsecutiveWithinEachWholeCopy() {
        val source = PrintSource("a.note", 2, 0)
        source.preset("all")
        source.copies(0, 2)
        val pages = PrintPrefs(copies = 2).options(listOf(source), false).snapshot().pages
        assertEquals(listOf(0, 0, 1, 0, 0, 1), pages.map { it.second })
    }

    @Test fun settingsRememberNoteAndPdfChoicesIndependently() {
        val defaults = PrintPrefs()
        assertEquals(5, defaults.noteMarginMm)
        assertEquals(5, defaults.pdfMarginMm)
        val prefs = defaults.copy(noteMarginMm = 3, pdfMarginMm = 15, noteLandscape = true,
            noteText = 3, noteLink = 2, pdfText = 1, black = 1, deepGray = 3, lightGray = 2)
        assertEquals(prefs, AppSettings.decode(AppSettings(print = prefs).encode()).print)
        val invalid = AppSettings.decode("""{"print":{"copies":1000, "pdfMarginMm":9, "black":-1, "noteLink":55}}""").print
        assertEquals(99, invalid.copies)
        assertEquals(8, invalid.pdfMarginMm)
        assertEquals(0, invalid.black)
        assertEquals(3, invalid.noteLink)
    }

    @Test fun copiesAndLayoutApplyAcrossIncludedSourcesOnly() {
        val a = PrintSource("a.note", 8, 1)
        val b = PrintSource("b.pdf", 4, 2).apply { includeAnnotations = false }
        val c = PrintSource("c.note", 6, 5).apply { included = false }
        a.preset("odd")
        assertEquals(listOf(0,2,4,6), a.selected.toList())
        a.preset("invert")
        assertEquals(listOf(1,3,5,7), a.selected.toList())
        b.preset("even")
        val prefs = PrintPrefs(perSheet = 2, reverse = true, copies = 2, highQuality = true,
            duplex = "two-sided-short-edge", noteMarginMm = 10, pdfMarginMm = 3, black = 1,
            deepGray = 2, lightGray = 3, noteText = 2, noteLink = 1, pdfText = 3)
        val options = prefs.options(listOf(a,b,c), document = false)
        assertEquals("2upr", options.layout)
        assertEquals("two-sided-short-edge", options.sides)
        assertEquals(10, options.marginMm)
        assertEquals(600, options.dpi)
        assertEquals(setOf("b.pdf"), options.withoutAnnotations)
        assertEquals(listOf(2,1,3), listOf(options.noteText, options.noteLink, options.pdfText))
        assertArrayEquals(intArrayOf(1,2,3), options.ink)
        val pages = listOf("a.note" to 1, "a.note" to 3, "a.note" to 5, "a.note" to 7, "b.pdf" to 1, "b.pdf" to 3)
        assertEquals(pages + pages, options.snapshot().pages)
    }

    @Test fun pdfUsesSeparateOrientationAndDoesNotApplyNoteColors() {
        val prefs = PrintPrefs(noteMarginMm = 8, pdfMarginMm = 3, pdfLandscape = true, noteText = 1,
            noteLink = 1, pdfText = 2)
        val source = PrintSource("b.pdf", 5, 4)
        val options = prefs.options(listOf(source), document = true)
        assertEquals(listOf("b.pdf" to 4), options.pages)
        assertTrue(options.rotateSheet)
        assertEquals(3, options.marginMm)
        assertEquals(300, options.dpi)
        assertEquals(listOf(0, 0, 2), listOf(options.noteText, options.noteLink, options.pdfText))
        assertEquals("4up", prefs.copy(perSheet = 4).options(listOf(source), true).layout)
        assertEquals("noteblank", prefs.copy(noteBlank = true).options(listOf(source), false).layout)
    }
}
