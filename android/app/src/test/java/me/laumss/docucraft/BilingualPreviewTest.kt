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

    /** Three chapters: a0; b1 b2 b3; c0. */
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

    @Test fun epubOutlineDoesNotExtractABook() {
        val preview = BilingualPreview(ctx, File(ctx.cacheDir, "index")) { _, dir, opts, _ ->
            assertTrue(opts.optBoolean("epubIndexOnly"))
            File(dir, "source.json").writeText("""{"indexOnly":true,"blocks":[],
                "sections":[{"title":"First","target":"a#start","level":1}]}""")
        }
        val item = ConversionItem(listOf(text("illustrated.epub").path), Mode.BILINGUAL_PDF)
        val index = preview.source(item, JSONObject(), null, ticket())
        assertEquals("First", preview.units(index).single().title)
    }

    @Test fun previewAndFormalReadShareCompletedFullExtraction() {
        val input = text("full.md")
        val item = ConversionItem(listOf(input.path), Mode.BILINGUAL_PDF)
        val preview = BilingualPreview(ctx, Dirs.cache(ctx, "preview/bilingual")) { _, dir, _, _ ->
            File(dir, "source.json").writeText(book.toString())
        }
        preview.source(item, JSONObject(), null, ticket())
        val formal = BilingualSource.load(ctx, input, JSONObject(), ticket()) { _, _, _, _, _ ->
            fail("full extraction already finished")
        }
        assertEquals(5, formal.blocks.length())
    }

    @Test fun smallCachedBooksReuseParsedBlocksButNotUiState() {
        val input = text("reuse.md")
        fun load() = BilingualSource.load(ctx, input, JSONObject(), ticket()) { _, dir, _, _, _ ->
            File(dir, "source.json").writeText(book.toString())
        }
        val first = load()
        first.chapters.toggle(0)
        val second = load()
        assertSame(first.blocks, second.blocks)
        assertTrue(second.chapters.expanded(0))
    }

    @Test fun smallEntriesAreNotEvictedByDocumentCount() {
        val root = File(ctx.cacheDir, "tiny")
        val inputs = List(7) { text("small-$it.txt") }
        var calls = 0
        for (file in inputs + inputs.first()) {
            BilingualSource.load(ctx, file, JSONObject(), ticket(), root = root) { _, dir, _, _, _ ->
                calls++
                File(dir, "source.json").writeText(book.toString())
            }
        }
        assertEquals(7, calls)
    }

    @Test fun diskLimitEvictsOlderLargeSourcesAndProtectsTheActiveOne() {
        val root = Dirs.cache(ctx, "preview/bilingual")
        fun load(name: String) = BilingualSource.load(ctx, text(name), JSONObject(), ticket(), root = root) { _, dir, _, _, _ ->
            File(dir, "source.json").writeText(book.toString())
            java.io.RandomAccessFile(File(dir, "picture"), "rw").use { it.setLength(64L * 1024 * 1024) }
        }
        val old = load("first.md")
        val active = load("second.md")
        assertTrue(active.dir.exists())
        assertFalse(old.dir.exists())
    }

    @Test fun chapterTargetsSurvivePrefaceAndCacheIsolation() {
        val input = text("target.epub")
        val item = ConversionItem(listOf(input.path), Mode.BILINGUAL_PDF)
        val calls = mutableListOf<String>()
        val index = """{"indexOnly":true,"blocks":[],"sections":[
            {"level":1,"title":"Same","target":"1:a#x"},{"level":2,"title":"Same","target":"2:a#y"}]}"""
        val root = Dirs.cache(ctx, "preview/bilingual")
        val preview = BilingualPreview(ctx, root) { _, dir, opts, _ ->
            val id = if (opts.optBoolean("epubIndexOnly")) "index" else opts.getString("epubPreviewChapter")
            calls += id
            File(dir, "source.json").writeText(if (id == "index") index else
                """{"singleChapter":true,"blocks":[{"kind":"paragraph","text":"$id"}]}""")
        }
        val tree = preview.source(item, JSONObject(), null, ticket()).chapters
        val scope = readTranslationScope(ctx, item, JSONObject(), false, ticket()).first
        assertEquals(tree.chapters, scope.chapters)
        val selected = scope.selection(setOf(1))
        val child = preview.source(item, JSONObject(), 1, ticket())
        assertEquals(setOf("2:a#y"), preview.texts(child, 1))
        preview.source(item, JSONObject(), 0, ticket())
        preview.source(item, JSONObject(), 1, ticket())
        assertEquals(listOf("index", "2:a#y", "1:a#x"), calls)
        val full = BilingualSource.load(ctx, input, JSONObject(), ticket()) { _, dir, _, _, _ ->
            val sections = book.getJSONArray("sections")
            sections.getJSONObject(1).put("target","1:a#x").put("lastBlock",4)
            sections.getJSONObject(2).put("target","2:a#y")
            File(dir,"source.json").writeText(book.toString())
        }
        assertFalse(full.singleChapter)
        assertEquals(listOf(4), full.select(selected))
        assertEquals(listOf(1,2,3,4), full.select(tree.selection(setOf(0,1))))
        assertThrows(NoTranslationText::class.java) {
            full.select(Scope.Sections(setOf(0), setOf("missing")))
        }
    }

    @Test fun noNavigationUsesOneSharedFullExtraction() {
        val input = text("fallback.epub")
        val item = ConversionItem(listOf(input.path), Mode.BILINGUAL_TXT)
        var calls = 0
        val preview = BilingualPreview(ctx, Dirs.cache(ctx,"preview/bilingual")) { _, dir, opts, _ ->
            calls++
            File(dir,"source.json").writeText(if (opts.optBoolean("epubIndexOnly"))
                """{"blocks":[],"indexOnly":true,"sections":[]}""" else book.toString())
        }
        assertEquals(3, preview.source(item, JSONObject(), null, ticket()).chapters.chapters.size)
        assertEquals(setOf("c0"), preview.texts(preview.source(item, JSONObject(), 2, ticket()),2))
        val formal = BilingualSource.load(ctx, input, JSONObject(), ticket()) { _, _, _, _, _ -> fail() }
        assertEquals(5, formal.blocks.length())
        assertEquals(2, calls)
    }

    @Test fun cancelledChapterCannotPublishPartialData() {
        val root = Dirs.cache(ctx, "preview/bilingual")
        val input = text("cancel.epub")
        val opts = JSONObject().put("epubPreviewChapter","1:doc#fragment")
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            BilingualSource.load(ctx, input, opts, ticket(), root = root) { _, dir, _, t, _ ->
                File(dir,"source.json").writeText(book.toString())
                t.stop()
            }
        }
        assertTrue(root.listFiles().orEmpty().none { it.name.startsWith("src-") })
    }

    @Test fun replacedRequestStopsWhileWalkingParsedBlocks() {
        val preview = BilingualPreview(ctx, File(ctx.cacheDir, "cancel-text"))
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            preview.units(source()) { true }
        }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            preview.texts(source(), 1) { true }
        }
    }
}
