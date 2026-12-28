package me.laumss.docucraft.ui.convert

import me.laumss.docucraft.host.STANDALONE
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.convert.Modes

/** Show conversion modes in a single row of tabs, grouping bilingual options together. */
internal enum class Tab(val label: String) {
    RASTER("tab_raster"), REFLOW("tab_reflow"), COMIC("tab_comic"), IMAGES("tab_images"), BILINGUAL("tab_bilingual")
}

internal object ModeTabs {
    private val all = listOf(Tab.REFLOW, Tab.RASTER, Tab.COMIC, Tab.IMAGES) + if (STANDALONE) emptyList() else listOf(Tab.BILINGUAL)

    /** The tabs a selection of [paths] offers, in order; every tab before a file is chosen. */
    fun tabs(paths: List<String>, translatable: (String) -> Boolean = { Modes.choices(it, true).isNotEmpty() }): List<Tab> {
        val path = paths.firstOrNull() ?: return all
        val tabs = Modes.choices(path).map(::tabOf)
        val bilingual = !STANDALONE && paths.size == 1 && Modes.ext(path) !in Modes.images && translatable(path)
        return if (bilingual) tabs + Tab.BILINGUAL else tabs
    }

    fun tabOf(mode: Mode) = when (mode) {
        Mode.PDF_RASTER -> Tab.RASTER
        Mode.REFLOW -> Tab.REFLOW
        Mode.COMIC -> Tab.COMIC
        Mode.IMAGE_PDF -> Tab.IMAGES
        Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT -> Tab.BILINGUAL
    }

    fun modeFor(tab: Tab, bilingualTxt: Boolean) = when (tab) {
        Tab.RASTER -> Mode.PDF_RASTER
        Tab.REFLOW -> Mode.REFLOW
        Tab.COMIC -> Mode.COMIC
        Tab.IMAGES -> Mode.IMAGE_PDF
        Tab.BILINGUAL -> if (bilingualTxt) Mode.BILINGUAL_TXT else Mode.BILINGUAL_PDF
    }
}
