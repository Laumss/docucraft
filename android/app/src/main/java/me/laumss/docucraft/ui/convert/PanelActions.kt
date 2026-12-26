package me.laumss.docucraft.ui.convert

import me.laumss.docucraft.convert.*
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.ui.picker.PickerFormats

internal object PanelActions {
    data class Controls(val mode: Mode) {
        val textOnly get() = mode == Mode.BILINGUAL_TXT
        val typography get() = mode == Mode.REFLOW || mode == Mode.BILINGUAL_PDF
        val tone get() = mode == Mode.PDF_RASTER
        val image get() = mode == Mode.IMAGE_PDF
        val comic get() = mode == Mode.COMIC
    }
    fun controls(mode: Mode) = Controls(mode)

    fun persistParameters(current: AppSettings, draft: AppSettings): AppSettings {
        // Keep the columns snapshot without replacing the preset selected in ordinary reflow.
        val layout = if (draft.convert.preset == BILINGUAL_COLUMNS) {
            val previous = current.convert
            draft.convert.switchPreset(if (previous.isColumnStyle()) "publish" else previous.activePresetKey())
        } else draft.convert
        return current.copy(convert = layout, pdf = draft.pdf, comic = draft.comic, translate = draft.translate)
    }

    fun changes(mode: Mode, settings: AppSettings, a5: Boolean, item: ConversionItem?) = buildList {
        addAll(FineTune.changedKeys(mode, settings, a5))
        if (item?.ocr == true) add("pdf_ocr")
        if (item?.ignoreText == true) add("pdf_ignore_text")
    }

    /** Recognition belongs to this selection, not to persisted preferences. */
    fun resetExport(item: ConversionItem): ConversionItem {
        val mode = if (item.mode == Mode.BILINGUAL_TXT) Mode.BILINGUAL_PDF else item.mode
        if (mode == item.mode && !item.ocr && !item.ignoreText) return item
        return ConversionItem(item.paths, mode, item.scope)
    }


    /** Run identification before displaying the selection. Preview never reopens these files. */
    fun select(paths: List<String>, translation: Boolean,
               detect: (String) -> Boolean = { DocConverter.detectComic(it) }): List<ConversionItem> {
        val result = mutableListOf<ConversionItem>()
        val images = paths.filter { Modes.ext(it) in Modes.images }
        var documents = 0
        for (path in paths.distinct()) {
            if (Modes.ext(path) in Modes.images) {
                if (path == images.first() && !translation) result.add(ConversionItem(images,Mode.IMAGE_PDF))
                continue
            }
            val choices = Modes.choices(path,translation)
            if (choices.isEmpty() || documents >= PickerFormats.MAX_DOCUMENTS) continue
            documents++
            val mode = if (translation) choices.first() else Modes.defaults(path,detect)
            result.add(ConversionItem(listOf(path),mode))
        }
        return result
    }
}
