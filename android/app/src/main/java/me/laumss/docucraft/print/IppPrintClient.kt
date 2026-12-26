package me.laumss.docucraft.print

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings

object IppPrintClient {

    private const val TAG = "IppPrintClient"

    enum class PrintDocFormat(val mimeType: String) {
        PWG_RASTER("image/pwg-raster"),
        APPLE_URF("image/urf"),
        PDF("application/pdf"),
    }

    data class PrinterConfig(
        val host: String,
        val port: Int = 631,
        val path: String = "/ipp/print",
        val tls: Boolean = false,
    ) {
        val key: String get() = "$host:$port"
        val printerUri: String get() = "${if (tls) "ipps" else "ipp"}://$host:$port$path"
    }

    data class PrinterMedia(
        val keyword: String,
        val raw: String,
    )

    /** Get-Printer-Attributes results. Empty lists and null values indicate missing information. */
    data class PrinterCaps(
        val endpoint: PrinterConfig = PrinterConfig("localhost"),
        val ippVersions: List<String> = emptyList(),
        val operationsSupported: Set<Int> = emptySet(),
        val documentFormats: List<String> = emptyList(),
        val media: PrinterMedia? = null,
        val mediaSupported: List<String> = emptyList(),
        val colorSupported: Boolean? = null,
        val printColorModes: List<String> = emptyList(),
        val pwgTypes: List<String> = emptyList(),
        val pwgResolutions: List<Int> = emptyList(),
        val pwgSheetBack: String? = null,
        val urfTokens: List<String> = emptyList(),
        val urfResolutions: List<Int> = emptyList(),
        val printerResolutions: List<Int> = emptyList(),
        /** PCLm (Mopria) source resolutions and strip settings. Logged only; no PCLm encoder yet. */
        val pclmResolutions: List<Int> = emptyList(),
        val pclmResolutionDefault: Int? = null,
        val pclmStripHeight: Int? = null,
        val pclmCompression: List<String> = emptyList(),
        /** `print-scaling-supported` / `-default`: how the printer fits a full-page raster. */
        val printScaling: List<String> = emptyList(),
        val printScalingDefault: String? = null,
        /** Unprintable edges in 1/100 mm, keyed top/bottom/left/right; only edges the printer reported. */
        val mediaMargins: Map<String, List<Int>> = emptyMap(),
        val sides: List<String> = emptyList(),
        val supportsCopies: Boolean = false,
        val acceptingJobs: Boolean? = null,
        val state: Int? = null,
        val stateReasons: List<String> = emptyList(),
    ) {
        internal fun requireAcceptingJobs() {
            check(acceptingJobs != false) {
                stoppedReason(this) ?: Strings.t("printer_not_accepting")
            }
        }

        val preferredIppVersion: Int
            get() = if (ippVersions.any { it.startsWith("2.") }) VERSION_2_0 else VERSION_1_1

        /** Expose PWG color support for compatibility with older callers. */
        val acceptsSrgb: Boolean?
            get() = acceptsColorFor(PrintDocFormat.PWG_RASTER, null)

        /** List supported formats in client preference order. */
        fun candidateFormats(
            hints: IppPrinterDiscovery.DiscoveryHints? = null,
            requestedDpi: Int = 300,
            allowPdfPromotion: Boolean = false,
        ): List<PrintDocFormat> {
            val formats = (documentFormats.ifEmpty { hints?.formats.orEmpty() })
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
            val effectiveUrf = urfTokens.ifEmpty { hints?.urfTokens.orEmpty() }

            val matched = ArrayList<PrintDocFormat>(3)
            val supportsPwg = "image/pwg-raster" in formats ||
                (formats.isEmpty() && pwgTypes.isNotEmpty())
            val supportsUrf = "image/urf" in formats ||
                (formats.isEmpty() && effectiveUrf.isNotEmpty()) ||
                ("image/pwg-raster" !in formats && effectiveUrf.isNotEmpty())
            val supportsPdf = "application/pdf" in formats

            if (supportsPwg) matched += PrintDocFormat.PWG_RASTER
            if (supportsUrf && PrintDocFormat.APPLE_URF !in matched) matched += PrintDocFormat.APPLE_URF
            if (supportsPdf) matched += PrintDocFormat.PDF

            if (matched.isEmpty()) {
                return listOf(PrintDocFormat.PWG_RASTER, PrintDocFormat.APPLE_URF, PrintDocFormat.PDF)
            }

            if (requestedDpi > 300 && matched.size > 1) {
                fun canReachRequestedDpi(fmt: PrintDocFormat): Boolean {
                    if (fmt == PrintDocFormat.PDF) return true
                    val res = resolutionsFor(fmt, hints)
                    return res.isEmpty() || res.any { it >= requestedDpi }
                }
                val rasters = matched.filter { it != PrintDocFormat.PDF }
                val sortedRasters = rasters.sortedByDescending { canReachRequestedDpi(it) }
                val hasPdf = PrintDocFormat.PDF in matched
                val allRastersBelowRequested = sortedRasters.isNotEmpty() &&
                    sortedRasters.none { canReachRequestedDpi(it) }
                return when {
                    hasPdf && allowPdfPromotion && allRastersBelowRequested ->
                        listOf(PrintDocFormat.PDF) + sortedRasters
                    hasPdf ->
                        sortedRasters + PrintDocFormat.PDF
                    else ->
                        sortedRasters
                }
            }

            return matched
        }

        /** Determine color support for the selected output format. */
        fun acceptsColorFor(
            format: PrintDocFormat,
            hints: IppPrinterDiscovery.DiscoveryHints? = null,
        ): Boolean? {
            if (colorSupported == false) return false
            if (printColorModes.isNotEmpty() &&
                printColorModes.none { it.equals("color", true) || it.equals("auto", true) }
            ) {
                return false
            }
            val effectiveUrf = urfTokens.ifEmpty { hints?.urfTokens.orEmpty() }
            return when (format) {
                PrintDocFormat.PWG_RASTER -> when {
                    pwgTypes.isNotEmpty() -> pwgTypes.any {
                        it.equals("srgb_8", true) || it.equals("srgb_16", true) || it.equals("rgb_8", true)
                    }
                    printColorModes.any { it.equals("color", true) } -> true
                    else -> colorSupported ?: hints?.color
                }
                PrintDocFormat.APPLE_URF -> when {
                    effectiveUrf.isNotEmpty() -> effectiveUrf.any {
                        it.startsWith("SRGB24", ignoreCase = true) ||
                            it.startsWith("ADOBERGB", ignoreCase = true)
                    }
                    printColorModes.any { it.equals("color", true) } -> true
                    else -> colorSupported ?: hints?.color
                }
                PrintDocFormat.PDF -> when {
                    printColorModes.any { it.equals("color", true) } -> true
                    else -> colorSupported ?: hints?.color
                }
            }
        }

        /** Choose the raster pixel format for [wantColor]. */
        fun pixelModeFor(
            format: PrintDocFormat,
            wantColor: Boolean,
            hints: IppPrinterDiscovery.DiscoveryHints? = null,
        ): PwgRasterEncoder.PixelMode {
            return when (format) {
                PrintDocFormat.PWG_RASTER -> {
                    val types = pwgTypes.map { it.lowercase() }
                    when {
                        wantColor && (types.isEmpty() || "srgb_8" in types || "rgb_8" in types || "srgb_16" in types) ->
                            PwgRasterEncoder.PixelMode.SRGB_8
                        types.isEmpty() || "sgray_8" in types || "sgray_16" in types ->
                            PwgRasterEncoder.PixelMode.SGRAY_8
                        "black_1" in types ->
                            PwgRasterEncoder.PixelMode.BLACK_1
                        "srgb_8" in types ->
                            PwgRasterEncoder.PixelMode.SRGB_8
                        else ->
                            PwgRasterEncoder.PixelMode.SGRAY_8
                    }
                }
                PrintDocFormat.APPLE_URF -> {
                    val urf = (urfTokens.ifEmpty { hints?.urfTokens.orEmpty() }).map { it.uppercase() }
                    when {
                        wantColor && (urf.isEmpty() || urf.any { it.startsWith("SRGB24") || it.startsWith("ADOBERGB") }) ->
                            PwgRasterEncoder.PixelMode.SRGB_8
                        urf.isEmpty() || urf.any { it == "W8" || it.startsWith("W8-") } ->
                            PwgRasterEncoder.PixelMode.SGRAY_8
                        urf.any { it.startsWith("SRGB24") } ->
                            PwgRasterEncoder.PixelMode.SRGB_8
                        else ->
                            PwgRasterEncoder.PixelMode.SGRAY_8
                    }
                }
                PrintDocFormat.PDF -> {
                    if (wantColor) PwgRasterEncoder.PixelMode.SRGB_8 else PwgRasterEncoder.PixelMode.SGRAY_8
                }
            }
        }

        /** Return the maximum raster input resolution advertised for this driverless format. */
        fun resolutionsFor(
            format: PrintDocFormat,
            hints: IppPrinterDiscovery.DiscoveryHints? = null,
        ): List<Int> = when (format) {
            PrintDocFormat.PWG_RASTER -> pwgResolutions
            PrintDocFormat.APPLE_URF -> urfResolutions
                .ifEmpty { parseUrfResolutions(hints?.urfTokens.orEmpty()) }
            PrintDocFormat.PDF -> emptyList()
        }

        fun sheetBackFor(hints: IppPrinterDiscovery.DiscoveryHints? = null): PwgRasterEncoder.SheetBack =
            PwgRasterEncoder.parseSheetBack(
                pwgSheetBack,
                urfTokens.ifEmpty { hints?.urfTokens.orEmpty() },
            )
    }

