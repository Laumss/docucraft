package me.laumss.docucraft

import me.laumss.docucraft.convert.*
import me.laumss.docucraft.host.*
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.ui.convert.*
import org.junit.Assert.*
import org.junit.Test

class PanelRoutingTest {
    @Test fun onlyCompletedPullChangesState() {
        val gesture = LauncherPullGesture(8f)
        for (reason in listOf("pen","multi","scroll","cancel")) {
            gesture.onTouch(0,10f,1,true)
            gesture.onTouch(2,220f,1,true)
            val end = when (reason) {
                "pen" -> gesture.onPenNear()
                "multi" -> gesture.onTouch(5,230f,2,true)
                "scroll" -> gesture.onTouch(2,235f,1,true,true)
                else -> gesture.onTouch(3,226f,1,true)
            }
            assertFalse(end.close)
            assertFalse(gesture.onTouch(1,240f,1,true).close)
        }
        gesture.onTouch(0,0f,1,true)
        assertTrue(gesture.onTouch(1,181f,1,true).close)
    }

    @Test fun sixRoutesAndSelection() {
        for (mode in Mode.entries) {
            val controls = PanelActions.controls(mode)
            assertEquals(mode == Mode.COMIC, controls.comic)
            assertEquals(mode == Mode.BILINGUAL_TXT, controls.textOnly)
            assertEquals(mode == Mode.PDF_RASTER,controls.tone)
            assertEquals(mode == Mode.IMAGE_PDF,controls.image)
            assertEquals(mode in listOf(Mode.BILINGUAL_PDF,Mode.REFLOW),controls.typography)
        }
        val input = listOf("a.pdf","b.docx","c.mobi","d.zip")
        val items = PanelActions.select(input,false) { true }
        assertEquals(listOf(Mode.PDF_RASTER,Mode.REFLOW,Mode.COMIC,Mode.COMIC),items.map { it.mode })
        assertEquals(Mode.BILINGUAL_PDF,PanelActions.select(listOf("b.docx"),true) { false }.single().mode)
        val photos = listOf("b.jpg","a.png")
        assertEquals(photos, PanelActions.select(photos,false) { false }.single().paths)
    }

    @Test fun tabsFollowFileKinds() {
        val translatable = { path: String -> !path.endsWith(".zip") }
        assertEquals(listOf(Tab.RASTER,Tab.REFLOW,Tab.COMIC,Tab.BILINGUAL), ModeTabs.tabs(listOf("a.pdf"),translatable))
        assertEquals(listOf(Tab.REFLOW,Tab.COMIC,Tab.BILINGUAL), ModeTabs.tabs(listOf("a.epub"),translatable))
        assertEquals(listOf(Tab.REFLOW,Tab.COMIC,Tab.BILINGUAL), ModeTabs.tabs(listOf("a.mobi"),translatable))
        assertEquals(listOf(Tab.REFLOW,Tab.BILINGUAL), ModeTabs.tabs(listOf("a.txt"),translatable))
        assertEquals(listOf(Tab.IMAGES,Tab.COMIC), ModeTabs.tabs(listOf("b.jpg","a.png"),translatable))
        assertEquals(listOf(Tab.COMIC), ModeTabs.tabs(listOf("d.cbz")))
        assertEquals(listOf(Tab.REFLOW,Tab.COMIC), ModeTabs.tabs(listOf("fixed.epub")) { false })
        assertEquals(listOf(Tab.REFLOW,Tab.RASTER,Tab.COMIC,Tab.IMAGES,Tab.BILINGUAL), ModeTabs.tabs(emptyList()))
        assertEquals(Mode.BILINGUAL_TXT, ModeTabs.modeFor(Tab.BILINGUAL, bilingualTxt = true))
        assertEquals(Mode.BILINGUAL_PDF, ModeTabs.modeFor(Tab.BILINGUAL, bilingualTxt = false))
        assertEquals(Mode.PDF_RASTER, ModeTabs.modeFor(Tab.RASTER, bilingualTxt = false))
        for (mode in Mode.entries) assertEquals(mode, ModeTabs.modeFor(ModeTabs.tabOf(mode),
            bilingualTxt = mode == Mode.BILINGUAL_TXT))
    }

    @Test fun conversionChangesPreserveGeneralSettings() {
        val disabled = AppSettings()
        val on = disabled.copy(general = GeneralPrefs(enableCompanion=true))
        val newSettings = PanelActions.persistParameters(on, disabled.copy(convert=ConvertPrefs(fontSize=67)))
        assertEquals(on.general,newSettings.general)
        assertEquals(67,newSettings.convert.fontSize)
    }
}
