package me.laumss.docucraft

import me.laumss.docucraft.ui.picker.*
import org.junit.Assert.*
import org.junit.Test

class PickerUiTest {
    @Test fun printSourcesAlreadyInJobCountOnlyOnce() {
        val existing = setOf("host.note", "link.pdf", "2.note", "3.pdf")
        val picked = PickerSelection(false, true, 30, existing)
        assertTrue(picked.select("added.pdf", false))
        assertTrue(picked.select("link.pdf", false))
        assertFalse(picked.select("overflow.note", false))
    }

    @Test fun conversionSkipsExcessDocumentsBeforeDetectionAndStillAcceptsImages() {
        val inputs = (1..6).map { "$it.pdf" } + "last.png"
        val batch = me.laumss.docucraft.ui.convert.PanelActions.select(inputs, false) { false }
        assertEquals(inputs.take(5) + "last.png", batch.flatMap { it.paths })
    }

    @Test fun fiveDocumentsAcrossFoldersLeaveTheImageBudgetIndependent() {
        val picked = PickerSelection(true, true, 30)
        repeat(5) { assertTrue(picked.select("$it/book.pdf", false)) }
        assertFalse(picked.select("extra.txt", false))
        repeat(30) { assertTrue(picked.select("$it.png", true)) }
        assertFalse(picked.select("extra.jpg", true))
        assertTrue(picked.select("1/book.pdf", false))
        assertTrue(picked.select("extra.txt", false))
        assertEquals(35, picked.paths.size)
    }

    @Test fun zipIsOptInOnlyAtRoot() {
        val types = PickerFormats.documents + PickerFormats.images
        assertEquals(types - "zip", PickerFormats.scanTypes(types, true, emptySet()))
        assertEquals(types - "zip", PickerFormats.scanTypes(types, true, setOf("jpg")))
        assertEquals(types, PickerFormats.scanTypes(types, true, setOf("zip")))
        assertEquals(types, PickerFormats.scanTypes(types, false, emptySet()))
        assertTrue(PickerFormats.matches("book.ZIP", types, setOf("zip")))
    }

    @Test fun conversionFormatsAcceptEverySupportedFileAndRespectModeFilters() {
        val docs = setOf("txt","md","markdown","epub","docx","mobi","azw3","prc","kf8","pdf","cbz","zip")
        val images = setOf("jpg", "jpeg", "png", "webp")
        assertEquals(docs, PickerFormats.documents)
        assertEquals(images, PickerFormats.images)
        val types = docs + images
        for (ext in types) assertTrue(PickerFormats.matches("Book.${ext.uppercase()}", types))
        assertFalse(PickerFormats.matches("book.epub.bak", types))
        assertFalse(PickerFormats.matches("book.note", types))
        assertFalse(PickerFormats.matches("book.epub", PickerFormats.printable))
        assertTrue(PickerFormats.matches("book.NOTE", PickerFormats.printable))
        assertTrue(PickerFormats.matches("book.Pdf", PickerFormats.printable))
        val filter = setOf("md", "jpg")
        assertTrue(PickerFormats.matches("1.JPEG", types, filter))
        assertTrue(PickerFormats.matches("1.markdown", types, filter))
        assertFalse(PickerFormats.matches("1.md", images, filter))
        assertFalse(PickerFormats.matches("1.png", types, filter))
        assertEquals(types - setOf("jpeg", "markdown"), PickerFormats.keys(types).toSet())
    }

    @Test fun selectingDocumentsAndImagesRetainsTapOrderAndLimitsImages() {
        val picked = PickerSelection(allowImageMulti = true, allowDocMulti = true, maxImages = 2)
        picked.select("1.png", true)
        picked.select("B.pdf", false)
        picked.select("2.png", true)
        assertFalse(picked.select("3.png", true))
        picked.select("A.docx", false)
        assertEquals(listOf("1.png", "B.pdf", "2.png", "A.docx"), picked.paths)
        picked.select("1.png", true)
        assertTrue(picked.select("3.png", true))
        assertEquals(listOf("B.pdf", "2.png", "A.docx", "3.png"), picked.paths)
        val single = PickerSelection(allowImageMulti = false, allowDocMulti = false, maxImages = 2)
        single.select("1.png", true)
        single.select("2.png", true)
        assertEquals(listOf("2.png"), single.paths)
        single.select("2.png", true)
        assertTrue(single.paths.isEmpty())
    }

    @Test fun pagePickerKeepsAbsolutePageAcrossResizeAndClampsBoundaries() {
        val nav = PagePickerPagination()
        nav.configure(42, 15, 38)
        assertEquals(30..41, nav.visibleItems)
        nav.configure(42, 10)
        assertEquals(30..39, nav.visibleItems)
        nav.moveTo(10)
        assertEquals(40..41, nav.visibleItems)
        nav.configure(Int.MAX_VALUE, 20, Int.MAX_VALUE - 1)
        assertEquals(Int.MAX_VALUE - 1, nav.visibleItems.last)
        nav.configure(0, 0)
        assertTrue(nav.visibleItems.isEmpty())
        assertEquals(listOf(5), PagePickerPagination.initialSelection(6, 8, emptyList()))
        assertEquals(listOf(1, 3), PagePickerPagination.initialSelection(6, 0, listOf(3, 1, 3, -1, 7)))
        val card = PagePickerGridGeometry.fit(1920, 2000, 5, 4, 12, 36)
        assertTrue(card.cellHeight * 4 <= 2000 && card.cellWidth * 5 <= 1920)
        assertEquals(360, card.thumbnailWidth)
        assertEquals(440, card.thumbnailHeight)
    }
}
