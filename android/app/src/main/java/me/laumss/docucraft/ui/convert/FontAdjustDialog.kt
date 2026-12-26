package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.settings.ConvertPrefs
import me.laumss.docucraft.ui.widgets.HcWidgets
import java.io.File

internal enum class FontSlot(val labelKey: String, val path: (ConvertPrefs) -> String) {
    MAIN("main_font", ConvertPrefs::fontPath),
    SANS("font_sans", ConvertPrefs::sans),
    KAI("font_kai_mono", ConvertPrefs::kai);

    fun select(prefs: ConvertPrefs, path: String) = when (this) {
        MAIN -> prefs.copy(fontPath = path)
        SANS -> prefs.copy(sans = path)
        KAI -> prefs.copy(kai = path)
    }
}

/** Font choices take effect immediately. Done returns to the detail view. */
internal class FontAdjustDialog(
    private val ctx: Context,
    prefs: ConvertPrefs,
    private val onPick: (FontSlot) -> Unit,
    private val onClose: () -> Unit,
) {
    private fun dp(v: Int) = HcScale.dp(ctx, v)
    private fun t(key: String) = Strings.t(key)
    private val valueLabels = mutableMapOf<FontSlot, TextView>()

    private fun fontName(path: String) = File(path).nameWithoutExtension.ifBlank { t("system_default") }

    fun refresh(prefs: ConvertPrefs) {
        for ((slot, label) in valueLabels) label.text = fontName(slot.path(prefs))
    }

    private val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        FontSlot.entries.forEach { slot ->
            val label = t(slot.labelKey)
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                contentDescription = label
                setOnClickListener { onPick(slot) }
                addView(TextView(ctx).apply {
                    text = label
                    textSize = HcScale.sp(ctx, 16.5f)
                    setTextColor(Color.BLACK)
                    typeface = Typeface.DEFAULT_BOLD
                })
                val value = HcWidgets.underlinedTextLink(ctx, fontName(slot.path(prefs))) { onPick(slot) }.apply {
                    textSize = HcScale.sp(ctx, 15.5f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    gravity = Gravity.END
                }
                valueLabels[slot] = value
                addView(value, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16) })
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    val view: FrameLayout = conversionOptionCard(ctx, t("font_adjust"), body, onClose, t("done"), onClose)
}
