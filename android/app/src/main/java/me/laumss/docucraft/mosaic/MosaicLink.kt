package me.laumss.docucraft.mosaic

import android.content.Context
import android.os.Handler
import android.os.Looper
import me.laumss.docucraft.common.HostBroadcast
import me.laumss.docucraft.common.status
import java.io.File

/** Mosaic asks DocuCraft to print one PDF; the answer goes to Mosaic's status receiver. */
internal object MosaicLink {
    private const val STATUS = "me.laumss.docucraft.MOSAIC_STATUS"
    private val requests = HostBroadcast("me.laumss.mosaic.DOCUCRAFT_REQUEST")
    private val main = Handler(Looper.getMainLooper())
    data class PrintRequest(val id: String, val input: String, val title: String)
    var onPrint: ((PrintRequest) -> Unit)? = null

    fun ensureRegistered(context: Context) {
        val registered = requests.register(context) { app, intent ->
            when (intent.getStringExtra("cmd")) {
                "print" -> onPrint?.let { print ->
                    fun field(key: String) = intent.getStringExtra(key).orEmpty()
                    val r = PrintRequest(field("id"),field("input"),field("title"))
                    if (r.id.isEmpty() || r.input.isEmpty()) return@register
                    val problem = check(r.input)
                    if (problem != null) {
                        app.status(STATUS,"print_rejected") {
                            putExtra("id",r.id)
                            putExtra("message",problem)
                        }
                        return@register
                    }
                    app.status(STATUS,"print_accepted") {
                        putExtra("id",r.id)
                        putExtra("message","")
                    }
                    main.post { print(r) }
                }
            }
        }
        if (registered) context.applicationContext.status(STATUS,"registered")
    }

    fun notifyPrintClosing(context: Context, id: String) {
        context.applicationContext.status(STATUS, "print_closing") {
            putExtra("id", id)
        }
    }

    /** Null when the file is a readable PDF, otherwise the reason sent back. */
    private fun check(path: String): String? {
        val file = File(path)
        if (!file.isFile || !file.canRead()) return "file unreadable"
        if (!file.name.endsWith(".pdf",ignoreCase = true)) return "not a PDF"
        val head = ByteArray(5)
        val read = try {
            file.inputStream().use { it.read(head) }
        } catch (e: java.io.IOException) {
            return "file unreadable"
        }
        return if (read == 5 && String(head,Charsets.ISO_8859_1) == "%PDF-") null else "not a PDF"
    }
}
