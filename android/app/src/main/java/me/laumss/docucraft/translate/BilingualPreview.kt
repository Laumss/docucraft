package me.laumss.docucraft.translate

import android.content.Context
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.ConversionSession
import me.laumss.docucraft.convert.DocConverter
import me.laumss.docucraft.convert.PreviewUnit
import org.json.JSONObject
import java.io.File

internal class BilingualPreview(
    private val ctx: Context,
    private val previewRoot: File,
    private val extract: (File, File, JSONObject, ConversionSession.Ticket) -> Unit =
        { input, dir, options, ticket -> DocConverter.extract(input, dir, options, ticket) },
) {
    fun source(item: ConversionItem, options: JSONObject, page: Int?, ticket: ConversionSession.Ticket): BilingualSource {
        BilingualSource.cached(ctx, item.source, options)?.let { return it }
        val scoped = JSONObject(options.toString())
            .put("ocrCacheDir", Dirs.cache(ctx, "ocr").absolutePath)
            .put("previewOcrCacheDir", Dirs.cache(ctx, "preview/ocr").absolutePath)
        if (page != null) scoped.put("pdfPreviewSourcePage", page)
        return BilingualSource.load(ctx, item.source, scoped, ticket, null, previewRoot) { input, dir, o, t, _ ->
            extract(input, dir, o, t)
        }
    }

    fun units(source: BilingualSource): List<PreviewUnit> {
        val chapters = source.chapters.chapters
        if (chapters.isEmpty()) return listOf(PreviewUnit("", 1, chars(source, blocks(source, 0, false))))
        return chapters.mapIndexed { i, chapter -> PreviewUnit(chapter.title, chapter.level, chars(source, blocks(source, i, false))) }
    }

    fun texts(source: BilingualSource, unit: Int, pages: Boolean = false): Set<String> =
        linkedSetOf<String>().apply { for (index in blocks(source, unit, pages)) source.texts(index) { add(it) } }

    fun chapter(source: BilingualSource, unit: Int, target: String, pages: Boolean = false,
                memory: (String) -> String?): Pair<JSONObject, Int> {
        var missing = 0
        val book = source.merge(blocks(source, unit, pages), target) { text ->
            memory(text) ?: text.also { if (it.isTranslatable()) missing++ }
        }
        return book to missing
    }

    private fun blocks(source: BilingualSource, unit: Int, pages: Boolean): List<Int> {
        if (pages) return source.select(Scope.Pages(setOf(unit)))
        val chapters = source.chapters.chapters
        val count = source.blocks.length()
        if (chapters.isEmpty()) return (0 until count).toList()
        val index = unit.coerceIn(0, chapters.size - 1)
        val chapter = chapters[index]
        val next = chapters.getOrNull(index + 1)?.firstBlock ?: Int.MAX_VALUE
        val first = chapter.firstBlock.coerceAtLeast(0)
        val own = first..minOf(chapter.lastBlock, next - 1, count - 1)
        return (if (own.isEmpty()) first..minOf(chapter.lastBlock, count - 1) else own).toList()
    }

    private fun chars(source: BilingualSource, indices: List<Int>): Int {
        var total = 0
        for (index in indices) source.texts(index) {
            if (it.isTranslatable()) total += it.codePointCount(0, it.length)
        }
        return total
    }
}