    /** Execution plan negotiated with Validate-Job. */
    data class ValidatedJobPlan(
        val endpoint: PrinterConfig,
        val format: PrintDocFormat,
        val fallbackFormats: List<PrintDocFormat>,
        val minimalAttributes: Boolean = false,
        val ippVersion: Int = VERSION_2_0,
    )

    /** Surface a rejected document format (0x040A) so the caller can try another format. */
    class UnsupportedDocumentFormatException(
        val format: PrintDocFormat,
        message: String,
    ) : RuntimeException(message)

    // IPP versions
    const val VERSION_1_1 = 0x0101
    const val VERSION_2_0 = 0x0200

    // Operations
    private const val OP_PRINT_JOB = 0x0002
    private const val OP_VALIDATE_JOB = 0x0004
    // IPP Status Codes
    internal const val STATUS_BAD_REQUEST = 0x0400
    private const val STATUS_FORBIDDEN = 0x0401
    private const val STATUS_NOT_AUTHENTICATED = 0x0402
    private const val STATUS_NOT_AUTHORIZED = 0x0403
    internal const val STATUS_NOT_POSSIBLE = 0x0404
    internal const val STATUS_NOT_FOUND = 0x0406
    internal const val STATUS_FORMAT_NOT_SUPPORTED = 0x040A
    internal const val STATUS_ATTRS_NOT_SUPPORTED = 0x040B
    internal const val STATUS_URI_SCHEME_NOT_SUPPORTED = 0x040C
    internal const val STATUS_CONFLICTING_ATTRS = 0x040E
    private const val STATUS_OP_NOT_SUPPORTED = 0x0501
    internal const val STATUS_VERSION_NOT_SUPPORTED = 0x0503
    internal const val STATUS_TEMP_ERROR = 0x0505
    private const val STATUS_NOT_ACCEPTING_JOBS = 0x0506
    internal const val STATUS_BUSY = 0x0507

