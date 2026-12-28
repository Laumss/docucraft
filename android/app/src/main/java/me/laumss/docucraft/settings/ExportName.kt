package me.laumss.docucraft.settings

import me.laumss.docucraft.common.Dirs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportName(val label: String) {
    DATE_FIRST("settings_name_first"),
    ORIGINAL("settings_name_original"),
    DATE_LAST("settings_name_last"),
}

/** Use the first source for merged output. Never save beside temporary inputs. */
internal fun GeneralPrefs.outputFile(
    source: File, export: File, extension: String, suffix: String = "", temporary: Boolean = false,
): File {
    val directory = if (exportFolder || temporary) export else source.parentFile ?: export
    val stem = source.nameWithoutExtension.ifBlank { "document" }
    val date = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())
    val name = when (exportName) {
        ExportName.ORIGINAL -> stem
        ExportName.DATE_FIRST -> date + "_" + stem.replace(Regex("^(?:[0-9]{8}_)+"), "").ifBlank { "document" }
        ExportName.DATE_LAST -> stem.replace(Regex("(?:_[0-9]{8})+$"), "").ifBlank { "document" } + "_" + date
    }
    return Dirs.available(File(directory, "$name$suffix.$extension"))
}
