package me.laumss.docucraft.ui.convert

import me.laumss.docucraft.host.STANDALONE
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.translate.Scope

internal class SourceNotices(
    private val current: () -> ConversionItem?,
    private val confirm: (String, String, String, (Boolean) -> Unit) -> Unit,
    private val enableOcr: (ConversionItem) -> Unit,
    private val switchComic: () -> Unit,
    private val changeFile: () -> Unit,
) {
    private var last: Pair<String, Tab>? = null

    fun reset() { last = null }

    // Index-only EPUB units have unknown text length (-1). Only a measured zero is evidence.
    fun outlined(item: ConversionItem, outline: PreviewOutline) {
        if (outline.pages || outline.units.any { it.chars != 0 }) return
        when (ModeTabs.tabOf(item.mode)) {
            Tab.REFLOW -> if (Mode.COMIC in Modes.choices(item.source.path))
                ask(item, "reflow_image_book", "switch_comic", switchComic)
            Tab.BILINGUAL -> ask(item, "bi_no_text", "bi_change_file", changeFile)
            else -> Unit
        }
    }

    fun rendered(item: ConversionItem, sheet: PreviewSheet) {
        if (STANDALONE || sheet.pages != 0 || item.ocr || Modes.ext(item.source.path) != "pdf") return
        val message = when (ModeTabs.tabOf(item.mode)) {
            Tab.REFLOW -> "reflow_pdf_ocr"
            Tab.BILINGUAL -> "bi_pdf_ocr"
            else -> return
        }
        ask(item, message, "preview_enable_ocr") { enableOcr(item) }
    }

    // An explicit export attempt gets a fresh explanation even after a preview warning.
    fun emptyTranslation(item: ConversionItem) {
        reset()
        if (Modes.ext(item.source.path) == "pdf" && !item.ocr) {
            ask(item, "bi_scope_ocr", "preview_enable_ocr") { enableOcr(item) }
        } else {
            val message = if (item.scope == Scope.Whole) "bi_no_text" else "bi_nothing_selected"
            ask(item, message, "bi_change_file", changeFile)
        }
    }

    private fun ask(item: ConversionItem, message: String, button: String, action: () -> Unit) {
        val key = item.source.path to ModeTabs.tabOf(item.mode)
        if (current() !== item || last == key) return
        last = key
        confirm(Strings.t(message), Strings.t("return_panel"), Strings.t(button)) { ok ->
            if (ok && current() === item) action()
        }
    }
}
