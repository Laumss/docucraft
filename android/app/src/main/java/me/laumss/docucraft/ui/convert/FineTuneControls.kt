package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.ui.widgets.HcSwitchMark
import me.laumss.docucraft.ui.widgets.HcWidgets
import me.laumss.docucraft.ui.widgets.VerticalSpacing
import me.laumss.docucraft.ui.widgets.tabCards
import kotlin.math.roundToInt

/** Parameter cells share a single slider or choice strip below the matrix. */
internal object FineTuneMatrix {
    private sealed class ControlSpec(val item: FineTuneItem, val label: String) {
        class Range(
            item: FineTuneItem,
            label: String,
            val value: Int,
            val range: IntRange,
            val format: (Int) -> String,
            val onChange: (Int) -> Unit,
        ) : ControlSpec(item, label)

        class Choice(
            item: FineTuneItem,
            label: String,
            val options: List<String>,
            val selected: Int,
            val onSelect: (Int) -> Unit,
        ) : ControlSpec(item, label)

        class NoteSize(item: FineTuneItem, label: String, val area: Choice, val gap: Choice) :
            ControlSpec(item, label)

        class Toggle(
            item: FineTuneItem,
            label: String,
            val checked: Boolean,
            val onToggle: (Boolean) -> Unit,
        ) : ControlSpec(item, label)
    }

    fun build(
        ctx: Context,
        mode: Mode,
        a5: Boolean,
        selectedItem: FineTuneItem?,
        readSettings: () -> AppSettings,
        edit: (Boolean, AppSettings.() -> AppSettings) -> Unit,
        onSelectItem: (FineTuneItem) -> Unit,
        onTracking: (Boolean) -> Unit,
        columns: Int,
        sharedHost: FrameLayout? = null,
    ): LinearLayout {
        fun dp(v: Int) = HcScale.dp(ctx, v)
        fun t(key: String) = Strings.t(key)

        val settings = readSettings()
        val items = FineTune.items(mode, settings, a5)
        val specs = items.map { specOf(it, settings, mode, ::t, edit) }

        val selectable = specs.filterNot { it is ControlSpec.Toggle }
        val activeSpec = selectable.firstOrNull { it.item == selectedItem } ?: selectable.firstOrNull()

        val colCount = columns.coerceIn(1, 3)
        val padX = if (colCount == 1) dp(14) else dp(22)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(padX, dp(12), padX, dp(8))
        }

