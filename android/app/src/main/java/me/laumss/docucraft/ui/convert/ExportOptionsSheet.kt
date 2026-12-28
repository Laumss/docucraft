package me.laumss.docucraft.ui.convert

import me.laumss.docucraft.host.STANDALONE
import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.convert.usesBookSpread
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.ConvertPrefs
import me.laumss.docucraft.ui.widgets.HcWidgets
import java.io.File

/**
 * Pre-export confirmation sheet triggered by the top-right Generate button.
 * Collects export-time options:
 * - Bilingual: output format (PDF / TXT, independent of the layout preset)
 * - Reflow & Bilingual PDF: Bookmarks, Footer progress, Page background, Black bg / White text,
 *   Chinese script conversion, Ruling lines, plus OCR / Ignore text layer for PDF sources
 * - PDF Raster: Auto trim, OCR, Ignore text layer, Black bg / White text, Bookmarks
 */
internal class ExportOptionsSheet(
    private val ctx: Context,
    private val mode: Mode,
    private val item: ConversionItem?,
    private val readSettings: () -> AppSettings,
    private val onUpdateSettings: (AppSettings) -> Unit,
    private val onChangeItem: (ConversionItem) -> Unit,
    private val onPickBackground: () -> Unit,
    private val onCancel: () -> Unit,
    private val onConfirm: () -> Unit,
) {
    private fun dp(v: Int) = HcScale.dp(ctx, v)
    private fun t(key: String) = Strings.t(key)

    private var currentItem: ConversionItem? = item
    private var currentMode: Mode = mode
    private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    val view: FrameLayout = conversionOptionCard(
        ctx, t("export_options_title"), body, onCancel, t("export_confirm"), onConfirm, t("export_back"),
    )

    init { rebuildBody() }

    fun refresh() = rebuildBody()

    private fun edit(apply: AppSettings.() -> AppSettings) {
        onUpdateSettings(readSettings().apply())
        rebuildBody()
    }

    private fun editItem(ocr: Boolean, ignoreText: Boolean, nextMode: Mode = currentMode) {
        val it = currentItem ?: return
        val updated = ConversionItem(it.paths, nextMode, it.scope, ocr, ignoreText)
        currentItem = updated
        currentMode = nextMode
        onChangeItem(updated)
        rebuildBody()
    }

    private fun twoColRow(left: View, right: View?, align: Int = Gravity.BOTTOM): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = align
        setPadding(0, dp(8), 0, dp(8))
        addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(24)
        })
        addView(right ?: View(ctx), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun addBackgroundRows(c: ConvertPrefs) {
        body.addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(HcWidgets.plusRow(ctx, t("page_background")) {
                HcWidgets.dismissAllSelectPopups()
                onPickBackground()
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(HcWidgets.underlinedTextLink(ctx, t("restore_white")) {
                edit { copy(convert = convert.copy(background = "", backgroundName = "")) }
            })
        }, LinearLayout.LayoutParams(-1, -2))
        body.addView(TextView(ctx).apply {
            text = if (c.background.isBlank()) t("white_bg") else c.backgroundName.ifBlank { File(c.background).name }
            textSize = HcScale.sp(ctx, 13f)
            setTextColor(Color.BLACK)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(dp(38), dp(4), 0, dp(8))
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun outputFormat(): View {
        val formats = listOf(Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT)
        return HcWidgets.selectField(ctx, t("bi_output"), listOf("PDF", "TXT"), formats.indexOf(currentMode)) { index ->
            currentItem?.let { editItem(it.ocr, it.ignoreText, formats[index]) }
        }
    }

    private fun rebuildBody() {
        body.removeAllViews()
        val settings = readSettings()
        val isPdfSource = currentItem?.pdfSource == true
        if (isPdfSource && (currentMode == Mode.BILINGUAL_PDF || currentMode == Mode.BILINGUAL_TXT)) {
            body.addView(TextView(ctx).apply {
                text = t("bi_review_pdf")
                textSize = HcScale.sp(ctx,15f)
                setTextColor(Color.BLACK)
                setPadding(0,dp(8),0,dp(12))
            })
        }

        when (currentMode) {
            Mode.REFLOW, Mode.BILINGUAL_PDF -> {
                val c = settings.convert
                addBackgroundRows(c)
                val zhCodes = listOf("none", "s2t", "t2s")
                val zhField = HcWidgets.selectField(ctx, t("zh_convert"),
                    listOf(t("zh_original"), t("zh_s2t"), t("zh_t2s")),
                    zhCodes.indexOf(c.zhConvert).coerceAtLeast(0)) { i ->
                    HcWidgets.dismissAllSelectPopups()
                    edit { copy(convert = convert.copy(zhConvert = zhCodes[i])) }
                }
                val rulingCodes = listOf("none", "dotted", "dashed")
                val rulingField = HcWidgets.selectField(ctx, t("ruling"),
                    rulingCodes.map { t("ruling_$it") },
                    rulingCodes.indexOf(c.ruling).coerceAtLeast(0)) { i ->
                    HcWidgets.dismissAllSelectPopups()
                    edit { copy(convert = convert.copy(ruling = rulingCodes[i])) }
                }
                body.addView(twoColRow(zhField, rulingField))
                body.addView(twoColRow(
                    supernoteSwitchRow(ctx, t("bookmarks"), c.bookmarks) { v -> edit { copy(convert = convert.copy(bookmarks = v)) } },
                    supernoteSwitchRow(ctx, t("footer_progress"), c.footer) { v -> edit { copy(convert = convert.copy(footer = v)) } },
                ))
                if (!STANDALONE && isPdfSource && currentItem != null) {
                    val it = currentItem!!
                    body.addView(twoColRow(
                        supernoteSwitchRow(ctx, t("pdf_ocr"), it.ocr) { v -> editItem(v, it.ignoreText) },
                        supernoteSwitchRow(ctx, t("pdf_ignore_text"), it.ignoreText) { v -> editItem(it.ocr, v) },
                    ))
                }
                val darkMode = supernoteSwitchRow(ctx, t("white_text"), c.white) { v ->
                    edit { copy(convert = convert.copy(white = v)) }
                }
                if (isPdfSource) {
                    body.addView(if (currentMode == Mode.BILINGUAL_PDF) twoColRow(darkMode, outputFormat(), Gravity.TOP) else darkMode)
                } else {
                    val spread = settings.usesBookSpread(currentMode)
                    val columns = currentMode == Mode.BILINGUAL_PDF && settings.translate.columns
                    val rotated = if (columns) settings.translate.landscape else c.textLandscape
                    val landscape = supernoteSwitchRow(ctx, t("page_landscape"), !spread && rotated) { v ->
                        if (columns) edit { copy(translate = translate.copy(landscape = v)) }
                        else edit { copy(convert = convert.copy(textLandscape = v)) }
                    }
                    if (spread) {
                        landscape.setOnClickListener(null)
                        landscape.isClickable = false
                        landscape.isEnabled = false
                        landscape.alpha = .4f
                    }
                    body.addView(twoColRow(darkMode, landscape))
                    if (currentMode == Mode.BILINGUAL_PDF) body.addView(twoColRow(outputFormat(), null))
                }
            }
            Mode.PDF_RASTER -> {
                val p = settings.pdf
                val it = currentItem
                if (!STANDALONE && it != null) {
                    body.addView(twoColRow(
                        supernoteSwitchRow(ctx, t("pdf_ocr"), it.ocr) { v -> editItem(v, it.ignoreText) },
                        supernoteSwitchRow(ctx, t("pdf_ignore_text"), it.ignoreText) { v -> editItem(it.ocr, v) },
                    ))
                }
                body.addView(twoColRow(
                    supernoteSwitchRow(ctx, t("white_text"), p.white) { v -> edit { copy(pdf = pdf.copy(white = v)) } },
                    supernoteSwitchRow(ctx, t("pdf_trim_white"), p.trim) { v -> edit { copy(pdf = pdf.withTrim(v)) } },
                ))
                body.addView(twoColRow(
                    supernoteSwitchRow(ctx, t("bookmarks"), settings.convert.bookmarks) { v ->
                        edit { copy(convert = convert.copy(bookmarks = v)) }
                    },
                    null,
                ))
            }
            Mode.BILINGUAL_TXT -> {
                if (!STANDALONE && isPdfSource && currentItem != null) {
                    val it = currentItem!!
                    body.addView(twoColRow(
                        supernoteSwitchRow(ctx, t("pdf_ocr"), it.ocr) { v -> editItem(v, it.ignoreText) },
                        supernoteSwitchRow(ctx, t("pdf_ignore_text"), it.ignoreText) { v -> editItem(it.ocr, v) },
                    ))
                }
                body.addView(twoColRow(outputFormat(), null))
            }
            Mode.COMIC, Mode.IMAGE_PDF -> {
                body.addView(TextView(ctx).apply {
                    text = t("export_no_extra")
                    textSize = HcScale.sp(ctx, 15.5f)
                    setTextColor(Color.DKGRAY)
                    setPadding(0, dp(10), 0, dp(10))
                })
            }
        }
    }
}
