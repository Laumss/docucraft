package me.laumss.docucraft.ui.convert

import org.junit.Assert.*
import org.junit.Test

class StandaloneTest {
    @Test fun ignoreExpiredImportsButKeepRecentFiles() {
        val root = java.nio.file.Files.createTempDirectory("imports").toFile()
        try {
            val old = root.resolve("pick-old").apply { mkdir(); setLastModified(1) }
            val other = root.resolve("other").apply { mkdir(); setLastModified(1) }
            val recent = root.resolve("pick-recent").apply { mkdir() }
            me.laumss.docucraft.trimImports(root)
            assertFalse(old.exists())
            assertTrue(other.exists())
            assertTrue(recent.exists())
        } finally {
            root.deleteRecursively()
        }
    }
    @Test fun validateProviderNames() {
        val types = setOf("png", "pdf")
        assertNull(me.laumss.docucraft.checkedName("../book.pdf", types, 1))
        assertNull(me.laumss.docucraft.checkedName("book.pdf", types, 2))
        assertNull(me.laumss.docucraft.checkedName("x.txt", types, 1))
        assertEquals("图.PNG", me.laumss.docucraft.checkedName("图.PNG", types, 2))
    }
    @Test fun localModesOnly() {
        assertEquals(listOf(Tab.REFLOW, Tab.RASTER, Tab.COMIC, Tab.IMAGES), ModeTabs.tabs(emptyList()))
        assertFalse(Tab.BILINGUAL in ModeTabs.tabs(listOf("book.epub")) { true })
        assertTrue(Tab.RASTER in ModeTabs.tabs(listOf("book.pdf")))
    }
}
