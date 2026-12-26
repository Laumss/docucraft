package me.laumss.docucraft

import android.app.Application
import android.content.Intent
import android.os.Looper
import me.laumss.docucraft.notipal.NotipalLink
import me.laumss.docucraft.translate.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], manifest=Config.NONE, application=Application::class)
class TranslationGatewayTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private fun broadcast(action: String) = Intent("me.laumss.$action").setPackage(app.packageName)
    private fun send(intent: Intent) {
        app.sendBroadcast(intent)
        main.idle()
    }
    private fun messages(action: String) = shadowOf(app).broadcastIntents.filter {
        it.action == "me.laumss.$action" && it.`package` == app.packageName
    }

    @Test fun hostRoutesRequestsOnceAndKeepsOwnersIsolated() {
        val actions = mutableListOf<String>()
        val path = File(app.filesDir,"章节.md").absolutePath
        try {
            NotipalLink.onConvert = { actions.add("open") }
            NotipalLink.onExportAnnotated = {
                assertTrue(it.closeView)
                NotipalLink.exportDone(app,it.id,true,null)
            }
            NotipalLink.onCloseView = { actions.add("close") }
            repeat(2) { NotipalLink.ensureRegistered(app) }
            fun command(peer: String, command: String) =
                broadcast("$peer.DOCUCRAFT_REQUEST").putExtra("cmd",command)
            // Lexi no longer hands documents over: its old broadcasts find no receiver.
            send(command("lexi","ping"))
            send(command("lexi","translate").putExtra("input",path))
            send(command("notipal","convert"))
            send(command("notipal","export_annotated").putExtra("id","incomplete"))
            send(command("notipal","export_annotated").putExtra("id","export")
                .putExtra("input","sample.pdf").putExtra("output","result.pdf").putExtra("closeView",true))
            send(command("notipal","close_view"))
            assertEquals(listOf("open","close"),actions)
            assertTrue(messages("docucraft.LEXI_STATUS").isEmpty())
            val events = messages("docucraft.NOTIPAL_STATUS")
            assertEquals(listOf("registered","registered","opening","export_accepted","export_done"),
                events.map { it.getStringExtra("reason") })
            assertTrue(events.last().getBooleanExtra("ok",false))
            assertEquals("export",events.last().getStringExtra("id"))

            val received = mutableListOf<NotipalTranslate.Result>()
            val f = File(app.cacheDir,"batch.json")
            f.writeText(TranslatePrompt.batchJson("zh",listOf(1 to "River",2 to "Sky")))
            fun submit(owner: String) = NotipalTranslate.newId("batch").also { id ->
                NotipalTranslate.translateBatch(app,owner,id,f,TranslatePrompt.systemPrompt("zh"),"zh") { received.add(it) }
            }
            val a = submit("first")
            val b = submit("second")
            NotipalTranslate.ping(app) { received.add(it) }
            NotipalTranslate.cancelJob(app,"first")
            main.idle()
            val requests = messages("notipal.TRANSLATE_REQUEST")
            assertEquals(listOf("batch","batch","ping"),requests.map { it.getStringExtra("kind") })
            assertEquals(f.absolutePath,requests.first().getStringExtra("file"))
            val ping = requests.last().getStringExtra("id")
            fun result(id: String, caller: String) = broadcast("notipal.TRANSLATE_RESULT")
                .putExtra("caller",caller).putExtra("id",id).putExtra("ok",true).putExtra("ms",17)
            send(result(a,"docucraft"))
            send(result(b,"other"))
            assertTrue(received.isEmpty())
            repeat(2) { send(result(b,"docucraft")) }
            main.idleFor(Duration.ofSeconds(11))
            assertEquals(listOf(b,ping),received.map { it.id })
            assertEquals(17L,received.first().ms)
            assertEquals("timeout",received.last().error)
            assertEquals(listOf(a,ping),messages("notipal.TRANSLATE_CANCEL").map { it.getStringExtra("id") })
        } finally {
            NotipalLink.onConvert = null
            NotipalLink.onExportAnnotated = null
            NotipalLink.onCloseView = null
        }
    }

    @Test fun conflictingOrMalformedRepliesNeverBecomeConfirmedTranslations() {
        val entries = JSONArray()
        fun add(id: Any, text: Any) { entries.put(JSONObject().put("id",id).put("text",text)) }
        add(1,"left")
        add("1","right")
        add(2.5,"fractional id")
        add(4294967299L,"overflow")
        add(4,JSONObject())
        add("5","有效")
        add(6,"相同")
        add("6","相同")
        assertEquals(mapOf(5 to "有效",6 to "相同"),TranslatePrompt.parseReply(entries.toString()))
    }
}