    private val resolvedEndpoints = ConcurrentHashMap<String, PrinterConfig>()

    /** Query printer capabilities including formats, color, resolutions and media. */
    fun queryPrinterCaps(
        config: PrinterConfig,
        callback: (PrinterCaps?, String?) -> Unit,
    ) {
        Thread {
            PluginIdentity.claim()
            try {
                val caps = queryPrinterCapsBlocking(config)
                callback(caps, null)
            } catch (error: Throwable) {
                AppLog.w(TAG, "printer attribute query failed: ${error.message}")
                callback(null, error.message ?: "IPP attribute query failed")
            }
        }.apply { isDaemon = true }.start()
    }

    fun queryPrinterCapsBlocking(config: PrinterConfig): PrinterCaps {
        PluginIdentity.claim()
        val startConfig = resolvedEndpoints[config.key]?.let { cached ->
            // Honor an explicitly requested path or TLS setting first.
            if (config.path != "/ipp/print" || config.tls) config else cached
        } ?: config

        val (workingEndpoint, parsed) = probeAndRequestAttributes(startConfig)
        resolvedEndpoints[config.key] = workingEndpoint

        // Some older firmware omits document formats when requested-attributes is present.
        val finalParsed = if (parsed.attributes["document-format-supported"].isNullOrEmpty()) {
            runCatching {
                val fullBody = sendSmallIppRequest(
                    workingEndpoint,
                    buildPrinterAttributesRequest(workingEndpoint, includeRequestedList = false),
                )
                val fullParsed = parseIppMessage(fullBody)
                // A formats-only reply must not erase readiness, reasons or paper from the first query.
                if (fullParsed.statusCode <= 0x00FF && fullParsed.attributes.isNotEmpty())
                    fullParsed.copy(attributes = parsed.attributes + fullParsed.attributes)
                else parsed
            }.getOrDefault(parsed)
        } else parsed

        if (finalParsed.statusCode > 0x00FF) {
            AppLog.w(
                TAG,
                "Get-Printer-Attributes status=0x${finalParsed.statusCode.toString(16).uppercase()} " +
                    "msg=${finalParsed.statusMessage} unsupported=${finalParsed.unsupportedAttributes.keys}",
            )
        }
        val caps = buildCaps(workingEndpoint, finalParsed)
        AppLog.i(
            TAG,
            "printer caps (${workingEndpoint.printerUri}): " +
                "formats=${caps.documentFormats} " +
                "media-ready=${caps.media?.raw ?: "<not reported>"} " +
                "color=${caps.colorSupported} color-modes=${caps.printColorModes} " +
                "pwg-types=${caps.pwgTypes} pwg-dpi=${caps.pwgResolutions} back=${caps.pwgSheetBack} " +
                "urf=${caps.urfTokens} urf-dpi=${caps.urfResolutions} " +
                "printer-dpi=${caps.printerResolutions} " +
                "pclm-dpi=${caps.pclmResolutions} pclm-default=${caps.pclmResolutionDefault} " +
                "pclm-strip=${caps.pclmStripHeight} pclm-compression=${caps.pclmCompression} " +
                "scaling=${caps.printScaling} scaling-default=${caps.printScalingDefault} " +
                "margins=${caps.mediaMargins} " +
                "sides=${caps.sides} copies=${caps.supportsCopies} " +
                "versions=${caps.ippVersions} state=${caps.state} reasons=${caps.stateReasons}",
        )
        return caps
    }

