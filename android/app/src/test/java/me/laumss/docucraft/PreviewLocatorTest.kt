package me.laumss.docucraft

import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.PreviewOutline
import me.laumss.docucraft.convert.PreviewPosition
import me.laumss.docucraft.convert.PreviewUnit
import me.laumss.docucraft.ui.convert.label
import me.laumss.docucraft.ui.convert.next
import me.laumss.docucraft.ui.convert.previous
import org.junit.Assert.*
import org.junit.Test

class PreviewLocatorTest {
    private val book = PreviewOutline(false, listOf(PreviewUnit("封面",1,0), PreviewUnit("",1,900), PreviewUnit("引言",1,700)))

    @Test fun nextCrossesChapter() {
        assertEquals(PreviewPosition(0,1), book.next(PreviewPosition(0,0), 3))
        assertEquals(PreviewPosition(1,0), book.next(PreviewPosition(0,2), 3))
        assertNull(book.next(PreviewPosition(2,4), 5))
    }

    @Test fun previousGoesToLastPageOfPreviousUnit() {
        assertEquals(PreviewPosition(0, PreviewPosition.LAST_PAGE), book.previous(PreviewPosition(1,0)))
        assertEquals(PreviewPosition(1,2), book.previous(PreviewPosition(1,3)))
        assertNull(book.previous(PreviewPosition(0,0)))
    }

    @Test fun labelsByKind() {
        Strings.setLocale("zh")
        assertEquals("引言 · 2–3", book.label(PreviewPosition(2,1), Int.MAX_VALUE, secondUnit = 2, secondPage = 2))
        assertEquals("引言 · 2/14", book.label(PreviewPosition(2,1), 14))
        assertEquals("引言 · 2–3/14", book.label(PreviewPosition(2,1), 14, secondUnit = 2, secondPage = 2))
        assertEquals("第 2 章 · 1/3", book.label(PreviewPosition(1,0), 3))
        val pdf = PreviewOutline(true, List(50) { PreviewUnit("",1,0) })
        assertEquals("第 12 页", pdf.label(PreviewPosition(11,0), 1))
        assertEquals("第 43–44 页", pdf.label(PreviewPosition(42,0), 1, secondUnit = 43, secondPage = 0))
        val comic = PreviewOutline(true, List(180) { PreviewUnit("",1,0) })
        assertEquals("2/180", comic.label(PreviewPosition(1,0), 1, pdf = false))
        assertEquals("2–3/180", comic.label(PreviewPosition(1,0), 1, pdf = false, secondUnit = 2, secondPage = 0))
    }

    @Test fun spreadSheetLabelsItsSourcePages() {
        Strings.setLocale("zh")
        // 5 source pages on 3 sheets; the last sheet holds page 5 alone.
        val sheets = PreviewOutline(true, List(3) { PreviewUnit("",1,0) }, pagesPerUnit = 2, sourcePages = 5)
        assertEquals("第 1–2 页", sheets.label(PreviewPosition(0,0), 1))
        assertEquals("第 3–4 页", sheets.label(PreviewPosition(1,0), 1))
        assertEquals("第 1–4 页", sheets.label(PreviewPosition(0,0), 1, secondUnit = 1))
        assertEquals("第 3–5 页", sheets.label(PreviewPosition(1,0), 1, secondUnit = 2))
        assertEquals("第 5 页", sheets.label(PreviewPosition(2,0), 1))
    }
}
