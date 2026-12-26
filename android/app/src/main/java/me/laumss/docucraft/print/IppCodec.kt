package me.laumss.docucraft.print

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.atomic.AtomicInteger
import me.laumss.docucraft.print.IppPrintClient.PrintDocFormat
import me.laumss.docucraft.print.IppPrintClient.PrinterCaps
import me.laumss.docucraft.print.IppPrintClient.PrinterConfig
import me.laumss.docucraft.print.IppPrintClient.PrinterMedia
import me.laumss.docucraft.print.IppPrintClient.VERSION_1_1

private const val OP_GET_PRINTER_ATTRIBUTES = 0x000B

// Attribute group tags
private const val TAG_OPERATION: Byte = 0x01
private const val TAG_JOB: Byte = 0x02
private const val TAG_END: Byte = 0x03
private const val TAG_UNSUPPORTED_GROUP = 0x05

// Value tags
private const val VALUE_INTEGER: Byte = 0x21
private const val VALUE_BOOLEAN: Byte = 0x22
private const val VALUE_ENUM: Byte = 0x23
private const val VALUE_RESOLUTION: Byte = 0x32
private const val VALUE_RANGE_OF_INTEGER: Byte = 0x33
private const val VALUE_BEG_COLLECTION = 0x34
private const val VALUE_TEXT_WITH_LANG = 0x35
private const val VALUE_NAME_WITH_LANG = 0x36
private const val VALUE_END_COLLECTION = 0x37
private const val VALUE_TEXT_WITHOUT_LANG: Byte = 0x41
private const val VALUE_NAME_WITHOUT_LANG: Byte = 0x42
private const val VALUE_KEYWORD: Byte = 0x44
private const val VALUE_URI: Byte = 0x45
private const val VALUE_CHARSET: Byte = 0x47
private const val VALUE_NATURAL_LANGUAGE: Byte = 0x48
private const val VALUE_MIME_MEDIA_TYPE: Byte = 0x49
private const val VALUE_MEMBER_ATTR_NAME = 0x4A

// Resolution unit byte 3 denotes dots per inch and 4 denotes dots per centimeter.
private const val RESOLUTION_DPI = 3
private const val RESOLUTION_DPCM = 4

private val requestIdSeq = AtomicInteger(1)
// ── IPP Request Builders ───────────────────────────────

internal fun buildPrinterAttributesRequest(
    config: PrinterConfig,
    includeRequestedList: Boolean = true,
): ByteArray {
    val buf = ByteArrayOutputStream()
    val out = DataOutputStream(buf)
    out.writeShort(VERSION_1_1) // Use IPP 1.1 to query attributes from both 1.1 and 2.0 printers.
    out.writeShort(OP_GET_PRINTER_ATTRIBUTES)
    out.writeInt(requestIdSeq.getAndIncrement())
    out.writeByte(TAG_OPERATION.toInt())
    writeStrAttr(out, VALUE_CHARSET, "attributes-charset", "utf-8")
    writeStrAttr(out, VALUE_NATURAL_LANGUAGE, "attributes-natural-language", "en")
    writeStrAttr(out, VALUE_URI, "printer-uri", config.printerUri)
    writeStrAttr(out, VALUE_NAME_WITHOUT_LANG, "requesting-user-name", "Supernote")
    if (includeRequestedList) {
        listOf(
            "printer-state",
            "printer-state-reasons",
            "printer-is-accepting-jobs",
            "ipp-versions-supported",
            "operations-supported",
            "document-format-supported",
            "color-supported",
            "print-color-mode-supported",
            "pwg-raster-document-type-supported",
            "pwg-raster-document-resolution-supported",
            "pwg-raster-document-sheet-back",
            "urf-supported",
            "printer-resolution-supported",
            // PCLm (Mopria) may allow a higher resolution than URF; logged for now, not used to print.
            "pclm-source-resolution-supported",
            "pclm-source-resolution-default",
            "pclm-strip-height-preferred",
            "pclm-compression-method-preferred",
            // How the printer places a full-page raster, and its unprintable edges (1/100 mm).
            "print-scaling-supported",
            "print-scaling-default",
            "media-top-margin-supported",
            "media-bottom-margin-supported",
            "media-left-margin-supported",
            "media-right-margin-supported",
            "media-ready",
            "media-default",
            "media-supported",
            "media-col-ready",
            "sides-supported",
            "copies-supported",
        ).forEachIndexed { index, keyword ->
            writeStrAttr(out, VALUE_KEYWORD, if (index == 0) "requested-attributes" else "", keyword)
        }
    }
    out.writeByte(TAG_END.toInt())
    out.flush()
    return buf.toByteArray()
}

