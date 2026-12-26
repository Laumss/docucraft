package me.laumss.docucraft.print

import android.annotation.SuppressLint
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.print.IppPrintClient.PrintDocFormat
import me.laumss.docucraft.print.IppPrintClient.PrinterCaps
import me.laumss.docucraft.print.IppPrintClient.PrinterConfig

private const val TAG = "IppPrintClient"

// Probe common IPP paths when mDNS is unavailable.
private val CANDIDATE_PATHS = listOf(
    "/ipp/print",
    "/ipp/port1",
    "/ipp",
    "/",
)

// Local IPPS printers often use self-signed certificates.
private val lanSslContext: SSLContext by lazy {
    val trustAll = arrayOf<TrustManager>(
        @SuppressLint("CustomX509TrustManager")
        object : X509TrustManager {
            @SuppressLint("TrustAllX509TrustManager")
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            @SuppressLint("TrustAllX509TrustManager")
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        },
    )
    SSLContext.getInstance("TLS").apply {
        init(null, trustAll, SecureRandom())
    }
}

internal fun openSocket(config: PrinterConfig, connectTimeoutMs: Int, readTimeoutMs: Int): Socket {
    val raw = Socket()
    try {
        raw.connect(InetSocketAddress(config.host, config.port), connectTimeoutMs)
        raw.soTimeout = readTimeoutMs
        if (!config.tls) return raw
        val ssl = lanSslContext.socketFactory.createSocket(raw, config.host, config.port, true) as SSLSocket
        ssl.soTimeout = readTimeoutMs
        ssl.startHandshake()
        return ssl
    } catch (t: Throwable) {
        runCatching { raw.close() }
        throw t
    }
}
// ── Endpoint probing & small IPP requests ──────────────

internal fun probeAndRequestAttributes(initial: PrinterConfig): Pair<PrinterConfig, ParsedIppMessage> {
    val paths = buildList {
        add(initial.path)
        for (p in CANDIDATE_PATHS) if (p != initial.path) add(p)
    }
    val tlsModes = if (initial.tls) listOf(true, false) else listOf(false, true)
    var lastError: Throwable? = null
    var firstParsed: Pair<PrinterConfig, ParsedIppMessage>? = null

    for (tls in tlsModes) {
        for (path in paths) {
            val candidate = initial.copy(path = path, tls = tls)
            try {
                val body = sendSmallIppRequest(candidate, buildPrinterAttributesRequest(candidate))
                val parsed = decodeIppMessage(body)
                if (firstParsed == null) firstParsed = candidate to parsed
                if (parsed.statusCode <= 0x00FF) {
                    return candidate to parsed
                }
                if (parsed.statusCode != IppPrintClient.STATUS_NOT_FOUND &&
                    parsed.statusCode != IppPrintClient.STATUS_BAD_REQUEST &&
                    parsed.statusCode != IppPrintClient.STATUS_NOT_POSSIBLE
                ) {
                    return candidate to parsed
                }
            } catch (e: IppPrintClient.HttpUpgradeRequiredException) {
                val upgraded = e.upgraded
                runCatching {
                    val body = sendSmallIppRequest(upgraded, buildPrinterAttributesRequest(upgraded))
                    val parsed = decodeIppMessage(body)
                    if (parsed.statusCode <= 0x00FF) return upgraded to parsed
                }.onFailure { lastError = it }
            } catch (e: HttpStatusException) {
                lastError = e
                // Try another path on 404, 400 or 405. A 401 or 403 indicates an existing endpoint.
                if (e.code == 401 || e.code == 403) throw RuntimeException("IPP HTTP ${e.code}")
            } catch (e: Throwable) {
                lastError = e
                // Changing paths on the same port cannot resolve a TCP timeout or refusal.
                if (e is java.net.SocketTimeoutException || e is java.net.ConnectException) {
                    if (!tls) throw e else break
                }
            }
        }
    }
    firstParsed?.let { return it }
    throw lastError ?: RuntimeException("IPP attribute query failed")
}

