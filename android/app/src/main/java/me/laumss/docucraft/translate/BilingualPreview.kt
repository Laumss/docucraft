package me.laumss.docucraft.translate

import android.content.Context
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.ConversionSession
import me.laumss.docucraft.convert.DocConverter
import me.laumss.docucraft.convert.PreviewUnit
import org.json.JSONObject
import java.io.File

/**
 * Bilingual preview data without a translator: the conversion's translation memory is only read, untranslated
 * paragraphs keep their source text, and nothing is written outside [previewRoot].
 */
internal class BilingualPreview(
    private val ctx: Context,
    private val previewRoot: File,
    private val extract: (File, File, JSONObject, ConversionSession.Ticket) -> Unit =
        { input, dir, options, ticket -> DocConverter.extract(input, dir, options, ticket) },
) {
    /** A null unit asks for the outline. EPUB chapters and individual PDF pages stay in preview storage. */
    fun source(item: ConversionItem, options: JSONObject, unit: Int?, ticket: ConversionSession.Ticket): BilingualSource {
        val scoped = JSONObject(options.toString())
            .put("ocrCacheDir", Dirs.cache(ctx, "ocr").absolutePath)
            .put("previewOcrCacheDir", Dirs.cache(ctx, "preview/ocr").absolutePath)
        fun load(opts: JSONObject) = BilingualSource.load(ctx, item.source, opts, ticket, null, previewRoot) {
            input, dir, o, t, _ -> extract(input, dir, o, t)
        }
        if (item.source.extension.equals("epub", true)) {
            val index = try {
                load(JSONObject(scoped.toString()).put("epubIndexOnly", true))
            } catch (e: IllegalStateException) {
                // Unsupported XHTML may still be readable by the full extraction's PDF fallback.
                Dirs.checkActive(ticket.cancelled)
                null
            }
            if (index != null && index.indexOnly && index.chapters.chapters.isNotEmpty()) {
                if (unit == null) return index
                val target = index.chapters.chapters[unit].target
                return load(scoped.put("epubPreviewChapter", target))
            }
        }
        BilingualSource.cached(ctx, item.source, options)?.let { return it }
        if (item.pdfSource && unit != null) scoped.put("pdfPreviewSourcePage", unit)
        return load(scoped)
    }

    /** One locator unit per chapter, or one for a book without chapters. */
    fun units(source: BilingualSource, cancelled: () -> Boolean = { false }): List<PreviewUnit> {
        val chapters = source.chapters.chapters
        if (source.indexOnly) return chapters.map { PreviewUnit(it.title, it.level, -1) }
        if (chapters.isEmpty()) return listOf(PreviewUnit("", 1, chars(source, blocks(source, 0, false), cancelled)))
        return chapters.mapIndexed { i, chapter ->
            Dirs.checkActive(cancelled)
            PreviewUnit(chapter.title, chapter.level, chars(source, blocks(source, i, false), cancelled))
        }
    }

    /** The texts [chapter] would translate, to look up in the translation memory. */
    fun texts(source: BilingualSource, unit: Int, pages: Boolean = false,
              cancelled: () -> Boolean = { false }): Set<String> = linkedSetOf<String>().apply {
        for (index in blocks(source, unit, pages)) {
            Dirs.checkActive(cancelled)
            source.texts(index) { add(it) }
        }
    }

    /**
     * One chapter (with [pages], one PDF source page) as bilingual JSON, and how many of its paragraphs are not
     * translated yet. Their translation is the source text.
     */
    fun chapter(source: BilingualSource, unit: Int, target: String, pages: Boolean = false,
                memory: (String) -> String?): Pair<JSONObject, Int> {
        var missing = 0
        val book = source.merge(blocks(source, unit, pages), target) { text ->
            memory(text) ?: text.also { if (it.isTranslatable()) missing++ }
        }
        return book to missing
    }

    /** A chapter's own blocks: up to where the next chapter, which may be its own subsection, starts. */
    private fun blocks(source: BilingualSource, unit: Int, pages: Boolean): List<Int> {
        if (pages) return source.select(Scope.Pages(setOf(unit)))
        val chapters = source.chapters.chapters
        val count = source.blocks.length()
        if (source.singleChapter || chapters.isEmpty()) return (0 until count).toList()
        val index = unit.coerceIn(0, chapters.size - 1)
        val chapter = chapters[index]
        val next = chapters.getOrNull(index + 1)?.firstBlock ?: Int.MAX_VALUE
        val first = chapter.firstBlock.coerceAtLeast(0)
        val own = first..minOf(chapter.lastBlock, next - 1, count - 1)
        return (if (own.isEmpty()) first..minOf(chapter.lastBlock, count - 1) else own).toList()
    }

    private fun chars(source: BilingualSource, indices: List<Int>, cancelled: () -> Boolean): Int {
        var total = 0
        for (index in indices) {
            Dirs.checkActive(cancelled)
            source.texts(index) { if (it.isTranslatable()) total += it.codePointCount(0, it.length) }
        }
        return total
    }
}

/** Reuse the preview's non-PDF data. A PDF page count doesn't need extraction or OCR. */
internal fun readTranslationScope(ctx: Context, item: ConversionItem, options: JSONObject, pages: Boolean,
                                  ticket: ConversionSession.Ticket): Pair<TranslateScopePages, Int> {
    if (pages) {
        val count = runCatching {
            android.os.ParcelFileDescriptor.open(item.source, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                android.graphics.pdf.PdfRenderer(fd).use { it.pageCount }
            }
        }.getOrNull()
        if (count != null && count > 0) return TranslateScopePages(emptyList()) to count
    }
    val source = if (item.pdfSource) BilingualSource.load(ctx, item.source, options, ticket)
        else BilingualPreview(ctx, Dirs.cache(ctx, "preview/bilingual")).source(item, options, null, ticket)
    return source.chapters to source.pages
}