    /** Run Validate-Job before rendering a potentially large raster or PDF. */
    fun negotiateJobPlan(
        config: PrinterConfig,
        caps: PrinterCaps?,
        hints: IppPrinterDiscovery.DiscoveryHints?,
        jobName: String,
        media: String,
        sides: String,
        useColor: Boolean,
        requestedDpi: Int = 300,
        allowPdfPromotion: Boolean = false,
    ): ValidatedJobPlan {
        PluginIdentity.claim()
        caps?.requireAcceptingJobs()
        val endpoint = caps?.endpoint ?: resolvedEndpoints[config.key] ?: config
        val candidates = caps?.candidateFormats(hints, requestedDpi, allowPdfPromotion)
            ?: listOf(PrintDocFormat.PWG_RASTER, PrintDocFormat.APPLE_URF, PrintDocFormat.PDF)
        var ippVersion = caps?.preferredIppVersion ?: VERSION_2_0

        // A printer may not implement validation. A malformed reply is a different failure.
        fun validate(request: ByteArray): ParsedIppMessage? = try {
            parseIppMessage(sendSmallIppRequest(endpoint, request))
        } catch (invalid: IllegalArgumentException) {
            throw invalid
        } catch (unavailable: Exception) {
            AppLog.w(TAG, "Validate-Job unavailable: ${unavailable.message}")
            null
        }

        // Skip Validate-Job (0x0004) when the printer explicitly reports it as unsupported.
        if (caps != null && caps.operationsSupported.isNotEmpty() && OP_VALIDATE_JOB !in caps.operationsSupported) {
            return ValidatedJobPlan(
                endpoint = endpoint,
                format = candidates.first(),
                fallbackFormats = candidates.drop(1),
                minimalAttributes = false,
                ippVersion = ippVersion,
            )
        }

        var sawFormatRejection = false
        for ((index, format) in candidates.withIndex()) {
            val remaining = candidates.drop(index + 1)
            for (minimal in listOf(false, true)) {
                val req = buildJobRequest(
                    operation = OP_VALIDATE_JOB,
                    ippVersion = ippVersion,
                    config = endpoint,
                    format = format,
                    jobName = jobName,
                    media = media,
                    sides = sides,
                    useColor = useColor,
                    caps = caps,
                    minimalAttributes = minimal,
                )
                val reply = validate(req)
                    ?: return ValidatedJobPlan(endpoint, format, remaining, minimal, ippVersion)

                // Retry the same combination with IPP 1.1 if older firmware rejects IPP 2.0.
                if (reply.statusCode == STATUS_VERSION_NOT_SUPPORTED && ippVersion != VERSION_1_1) {
                    ippVersion = VERSION_1_1
                    val fallbackReq = buildJobRequest(
                        operation = OP_VALIDATE_JOB,
                        ippVersion = VERSION_1_1,
                        config = endpoint,
                        format = format,
                        jobName = jobName,
                        media = media,
                        sides = sides,
                        useColor = useColor,
                        caps = caps,
                        minimalAttributes = minimal,
                    )
                    val retryReply = validate(fallbackReq)
                        ?: return ValidatedJobPlan(endpoint, format, remaining, minimal, VERSION_1_1)
                    if (retryReply.statusCode <= 0x00FF || retryReply.statusCode == STATUS_OP_NOT_SUPPORTED) {
                        return ValidatedJobPlan(endpoint, format, remaining, minimal, VERSION_1_1)
                    }
                    if (retryReply.statusCode == STATUS_FORMAT_NOT_SUPPORTED) {
                        sawFormatRejection = true
                        AppLog.w(TAG, "Validate-Job (1.1): $format rejected with 0x40A, trying next format")
                        break
                    }
                }

                when {
                    reply.statusCode <= 0x00FF -> {
                        AppLog.i(TAG, "Validate-Job passed: format=$format minimal=$minimal version=0x${ippVersion.toString(16)}")
                        return ValidatedJobPlan(endpoint, format, remaining, minimal, ippVersion)
                    }
                    reply.statusCode == STATUS_OP_NOT_SUPPORTED -> {
                        AppLog.i(TAG, "Validate-Job not supported (0x501), proceeding with $format")
                        return ValidatedJobPlan(endpoint, format, remaining, minimal, ippVersion)
                    }
                    reply.statusCode == STATUS_BUSY || reply.statusCode == STATUS_TEMP_ERROR -> {
                        AppLog.i(TAG, "Validate-Job reported busy (0x${reply.statusCode.toString(16)}), keeping $format")
                        return ValidatedJobPlan(endpoint, format, remaining, minimal, ippVersion)
                    }
                    reply.statusCode == STATUS_FORMAT_NOT_SUPPORTED -> {
                        sawFormatRejection = true
                        AppLog.w(TAG, "Validate-Job: ${format.mimeType} rejected with 0x40A, trying next candidate")
                        break // Move to the next format without retrying minimal attributes.
                    }
                    reply.statusCode == STATUS_ATTRS_NOT_SUPPORTED ||
                        reply.statusCode == STATUS_CONFLICTING_ATTRS ||
                        reply.statusCode == STATUS_BAD_REQUEST -> {
                        AppLog.w(
                            TAG,
                            "Validate-Job ($format, minimal=$minimal) status=0x${reply.statusCode.toString(16).uppercase()} " +
                                "unsupported=${reply.unsupportedAttributes.keys}",
                        )
                        // Retry once with minimal attributes before moving on.
                    }
                    reply.statusCode == STATUS_NOT_ACCEPTING_JOBS ||
                        reply.statusCode == STATUS_FORBIDDEN ||
                        reply.statusCode == STATUS_NOT_AUTHENTICATED ||
                        reply.statusCode == STATUS_NOT_AUTHORIZED -> {
                        throw RuntimeException(formatIppError(reply.statusCode, reply.statusMessage, caps))
                    }
                    else -> {
                        AppLog.w(TAG, "Validate-Job unexpected status=0x${reply.statusCode.toString(16).uppercase()}")
                        if (minimal) break
                    }
                }
            }
        }

        if (sawFormatRejection) {
            val reported = caps?.documentFormats.orEmpty()
                .ifEmpty { hints?.formats.orEmpty() }
                .joinToString(", ")
                .ifEmpty { Strings.t("unknown_error") }
            throw RuntimeException(Strings.t("printer_format_unsupported", reported))
        }

        return ValidatedJobPlan(
            endpoint = endpoint,
            format = candidates.first(),
            fallbackFormats = candidates.drop(1),
            minimalAttributes = false,
            ippVersion = ippVersion,
        )
    }

