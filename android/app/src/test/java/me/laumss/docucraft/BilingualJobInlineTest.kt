package me.laumss.docucraft

import me.laumss.docucraft.translate.*
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class BilingualJobInlineTest {
    @Test fun chapterRanges() {
        val sections = List(450) { i ->
            val level = if (i < 446) 1 else i - 445
            Chapter("c$i",level,i, if (i >= 446) 449 else i)
        }
        val tree = TranslateScopePages(sections)
        assertEquals(448, tree.visible().size)
        tree.toggle(447)
        tree.toggle(448)
        assertEquals(449, tree.page(44,10).last())
        assertEquals(listOf(449),tree.blocks(setOf(449),450))
        assertEquals((446..449).toList(),tree.blocks(setOf(446,448),450))
        assertEquals(listOf(445),tree.blocks(setOf(445),450))
    }

    @Test fun literalSymbolsAndFormula() {
        assertEquals("a * b, x, y（u）, `c`, a*b", BilingualText.plain("a \\* b, **x**, [*y*](u), \\`c\\`, `a*b`"))
        val book = JSONObject("""{"blocks":[{"kind":"image","formula":true,"formulaText":"a*b"},
            {"kind":"image"},{"kind":"image","formula":true},{"kind":"code","text":"**x**"}]}""")
        assertEquals("a*b\n\n[公式]\n\n**x**\n", BilingualText.format(book))
        assertEquals(BilingualText.format(BilingualText.sample()), BilingualText.preview())
        assertTrue(BilingualText.preview().contains(" | "))
        assertTrue(TranslatePrompt.systemPrompt("en").contains("**"))
    }

    @Test fun serialSections() {
        val book = JSONObject("""{"sections":[{"title":"A","level":1,"firstBlock":1,"lastBlock":3},
            {"title":"A.1","level":2,"firstBlock":2,"lastBlock":3},{"title":"B","level":1,"firstBlock":4,"lastBlock":5}],
            "blocks":[{"kind":"p","text":"front"},{"kind":"h","text":"A"},{"kind":"p","text":"a1"},
            {"kind":"table","rows":[["x","y"]]},{"kind":"code","text":"skip"},{"kind":"p","text":"b"}]}""")
        val source = BilingualSource(java.io.File("."),book)
        // Subsections stay in their top-level chapter; text before the first chapter is its own group.
        assertEquals(listOf(-1,0,0,0,1,1),(0..5).map(source::section))
        val texts = mutableListOf<String>()
        for (i in 0..5) source.texts(i) { texts.add(it) }
        assertEquals(listOf("front","A","a1","x","y","b"),texts)
        val fenced = TranslatePrompt.systemPrompt("zh",fenced = true)
        assertTrue(fenced.contains("```json"))
        assertFalse(fenced.contains("only a JSON object") || fenced.contains("no markdown code fences"))
        assertTrue(TranslatePrompt.systemPrompt("zh").contains("no markdown code fences"))
    }

    @Test fun truncatedReplyKeepsItsCompleteItems() {
        // A web chat cut the reply off inside item 3: items 1 and 2 count, 3 goes again.
        val cut = "```json\n{\"items\":[{\"id\":1,\"text\":\"一 \\\"引号\\\"\"},\n {\"id\": \"2\", \"text\": \"二}\"},{\"id\":3,\"text\":\"三"
        assertEquals(mapOf(1 to "一 \"引号\"",2 to "二}"),TranslatePrompt.parseReply(cut))
        assertNull(TranslatePrompt.parseReply("Sorry, I cannot help with that."))
    }
}
