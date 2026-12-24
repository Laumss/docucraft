package me.laumss.docucraft

import me.laumss.docucraft.translate.*
import me.laumss.docucraft.companion.CompanionClient
import me.laumss.docucraft.convert.*
import java.io.*
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntegrationContractsTest {
    @Test fun shortDownloadCannotPublish() {
        assertThrows(EOFException::class.java) {
            CompanionClient.transfer("1234".byteInputStream(),ByteArrayOutputStream(),5) { _,_ -> }
        }
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            CompanionClient.transfer(ByteArray(200000).inputStream(),ByteArrayOutputStream(),200000) { _,_ ->
                throw java.util.concurrent.CancellationException()
            }
        }
    }
    @Test fun completedTranslationsSurviveTornTail() {
        val root = Files.createTempDirectory("translations").toFile()
        try {
            TranslationMemory(root,"zh",setOf("a","b")).store(mapOf("a" to "甲","b" to "旧"))
            root.listFiles()!!.single().appendText("{\"key\":")
            val next = TranslationMemory(root,"zh",setOf("a"))
            assertNull(next["b"])
            assertEquals("甲",next["a"])
            val other = TranslationMemory(root,"zh",setOf("b"))
            assertEquals("旧",other["b"])
            assertNull(other["a"])
            other.store(mapOf("b" to "乙"))
            assertEquals("乙",TranslationMemory(root,"zh",setOf("b"))["b"])
            assertNull(TranslationMemory(root,"ja",setOf("b"))["b"])
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                TranslationMemory(root,"zh",setOf("a")) { true }
            }
            assertEquals("甲",TranslationMemory(root,"zh",setOf("a"))["a"])
        } finally { root.deleteRecursively() }
    }
    @Test fun mergeAndTxtShareSyntax() {
        val book = BilingualText.sample()
        val src = JSONObject("""{"blocks":[{"kind":"paragraph","text":"**Sun**"},
            {"kind":"image","formula":true,"inlineWithPrevious":true,"inlineWithNext":true,"formulaText":"a*b"},
            {"kind":"paragraph","text":"[Moon](u)"},{"kind":"table","rows":[["*t*"]]}]}""")
        val source = BilingualSource(File("."),src)
        val selected = source.merge(source.select(Scope.Whole),"zh") { it.replace("Sun","日").replace("Moon","月").replace("t","表") }
        assertEquals("Suna*bMoon（u）\n日a*b月（u）\n\nt\n\n表\n",BilingualText.format(selected))
        assertEquals(BilingualText.preview(), BilingualText.format(book))
        assertEquals("\$\$x*y\$\$", BilingualText.plain("\$\$x*y\$\$"))
        assertEquals("x（a(b)）",BilingualText.plain("[x](a\\(b\\))"))
        assertEquals("**Sun**",selected.getJSONArray("blocks").getJSONObject(0).getString("src"))
    }
    @Test fun closeHandshake() {
        val r = ResultDelivery()
        r.beginClose()
        r.closeFinished(true)
        assertEquals(ResultDelivery.Action.WAIT, r.next(true,false,true))
        r.hostClosed()
        assertEquals(ResultDelivery.Action.REVEAL, r.next(true,false,false))
        assertEquals(ResultDelivery.Action.WAIT, r.next(true,false,false))
        assertEquals(ResultDelivery.Action.PRESENT, r.next(true,false,true))
    }

    @Test fun cancellationIsScopedToOneTranslationAndLeavesPingAndOtherTimersLive() {
        val stopped = mutableListOf<String>()
        val received = mutableListOf<String>()
        val timers = mutableMapOf<Runnable,String>()
        val pending = TranslationRequests { timer -> stopped += timers.getValue(timer) }
        fun submit(id: String, owner: String?) {
            val timer = Runnable { fail("Unexpected timeout for $id") }
            timers[timer] = id
            pending.add(id,owner,timer) { received += it.id }
        }
        submit("first", "job-a")
        submit("ping", null)
        submit("second", "job-b")
        submit("third", "job-a")
        val cancelled = mutableListOf<String>()
        pending.cancel("job-a") { cancelled += it }
        assertEquals(listOf("first", "third"),cancelled)
        assertEquals(cancelled,stopped)
        listOf("first","second","second","ping","third").forEach { id ->
            pending.take(id)?.invoke(NotipalTranslate.Result(id,true))
        }
        assertEquals(listOf("second","ping"),received)
        assertEquals(4,stopped.size)
    }
}