        val colGap = dp(18)
        val rowGap = dp(8)
        val activeValueViews = mutableMapOf<FineTuneItem, TextView>()
        val rows = specs.chunked(colCount)
        rows.forEachIndexed { rowIdx, group ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (col in 0 until colCount) {
                val spec = group.getOrNull(col)
                val cell: View = if (spec == null) {
                    View(ctx)
                } else {
                    val isActive = activeSpec != null && spec.item == activeSpec.item
                    buildCell(ctx, spec, isActive, onSelectItem)?.also { (view, valueTv) ->
                        if (valueTv != null) activeValueViews[spec.item] = valueTv
                    }?.first ?: View(ctx)
                }
                row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (col > 0) marginStart = colGap
                })
            }
            root.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (rowIdx > 0) topMargin = rowGap
            })
        }

        // 2. Single Full-Width Shared Supernote Precision Slider (or Choice Bar)
        val stacked = colCount == 1
        sharedHost?.removeAllViews()
        if (activeSpec != null) {
            val shared = when (activeSpec) {
                is ControlSpec.Range -> buildSharedSlider(ctx, activeSpec, activeValueViews[activeSpec.item], onTracking, stacked)
                is ControlSpec.Choice -> buildSharedChoice(ctx, activeSpec, stacked)
                is ControlSpec.NoteSize -> LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(buildSharedChoice(ctx, activeSpec.area, stacked), LinearLayout.LayoutParams(-1, -2))
                    addView(buildSharedChoice(ctx, activeSpec.gap, stacked), LinearLayout.LayoutParams(-1, -2).apply {
                        topMargin = dp(8)
                    })
                }
                is ControlSpec.Toggle -> null
            }
            if (shared != null) {
                if (activeSpec.item == FineTuneItem.NOTE_SIDE && settings.convert.noteSide == "auto") {
                    root.addView(TextView(ctx).apply {
                        text = t("note_auto_hint")
                        gravity = Gravity.CENTER
                        setTextColor(Color.BLACK)
                        textSize = HcScale.sp(ctx, 13f)
                    })
                }
                if (sharedHost != null) {
                    val box = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(Color.WHITE)
                        setPadding(padX, dp(8), padX, dp(10))
                        addView(View(ctx).apply {
                            setBackgroundColor(Color.rgb(210, 210, 206))
                        }, LinearLayout.LayoutParams(-1, HcScale.px(ctx, 2).coerceAtLeast(1)).apply {
                            bottomMargin = dp(8)
                        })
                        addView(shared, LinearLayout.LayoutParams(-1, -2))
                    }
                    sharedHost.visibility = View.VISIBLE
                    sharedHost.addView(box, FrameLayout.LayoutParams(-1, -2))
                } else {
                    root.addView(shared, LinearLayout.LayoutParams(-1, -2).apply {
                        topMargin = dp(18)
                    })
                }
            } else {
                sharedHost?.visibility = View.GONE
            }
        } else {
            sharedHost?.visibility = View.GONE
        }
        return root
    }

    private fun buildCell(
        ctx: Context,
        spec: ControlSpec,
        active: Boolean,
        onSelectItem: (FineTuneItem) -> Unit,
    ): Pair<LinearLayout, TextView?> {
        val padX = HcScale.dp(ctx, 8)
        val padY = HcScale.dp(ctx, 10)
        val fg = if (active) Color.WHITE else Color.BLACK
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = HcScale.dp(ctx, 44)
            setPadding(padX, padY, padX, padY)
            setBackgroundColor(if (active) Color.BLACK else Color.WHITE)
            isSelected = active
            contentDescription = spec.label
            isClickable = true
        }
        cell.addView(TextView(ctx).apply {
            text = spec.label
            textSize = HcScale.sp(ctx, 16f)
            setTextColor(fg)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = HcScale.dp(ctx, 6)
            }
        })

        var valueView: TextView? = null
        when (spec) {
            is ControlSpec.Toggle -> {
                val toggle = HcSwitchMark(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(HcScale.px(ctx, 88), HcScale.px(ctx, 44))
                }
                val stateText = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, HcScale.px(ctx, 24).toFloat())
                    setTextColor(fg)
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    minWidth = kotlin.math.ceil(paint.measureText("OFF")).toInt()
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = HcScale.px(ctx, 10) }
                }
                toggle.stateLabel = stateText
                toggle.checked = spec.checked
                cell.addView(stateText)
                cell.addView(toggle)
                cell.setOnClickListener {
                    val next = !toggle.checked
                    toggle.checked = next
                    spec.onToggle(next)
                }
            }
            is ControlSpec.Range -> {
                valueView = TextView(ctx).apply {
                    text = spec.format(spec.value)
                    textSize = HcScale.sp(ctx, 16f)
                    setTextColor(fg)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    maxLines = 1
                }
                cell.addView(valueView)
                cell.setOnClickListener { onSelectItem(spec.item) }
            }
            is ControlSpec.NoteSize, is ControlSpec.Choice -> {
                valueView = TextView(ctx).apply {
                    text = when (spec) {
                        is ControlSpec.NoteSize -> listOf(spec.area, spec.gap).joinToString(" / ") {
                            it.options.getOrNull(it.selected).orEmpty()
                        }
                        is ControlSpec.Choice -> spec.options.getOrNull(spec.selected).orEmpty()
                        else -> ""
                    }
                    textSize = HcScale.sp(ctx, 15f)
                    setTextColor(fg)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                cell.addView(valueView)
                cell.setOnClickListener { onSelectItem(spec.item) }
            }
        }
        return cell to valueView
    }

    private fun buildSharedSlider(
        ctx: Context,
        spec: ControlSpec.Range,
        cellValueView: TextView?,
        onTracking: (Boolean) -> Unit,
        stacked: Boolean = false,
    ): LinearLayout {
        fun dp(v: Int) = HcScale.dp(ctx, v)
        var current = spec.value.coerceIn(spec.range)
        val range = spec.range
        val span = (range.last - range.first).coerceAtLeast(1)

        val valueLabel = TextView(ctx).apply {
            text = spec.format(current)
            textSize = HcScale.sp(ctx, 17f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            minWidth = dp(48)
            gravity = Gravity.END
        }

        fun thumb(dragging: Boolean) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (dragging) Color.BLACK else Color.WHITE)
            if (!dragging) setStroke(HcScale.px(ctx, 2).coerceAtLeast(1), Color.BLACK)
            val sz = dp(26)
            setSize(sz, sz)
        }

        lateinit var seek: SeekBar
        lateinit var minus: View
        lateinit var plus: View
        fun syncEndpoints() {
            minus.isEnabled = current > range.first
            plus.isEnabled = current < range.last
            minus.invalidate()
            plus.invalidate()
        }
        fun applyValue(next: Int, syncSeek: Boolean) {
            val clamped = next.coerceIn(range)
            if (clamped == current) return
            current = clamped
            val formatted = spec.format(current)
            valueLabel.text = formatted
            cellValueView?.text = formatted
            if (syncSeek) seek.progress = ((current - range.first) * 100f / span).roundToInt()
            syncEndpoints()
            spec.onChange(current)
        }

        minus = HcWidgets.stepperButton(ctx, plus = false) { applyValue(current - 1, syncSeek = true) }
        plus = HcWidgets.stepperButton(ctx, plus = true) { applyValue(current + 1, syncSeek = true) }

        seek = SeekBar(ctx).apply {
            max = 100
            progress = ((current - range.first) * 100f / span).roundToInt()
            splitTrack = false
            progressTintList = null
            progressBackgroundTintList = null
            thumbTintList = null
            background = null
            val track = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(HcScale.px(ctx, 2).coerceAtLeast(1), Color.BLACK)
                cornerRadius = HcScale.px(ctx, 8).toFloat()
            }
            progressDrawable = LayerDrawable(arrayOf(track)).apply {
                setId(0, android.R.id.background)
                setLayerHeight(0, dp(9).coerceAtLeast(1))
                setLayerGravity(0, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
            }
            thumb = thumb(false)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    applyValue(range.first + (span * progress / 100f).roundToInt(), syncSeek = false)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    seekBar.thumb = thumb(true)
                    onTracking(true)
                }
                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    seekBar.thumb = thumb(false)
                    onTracking(false)
                }
            })
        }
        syncEndpoints()

        val btnSize = dp(30)
        val titleView = TextView(ctx).apply {
            text = spec.label
            textSize = HcScale.sp(ctx, 17f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
        }
        if (stacked) {
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(valueLabel)
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    addView(minus, LinearLayout.LayoutParams(btnSize, btnSize))
                    addView(seek, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                        marginStart = dp(6)
                        marginEnd = dp(6)
                    })
                    addView(plus, LinearLayout.LayoutParams(btnSize, btnSize))
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }

        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            addView(titleView)
            addView(valueLabel, LinearLayout.LayoutParams(-2, -2).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
            })
            addView(minus, LinearLayout.LayoutParams(btnSize, btnSize))
            addView(seek, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
            addView(plus, LinearLayout.LayoutParams(btnSize, btnSize))
        }
    }

    private fun buildSharedChoice(ctx: Context, spec: ControlSpec.Choice, stacked: Boolean = false): LinearLayout {
        val labelView = TextView(ctx).apply {
            text = spec.label
            textSize = HcScale.sp(ctx, 17f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val cards = tabCards(ctx, spec.options, spec.selected, spec.onSelect)
        if (stacked) {
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(labelView, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = HcScale.dp(ctx, 8) })
                addView(cards, LinearLayout.LayoutParams(-1, -2))
            }
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = HcScale.dp(ctx, 56)
            addView(labelView, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = HcScale.dp(ctx, 16) })
            addView(cards, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun specOf(
        item: FineTuneItem,
        s: AppSettings,
        mode: Mode,
        t: (String) -> String,
        edit: (Boolean, AppSettings.() -> AppSettings) -> Unit,
    ): ControlSpec {
        val label = t(item.labelKey)
        val c = s.convert
        val p = s.pdf
        val comic = s.comic
        fun tenths(v: Float) = (v * 10).roundToInt()
        val dec1: (Int) -> String = { if (it % 10 == 0) "${it / 10}" else "${it / 10f}" }
        val dec2: (Int) -> String = { (it / 20f).toString() }
        val pdfMode = mode == Mode.PDF_RASTER
        val leftOnTop = if (pdfMode) p.spreadLeftOnTop else c.spreadLeftOnTop
        return when (item) {
            FineTuneItem.NOTE_SIDE -> ControlSpec.Choice(item, label,
                noteSides.map { t("note_$it") }, noteSides.indexOf(c.noteSide)) { i ->
                edit(true) { copy(convert = convert.copy(noteSide = noteSides[i])) }
            }
            FineTuneItem.NOTE_SIZE -> ControlSpec.NoteSize(item, label,
                ControlSpec.Choice(item, t("note_percent"), noteSizes.map { "$it%" }, noteSizes.indexOf(c.notePercent)) { i ->
                    edit(true) { copy(convert = convert.copy(notePercent = noteSizes[i])) }
                },
                ControlSpec.Choice(item, t("note_gap"), noteGaps.map { "$it%" }, noteGaps.indexOf(c.noteGap)) { i ->
                    edit(true) { copy(convert = convert.copy(noteGap = noteGaps[i])) }
                },
            )
            FineTuneItem.SPREAD_GAP -> ControlSpec.Range(item, label,
                if (pdfMode) p.spreadGap else c.spreadGap, -20..20, { "$it%" }) { n ->
                edit(false) {
                    if (pdfMode) copy(pdf = pdf.copy(spreadGap = n))
                    else copy(convert = convert.copy(spreadGap = n))
                }
            }
            FineTuneItem.SPREAD_TOP -> ControlSpec.Choice(item, label,
                listOf(t("note_left"), t("note_right")),
                if (leftOnTop) 0 else 1) { i ->
                edit(true) {
                    if (pdfMode) copy(pdf = pdf.copy(spreadLeftOnTop = i == 0))
                    else copy(convert = convert.copy(spreadLeftOnTop = i == 0))
                }
            }
            FineTuneItem.MARGIN_H -> ControlSpec.Range(item, label, tenths(c.marginH), 0..420, dec1) { n ->
                edit(false) { copy(convert = convert.copy(marginH = n / 10f)) }
            }
            FineTuneItem.MARGIN_V -> ControlSpec.Range(item, label, tenths(c.marginV), 0..420, dec1) { n ->
                edit(false) { copy(convert = convert.copy(marginV = n / 10f)) }
            }
            FineTuneItem.LINE_HEIGHT -> if (c.vertical) {
                val spaces = VerticalSpacing.choices
                ControlSpec.Choice(item, label, spaces.map { t(it.labelKey) },
                    VerticalSpacing.indexOf(c.verticalSpacing, c.paragraph)) { i ->
                    edit(true) { copy(convert = convert.copy(verticalSpacing = spaces[i].lineHeight, paragraph = spaces[i].paraSpacingEm)) }
                }
            } else ControlSpec.Range(item, label, (c.lineHeight * 20).roundToInt(), 20..60, dec2) { n ->
                edit(false) { copy(convert = convert.copy(lineHeight = n / 20f)) }
            }
            FineTuneItem.PARAGRAPH -> ControlSpec.Range(item, label, tenths(c.paragraph), 0..40, dec1) { n ->
                edit(false) { copy(convert = convert.copy(paragraph = n / 10f)) }
            }
            FineTuneItem.INDENT -> ControlSpec.Range(item, label, c.indent, 0..8, { "$it" }) { n ->
                edit(false) { copy(convert = convert.copy(indent = n)) }
            }
            FineTuneItem.STROKE -> ControlSpec.Range(item, label, (c.stroke * 100).roundToInt(), 0..10, { "$it" }) { n ->
                edit(false) { copy(convert = convert.copy(stroke = n / 100f)) }
            }
            FineTuneItem.CONTRAST -> ControlSpec.Range(item, label, (c.contrast * 20).roundToInt(), 0..20, dec2) { n ->
                edit(false) { copy(convert = convert.copy(contrast = n / 20f)) }
            }
            FineTuneItem.PICTURE -> ControlSpec.Range(item, label, (c.picture * 20).roundToInt(), -10..20, dec2) { n ->
                edit(false) { copy(convert = convert.copy(picture = n / 20f)) }
            }
            FineTuneItem.REVERSE -> ControlSpec.Toggle(item, label, c.reverse) { v ->
                edit(false) { copy(convert = convert.copy(reverse = v)) }
            }
            FineTuneItem.SCAN_CLARITY -> ControlSpec.Range(item, label, p.scanClarity, 0..10, { "$it" }) { n ->
                edit(false) { copy(pdf = pdf.copy(scanClarity = n)) }
            }
            FineTuneItem.SCAN_CLEAN -> ControlSpec.Range(item, label, p.scanClean, 0..10, { "$it" }) { n ->
                edit(false) { copy(pdf = pdf.copy(scanClean = n)) }
            }
            FineTuneItem.PDF_WEIGHT -> ControlSpec.Range(item, label, p.weight, 0..10, { "$it" }) { n ->
                edit(false) { copy(pdf = pdf.copy(weight = n)) }
            }
            FineTuneItem.PDF_INK -> ControlSpec.Range(item, label, p.ink, -5..16, { "$it" }) { n ->
                edit(false) { copy(pdf = pdf.copy(ink = n)) }
            }
            FineTuneItem.PDF_WATERMARK -> ControlSpec.Range(item, label,
                if (p.watermark == 0) 0 else (256 - p.watermark) / 8, 0..16, { "$it" }) { n ->
                edit(false) { copy(pdf = pdf.copy(watermark = if (n == 0) 0 else 256 - 8 * n)) }
            }
            FineTuneItem.PDF_FILL -> ControlSpec.Range(item, label, p.fill, -10..10, { "$it" }) { n ->
                edit(false) { copy(pdf = pdf.copy(fill = n)) }
            }
            FineTuneItem.PDF_PICTURE -> ControlSpec.Range(item, label, p.picture, -10..20, { "$it" }) { n ->
                edit(false) { copy(pdf = pdf.copy(picture = n)) }
            }
            FineTuneItem.PDF_SPACING -> {
                val levels = listOf("", "web", "publish", "fresh")
                val labels = levels.map { t(if (it.isBlank()) "pdf_spacing_original" else "preset_$it") }
                ControlSpec.Choice(item, label, labels, levels.indexOf(p.spacing).coerceAtLeast(0)) { n ->
                    edit(true) { copy(pdf = pdf.copy(spacing = levels[n])) }
                }
            }
            FineTuneItem.PDF_MARGIN_H -> ControlSpec.Range(item, label, tenths(p.marginH), 0..500, dec1) { n ->
                edit(false) { copy(pdf = pdf.copy(marginH = n / 10f)) }
            }
            FineTuneItem.PDF_MARGIN_V -> ControlSpec.Range(item, label, tenths(p.marginV), 0..500, dec1) { n ->
                edit(false) { copy(pdf = pdf.copy(marginV = n / 10f)) }
            }
            FineTuneItem.COMIC_TONE -> ControlSpec.Range(item, label, comic.tone, -10..10, { "$it" }) { n ->
                edit(false) { copy(comic = this.comic.copy(tone = n)) }
            }
            FineTuneItem.COMIC_MARGIN -> ControlSpec.Range(item, label, comic.margin, 0..25, { "$it%" }) { n ->
                edit(false) { copy(comic = this.comic.copy(margin = n)) }
            }
            FineTuneItem.COMIC_DITHER -> ControlSpec.Choice(item, label,
                listOf(t("dither_none"), "Bayer", "Floyd–Steinberg"), comic.dither.coerceIn(0, 2)) { n ->
                edit(true) { copy(comic = this.comic.copy(dither = n)) }
            }
        }
    }
}
