package me.laumss.docucraft

import me.laumss.docucraft.print.PrintSheetLayout
import me.laumss.docucraft.print.PrintSession
import org.junit.Assert.*
import org.junit.Test

class PrintSheetLayoutTest {
    @Test fun twoUpUsesPortraitFeedRotatedCellsAndReversedOrder() {
        val normal = PrintSheetLayout.sheetFor("A4", "2up", true)
        val reverse = PrintSheetLayout.sheetFor("A4", "2upr", false)
        assertEquals(595 to 842, normal.widthPoints to normal.heightPoints)
        assertTrue(reverse.rotate90 && normal.rotate90)
        assertEquals(normal.cells.reversed(), reverse.cells)
        assertEquals(421f, reverse.dividers.single()[1], 0.01f)
        assertEquals(5f * 72 / 25.4f, normal.cells[1].top - normal.cells[0].bottom, 0.001f)
    }

    @Test fun noteBlankReservesLowerOrRightHalfAndFourUpClampsMargins() {
        val left = PrintSheetLayout.sheetFor("B5J", "noteblank", false, sourceLandscape = true)
        assertTrue(left.stretchContent && left.cells.single().right < left.widthPoints / 2f)
        val top = PrintSheetLayout.sheetFor("B5", "noteblank", true)
        assertTrue(top.stretchContent && top.cells.single().bottom < top.heightPoints / 2f)
        val four = PrintSheetLayout.sheetFor("A5", "4up", true, marginMm = 99)
        assertEquals(4, four.cells.size)
        assertEquals(30 * 72f / 25.4f, four.cells.first().left, 0.01f)
    }

    @Test fun selectedPagesKeepSourceAndPageOrderAcrossCopies() {
        val selection = listOf("A.note" to 3, "A.note" to 1, "B.pdf" to 0)
        assertEquals(selection + selection, PrintSession.expand(selection, 2))
    }

    @Test fun optionsRejectInvalidCopiesAndSnapshotMutableUiState() {
        val pages = mutableListOf("A.note" to 0)
        val ink = intArrayOf(1, 2, 3)
        val options = PrintSession.Options(pages, copies = 2, ink = ink)
        val snapshot = options.snapshot()
        pages.clear()
        ink.fill(0)
        assertEquals(listOf("A.note" to 0, "A.note" to 0), snapshot.pages)
        assertArrayEquals(intArrayOf(1,2,3), snapshot.ink)
        assertThrows(IllegalArgumentException::class.java) { PrintSession.expand(snapshot.pages, 100) }
    }

    @Test fun cancellingUnansweredPaperPromptCompletesOnceAndAllowsRestart() {
        val printer = me.laumss.docucraft.print.IppPrintClient.PrinterConfig("localhost")
        val caps = me.laumss.docucraft.print.IppPrintClient.PrinterCaps(
            media = me.laumss.docucraft.print.IppPrintClient.PrinterMedia("iso_a5_148x210mm","A5"))
        val target = me.laumss.docucraft.print.PrintTarget(printer, caps, null,
            me.laumss.docucraft.print.IppPrintClient.PrintDocFormat.PWG_RASTER, false, true)
        val session = PrintSession({ error("no rendering") }, { it() }) { _, _, _, ready ->
            ready(Result.success(target))
        }
        var results = 0
        val replies = mutableListOf<(String?) -> Unit>()
        fun begin() = session.print(
            PrintSession.Options(listOf("x.pdf" to 0)), printer,
            paperMismatch = { _, reply -> replies.add(reply) },
        ) {
            results++
            assertTrue(it.exceptionOrNull() is java.util.concurrent.CancellationException)
        }
        begin()
        assertTrue(session.isBusy)
        session.cancel()
        assertFalse(session.isBusy)
        assertEquals(1,results)
        begin()
        replies[0]("A4")
        assertTrue(session.isBusy)
        replies[1](null)
        assertFalse(session.isBusy)
        assertEquals(2,results)
    }
}