private class HttpStatusException(val code: Int) : RuntimeException("IPP HTTP $code")

internal fun requireReplyId(request: ByteArray, response: ByteArray) {
    require(request.size >= 8 && response.size >= 8 && (4..7).all { request[it] == response[it] }) {
        "Mismatched IPP request ID"
    }
}

internal fun sendSmallIppRequest(config: PrinterConfig, request: ByteArray): ByteArray {
    openSocket(config, connectTimeoutMs = 8_000, readTimeoutMs = 10_000).use { sock ->
        val out = sock.getOutputStream().buffered()
        val header = buildString {
            append("POST ${config.path} HTTP/1.1\r\n")
            append("Host: ${config.host}:${config.port}\r\n")
            append("Content-Type: application/ipp\r\n")
            append("Content-Length: ${request.size}\r\n")
            append("Accept: application/ipp\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(request)
        out.flush()

        val input = sock.getInputStream().buffered()
        var contentLength = -1
        var chunked = false
        var status = -1
        var location: String? = null
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val lower = line.lowercase()
            if (lower.startsWith("http/")) {
                status = lower.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
            } else if (lower.startsWith("content-length:")) {
                contentLength = lower.substringAfter(":").trim().toIntOrNull() ?: -1
            } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                chunked = true
            } else if (lower.startsWith("location:")) {
                location = line.substringAfter(":").trim()
            }
        }
        if (status == 426 || status in listOf(301, 302, 307, 308)) {
            val upgraded = IppPrintClient.resolveRedirectOrTls(config, status, location)
            if (upgraded != null) throw IppPrintClient.HttpUpgradeRequiredException(status, upgraded)
        }
        if (status !in 200..299) throw HttpStatusException(status)
        return when {
            contentLength >= 0 -> ByteArray(contentLength).also { readFully(input, it) }
            chunked -> readChunked(input)
            else -> input.readBytes()
        }.also { requireReplyId(request,it) }
    }
}

internal fun readFully(input: InputStream, target: ByteArray) {
    var offset = 0
    while (offset < target.size) {
        val count = input.read(target, offset, target.size - offset)
        require(count > 0) { "IPP response truncated" }
        offset += count
    }
}

internal fun readChunked(input: InputStream): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    fun line() = requireNotNull(readLine(input, strict = true)) { "Incomplete chunked IPP response" }
    while (true) {
        val digits = line().substringBefore(';')
        require(digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) { "Invalid IPP chunk size" }
        val size = digits.toIntOrNull(16)
        require(size != null && size >= 0) { "Invalid IPP chunk size" }
        if (size == 0) {
            while (line().isNotEmpty()) {
                // Consume any trailer fields through the final empty line.
            }
            return result.toByteArray()
        }
        var remaining = size
        while (remaining > 0) {
            val n = input.read(buffer,0,minOf(buffer.size,remaining))
            require(n > 0) { "IPP chunk truncated" }
            result.write(buffer,0,n)
            remaining -= n
        }
        require(line().isEmpty()) { "Invalid IPP chunk terminator" }
    }
}

internal fun readLine(inp: InputStream, strict: Boolean = false): String? {
    val sb = StringBuilder()
    while (true) {
        val b = inp.read()
        if (b < 0) {
            require(sb.isEmpty()) { "IPP response line truncated" }
            return null
        }
        if (strict && b == 0x0D) {
            require(inp.read() == 0x0A) { "Invalid IPP chunk line ending" }
            return sb.toString()
        }
        if (b == 0x0A) {
            require(!strict) { "Missing CR in IPP chunk line" }
            return sb.toString().trimEnd('\r')
        }
        sb.append(b.toChar())
    }
}