internal fun buildJobRequest(
    operation: Int,
    ippVersion: Int,
    config: PrinterConfig,
    format: PrintDocFormat,
    jobName: String,
    media: String,
    sides: String,
    useColor: Boolean,
    caps: PrinterCaps?,
    minimalAttributes: Boolean,
): ByteArray {
    val buf = ByteArrayOutputStream()
    val out = DataOutputStream(buf)

    out.writeShort(ippVersion)
    out.writeShort(operation)
    out.writeInt(requestIdSeq.getAndIncrement())

    // Operation attributes
    out.writeByte(TAG_OPERATION.toInt())
    writeStrAttr(out, VALUE_CHARSET, "attributes-charset", "utf-8")
    writeStrAttr(out, VALUE_NATURAL_LANGUAGE, "attributes-natural-language", "en")
    val uri = if (minimalAttributes && config.tls) {
        // On a minimal retry, use an ipp:// URI if the TLS printer rejects ipps://.
        "ipp://${config.host}:${config.port}${config.path}"
    } else {
        config.printerUri
    }
    writeStrAttr(out, VALUE_URI, "printer-uri", uri)
    writeStrAttr(out, VALUE_NAME_WITHOUT_LANG, "requesting-user-name", "Supernote")
    writeStrAttr(out, VALUE_NAME_WITHOUT_LANG, "job-name", jobName.ifBlank { "Supernote" })
    if (!minimalAttributes) {
        // Allow the printer to substitute supported values for nonessential job attributes.
        writeBoolAttr(out, "ipp-attribute-fidelity", false)
    }
    // Encode document-format with the mimeMediaType tag (0x49).
    writeStrAttr(out, VALUE_MIME_MEDIA_TYPE, "document-format", format.mimeType)

    // Include supported job template attributes only outside minimal mode.
    if (!minimalAttributes) {
        val jobAttrs = ByteArrayOutputStream()
        val jobOut = DataOutputStream(jobAttrs)

        // The client already repeats raster pages for each copy. Omit copies to avoid duplication.
        if (format == PrintDocFormat.PDF && caps?.supportsCopies == true) {
            writeIntAttr(jobOut, "copies", 1)
        }

        val matchedMedia = resolveSupportedMedia(media, caps)
        if (matchedMedia != null) {
            writeStrAttr(jobOut, VALUE_KEYWORD, "media", matchedMedia)
        }

        val supportedSides = caps?.sides.orEmpty()
        val canSendSides = when {
            sides.isBlank() -> false
            supportedSides.isNotEmpty() -> sides in supportedSides
            else -> sides != "one-sided"
        }
        if (canSendSides) {
            writeStrAttr(jobOut, VALUE_KEYWORD, "sides", sides)
        }

        val colorModes = caps?.printColorModes.orEmpty()
        if (colorModes.isNotEmpty()) {
            val wantedMode = if (useColor) "color" else "monochrome"
            val matchedMode = colorModes.firstOrNull { it.equals(wantedMode, ignoreCase = true) }
            if (matchedMode != null) {
                writeStrAttr(jobOut, VALUE_KEYWORD, "print-color-mode", matchedMode)
            }
        }

        jobOut.flush()
        val jobBytes = jobAttrs.toByteArray()
        if (jobBytes.isNotEmpty()) {
            out.writeByte(TAG_JOB.toInt())
            out.write(jobBytes)
        }
    }

    out.writeByte(TAG_END.toInt())
    out.flush()
    return buf.toByteArray()
}

private fun resolveSupportedMedia(requested: String, caps: PrinterCaps?): String? {
    if (requested.isBlank()) return null
    val supported = caps?.mediaSupported.orEmpty()
    if (supported.isEmpty()) return requested
    supported.firstOrNull { it.equals(requested, ignoreCase = true) }?.let { return it }
    // Match media by prefix, e.g. iso_a4 matches iso_a4_210x297mm.
    val prefix = requested.substringBeforeLast('_')
    if (prefix.contains('_')) {
        supported.firstOrNull { it.startsWith(prefix, ignoreCase = true) }?.let { return it }
    }
    // Omit a requested medium if the printer's supported list excludes it.
    return null
}

