package me.laumss.docucraft.print

import me.laumss.docucraft.common.AppLog

private const val TAG = "PrintTarget"

internal fun mediaPaperName(keyword: String): String? {
    val value = keyword.lowercase()
    return when {
        value.contains("iso_a4") -> "A4"
        value.contains("iso_a5") -> "A5"
        value.contains("iso_a6") -> "A6"
        value.contains("jis_b4") -> "B4J"
        value.contains("jis_b5") -> "B5J"
        value.contains("iso_b4") -> "B4"
        value.contains("iso_b5") -> "B5"
        value.contains("na_letter") -> null
        else -> null
    }
}

/** Print target derived from the printer's driverless capabilities. */
internal class PrintTarget(
    val endpoint: IppPrintClient.PrinterConfig,
    val caps: IppPrintClient.PrinterCaps?,
    val hints: IppPrinterDiscovery.DiscoveryHints?,
    val primaryFormat: IppPrintClient.PrintDocFormat,
    val color: Boolean,
    val colorKnown: Boolean,
) {
    val sheetBack: PwgRasterEncoder.SheetBack
        get() = caps?.sheetBackFor(hints)
            ?: PwgRasterEncoder.parseSheetBack(null, hints?.urfTokens.orEmpty())

    fun dpi(requested: Int): Int = dpiFor(primaryFormat, requested)

    fun dpiFor(format: IppPrintClient.PrintDocFormat, requested: Int): Int {
        val resolutions = caps?.resolutionsFor(format, hints)
            ?: if (format == IppPrintClient.PrintDocFormat.APPLE_URF) {
                IppPrintClient.parseUrfResolutions(hints?.urfTokens.orEmpty())
            } else emptyList()
        return if (resolutions.isEmpty() || requested in resolutions) requested
        else resolutions.filter { it <= requested }.maxOrNull() ?: resolutions.first()
    }

    fun acceptsColor(format: IppPrintClient.PrintDocFormat): Boolean =
        caps?.acceptsColorFor(format, hints) ?: hints?.color ?: color

    fun pixelMode(format: IppPrintClient.PrintDocFormat, wantColor: Boolean): PwgRasterEncoder.PixelMode =
        caps?.pixelModeFor(format, wantColor, hints)
            ?: if (wantColor) PwgRasterEncoder.PixelMode.SRGB_8 else PwgRasterEncoder.PixelMode.SGRAY_8
}

private fun discoveryHintsWithSaved(ctx: android.content.Context, config: IppPrintClient.PrinterConfig): IppPrinterDiscovery.DiscoveryHints? {
    IppPrinterDiscovery.hintsFor(config.host, config.port)?.let { return it }
    val saved = IppPrinterDiscovery.getDefaultPrinter(ctx)?.takeIf { it.key == config.key } ?: return null
    val formats = saved.formats.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    val urf = saved.urf.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    return IppPrinterDiscovery.DiscoveryHints(
        formats = formats,
        urfTokens = urf,
        color = saved.color,
        path = saved.path.takeIf { it.isNotBlank() },
        tlsSupported = saved.tlsSupported,
    )
}

internal fun printTargetFor(
    ctx: android.content.Context,
    config: IppPrintClient.PrinterConfig,
    caps: IppPrintClient.PrinterCaps?,
    requestedDpi: Int = PrintSession.PRINT_DPI_FAST,
    allowPdfPromotion: Boolean = false,
): PrintTarget {
    // Validate-Job can succeed for a stopped, paperless printer. Check before rendering.
    caps?.requireAcceptingJobs()
    val hints = discoveryHintsWithSaved(ctx, config)
    val endpoint = caps?.endpoint ?: config
    val primaryFormat = (caps?.candidateFormats(hints, requestedDpi, allowPdfPromotion)
        ?: listOf(IppPrintClient.PrintDocFormat.PWG_RASTER)).first()
    val fromIpp = caps?.acceptsColorFor(primaryFormat, hints)
    val fromTxt = hints?.color
    // Use monochrome when no source reports color support.
    val color = fromIpp ?: fromTxt ?: false
    val target = PrintTarget(
        endpoint = endpoint,
        caps = caps,
        hints = hints,
        primaryFormat = primaryFormat,
        color = color,
        colorKnown = fromIpp != null || fromTxt != null,
    )
    AppLog.i(
        TAG,
        "print target ${endpoint.printerUri}: format=${primaryFormat.mimeType} " +
            "requestedDpi=$requestedDpi effectiveDpi=${target.dpi(requestedDpi)} " +
            "color=$color (ipp=$fromIpp txt=$fromTxt) " +
            "rasterRes=${caps?.resolutionsFor(primaryFormat, hints)} back=${target.sheetBack}",
    )
    return target
}
