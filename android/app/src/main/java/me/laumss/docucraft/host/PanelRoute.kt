package me.laumss.docucraft.host

enum class PanelHost { NOTE, DOCUMENT }

enum class PanelWorkflow { PRINTING, CONVERSION, PAGE_GRID, SETTINGS }

data class PanelRoute(val section: Int, val workflow: PanelWorkflow) {
    fun <T> createPanel(
        printing: () -> T,
        conversion: () -> T,
        pageGrid: () -> T,
        settings: () -> T,
    ): T = when (workflow) {
        PanelWorkflow.PRINTING -> printing()
        PanelWorkflow.CONVERSION -> conversion()
        PanelWorkflow.PAGE_GRID -> pageGrid()
        PanelWorkflow.SETTINGS -> settings()
    }

    companion object {
        const val PAGE_GRID_SECTION = 3
        const val SETTINGS_SECTION = 4
        const val DOCUMENT_PRINT_SECTION = 5

        fun resolve(section: Int?, host: PanelHost): PanelRoute {
            val requested = section ?: 1
            return when {
                requested == 0 && host == PanelHost.NOTE ->
                    PanelRoute(0, PanelWorkflow.PRINTING)
                (requested == 2 || requested == DOCUMENT_PRINT_SECTION) && host == PanelHost.DOCUMENT ->
                    PanelRoute(requested, PanelWorkflow.PRINTING)
                requested == PAGE_GRID_SECTION -> PanelRoute(PAGE_GRID_SECTION, PanelWorkflow.PAGE_GRID)
                requested == SETTINGS_SECTION -> PanelRoute(SETTINGS_SECTION, PanelWorkflow.SETTINGS)
                else -> PanelRoute(1, PanelWorkflow.CONVERSION)
            }
        }
    }
}