// ── RFC 8010 IPP Response Parser ───────────────────────

internal data class ParsedIppMessage(
    val versionMajor: Int,
    val versionMinor: Int,
    val statusCode: Int,
    val attributes: Map<String, List<Pair<Int, ByteArray>>>,
    val unsupportedAttributes: Map<String, List<Pair<Int, ByteArray>>>,
    val statusMessage: String,
)

/** Keep the unsupported-attributes group (0x05) separate when parsing IPP responses. */
internal fun decodeIppMessage(body: ByteArray): ParsedIppMessage {
    val valid = LinkedHashMap<String, MutableList<Pair<Int, ByteArray>>>()
    val unsupported = LinkedHashMap<String, MutableList<Pair<Int, ByteArray>>>()
    require(body.size >= 9) { "IPP response header or end tag missing" }
    var ended = false
    val vMaj = body[0].toInt() and 0xFF
    val vMin = body[1].toInt() and 0xFF
    val status = readUnsignedShort(body, 2)

    var pos = 8
    var currentGroup = 0
    var previousName = ""
    var collectionDepth = 0
    var topCollectionName = ""
    var currentMemberName = ""
    var mediaColXDim: Int? = null
    var mediaColYDim: Int? = null
    var statusMsg = ""

    while (pos < body.size) {
        val tag = body[pos++].toInt() and 0xFF
        if (tag == TAG_END.toInt()) {
            ended = true
            break
        }
        if (tag < 0x10) {
            currentGroup = tag
            previousName = ""
            collectionDepth = 0
            topCollectionName = ""
            currentMemberName = ""
            continue
        }
        if (pos + 2 > body.size) break
        val nameLength = readUnsignedShort(body, pos)
        pos += 2
        if (pos + nameLength + 2 > body.size) break
        val rawName = if (nameLength > 0) String(body, pos, nameLength, Charsets.UTF_8) else ""
        pos += nameLength
        val valueLength = readUnsignedShort(body, pos)
        pos += 2
        if (pos + valueLength > body.size) break
        val valueBytes = body.copyOfRange(pos, pos + valueLength)
        pos += valueLength

        if (collectionDepth > 0) {
            when (tag) {
                VALUE_BEG_COLLECTION -> collectionDepth++
                VALUE_END_COLLECTION -> {
                    collectionDepth--
                    if (collectionDepth == 0) {
                        topCollectionName = ""
                        currentMemberName = ""
                    }
                }
                VALUE_MEMBER_ATTR_NAME -> {
                    currentMemberName = String(valueBytes, Charsets.UTF_8).trim()
                }
                VALUE_INTEGER.toInt() -> {
                    if (topCollectionName == "media-col-ready" && valueBytes.size == 4) {
                        when (currentMemberName) {
                            "x-dimension" -> if (mediaColXDim == null) mediaColXDim = readInt(valueBytes, 0)
                            "y-dimension" -> if (mediaColYDim == null) mediaColYDim = readInt(valueBytes, 0)
                        }
                    }
                }
            }
            continue
        }

        val name = if (nameLength > 0) rawName else previousName
        if (nameLength > 0) previousName = rawName

        if (tag == VALUE_BEG_COLLECTION) {
            collectionDepth = 1
            topCollectionName = if (currentGroup == TAG_UNSUPPORTED_GROUP) "" else name
            currentMemberName = ""
            continue
        }
        if (tag == VALUE_END_COLLECTION) continue

        if (name == "status-message" && statusMsg.isEmpty()) {
            statusMsg = decodeTextValue(tag, valueBytes)
        }

        val isOutOfBand = tag in 0x10..0x1F
        if (currentGroup == TAG_UNSUPPORTED_GROUP || isOutOfBand) {
            if (name.isNotEmpty()) {
                unsupported.getOrPut(name) { ArrayList() }.add(tag to valueBytes)
            }
            continue
        }

        if (name.isNotEmpty()) {
            valid.getOrPut(name) { ArrayList() }.add(tag to valueBytes)
        }
    }

    require(ended && collectionDepth == 0) { "Incomplete IPP attributes" }

    // Infer loaded media from media-col-ready dimensions if media-ready is absent.
    if (valid["media-ready"].isNullOrEmpty() && mediaColXDim != null && mediaColYDim != null) {
        mediaKeywordFromDimensions(mediaColXDim, mediaColYDim)?.let { inferred ->
            valid.getOrPut("media-ready") { ArrayList() }
                .add(VALUE_KEYWORD.toInt() to inferred.toByteArray(Charsets.UTF_8))
        }
    }

    return ParsedIppMessage(vMaj, vMin, status, valid, unsupported, statusMsg)
}

