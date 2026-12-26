package me.laumss.docucraft.companion

import android.content.Context
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.settings.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.*
import java.util.UUID

/** Companion v1. Called only on a plugin-owned worker. */
object CompanionClient {
    const val DEFAULT_PORT = 53421
    private const val BASE = "/api/v1"
    private const val KEY = "companion.peer"
    private const val DISCOVERY_MESSAGE = "HARDCOPY_DISCOVER_V1"
    private const val TAG = "Companion"
    data class Peer(val name: String, val host: String, val port: Int, val deviceId: String,
                    val token: String, val protocolVersion: Int, val capabilities: Set<String>)
    class Cancelled(message: String, val wholeBatch: Boolean) : IllegalStateException(message)

    private fun peer(json: JSONObject, address: String? = null, paired: Boolean = false): Peer {
        val host = address ?: json.getString("host")
        val port = json.optInt("port",DEFAULT_PORT)
        val id = json.getString("deviceId")
        val caps = json.optJSONArray("capabilities") ?: JSONArray()
        val token = json.optString("token")
        require(host.isNotBlank() && id.isNotBlank() && port in 1..65535)
        require(!paired || token.isNotBlank()) { Strings.t("pc_token_failed") }
        return Peer(json.optString("name","Hardcopy PC"), host, port, id, token,
            json.optInt("protocolVersion",1),List(caps.length()) { caps.optString(it) }.toSet())
    }

    fun getBoundPeer(ctx: Context) = AppSettings.store(ctx).getString(KEY,null)?.let {
        runCatching { peer(JSONObject(it),paired=true) }.getOrNull()
    }

    fun clearBinding(ctx: Context) = AppSettings.store(ctx).edit().remove(KEY).apply()

