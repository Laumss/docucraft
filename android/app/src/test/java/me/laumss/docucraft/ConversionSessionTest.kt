package me.laumss.docucraft

import me.laumss.docucraft.convert.*
import me.laumss.docucraft.settings.*
import org.junit.Assert.*
import org.junit.Test

class ConversionSessionTest {
    @Test fun lifecycle() {
        val s = ConversionSession()
        assertFalse(s.isBusy)
        val first = s.start()
        assertTrue(s.isBusy)
        s.cancel()
        assertTrue(s.state is ConversionSession.State.Cancelling)
        assertTrue(first.cancelled())
        assertTrue(s.finish(first, "cancelled"))
        assertFalse(s.isBusy)
        val retry = s.start()
        assertFalse(s.finish(first))
        assertTrue(s.isBusy)
        assertTrue(s.finish(retry))
        assertTrue(s.state is ConversionSession.State.Done)
    }
    @Test fun defaultModesByFormat() {
        assertEquals(Mode.PDF_RASTER, Modes.defaults("paper.pdf"))
        assertEquals(Mode.REFLOW, Modes.defaults("new.docx"))
        for (ext in listOf("mobi","PRC","azw3","kf8")) {
            val file = "book.$ext"
            assertEquals(Mode.COMIC, Modes.defaults(file) { true })
            assertEquals(Mode.REFLOW, Modes.defaults(file) { false })
            assertEquals(Mode.COMIC, Modes.resolve(file, Mode.COMIC) { error("manual") })
            assertEquals(Mode.REFLOW, Modes.resolve(file, Mode.REFLOW) { error("manual") })
        }
    }
}
