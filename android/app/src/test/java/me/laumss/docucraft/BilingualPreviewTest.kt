package me.laumss.docucraft

import android.app.Application
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.ConversionSession
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.translate.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], manifest=Config.NONE, application=Application::class)
class BilingualPreviewTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    private val book = JSONObject().put("title","T").put("pages",0).put("chars",10)
        .put("sections", JSONArray()
            .put(JSONObject().put("title","A").put("level",1).put("firstBlock",0).put("lastBlock",0))
            .put(JSONObject().put("title","B").put("level",1).put("firstBlock",1).put("lastBlock",3))
            .put(JSONObject().put("title","C").put("level",1).put("firstBlock",4).put("lastBlock",4)))
        .put("blocks", JSONArray(listOf("a0","b1","b2","b3","c0").map {
            JSONObject().put("kind","paragraph").put("text", it)
        }))

    private fun source() = BilingualSource(File(ctx.cacheDir,"src"), JSONObject(book.toString()))
    private fun paragraphs(json: JSONObject): List<JSONObject> {
        val blocks = json.getJSONArray("blocks")
        return List(blocks.length()) { blocks.getJSONObject(it) }.filter { it.optString("kind") == "paragraph" }
    }

    private fun text(name: String) = File(ctx.cacheDir, name).apply { writeText("body") }
    private fun ticket() = ConversionSession.Ticket()

    @Test fun memoryHitsAndMissesCounted() {
        val preview = BilingualPreview(ctx, File(ctx.cacheDir,"preview"))
        val (json, untranslated) = preview.chapter(source(), 1, "en") { if (it == "b1") "B-one" else null }
        assertEquals(listOf("B-one","b2","b3"), paragraphs(json).map { it.getString("dst") })
        assertEquals(listOf("b1","b2","b3"), paragraphs(json).map { it.getString("src") })
        assertEquals(2, untranslated)
    }

    @Test fun chapterSelectsOnlyThatChapter() {
        val (json, _) = BilingualPreview(ctx, File(ctx.cacheDir,"preview")).chapter(source(), 1, "en") { null }
        val texts = json.getJSONArray("blocks").toString()
        assertFalse(texts.contains("a0"))
        assertFalse(texts.contains("c0"))
        assertTrue(texts.contains("b3"))
    }

    @Test fun unitsCountOwnText() {
        val units = BilingualPreview(ctx, File(ctx.cacheDir,"preview")).units(source())
        assertEquals(listOf("A","B","C"), units.map { it.title })
        assertEquals(listOf(2, 6, 2), units.map { it.chars })
    }

    @Test fun imageMetadataAndPageNumbersDoNotCountAsTranslatableText() {
        val input = text("comic.mobi")
        val images = JSONObject().put("blocks", JSONArray()
            .put(JSONObject().put("kind","image").put("text","cover"))
            .put(JSONObject().put("kind","paragraph").put("text","123")))
        val loaded = BilingualSource.load(ctx, input, JSONObject(), ticket()) { _, dir, _, _, _ ->
            File(dir,"source.json").writeText(images.toString())
        }
        val output = File(ctx.cacheDir, "comic.bilingual.txt")
        val job = BilingualJob(ctx, ticket(), "en", { _, _ -> }, { _, _, _ -> fail() })
        val result = runCatching { job.run(input, output, JSONObject(), Scope.Whole, true) }
        assertTrue(result.exceptionOrNull() is NoTranslationText)
        assertFalse(output.exists())
        assertEquals(0, BilingualPreview(ctx, ctx.cacheDir).units(loaded).single().chars)
    }

    @Test fun pdfPageSelectsSourcePage() {
        val pdf = JSONObject(book.toString())
        val blocks = pdf.getJSONArray("blocks")
        for (i in 0 until blocks.length()) blocks.getJSONObject(i).put("sourcePage", if (i < 2) 2 else 3)
        val (json, _) = BilingualPreview(ctx, File(ctx.cacheDir,"preview"))
            .chapter(BilingualSource(File(ctx.cacheDir,"src"), pdf), 3, "en", pages = true) { null }
        val texts = json.getJSONArray("blocks").toString()
        assertFalse(texts.contains("b1"))
        assertTrue(texts.contains("b2"))
        assertTrue(texts.contains("c0"))
    }

    @Test fun previewNeverWritesFormalCaches() {
        val formal = Dirs.cache(ctx,"translate-v2").apply { mkdirs() }
        File(formal,"memory-x.jsonl").writeText("{}\n")
        fun snapshot() = formal.walkTopDown().map { "${it.path}|${it.length()}|${it.lastModified()}" }.toList()
        val before = snapshot()
        val root = File(ctx.cacheDir,"preview-bilingual")
        val writes = mutableListOf<File>()
        val preview = BilingualPreview(ctx, root) { _, dir, _, _ ->
            writes += dir
            File(dir,"source.json").writeText(book.toString())
        }
        val item = ConversionItem(listOf(text("never.txt").path), Mode.BILINGUAL_PDF)
        val loaded = preview.source(item, JSONObject(), null, ticket())
        val memory = TranslationMemory(formal, "en", setOf("b1"))
        preview.chapter(loaded, 1, "en") { memory[it] }
        assertTrue(writes.single().path.startsWith(root.path))
        assertEquals(before, snapshot())
    }

    @Test fun formalExtractionIsReused() {
        val input = text("reused.txt")
        BilingualSource.load(ctx, input, JSONObject(), ticket(), null) { _, dir, _, _, _ ->
            File(dir,"source.json").writeText(book.toString())
        }
        val preview = BilingualPreview(ctx, File(ctx.cacheDir,"preview-reuse")) { _, _, _, _ ->
            fail("The formal extraction must be reused")
        }
        val loaded = preview.source(ConversionItem(listOf(input.path), Mode.BILINGUAL_TXT), JSONObject(), null, ticket())
        assertEquals(3, loaded.chapters.chapters.size)
    }

    @Test fun pdfPreviewExtractsOnlyItsPage() {
        val root = File(ctx.cacheDir,"preview-pdf")
        var options: JSONObject? = null
        val preview = BilingualPreview(ctx, root) { _, dir, o, _ ->
            options = o
            File(dir,"source.json").writeText(book.toString())
        }
        val pdf = File(ctx.cacheDir,"single.pdf").apply { writeText("%PDF") }
        preview.source(ConversionItem(listOf(pdf.path), Mode.BILINGUAL_PDF), JSONObject().put("pdfOcr",true), 4, ticket())
        assertEquals(4, options!!.getInt("pdfPreviewSourcePage"))
        assertTrue(options!!.getString("previewOcrCacheDir").endsWith("/preview/ocr"))
        assertTrue(options!!.getString("ocrCacheDir").endsWith("/ocr"))
    }
}