    /** Stream the encoded print document from disk. */
    fun printDocumentFile(
        config: PrinterConfig,
        docFile: File,
        format: PrintDocFormat,
        jobName: String = "Supernote",
        media: String = "iso_a4_210x297mm",
        sides: String = "one-sided",
        useColor: Boolean = false,
        caps: PrinterCaps? = null,
        minimalAttributes: Boolean = false,
        ippVersion: Int = caps?.preferredIppVersion ?: VERSION_2_0,
        firstPageBytes: Long = 0L,
        onStatus: ((String) -> Unit)? = null,
        cancelled: () -> Boolean = { false },
    ) {
        caps?.requireAcceptingJobs()
        val endpoint = caps?.endpoint ?: resolvedEndpoints[config.key] ?: config
        sendIpp(
            config = endpoint,
            format = format,
            jobName = jobName,
            media = media,
            sides = sides,
            useColor = useColor,
            caps = caps,
            minimalAttributes = minimalAttributes,
            ippVersion = ippVersion,
            bodyLog = "format=${format.mimeType} file=${docFile.length()}B page1=${firstPageBytes}B",
            bodyBytes = docFile.length(),
            firstPageBytes = firstPageBytes,
            onStatus = onStatus,
            cancelled = cancelled,
        ) { out ->
            docFile.inputStream().buffered().use { input ->
                Dirs.copy(input, out, cancelled)
            }
        }
    }

    /** A busy printer or temporary error allows a later retry of the whole job. */
    internal class PrinterBusyException(status: Int) :
        RuntimeException("IPP 0x${status.toString(16).uppercase()}")

    /** Retry with fewer options if the printer rejects optional attributes or the IPP version. */
    internal class RetryableIppSpecException(val status: Int, message: String) :
        RuntimeException(message)

    /** A disconnect or stall before the first page finishes leaves the printer without a complete page. */
    private class FirstPageDropped(message: String, val sent: Long, cause: Throwable?) :
        RuntimeException(message, cause)

    private const val FIRST_PAGE_STALL_MS = 20_000L
    private const val RESEND_DELAY_MS = 3_000L

