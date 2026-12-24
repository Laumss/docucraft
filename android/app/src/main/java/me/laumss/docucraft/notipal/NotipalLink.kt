package me.laumss.docucraft.notipal

import android.content.Context
import android.os.Handler
import android.os.Looper
import me.laumss.docucraft.common.HostBroadcast
import me.laumss.docucraft.common.status

internal object NotipalLink {
    private const val STATUS = "me.laumss.docucraft.NOTIPAL_STATUS"
    private val requests = HostBroadcast("me.laumss.notipal.DOCUCRAFT_REQUEST")
    private val main = Handler(Looper.getMainLooper())
    data class ExportRequest(val id: String, val input: String, val output: String, val closeView: Boolean)
    var onConvert: (() -> Unit)? = null
    var onExportAnnotated: ((ExportRequest) -> Unit)? = null
    var onCloseView: (() -> Unit)? = null

    fun ensureRegistered(context: Context) {
        val registered = requests.register(context) { app, intent ->
            when (intent.getStringExtra("cmd")) {
                "convert" -> onConvert?.let {
                    app.status(STATUS,"opening")
                    main.post(it)
                }
                "close_view" -> onCloseView?.let { main.post(it) }
                "export_annotated" -> onExportAnnotated?.let { export ->
                    fun field(key: String) = intent.getStringExtra(key).orEmpty()
                    val r = ExportRequest(field("id"),field("input"),field("output"),intent.getBooleanExtra("closeView",false))
                    if (r.id.isEmpty() || r.input.isEmpty() || r.output.isEmpty()) return@register
                    app.status(STATUS,"export_accepted") { putExtra("id",r.id) }
                    main.post { export(r) }
                }
            }
        }
        if (registered) context.applicationContext.status(STATUS,"registered")
    }

    fun exportDone(context: Context, id: String, ok: Boolean, message: String?) {
        context.applicationContext.status(STATUS,"export_done") {
            putExtra("id",id)
            putExtra("ok",ok)
            putExtra("message",message.orEmpty())
        }
    }
}