private fun decodeTextValue(tag: Int, bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    // textWithLanguage (0x35) / nameWithLanguage (0x36): [langLen:2][lang][strLen:2][str]
    if ((tag == VALUE_TEXT_WITH_LANG || tag == VALUE_NAME_WITH_LANG) && bytes.size >= 4) {
        val langLen = readUnsignedShort(bytes, 0)
        val strLenPos = 2 + langLen
        if (strLenPos + 2 <= bytes.size) {
            val strLen = readUnsignedShort(bytes, strLenPos)
            val strPos = strLenPos + 2
            if (strPos + strLen <= bytes.size) {
                return String(bytes, strPos, strLen, Charsets.UTF_8).trim()
            }
        }
    }
    return String(bytes, Charsets.UTF_8).trim()
}

/** IPP media-col dimensions use hundredths of a millimeter. A4 is 21000 × 29700. */
private fun mediaKeywordFromDimensions(xHundredthsMm: Int, yHundredthsMm: Int): String? {
    val w = minOf(xHundredthsMm, yHundredthsMm)
    val h = maxOf(xHundredthsMm, yHundredthsMm)
    fun near(actual: Int, targetMm: Int) = kotlin.math.abs(actual - targetMm * 100) <= 250
    return when {
        near(w, 210) && near(h, 297) -> "iso_a4_210x297mm"
        near(w, 148) && near(h, 210) -> "iso_a5_148x210mm"
        near(w, 105) && near(h, 148) -> "iso_a6_105x148mm"
        near(w, 250) && near(h, 353) -> "iso_b4_250x353mm"
        near(w, 176) && near(h, 250) -> "iso_b5_176x250mm"
        near(w, 257) && near(h, 364) -> "jis_b4_257x364mm"
        near(w, 182) && near(h, 257) -> "jis_b5_182x257mm"
        near(w, 216) && near(h, 279) -> "na_letter_8.5x11in"
        else -> null
    }
}

