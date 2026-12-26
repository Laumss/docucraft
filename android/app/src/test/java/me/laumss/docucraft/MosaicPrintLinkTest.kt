package me.laumss.docucraft

import android.app.Application
import android.content.Intent
import android.os.Looper
import me.laumss.docucraft.mosaic.MosaicLink
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], manifest=Config.NONE, application=Application::class)
class MosaicPrintLinkTest {
    private val app = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private fun req() = Intent("me.laumss.mosaic.DOCUCRAFT_REQUEST").setPackage(app.packageName).putExtra("cmd","print")
    private fun send(intent: Intent) {
        app.sendBroadcast(intent)
        main.idle()
    }
    private fun messages(action: String) = shadowOf(app).broadcastIntents.filter {
        it.action == action && it.`package` == app.packageName
    }
    private fun replies() = messages("me.laumss.docucraft.MOSAIC_STATUS")
    private fun reasons() = replies().map { it.getStringExtra("reason") }

    @Test fun printRequestsAreValidatedAndAnswered() {
        val got = mutableListOf<MosaicLink.PrintRequest>()
        val pdf = File(app.filesDir,"board.pdf").apply { writeBytes("%PDF-1.4\n".toByteArray()) }
        val txt = File(app.filesDir,"x.txt").apply { writeText("x") }
        try {
            MosaicLink.onPrint = { got.add(it) }
            repeat(2) { MosaicLink.ensureRegistered(app) }
            send(req().putExtra("id","").putExtra("input",pdf.path))                       // invalid, no reply
            send(req().putExtra("id","a").putExtra("input",pdf.path).putExtra("title","Board"))
            send(req().putExtra("id","b").putExtra("input",txt.path))                      // not a PDF
            send(req().putExtra("id","c").putExtra("input",File(app.filesDir,"gone.pdf").path))
            assertEquals(listOf("registered","registered","print_accepted","print_rejected","print_rejected"),reasons())
            assertEquals(listOf("a","b","c"),replies().drop(2).map { it.getStringExtra("id") })
            assertEquals(listOf("not a PDF","file unreadable"),replies().drop(3).map { it.getStringExtra("message") })
            assertEquals(listOf(MosaicLink.PrintRequest("a",pdf.path,"Board")),got)
            MosaicLink.onPrint = null
            send(req().putExtra("id","d").putExtra("input",pdf.path))                      // no handler, no reply
            assertEquals(5,replies().size)
            assertTrue(messages("me.laumss.docucraft.NOTIPAL_STATUS").isEmpty())           // never leaks into Notipal's channel
        } finally {
            MosaicLink.onPrint = null
        }
    }
}