    private fun sendIpp(
        config: PrinterConfig,
        format: PrintDocFormat,
        jobName: String,
        media: String,
        sides: String,
        useColor: Boolean,
        caps: PrinterCaps?,
        minimalAttributes: Boolean,
        ippVersion: Int,
        bodyLog: String,
        bodyBytes: Long,
        firstPageBytes: Long = 0L,
        onStatus: ((String) -> Unit)? = null,
        cancelled: () -> Boolean = { false },
        writeBody: (OutputStream) -> Unit,
    ) {
        PluginIdentity.claim()
        var currentMinimal = minimalAttributes
        var currentVersion = ippVersion
        var currentConfig = config

        val maxAttempts = 5
        var attempt = 0
        var resentDropped = false
        var retriedSpec = false

        while (true) {
            Dirs.checkActive(cancelled)
            attempt++
            val ippAttrs = buildJobRequest(
                operation = OP_PRINT_JOB,
                ippVersion = currentVersion,
                config = currentConfig,
                format = format,
                jobName = jobName,
                media = media,
                sides = sides,
                useColor = useColor,
                caps = caps,
                minimalAttributes = currentMinimal,
            )
            val totalBody = ippAttrs.size + bodyBytes
            AppLog.i(
                TAG,
                "Print-Job ($attempt/$maxAttempts): uri=${currentConfig.printerUri}, " +
                    "v=0x${currentVersion.toString(16)}, minimal=$currentMinimal, " +
                    "job=$jobName, media=$media, sides=$sides, color=$useColor, " +
                    "ippAttrs=${ippAttrs.size}B, $bodyLog",
            )
            try {
                sendIppOnce(currentConfig, format, caps, ippAttrs, totalBody, firstPageBytes, writeBody)
                resolvedEndpoints[config.key] = currentConfig
                return
            } catch (e: PrinterBusyException) {
                if (attempt >= maxAttempts) {
                    throw RuntimeException(Strings.t("printer_busy", maxAttempts))
                }
                val waitMs = 5_000L * attempt
                AppLog.w(TAG, "printer busy, retry $attempt/${maxAttempts - 1} in ${waitMs}ms")
                Thread.sleep(waitMs)
            } catch (e: RetryableIppSpecException) {
                if (retriedSpec || attempt >= maxAttempts) {
                    throw RuntimeException(e.message, e)
                }
                if (e.status == STATUS_VERSION_NOT_SUPPORTED && currentVersion != VERSION_1_1) {
                    AppLog.w(TAG, "Print-Job rejected IPP 2.0 (0x503), falling back to IPP 1.1")
                    currentVersion = VERSION_1_1
                } else if (e.status == STATUS_URI_SCHEME_NOT_SUPPORTED && currentConfig.tls) {
                    // Some IPPS printers require an ipp:// printer-uri even over TLS.
                    AppLog.w(TAG, "Print-Job rejected ipps:// URI scheme (0x40C), retrying with ipp://")
                    currentMinimal = true
                } else if (!currentMinimal) {
                    AppLog.w(TAG, "Print-Job rejected optional job attributes (0x${e.status.toString(16)}), retrying minimal")
                    currentMinimal = true
                    retriedSpec = true
                } else {
                    throw RuntimeException(e.message, e)
                }
            } catch (e: HttpUpgradeRequiredException) {
                if (!currentConfig.tls && attempt < maxAttempts) {
                    AppLog.w(TAG, "HTTP ${e.httpCode} requires TLS/redirect, upgrading endpoint to ${e.upgraded.printerUri}")
                    currentConfig = e.upgraded
                } else {
                    throw RuntimeException("IPP HTTP ${e.httpCode}", e)
                }
            } catch (e: FirstPageDropped) {
                if (resentDropped || attempt >= maxAttempts) {
                    AppLog.e(TAG, "printer dropped the job again before page 1 was sent, giving up")
                    throw RuntimeException(e.message, e)
                }
                resentDropped = true
                AppLog.w(
                    TAG,
                    "printer dropped the job before page 1 was sent " +
                        "(${e.sent}/$firstPageBytes B), resending once in ${RESEND_DELAY_MS}ms",
                )
                onStatus?.invoke(Strings.t("printer_resending"))
                Thread.sleep(RESEND_DELAY_MS)
            }
        }
    }

    internal class HttpUpgradeRequiredException(val httpCode: Int, val upgraded: PrinterConfig) :
        RuntimeException("IPP HTTP $httpCode")

