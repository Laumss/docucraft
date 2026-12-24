package me.laumss.docucraft.common

import java.util.Locale

internal data class Words(val zh: String, val en: String, val tw: String, val ja: String)

object Strings {
    private val words by lazy { sharedWords + printingWords + readerWords + panelWords }
    @Volatile
    private var localeOverride: String? = null

    val isZh: Boolean
        get() = locale().startsWith("zh")

    fun setLocale(loc: String) {
        localeOverride = loc.lowercase()
    }

    fun locale(): String {
        val lang = (localeOverride ?: Locale.getDefault().toLanguageTag()).lowercase()
        if (lang.startsWith("ja")) return "ja"
        if (lang.startsWith("zh")) {
            if (lang.contains("tw") || lang.contains("hant") || lang.contains("hk")) return "zh-TW"
            return "zh"
        }
        return "en"
    }

    fun t(key: String, vararg args: Any): String {
        val value = words[key] ?: return key
        val text = when (locale()) {
            "zh" -> value.zh
            "zh-TW" -> value.tw
            "ja" -> value.ja
            else -> value.en
        }.ifEmpty { value.en.ifEmpty { key } }
        return if (args.isEmpty()) text else singularize(String.format(text, *args))
    }

    private val SINGULAR = mapOf(
        "pages" to "page", "files" to "file", "items" to "item", "images" to "image",
        "chapters" to "chapter", "sections" to "section", "characters" to "character",
        "paragraphs" to "paragraph", "copies" to "copy", "retries" to "retry",
    )
    private val ONE_PLURAL = Regex("(?<![\\d.,])1 (" + SINGULAR.keys.joinToString("|") + ")\\b")

    private fun singularize(text: String): String =
        ONE_PLURAL.replace(text) { "1 " + SINGULAR.getValue(it.groupValues[1]) }
}