    fun discover(timeoutMs: Int = 1800): List<Peer> {
        val found = linkedMapOf<String,Peer>()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 250
            val payload = DISCOVERY_MESSAGE.toByteArray()
            val addresses = linkedSetOf(InetAddress.getByName("255.255.255.255"), InetAddress.getByName("192.168.255.255"))
            runCatching {
                NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                    .forEach { n -> n.interfaceAddresses.mapNotNullTo(addresses) { it.broadcast } }
            }.onFailure { AppLog.w(TAG,"Interface discovery unavailable",it) }
            fun probe() {
                for (address in addresses) runCatching {
                    socket.send(DatagramPacket(payload,payload.size,address,DEFAULT_PORT))
                }.onFailure { AppLog.d(TAG,"Discovery unavailable on $address",it) }
            }
            probe()
            val start = System.nanoTime()
            val buffer = ByteArray(8192)
            while ((System.nanoTime()-start)/1_000_000 < timeoutMs) {
                val packet = DatagramPacket(buffer,buffer.size)
                try {
                    socket.receive(packet)
                    val json = JSONObject(String(buffer,0,packet.length,Charsets.UTF_8))
                    if (json.optString("service") != "hardcopy-companion") continue
                    val pc = peer(json,packet.address.hostAddress)
                    found[pc.deviceId] = pc
                } catch (_: SocketTimeoutException) { probe() }
                catch (e: Exception) { AppLog.d(TAG,"Ignoring bad discovery reply",e) }
            }
        }
        return found.values.toList()
    }

    fun bindFirstAvailable(ctx: Context, status: (String) -> Unit = {}): Peer {
        status(Strings.t("searching_pc"))
        val pc = discover().firstOrNull() ?: error(Strings.t("start_pc_pair"))
        val store = AppSettings.store(ctx)
        val client = store.getString("companion.id",null) ?: UUID.randomUUID().toString().also {
            store.edit().putString("companion.id",it).apply()
        }
        status(Strings.t("pairing_with",pc.name))
        val json = request(pc,"/pair",JSONObject().put("name","Supernote Hardcopy")
            .put("deviceId",client).put("protocolVersion",1))
        val bound = peer(json,pc.host,true)
        store.edit().putString(KEY,json.put("host",pc.host).toString()).apply()
        status(Strings.t("bound",bound.name))
        return bound
    }

    private fun bound(ctx: Context) = getBoundPeer(ctx) ?: error(Strings.t("bind_pc_first"))

    fun sendPdf(context: Context, pdfPath: String, onProgress: (String,Int) -> Unit = { _,_ -> }): Peer {
        val pc = bound(context)
        submit(pc, File(pdfPath), null, "pdf", JSONObject(), emptyMap(), { false }, onProgress)
        return pc
    }

    // optLong silently truncates fractional responses on Android.
    private fun JSONObject.byteCount(key: String): Long {
        val value = opt(key)
        check(value is Int || value is Long) { Strings.t("pc_wrong_size") }
        return (value as Number).toLong().also { check(it > 0) { Strings.t("pc_wrong_size") } }
    }

    fun submit(pc: Peer, input: File, dest: File?, format: String, options: JSONObject,
               assets: Map<String,File>, cancelled: () -> Boolean, progress: (String,Int) -> Unit) {
        Dirs.checkActive(cancelled)
        require(input.isFile && input.length() > 0L)
        val create = JSONObject().put("type",if (dest == null) "receive" else "convert")
            .put("fileName",input.name).put("inputFormat",input.extension.lowercase())
            .put("outputFormat",format.lowercase()).put("options",options)
        val id = request(pc,"/jobs",create).getString("id")
        require(id.matches(Regex("[a-zA-Z0-9_-]+")))
        val path = "/jobs/$id"
        fun tick(stage: String): (Long, Long) -> Unit = { n, total ->
            Dirs.checkActive(cancelled)
            progress(stage,(n*100 / total.coerceAtLeast(1)).toInt().coerceIn(0,100))
        }
        try {
            val slots = setOf("font","fontSans","fontKai","fontFallback","background")
            val groups = assets.filterKeys { it in slots }.entries.groupBy { it.value.canonicalPath }
            for ((_,entries) in groups) {
                Dirs.checkActive(cancelled)
                val (slot,file) = entries.first()
                val headers = mutableMapOf("X-File-Name" to file.name)
                if (entries.size > 1) headers["X-Asset-Also"] = entries.drop(1).joinToString(",") { it.key }
                val size = file.length()
                val receipt = request(pc,"$path/assets/$slot",send=file,headers=headers,progress=tick("upload-$slot"))
                check(receipt.opt("ok") == true && receipt.opt("slot") == slot) { Strings.t("pc_wrong_asset") }
                check(receipt.byteCount("bytes") == size) { Strings.t("pc_wrong_size") }
            }
            Dirs.checkActive(cancelled)
            val inputLength = input.length()
            val accepted = request(pc,"$path/input",send=input,progress=tick("upload"))
            check(accepted.optString("id") == id) { Strings.t("pc_wrong_job") }
            check(accepted.byteCount("receivedBytes") == inputLength) { Strings.t("pc_wrong_size") }
            val start = System.nanoTime()
            while (true) {
                Dirs.checkActive(cancelled)
                val job = request(pc,path)
                check(job.optString("id") == id) { Strings.t("pc_wrong_job") }
                progress(job.optString("stage"),job.optInt("progress"))
                val message = job.optString("message")
                when (job.optString("status")) {
                    "completed" -> {
                        check(job.optBoolean("outputReady")) { Strings.t("pc_output_pending") }
                        val bytes = job.byteCount("outputBytes")
                        if (dest == null) {
                            check(bytes == inputLength) { Strings.t("pc_wrong_size") }
                            return
                        }
                        Dirs.publish(dest,cancelled) { staged ->
                            request(pc,"$path/output",receive=staged,progress=tick("download"))
                            check(staged.length() == bytes) { Strings.t("pc_wrong_size") }
                        }
                        return
                    }
                    "failed" -> {
                        if (job.optBoolean("cancelled")) throw Cancelled(message,message.startsWith("Batch cancelled"))
                        error(message.ifBlank { Strings.t("pc_job_failed") })
                    }
                }
                check(System.nanoTime()-start < 1_800_000_000_000L) { Strings.t("pc_job_slow") }
                Thread.sleep(500)
            }
        } catch (failure: Exception) {
            if (failure !is Cancelled) runCatching {
                request(pc,"$path/cancel",JSONObject().put("batch",cancelled() && options.has("batchId")))
            }.onFailure { AppLog.w(TAG,"Could not cancel remote job",it) }
            throw failure
        }
    }
    private fun readHttpHeaders(input: InputStream): Pair<Int, Map<String, String>> {
        val raw = ByteArrayOutputStream()
        var prev = 0
        while (true) {
            val next = input.read()
            if (next < 0) break
            raw.write(next)
            require(raw.size() <= 65536)
            if (prev == '\r'.code && next == '\n'.code && raw.size() >= 4) {
                val bytes = raw.toByteArray()
                val n = bytes.size
                if (bytes[n - 4] == '\r'.code.toByte() && bytes[n - 3] == '\n'.code.toByte() &&
                    bytes[n - 2] == '\r'.code.toByte() && bytes[n - 1] == '\n'.code.toByte()
                ) break
            }
            prev = next
        }
        val lines = raw.toString("ISO-8859-1").split("\r\n")
        val status = lines.firstOrNull()
            ?.split(' ')
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: 0
        val headers = linkedMapOf<String, String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        return status to headers
    }

    internal fun transfer(source: InputStream, dest: OutputStream, size: Long, progress: (Long,Long) -> Unit) {
        val bytes = ByteArray(128 * 1024)
        var done = 0L
        while (done < size) {
            val n = source.read(bytes,0,minOf(bytes.size.toLong(),size-done).toInt())
            if (n < 0) throw EOFException("Incomplete Companion transfer")
            dest.write(bytes,0,n)
            done += n
            progress(done,size)
        }
    }

    private fun request(pc: Peer, path: String, json: JSONObject? = null, send: File? = null, receive: File? = null,
                        headers: Map<String,String> = emptyMap(), progress: (Long,Long) -> Unit = { _,_ -> }): JSONObject {
        val body = json?.toString()?.toByteArray()
        val length = send?.length() ?: body?.size?.toLong() ?: 0L
        val method = if (body != null || send != null) "POST" else "GET"
        val head = buildString {
            fun header(name: String, value: String) {
                require('\r' !in value && '\n' !in value)
                append("$name: $value\r\n")
            }
            append("$method $BASE$path HTTP/1.1\r\n")
            header("Host","${pc.host}:${pc.port}")
            header("Connection","close")
            if (path != "/pair") header("Authorization","Bearer ${pc.token}")
            if (body != null) header("Content-Type","application/json; charset=utf-8")
            if (send != null) header("Content-Type","application/octet-stream")
            headers.forEach { (name,value) -> header(name,value) }
            header("Content-Length",length.toString())
            append("\r\n")
        }
        Socket().use { socket ->
            socket.connect(InetSocketAddress(pc.host,pc.port),5000)
            socket.soTimeout = if (send == null) 60_000 else 180_000
            val stream = socket.getOutputStream()
            stream.write(head.toByteArray(Charsets.US_ASCII))
            if (send != null) send.inputStream().use { transfer(it,stream,length,progress) }
            if (body != null) stream.write(body)
            stream.flush()
            val input = socket.getInputStream().buffered()
            val (status,fields) = readHttpHeaders(input)
            val size = fields["content-length"]?.toLongOrNull() ?: error("Missing Content-Length")
            require(size >= 0)
            if (receive != null && status in 200..299) {
                receive.outputStream().use { transfer(input,it,size,progress) }
                return JSONObject()
            }
            require(size <= 8L*1024*1024)
            val bytes = ByteArrayOutputStream()
            transfer(input,bytes,size) { _,_ -> }
            val text = bytes.toString("UTF-8")
            if (status == 401) error(Strings.t("pc_rebind"))
            val data = if (text.isBlank()) JSONObject() else JSONObject(text)
            val message = data.optString("message","HTTP $status")
            if (status == 409 && (data.optString("code") in setOf("cancelled","batch_cancelled") ||
                    message.startsWith("Cancelled") || message.startsWith("Batch cancelled"))) {
                throw Cancelled(message,data.optString("code") == "batch_cancelled" || message.startsWith("Batch cancelled"))
            }
            check(status in 200..299) { message }
            return data
        }
    }
}