    private fun sendIppOnce(
        config: PrinterConfig,
        format: PrintDocFormat,
        caps: PrinterCaps?,
        ippAttrs: ByteArray,
        totalBody: Long,
        firstPageBytes: Long,
        writeBody: (OutputStream) -> Unit,
    ) {
        var sock: Socket? = null
        val docBytes = totalBody - ippAttrs.size
        val sent = AtomicLong(0L)
        try {
            val t0 = System.currentTimeMillis()
            val connected = openSocket(config, connectTimeoutMs = 10_000, readTimeoutMs = 120_000)
            sock = connected
            AppLog.i(
                TAG,
                "Socket connected to ${config.host}:${config.port} (tls=${config.tls}) " +
                    "in ${System.currentTimeMillis() - t0}ms",
            )

            val out = connected.getOutputStream().buffered()

            val httpHeader = buildString {
                append("POST ${config.path} HTTP/1.1\r\n")
                append("Host: ${config.host}:${config.port}\r\n")
                append("Content-Type: application/ipp\r\n")
                append("Content-Length: $totalBody\r\n")
                append("Accept: application/ipp\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            out.write(httpHeader.toByteArray(Charsets.US_ASCII))
            out.write(ippAttrs)
            AppLog.d(TAG, "IPP attrs sent (${ippAttrs.size}B), streaming ${format.mimeType} data…")

            val t1 = System.currentTimeMillis()
            var nextMark = 8L * 1024 * 1024
            val lastProgress = AtomicLong(t1)
            val counting = object : java.io.FilterOutputStream(out) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len)
                    val total = sent.addAndGet(len.toLong())
                    lastProgress.set(System.currentTimeMillis())
                    if (total >= nextMark) {
                        AppLog.d(TAG, "body progress: ${total / 1024 / 1024}MB / ${totalBody / 1024 / 1024}MB")
                        nextMark += 8L * 1024 * 1024
                    }
                }
                override fun write(b: Int) {
                    super.write(b)
                    sent.incrementAndGet()
                    lastProgress.set(System.currentTimeMillis())
                }
            }

            val lock = Any()
            var bodyDone = false
            var stalled = false
            val watchdog = if (firstPageBytes > 0) Thread {
                while (true) {
                    try {
                        Thread.sleep(1_000)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                    synchronized(lock) {
                        if (bodyDone || sent.get() >= firstPageBytes) return@Thread
                        val idle = System.currentTimeMillis() - lastProgress.get()
                        if (idle >= FIRST_PAGE_STALL_MS) {
                            stalled = true
                            AppLog.w(
                                TAG,
                                "Print body stalled ${idle}ms before page 1 was sent " +
                                    "(${sent.get()}/$firstPageBytes B), closing the connection",
                            )
                            try { connected.close() } catch (error: Exception) { AppLog.d("IppPrintClient", "Optional operation failed", error) }
                            return@Thread
                        }
                    }
                }
            }.apply {
                isDaemon = true
                name = "ipp-stall-watchdog"
                start()
            } else null

            try {
                writeBody(counting)
                out.flush()
            } catch (e: java.io.IOException) {
                val wasStalled = synchronized(lock) { bodyDone = true; stalled }
                val sentNow = sent.get()
                AppLog.e(
                    TAG,
                    "Print body write failed after $sentNow/$docBytes B " +
                        "(${System.currentTimeMillis() - t1}ms, stalled=$wasStalled): ${e.message}",
                )
                val earlyReply = if (wasStalled) null else readReplyAfterWriteFailure(connected, ippAttrs, format, caps)
                if (earlyReply != null) throw earlyReply
                val message = if (wasStalled) {
                    Strings.t("printer_stalled", FIRST_PAGE_STALL_MS / 1000, sentNow / 1024, docBytes / 1024)
                } else {
                    Strings.t("printer_dropped", sentNow / 1024, docBytes / 1024, e.message ?: "")
                }
                if (firstPageBytes > 0 && sentNow < firstPageBytes) throw FirstPageDropped(message, sentNow, e)
                throw RuntimeException(message, e)
            } finally {
                synchronized(lock) { bodyDone = true }
                watchdog?.interrupt()
            }
            AppLog.i(TAG, "All data sent (${sent.get()}/$docBytes B) in ${System.currentTimeMillis() - t1}ms, waiting response (timeout 120s)…")

            val t2 = System.currentTimeMillis()
            val inp = connected.getInputStream().buffered()
            val headerLines = StringBuilder()
            var contentLength = -1
            var chunked = false
            var locationHeader: String? = null
            while (true) {
                val line = readLine(inp) ?: break
                if (line.isEmpty()) break
                headerLines.append(line).append('\n')
                val lower = line.lowercase()
                if (lower.startsWith("content-length:")) {
                    contentLength = lower.substringAfter(":").trim().toIntOrNull() ?: -1
                } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                    chunked = true
                } else if (lower.startsWith("location:")) {
                    locationHeader = line.substringAfter(":").trim()
                }
            }
            AppLog.i(TAG, "HTTP response headers (after ${System.currentTimeMillis() - t2}ms):\n$headerLines")

            val statusLine = headerLines.toString().substringBefore("\n")
            val httpCode = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
            if (httpCode == 426 || httpCode in listOf(301, 302, 307, 308)) {
                val upgraded = resolveRedirectOrTls(config, httpCode, locationHeader)
                if (upgraded != null) throw HttpUpgradeRequiredException(httpCode, upgraded)
            }
            if (httpCode !in 200..299) {
                AppLog.e(TAG, "HTTP error $httpCode")
                throw RuntimeException("IPP HTTP $httpCode")
            }

            val ippBody: ByteArray = when {
                contentLength > 0 -> {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = inp.read(buf, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    AppLog.d(TAG, "Read $read/$contentLength body bytes")
                    require(read == contentLength) { "IPP response truncated" }
                    buf
                }
                chunked -> readChunked(inp).also { AppLog.d(TAG, "Read ${it.size} chunked body bytes") }
                else -> {
                    val buf = ByteArrayOutputStream()
                    val tmp = ByteArray(4096)
                    connected.soTimeout = 3_000
                    try {
                        while (true) {
                            val n = inp.read(tmp)
                            if (n < 0) break
                            buf.write(tmp, 0, n)
                            if (buf.size() >= 16384) break
                        }
                    } catch (error: java.net.SocketTimeoutException) { AppLog.d("IppPrintClient", "Optional operation failed", error) }
                    buf.toByteArray().also { AppLog.d(TAG, "Read ${it.size} body bytes (no Content-Length)") }
                }
            }

            // A transport-level 2xx alone does not confirm a Print-Job.
            requireReplyId(ippAttrs,ippBody)
            val parsed = parseIppMessage(ippBody)
            val ippStatus = parsed.statusCode
            val msg = parsed.statusMessage
            AppLog.i(
                TAG,
                "IPP response: version=${parsed.versionMajor}.${parsed.versionMinor} " +
                    "status=0x${ippStatus.toString(16).uppercase()} msg=$msg " +
                    "unsupported=${parsed.unsupportedAttributes.keys}",
            )
            if (ippStatus > 0x00FF && ippBody.size <= 512) {
                AppLog.w(TAG, "IPP error body hex: ${ippBody.joinToString(" ") { "%02X".format(it) }}")
            }
            if (ippStatus == STATUS_BUSY || ippStatus == STATUS_TEMP_ERROR) {
                throw PrinterBusyException(ippStatus)
            }
            if (ippStatus == STATUS_FORMAT_NOT_SUPPORTED) {
                throw UnsupportedDocumentFormatException(
                    format,
                    formatIppError(ippStatus, msg, caps),
                )
            }
            if (ippStatus == STATUS_ATTRS_NOT_SUPPORTED ||
                ippStatus == STATUS_CONFLICTING_ATTRS ||
                ippStatus == STATUS_VERSION_NOT_SUPPORTED ||
                ippStatus == STATUS_URI_SCHEME_NOT_SUPPORTED
            ) {
                throw RetryableIppSpecException(ippStatus, formatIppError(ippStatus, msg, caps))
            }
            if (ippStatus > 0x00FF) {
                throw RuntimeException(formatIppError(ippStatus, msg, caps))
            }
            AppLog.i(TAG, "Print job accepted by printer (${format.mimeType})")
        } catch (e: PrinterBusyException) {
            throw e
        } catch (e: UnsupportedDocumentFormatException) {
            throw e
        } catch (e: RetryableIppSpecException) {
            throw e
        } catch (e: HttpUpgradeRequiredException) {
            throw e
        } catch (e: FirstPageDropped) {
            throw e
        } catch (e: java.net.SocketTimeoutException) {
            AppLog.e(TAG, "Socket timeout（连接 10s / 读响应 120s）— 若是读超时说明数据已发完但打印机未应答", e)
            throw RuntimeException(Strings.t("printer_timeout", e.message ?: ""), e)
        } catch (e: Exception) {
            AppLog.e(TAG, "printDocument (${format.mimeType}) failed", e)
            throw e
        } finally {
            try { sock?.close() } catch (error: Exception) { AppLog.d("IppPrintClient", "Optional operation failed", error) }
        }
    }