/** If the connection closes mid-upload, the printer may already have sent an error response. */
internal fun readReplyAfterWriteFailure(
    sock: Socket,
    request: ByteArray,
    format: PrintDocFormat,
    caps: PrinterCaps?,
): RuntimeException? {
    val buf = ByteArrayOutputStream()
    try {
        sock.soTimeout = 2_000
        val inp = sock.getInputStream()
        val tmp = ByteArray(4096)
        while (buf.size() < 16 * 1024) {
            val n = inp.read(tmp)
            if (n < 0) break
            buf.write(tmp, 0, n)
        }
    } catch (e: Exception) {
        if (buf.size() == 0) AppLog.w(TAG, "no reply readable after write failure: ${e.message}")
    }
    val data = buf.toByteArray()
    if (data.isEmpty()) return null
    var headerEnd = -1
    for (i in 0..data.size - 4) {
        if (data[i] == '\r'.code.toByte() && data[i + 1] == '\n'.code.toByte() &&
            data[i + 2] == '\r'.code.toByte() && data[i + 3] == '\n'.code.toByte()
        ) {
            headerEnd = i + 4
            break
        }
    }
    if (headerEnd < 0) {
        AppLog.w(
            TAG,
            "partial reply after write failure (${data.size}B): " +
                String(data, 0, minOf(data.size, 200), Charsets.ISO_8859_1),
        )
        return null
    }
    val headers = String(data, 0, headerEnd, Charsets.ISO_8859_1).trim()
    AppLog.w(TAG, "reply after write failure:\n$headers")
    val httpCode = headers.substringBefore('\n').split(" ").getOrNull(1)?.toIntOrNull() ?: -1
    val location = headers.lines()
        .firstOrNull { it.lowercase().startsWith("location:") }
        ?.substringAfter(":")?.trim()
    if (httpCode == 426 || httpCode in listOf(301, 302, 307, 308)) {
        val base = caps?.endpoint ?: return RuntimeException("IPP HTTP $httpCode")
        IppPrintClient.resolveRedirectOrTls(base, httpCode, location)?.let {
            return IppPrintClient.HttpUpgradeRequiredException(httpCode, it)
        }
    }
    val chunked = headers.lines().any {
        it.lowercase().startsWith("transfer-encoding:") && it.lowercase().contains("chunked")
    }
    val rest = java.io.ByteArrayInputStream(data, headerEnd, data.size - headerEnd)
    val ippBody = if (chunked) {
        runCatching { readChunked(rest) }.getOrNull() ?: ByteArray(0)
    } else {
        data.copyOfRange(headerEnd, data.size)
    }
    if (ippBody.size >= 4) {
        val parsed = runCatching {
            requireReplyId(request,ippBody)
            decodeIppMessage(ippBody)
        }.getOrNull() ?: return null
        val status = parsed.statusCode
        val msg = parsed.statusMessage
        AppLog.w(TAG, "IPP reply after write failure: status=0x${status.toString(16).uppercase()} msg=$msg")
        if (status == IppPrintClient.STATUS_BUSY || status == IppPrintClient.STATUS_TEMP_ERROR) {
            return IppPrintClient.PrinterBusyException(status)
        }
        if (status == IppPrintClient.STATUS_FORMAT_NOT_SUPPORTED) {
            return IppPrintClient.UnsupportedDocumentFormatException(format, IppPrintClient.formatIppError(status, msg, caps))
        }
        if (status == IppPrintClient.STATUS_ATTRS_NOT_SUPPORTED ||
            status == IppPrintClient.STATUS_CONFLICTING_ATTRS ||
            status == IppPrintClient.STATUS_VERSION_NOT_SUPPORTED ||
            status == IppPrintClient.STATUS_URI_SCHEME_NOT_SUPPORTED
        ) {
            return IppPrintClient.RetryableIppSpecException(status, IppPrintClient.formatIppError(status, msg, caps))
        }
        if (status > 0x00FF) {
            return RuntimeException(IppPrintClient.formatIppError(status, msg, caps))
        }
    }
    return if (httpCode !in 200..299) RuntimeException("IPP HTTP $httpCode") else null
}
