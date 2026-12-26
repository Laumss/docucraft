package me.laumss.docucraft.translate

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.HostBroadcast
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Main-thread registry. A response, timeout or cancellation can claim each ID once. */
internal class TranslationRequests(private val stopTimer: (Runnable) -> Unit) {
    private data class Pending(
        val owner: String?,
        val timer: Runnable,
        val done: (NotipalTranslate.Result) -> Unit,
    )
    private val requests = mutableMapOf<String, Pending>()

    fun add(id: String, owner: String?, timer: Runnable, done: (NotipalTranslate.Result) -> Unit) {
        check(id !in requests)
        requests[id] = Pending(owner, timer, done)
    }

    fun take(id: String): ((NotipalTranslate.Result) -> Unit)? {
        val request = requests.remove(id) ?: return null
        stopTimer(request.timer)
        return request.done
    }

    fun cancel(owner: String, send: (String) -> Unit) {
        val ids = requests.filterValues { it.owner == owner }.keys
        for (id in ids) if (take(id) != null) send(id)
    }
}

internal object NotipalTranslate {
    private const val REQUEST = "me.laumss.notipal.TRANSLATE_REQUEST"
    private const val CANCEL = "me.laumss.notipal.TRANSLATE_CANCEL"
    private const val CALLER = "docucraft"
    const val WATCHDOG_MESSAGE = "no result from Notipal"
    const val BATCH_TIMEOUT_MS = 240_000L
    /** One chapter on a web AI through Anastrym: Notipal waits up to 65 minutes, so DocuCraft waits as long. */
    const val SERIAL_BATCH_TIMEOUT_MS = 65L * 60 * 1000
    private val receiver = HostBroadcast("me.laumss.notipal.TRANSLATE_RESULT")
    private val main = Handler(Looper.getMainLooper())
    private val sequence = AtomicLong()

    data class Result(val id: String, val ok: Boolean, val file: String = "", val error: String = "",
                      val message: String = "", val ms: Long = 0, val phone: Boolean = false, val model: String = "",
                      /** Ping: the translator handles one request at a time (Anastrym), so send one chapter per batch. */
                      val serial: Boolean = false,
                      /** Ping with [serial]: the most characters to send at once, 0 when unknown. */
                      val maxChars: Int = 0)
    private val pending = TranslationRequests { main.removeCallbacks(it) }

    fun newId(prefix: String) = "$prefix-${System.currentTimeMillis()}-${sequence.incrementAndGet()}"

    fun ensureRegistered(context: Context) = receiver.register(context) { _, intent ->
        fun field(key: String) = intent.getStringExtra(key).orEmpty()
        if (field("caller") != CALLER) return@register
        val id = field("id")
        val call = pending.take(id) ?: return@register
        @Suppress("DEPRECATION")
        val elapsed = (intent.extras?.get("ms") as? Number)?.toLong() ?: 0L
        call(Result(id,intent.getBooleanExtra("ok",false),field("file"),field("error"),field("message"),
            elapsed,intent.getBooleanExtra("phone",false),field("model"),
            intent.getBooleanExtra("serial",false),intent.getIntExtra("maxChars",0)))
    }

    fun ping(context: Context, done: (Result) -> Unit) = request(context,null,newId("ping"),10_000L,done) {
        putExtra("kind","ping")
    }

    fun translateBatch(context: Context, owner: String, id: String, file: File, system: String, target: String,
                       timeout: Long = BATCH_TIMEOUT_MS, done: (Result) -> Unit) =
        request(context,owner,id,timeout,done) {
            putExtra("kind","batch")
            putExtra("file",file.absolutePath)
            putExtra("system",system)
            putExtra("target",target)
        }

    private fun request(context: Context, owner: String?, id: String, timeout: Long, done: (Result) -> Unit, body: Intent.() -> Unit) {
        val app = context.applicationContext
        main.post {
            val timer = Runnable {
                val call = pending.take(id) ?: return@Runnable
                cancelMessage(app,id)
                call(Result(id,false,error="timeout",message=WATCHDOG_MESSAGE,ms=timeout))
            }
            try {
                check(ensureRegistered(app))
                pending.add(id,owner,timer,done)
                main.postDelayed(timer,timeout)
                app.sendBroadcast(Intent(REQUEST).setPackage(app.packageName).putExtra("caller",CALLER)
                    .putExtra("id",id).apply(body))
            } catch (e: Exception) {
                pending.take(id)
                done(Result(id,false,error="failed",message=e.message.orEmpty()))
            }
        }
    }

    private fun cancelMessage(context: Context, id: String) {
        runCatching {
            context.sendBroadcast(Intent(CANCEL).setPackage(context.packageName).putExtra("caller",CALLER)
                .putExtra("id",id))
        }.onFailure { AppLog.w("Notipal","Cancel failed",it) }
    }

    fun cancelJob(context: Context, owner: String) {
        val app = context.applicationContext
        main.post { pending.cancel(owner) { id -> cancelMessage(app, id) } }
    }
}