    internal fun resolveRedirectOrTls(
        current: PrinterConfig,
        httpCode: Int,
        location: String?,
    ): PrinterConfig? {
        if (!location.isNullOrBlank()) {
            runCatching {
                val uri = URI(location)
                val scheme = uri.scheme?.lowercase()
                val newTls = scheme == "https" || scheme == "ipps" || current.tls || httpCode == 426
                val newHost = uri.host?.takeIf { it.isNotBlank() } ?: current.host
                val newPort = if (uri.port > 0) uri.port else current.port
                val newPath = uri.rawPath?.takeIf { it.isNotBlank() } ?: current.path
                val next = PrinterConfig(newHost, newPort, newPath, newTls)
                if (next != current) return next
            }
        }
        if (!current.tls) return current.copy(tls = true)
        return null
    }

    // ── Error formatting & early write-failure recovery ────

    private fun stoppedReason(caps: PrinterCaps?): String? {
        val reasons = caps?.stateReasons.orEmpty().map { it.lowercase() }
        return when {
            reasons.any { "media-empty" in it || "media-needed" in it } ->
                Strings.t("printer_out_of_paper")
            reasons.any { "door-open" in it || "cover-open" in it } ->
                Strings.t("printer_cover_open")
            reasons.any { "media-jam" in it } ->
                Strings.t("printer_paper_jam")
            else -> null
        }
    }

    internal fun formatIppError(status: Int, msg: String, caps: PrinterCaps?): String {
        val code = status.toString(16).uppercase()
        val specificReason = when {
            status == STATUS_FORMAT_NOT_SUPPORTED -> {
                val fmts = caps?.documentFormats.orEmpty().joinToString(", ").ifEmpty { "none" }
                return Strings.t("printer_format_unsupported", fmts)
            }
            status == STATUS_NOT_ACCEPTING_JOBS -> {
                stoppedReason(caps)?.let { return it }
                msg
            }
            else -> msg
        }
        return if (specificReason.isNotEmpty()) {
            Strings.t("ipp_error_msg", code, specificReason)
        } else {
            Strings.t("ipp_error", code)
        }
    }

    internal fun buildCaps(endpoint: PrinterConfig, parsed: ParsedIppMessage) = decodeCaps(endpoint, parsed)
    internal fun printerAttributesRequest(config: PrinterConfig) = buildPrinterAttributesRequest(config)
    internal fun parseIppMessage(body: ByteArray) = decodeIppMessage(body)
    internal fun parseUrfResolutions(tokens: List<String>) = urfResolutions(tokens)
}