internal fun decodeCaps(endpoint: PrinterConfig, parsed: ParsedIppMessage): PrinterCaps {
    val attrs = parsed.attributes
    fun strings(name: String): List<String> = attrs[name].orEmpty()
        .map { decodeTextValue(it.first, it.second) }
        .filter { it.isNotEmpty() }

    fun boolAttr(name: String): Boolean? = attrs[name]?.firstOrNull()
        ?.takeIf { it.first == VALUE_BOOLEAN.toInt() && it.second.size == 1 }
        ?.let { it.second[0].toInt() != 0 }

    fun resolutionsAttr(name: String): List<Int> = attrs[name].orEmpty()
        .filter { it.first == VALUE_RESOLUTION.toInt() && it.second.size == 9 }
        .mapNotNull { (_, v) ->
            val x = readInt(v, 0)
            val y = readInt(v, 4)
            val unit = v[8].toInt() and 0xFF
            val dpiX = when (unit) {
                RESOLUTION_DPI -> x
                RESOLUTION_DPCM -> Math.round(x * 2.54f)
                else -> -1
            }
            val dpiY = when (unit) {
                RESOLUTION_DPI -> y
                RESOLUTION_DPCM -> Math.round(y * 2.54f)
                else -> -1
            }
            // Accept equal horizontal and vertical resolutions such as 300×300 or 600×600.
            if (dpiX > 0 && kotlin.math.abs(dpiX - dpiY) <= 2) dpiX else null
        }
        .distinct()
        .sorted()

    val operations = attrs["operations-supported"].orEmpty()
        .filter { (it.first == VALUE_ENUM.toInt() || it.first == VALUE_INTEGER.toInt()) && it.second.size == 4 }
        .map { readInt(it.second, 0) }
        .toSet()

    val copiesSupported = attrs["copies-supported"].orEmpty().any { (tag, v) ->
        when {
            tag == VALUE_RANGE_OF_INTEGER.toInt() && v.size == 8 -> readInt(v, 4) >= 1
            tag == VALUE_INTEGER.toInt() && v.size == 4 -> readInt(v, 0) >= 1
            else -> false
        }
    }

    val state = attrs["printer-state"]?.firstOrNull()
        ?.takeIf { it.second.size == 4 }
        ?.let { readInt(it.second, 0) }

    // Keep only valid PWG type names.
    val pwgTypes = strings("pwg-raster-document-type-supported").filter { token ->
        val lower = token.lowercase()
        lower.startsWith("sgray_") || lower.startsWith("srgb_") ||
            lower.startsWith("black_") || lower.startsWith("rgb_") ||
            lower.startsWith("adobe-rgb_") || lower.startsWith("cmyk_")
    }

    val urfRaw = strings("urf-supported")
        .flatMap { it.split(',') }
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    val mediaReady = strings("media-ready").firstOrNull()
        ?: strings("media-default").firstOrNull()

    fun integers(name: String): List<Int> = attrs[name].orEmpty()
        .filter { it.first == VALUE_INTEGER.toInt() && it.second.size == 4 }
        .map { readInt(it.second, 0) }

    val margins = listOf("top", "bottom", "left", "right")
        .associateWith { integers("media-$it-margin-supported") }
        .filterValues { it.isNotEmpty() }

    return PrinterCaps(
        endpoint = endpoint,
        ippVersions = strings("ipp-versions-supported"),
        operationsSupported = operations,
        documentFormats = strings("document-format-supported"),
        media = mediaReady?.let { PrinterMedia(it, it) },
        mediaSupported = strings("media-supported"),
        colorSupported = boolAttr("color-supported"),
        printColorModes = strings("print-color-mode-supported"),
        pwgTypes = pwgTypes,
        pwgResolutions = resolutionsAttr("pwg-raster-document-resolution-supported"),
        pwgSheetBack = strings("pwg-raster-document-sheet-back").firstOrNull(),
        urfTokens = urfRaw,
        urfResolutions = urfResolutions(urfRaw),
        printerResolutions = resolutionsAttr("printer-resolution-supported"),
        pclmResolutions = resolutionsAttr("pclm-source-resolution-supported"),
        pclmResolutionDefault = resolutionsAttr("pclm-source-resolution-default").firstOrNull(),
        pclmStripHeight = integers("pclm-strip-height-preferred").firstOrNull(),
        pclmCompression = strings("pclm-compression-method-preferred"),
        printScaling = strings("print-scaling-supported"),
        printScalingDefault = strings("print-scaling-default").firstOrNull(),
        mediaMargins = margins,
        sides = strings("sides-supported"),
        supportsCopies = copiesSupported,
        acceptingJobs = boolAttr("printer-is-accepting-jobs"),
        state = state,
        stateReasons = strings("printer-state-reasons"),
    )
}

internal fun urfResolutions(urfTokens: List<String>): List<Int> {
    return urfTokens
        .filter { it.startsWith("RS", ignoreCase = true) && it.length > 2 }
        .flatMap { token ->
            token.substring(2).split('-', '/', '_').mapNotNull { it.trim().toIntOrNull() }
        }
        .filter { it > 0 }
        .distinct()
        .sorted()
}

private fun readUnsignedShort(data: ByteArray, offset: Int): Int =
    ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

private fun readInt(data: ByteArray, offset: Int): Int =
    ((data[offset].toInt() and 0xFF) shl 24) or
        ((data[offset + 1].toInt() and 0xFF) shl 16) or
        ((data[offset + 2].toInt() and 0xFF) shl 8) or
        (data[offset + 3].toInt() and 0xFF)

private fun writeStrAttr(out: DataOutputStream, tag: Byte, name: String, value: String) {
    val nb = name.toByteArray(Charsets.UTF_8)
    val vb = value.toByteArray(Charsets.UTF_8)
    out.writeByte(tag.toInt())
    out.writeShort(nb.size)
    out.write(nb)
    out.writeShort(vb.size)
    out.write(vb)
}

private fun writeIntAttr(out: DataOutputStream, name: String, value: Int) {
    val nb = name.toByteArray(Charsets.UTF_8)
    out.writeByte(VALUE_INTEGER.toInt())
    out.writeShort(nb.size)
    out.write(nb)
    out.writeShort(4)
    out.writeInt(value)
}

private fun writeBoolAttr(out: DataOutputStream, name: String, value: Boolean) {
    val nb = name.toByteArray(Charsets.UTF_8)
    out.writeByte(VALUE_BOOLEAN.toInt())
    out.writeShort(nb.size)
    out.write(nb)
    out.writeShort(1)
    out.writeByte(if (value) 1 else 0)
}
