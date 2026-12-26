package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.settings.*

/** Two columns of illustrated built-in presets plus saved custom styles and a save button below. */
internal object PresetColumn {
    fun activeLabel(mode: Mode, prefs: AppSettings): String {
        fun t(key: String) = Strings.t(key)
        return when (mode) {
            Mode.REFLOW, Mode.BILINGUAL_PDF -> {
                val key = prefs.convert.activePresetKey()
                prefs.convert.customStyles.firstOrNull { it.id == key }?.name ?: t("preset_$key")
            }
            Mode.PDF_RASTER -> {
                val key = prefs.pdf.activePresetKey()
                prefs.pdf.customStyles.firstOrNull { it.id == key }?.name ?: t("pdf_preset_${PdfPreset.of(key).key}")
            }
            Mode.COMIC -> t("tab_comic")
            Mode.IMAGE_PDF -> t("tab_images")
            Mode.BILINGUAL_TXT -> t("tab_bilingual")
        }
    }

    private data class Entry(
        val glyph: String?,
        val title: String,
        val desc: String,
        val active: Boolean,
        val framed: Boolean = true,
        val onClick: () -> Unit,
        val onLongClick: (() -> Unit)? = null,
    )

    fun build(
        ctx: Context,
        mode: Mode,
        settings: AppSettings,
        landscape: Boolean,
        onSelectReflow: (String) -> Unit,
        onSaveCustom: (Int) -> Unit,
        onEditCustom: (String) -> Unit,
        onSelectPdf: (String) -> Unit,
        onComicDirection: (Boolean) -> Unit,
        onComicHandling: (SpreadHandling) -> Unit,
    ): View? {
        fun t(key: String, vararg args: Any) = Strings.t(key, *args)
        fun saveEntry(slot: Int) = Entry(
            glyph = null,
            title = "＋ " + t("preset_save_current"),
            desc = "",
            active = false,
            framed = false,
            onClick = { onSaveCustom(slot) },
        )

        val gridSize: Int
        val entries: List<Entry> = when (mode) {
            Mode.REFLOW, Mode.BILINGUAL_PDF -> {
                val activeKey = settings.convert.activePresetKey()
                val builtins = builtinReflowPresets.map { preset ->
                    val key = if (mode == Mode.BILINGUAL_PDF && preset == "vertical") BILINGUAL_COLUMNS else preset
                    Entry(
                        glyph = if (key == BILINGUAL_COLUMNS) "columns" else key,
                        title = t("preset_$key"),
                        desc = t("preset_desc_$key"),
                        active = activeKey == key,
                        onClick = { onSelectReflow(key) },
                    )
                }
                val customs = settings.convert.customStyles.map { style ->
                    Entry(
                        glyph = null,
                        title = style.name,
                        desc = style.desc.ifBlank { t("preset_desc_custom") },
                        active = activeKey == style.id,
                        onClick = { onSelectReflow(style.id) },
                        onLongClick = { onEditCustom(style.id) },
                    )
                }
                gridSize = builtins.size
                if (customs.size < reflowCustomSlots) builtins + customs + saveEntry(customs.size)
                else builtins + customs
            }
            Mode.PDF_RASTER -> {
                val activeKey = settings.pdf.activePresetKey()
                val builtins = PdfPreset.entries.map { preset ->
                    Entry(
                        glyph = preset.key,
                        title = t("pdf_preset_${preset.key}"),
                        desc = t("pdf_preset_desc_${preset.key}"),
                        active = activeKey == preset.key,
                        onClick = { onSelectPdf(preset.key) },
                    )
                }
                val customs = settings.pdf.customStyles.map { style ->
                    Entry(
                        glyph = null,
                        title = style.name,
                        desc = style.desc.ifBlank { t("preset_desc_custom") },
                        active = activeKey == style.id,
                        onClick = { onSelectPdf(style.id) },
                        onLongClick = { onEditCustom(style.id) },
                    )
                }
                gridSize = builtins.size
                if (customs.size < pdfCustomSlots) builtins + customs + saveEntry(customs.size)
                else builtins + customs
            }
            Mode.COMIC -> {
                gridSize = 0
                val c = settings.comic
                val handling = c.handling()
                listOf(
                    Entry("rtl", t("comic_rtl"), t("comic_desc_rtl"), c.rtl, onClick = { onComicDirection(true) }),
                    Entry("ltr", t("comic_ltr"), t("comic_desc_ltr"), !c.rtl, onClick = { onComicDirection(false) }),
                    Entry("keep", t("comic_handling_keep"), t("comic_desc_keep"), handling == SpreadHandling.KEEP,
                        onClick = { onComicHandling(SpreadHandling.KEEP) }),
                    Entry("merge", t("comic_handling_merge"), t("comic_desc_merge"), handling == SpreadHandling.MERGE,
                        onClick = { onComicHandling(SpreadHandling.MERGE) }),
                    Entry("split", t("comic_handling_split"), t("comic_desc_split"), handling == SpreadHandling.SPLIT,
                        onClick = { onComicHandling(SpreadHandling.SPLIT) }),
                )
            }
            Mode.IMAGE_PDF, Mode.BILINGUAL_TXT -> return null
        }

        fun dp(n: Int) = HcScale.dp(ctx, n)
        val gap = dp(6)
        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val heading = TextView(ctx).apply {
            text = t(when (mode) {
                Mode.PDF_RASTER -> "page_presets"
                Mode.COMIC -> "comic_presets"
                else -> "layout_presets"
            })
            textSize = HcScale.sp(ctx, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        val headerHeight = dp(if (landscape) 28 else 34)
        column.addView(heading, LinearLayout.LayoutParams(-1, headerHeight))
        column.addView(View(ctx).apply { setBackgroundColor(Color.GRAY) }, LinearLayout.LayoutParams(-1, 1))
        fun section(key: String) {
            column.addView(TextView(ctx).apply {
                text = t(key)
                textSize = HcScale.sp(ctx, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.BLACK)
                gravity = Gravity.BOTTOM
            }, LinearLayout.LayoutParams(-1, dp(if (landscape) 24 else 32)))
        }
        fun addRow(items: List<Entry>, height: Int, horizontal: Boolean = false) {
            val row = LinearLayout(ctx).apply { isBaselineAligned = false }
            items.forEachIndexed { i, entry ->
                row.addView(tile(ctx, entry, framed = true, horizontal = horizontal),
                    LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = gap })
            }
            column.addView(row, LinearLayout.LayoutParams(-1, dp(height)).apply { topMargin = gap })
        }
        if (mode == Mode.COMIC) {
            section("comic_direction")
            addRow(entries.take(2), if (landscape) 62 else 82)
            section("comic_handling")
            entries.drop(2).forEach {
                addRow(listOf(it), if (landscape) 44 else 54, horizontal = true)
            }
        } else {
            entries.take(gridSize).chunked(2).forEach { addRow(it, if (landscape) 62 else 84) }
            entries.drop(gridSize).forEach { entry ->
                column.addView(tile(ctx, entry, framed = entry.framed),
                    LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = gap })
            }
        }
        return ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(column)
        }
    }

    private fun tile(ctx: Context, entry: Entry, framed: Boolean, horizontal: Boolean = false): View {
        fun dp(n: Int) = HcScale.dp(ctx, n)
        fun label(value: String, bold: Boolean, size: Float) = TextView(ctx).apply {
            text = value
            textSize = HcScale.sp(ctx, size)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        return PresetTile(ctx, framed).apply {
            isSelected = entry.active
            contentDescription = if (entry.desc.isEmpty()) entry.title else "${entry.title} · ${entry.desc}"
            if (horizontal) orientation = LinearLayout.HORIZONTAL
            val pad = dp(5)
            val side = if (horizontal || entry.glyph == null) dp(15) else pad
            setPadding(side, pad, side, pad)
            if (entry.glyph != null) {
                addView(PresetGlyph(ctx, entry.glyph), LinearLayout.LayoutParams(if (horizontal) dp(32) else -1, -2).apply {
                    if (horizontal) marginEnd = dp(10) else bottomMargin = dp(3)
                })
            }
            val title = label(entry.title, entry.active, 14f)
            if (entry.glyph != null) {
                title.setAutoSizeTextTypeUniformWithConfiguration(
                    (title.textSize * .72f).toInt(), title.textSize.toInt(), 1, TypedValue.COMPLEX_UNIT_PX)
            }
            if (horizontal) title.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(-1, -2))
            if (entry.glyph == null && entry.desc.isNotEmpty()) {
                addView(label(entry.desc, false, 11.5f).apply { setTextColor(Color.BLACK) })
            }
            setOnClickListener { entry.onClick() }
            entry.onLongClick?.let { action -> setOnLongClickListener { action(); true } }
        }
    }
}
