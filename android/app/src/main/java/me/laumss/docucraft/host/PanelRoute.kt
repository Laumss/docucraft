package me.laumss.docucraft.host

enum class PanelHost { NOTE, DOCUMENT }

enum class PanelWorkflow { PRINTING, CONVERSION, PAGE_GRID, SETTINGS }

/** Resolve the user's entry before constructing either workflow's panel. */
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
        /** Settings button in the host's plugin manager. */
        const val SETTINGS_SECTION = 4
        const val DOCUMENT_PRINT_SECTION = 5

        /**
         * A cold surface may precede the button event, so a missing section
         * means conversion. Each printing section only exists in one host:
         * Note Print is registered for NOTE, Export is a DOCUMENT tab. A stale
         * section from the other host falls back to conversion instead of
         * mounting a print panel with no matching tab. Section 3 is the
         * reader's page grid (PageGridPanel); it checks the file type itself,
         * so a misdetected host still opens it.
         */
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
