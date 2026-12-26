package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.translate.Scope
import me.laumss.docucraft.ui.widgets.HcSwitchMark
import me.laumss.docucraft.ui.widgets.HcWidgets
import java.io.File

/** Callbacks for Level 1 primary controls and Level 2 navigation. */
internal class PrimaryActions(
    val pickFont: () -> Unit,
    val openScope: (Boolean) -> Unit,
    val probe: () -> Unit,
    val changeItem: (ConversionItem) -> Unit,
    val service: String = "",
    val openFineTune: () -> Unit = {},
    val openFontModal: () -> Unit = {},
)

/** Supernote-styled switch row (label + OFF/ON text + 2:1 HcSwitchMark capsule pill). */
internal fun supernoteSwitchRow(ctx: Context, label: String, checked: Boolean, onToggle: (Boolean) -> Unit): LinearLayout {
    val toggle = HcSwitchMark(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(HcScale.px(ctx, 112), HcScale.px(ctx, 56))
    }
    val stateText = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, HcScale.px(ctx, 28).toFloat())
        setTextColor(Color.BLACK)
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        minWidth = kotlin.math.ceil(paint.measureText("OFF")).toInt()
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = HcScale.px(ctx, 14) }
    }
    toggle.stateLabel = stateText
    toggle.checked = checked
    return LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = HcScale.dp(ctx, 48)
        setPadding(0, HcScale.dp(ctx, 6), 0, HcScale.dp(ctx, 6))
        isClickable = true
        contentDescription = label
        if (label.isNotEmpty()) addView(TextView(ctx).apply {
            text = label
            textSize = HcScale.sp(ctx, 16.5f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = HcScale.dp(ctx, 8)
            }
        })
        addView(stateText)
        addView(toggle)
        tag = toggle
        setOnClickListener {
            val next = !toggle.checked
            toggle.checked = next
            onToggle(next)
        }
    }
}

/** Compact tools below the preset rail. Keep bilingual scope and language in the full-width dock. */
private fun ParameterForm.railRow(
    label: String, value: View, landscape: Boolean, width: Int, stacked: Boolean = false,
): LinearLayout {
    val caption = TextView(ctx).apply {
        text = label
        textSize = HcScale.sp(ctx, if (landscape) 14f else 12f)
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    val inline = !stacked && caption.paint.measureText(label) + dp(width + 6) <= dp(if (landscape) 184 else 142)
    return LinearLayout(ctx).apply {
        orientation = if (inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = dp(if (!landscape) 52 else if (inline) 42 else 50)
        addView(caption, LinearLayout.LayoutParams(-2, -2))
        addView(value, if (inline) LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) }
            else LinearLayout.LayoutParams(-1, -2))
        contentDescription = label
    }
}

/** Bottom-underlined horizontal mode tab strip (clean, full-width, bold active + thick black bottom bar). */
internal fun modeTabStrip(ctx: Context, labels: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
    val strip = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
    }
    val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val items = ArrayList<Pair<TextView, View>>()
    labels.forEachIndexed { index, label ->
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            contentDescription = label
            isClickable = true
        }
        val tv = TextView(ctx).apply {
            text = label
            textSize = HcScale.sp(ctx, 16.5f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(HcScale.dp(ctx, 4), HcScale.dp(ctx, 11), HcScale.dp(ctx, 4), HcScale.dp(ctx, 9))
        }
        val bar = View(ctx).apply {
            setBackgroundColor(Color.BLACK)
        }
        col.addView(tv, LinearLayout.LayoutParams(-1, -2))
        col.addView(bar, LinearLayout.LayoutParams(-1, HcScale.px(ctx, 6).coerceAtLeast(3)))
        items.add(tv to bar)
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }
    fun mark(active: Int) = items.forEachIndexed { i, (tv, bar) ->
        val on = i == active
        tv.isSelected = on
        tv.setTextColor(Color.BLACK)
        tv.typeface = Typeface.create(Typeface.DEFAULT, if (on) Typeface.BOLD else Typeface.NORMAL)
        bar.visibility = if (on) View.VISIBLE else View.INVISIBLE
    }
    items.forEachIndexed { i, _ ->
        row.getChildAt(i).setOnClickListener {
            mark(i)
            onSelect(i)
        }
    }
    mark(selected)
    strip.addView(row, LinearLayout.LayoutParams(-1, -2))
    strip.addView(View(ctx).apply { setBackgroundColor(Color.BLACK) },
        LinearLayout.LayoutParams(-1, HcScale.px(ctx, 2).coerceAtLeast(1)))
    return strip
}

/** Shared floating bottom bar with a white background and black border. */
internal fun floatingBottomBar(
    ctx: Context,
    leftView: View,
    centerView: View?,
    rightView: View,
    onWholeClick: (() -> Unit)? = null,
): FrameLayout {
    val padX = HcScale.dp(ctx, 8)
    val padBottom = HcScale.dp(ctx, 6)
    val padTop = HcScale.dp(ctx, 6)
    val frame = FrameLayout(ctx).apply {
        setBackgroundColor(Color.WHITE)
        setPadding(padX, padTop, padX, padBottom)
    }
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = HcScale.dp(ctx, 50)
        setPadding(HcScale.dp(ctx, 16), HcScale.dp(ctx, 8), HcScale.dp(ctx, 16), HcScale.dp(ctx, 8))
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(HcScale.px(ctx, 3).coerceAtLeast(2), Color.BLACK)
        }
        if (centerView != null) {
            addView(leftView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(centerView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = HcScale.dp(ctx, 8)
                marginEnd = HcScale.dp(ctx, 8)
            })
        } else {
            addView(leftView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(rightView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        if (onWholeClick != null) setOnClickListener { onWholeClick() }
    }
    frame.addView(box, FrameLayout.LayoutParams(-1, -2))
    return frame
}

internal fun badgePill(ctx: Context, modified: Int): TextView = TextView(ctx).apply {
    text = if (modified > 0) Strings.t("fine_tune_modified", modified) else Strings.t("fine_tune_default")
    textSize = HcScale.sp(ctx, 13.5f)
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    val px = HcScale.dp(ctx, 8)
    val py = HcScale.dp(ctx, 3)
    setPadding(px, py, px, py)
    if (modified > 0) {
        setBackgroundColor(Color.BLACK)
        setTextColor(Color.WHITE)
    } else {
        setTextColor(Color.BLACK)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(HcScale.px(ctx, 2).coerceAtLeast(1), PANEL_GRAY)
        }
    }
}

private fun changeSummary(ctx: Context, changes: List<String>) = TextView(ctx).apply {
    text = changes.joinToString(" · ") { Strings.t(it) }
    setTextColor(Color.BLACK)
    textSize = HcScale.sp(ctx, 14f)
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    setPadding(HcScale.dp(ctx, 10), 0, 0, 0)
}

private fun resetLink(ctx: Context, onReset: () -> Unit) =
    HcWidgets.underlinedTextLink(ctx, Strings.t("fine_tune_reset"), onReset).apply {
        textSize = HcScale.sp(ctx, 15.5f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(HcScale.dp(ctx, 10), HcScale.dp(ctx, 6), HcScale.dp(ctx, 10), HcScale.dp(ctx, 6))
    }

internal fun fineTuneEntryBar(ctx: Context, changes: List<String>, onReset: () -> Unit, onOpen: (() -> Unit)?): FrameLayout {
    val left = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(ctx).apply {
            text = Strings.t("fine_tune")
            textSize = HcScale.sp(ctx, 17f)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        addView(badgePill(ctx, changes.size), LinearLayout.LayoutParams(-2, -2).apply { marginStart = HcScale.dp(ctx, 10) })
    }
    val right = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        if (changes.isNotEmpty()) addView(resetLink(ctx, onReset))
    }
    if (onOpen != null) right.addView(TextView(ctx).apply {
        text = "${Strings.t("more_params")} ›"
        background = GradientDrawable().apply {
            setColor(Color.BLACK)
            cornerRadius = HcScale.dp(ctx, 4).toFloat()
        }
        val pad = HcScale.dp(ctx, 7)
        setPadding(pad, pad, pad, pad)
        textSize = HcScale.sp(ctx, 16.5f)
        setTextColor(Color.WHITE)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    })
    return floatingBottomBar(ctx, left, changeSummary(ctx, changes), right, onOpen)
}

internal fun fineTuneDetailBar(
    ctx: Context,
    presetLabel: String,
    changes: List<String>,
    onBack: () -> Unit,
    onReset: () -> Unit,
): FrameLayout {
    fun d(v: Int) = HcScale.dp(ctx, v)
    val left = TextView(ctx).apply {
        text = "‹ ${Strings.t("back")}"
        textSize = HcScale.sp(ctx, 17f)
        setTextColor(Color.BLACK)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(d(2), d(6), d(14), d(6))
        setOnClickListener { onBack() }
    }
    val center = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(TextView(ctx).apply {
            text = presetLabel
            textSize = HcScale.sp(ctx, 15.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            maxWidth = d(134)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(badgePill(ctx, changes.size), LinearLayout.LayoutParams(-2, -2).apply { marginStart = d(8) })
        if (changes.isNotEmpty()) addView(changeSummary(ctx, changes), LinearLayout.LayoutParams(-2, -2, 1f))
    }
    val right = resetLink(ctx, onReset)
    return floatingBottomBar(ctx, left, center, right)
}

internal fun ParameterForm.pairRow(left: View, right: View?) = LinearLayout(ctx).apply {
    gravity = Gravity.CENTER_VERTICAL
    addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(24) })
    addView(right ?: android.widget.Space(ctx), LinearLayout.LayoutParams(0, -2, 1f))
}

internal fun ParameterForm.primary(
    mode: Mode, item: ConversionItem?, actions: PrimaryActions, tools: LinearLayout, landscape: Boolean,
) {
    fun field(label: String, value: String, stacked: Boolean = false, click: () -> Unit): View {
        val link = HcWidgets.textLink(ctx, value, click).apply {
            textSize = HcScale.sp(ctx, 13.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        return railRow(label, link, landscape, if (value.endsWith("%")) 48 else 74, stacked).apply {
            link.gravity = if (orientation == LinearLayout.HORIZONTAL) Gravity.END else Gravity.CENTER
            contentDescription = "$label $value"
            setOnClickListener { click() }
        }
    }

    fun stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit, stacked: Boolean = false): LinearLayout {
        val number = TextView(ctx).apply {
            text = value
            textSize = HcScale.sp(ctx, 15f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            maxLines = 1
        }
        val step = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            addView(HcWidgets.stepperButton(ctx, false, minus), LinearLayout.LayoutParams(dp(30), dp(30)))
            addView(number, LinearLayout.LayoutParams(0, -2, 1f))
            addView(HcWidgets.stepperButton(ctx, true, plus), LinearLayout.LayoutParams(dp(30), dp(30)))
        }
        return railRow(label, step, landscape, 120, stacked).apply { tag = number }
    }

    fun fontSizeWidget(): View {
        var size = settings.convert.fontSize.coerceIn(28, 110)
        lateinit var row: LinearLayout
        fun change(delta: Int) {
            val next = (size + delta).coerceIn(28, 110)
            if (next == size) return
            size = next
            (row.tag as? TextView)?.text = "${size}px"
            edit { copy(convert = convert.copy(fontSize = size)) }
        }
        row = stepper(t("font_size"), "${size}px", { change(-2) }, { change(2) }, stacked = true)
        return row
    }

    fun mainFontWidget(): View {
        val label = File(settings.convert.fontPath).nameWithoutExtension.ifBlank { t("system_default") }
        return field(t("main_font"), label, click = actions.pickFont)
    }

    fun qualityWidget(isComic: Boolean): View {
        val current = if (isComic) settings.comic.quality else settings.convert.quality
        return field(t("image_quality"), "$current%", stacked = true) {
            val next = nextQualityStep(current)
            edit(true) {
                if (isComic) copy(comic = comic.copy(quality = next))
                else copy(convert = convert.copy(quality = next))
            }
        }
    }

    fun resolutionWidget(): View {
        val idx = settings.convert.resolution.coerceIn(0, resolutions.lastIndex)
        val (w, h) = resolutions[idx]
        return field(t("screen_resolution"), "$w × $h", stacked = true) {
            val next = (idx + 1) % resolutions.size
            edit(true) { copy(convert = convert.copy(resolution = next)) }
        }
    }

    fun orientationWidget(key: String, checked: Boolean, change: (Boolean) -> Unit): View {
        if (key == "pdf_landscape") {
            val mark = HcSwitchMark(ctx).apply { this.checked = checked }
            return LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44)
                addView(TextView(ctx).apply {
                    text = t(key)
                    textSize = HcScale.sp(ctx, if (landscape) 14f else 12f)
                    setTextColor(Color.BLACK)
                    maxLines = 1
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(mark, LinearLayout.LayoutParams(dp(44), dp(22)))
                setOnClickListener { change(!mark.checked) }
            }
        }
        val toggle = supernoteSwitchRow(ctx, "", checked, change)
        return railRow(t(key), toggle, landscape, 90).apply {
            toggle.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            if (orientation == LinearLayout.VERTICAL) {
                toggle.gravity = Gravity.CENTER
                toggle.minimumHeight = dp(36)
                toggle.setPadding(0, dp(3), 0, dp(3))
            }
            setOnClickListener { toggle.performClick() }
        }
    }

    fun cutWidget(labelKey: String, current: Int, apply: (Int) -> Unit): View {
        var v = current
        fun fmt(n: Int) = if (n < 0) t("cut_auto") else "$n%"
        lateinit var row: LinearLayout
        fun change(delta: Int) {
            val next = (v + delta).coerceIn(-1, 25)
            if (next == v) return
            v = next
            (row.tag as? TextView)?.text = fmt(v)
            apply(v)
        }
        row = stepper(t(labelKey), fmt(v), { change(-1) }, { change(1) })
        return row
    }

    if (mode == Mode.COMIC) {
        tools.addView(TextView(ctx).apply {
            text = t("rail_output")
            textSize = HcScale.sp(ctx, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            setPadding(0, dp(8), 0, 0)
        })
    }
    if (mode == Mode.REFLOW || mode == Mode.BILINGUAL_PDF) {
        tools.addView(fontSizeWidget())
    }
    when (mode) {
        Mode.REFLOW -> {
            tools.addView(qualityWidget(false))
            tools.addView(resolutionWidget())
        }
        Mode.PDF_RASTER -> {
            val p = settings.pdf
            tools.addView(cutWidget("pdf_header_cut", p.header) { v -> edit { copy(pdf = pdf.copy(header = v)) } })
            tools.addView(cutWidget("pdf_footer_cut", p.footer) { v -> edit { copy(pdf = pdf.copy(footer = v)) } })
            if (!p.split) tools.addView(orientationWidget("pdf_landscape", p.landscape) { v ->
                edit(true) { copy(pdf = pdf.copy(landscape = v)) }
            })
        }
        Mode.COMIC -> tools.addView(qualityWidget(true))
        Mode.IMAGE_PDF -> {
            tools.addView(orientationWidget("rotate_page", settings.convert.landscape) { v ->
                edit(true) { copy(convert = convert.copy(landscape = v)) }
            })
            tools.addView(resolutionWidget())
        }
        Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT -> {
            if (mode == Mode.BILINGUAL_PDF && settings.translate.columns) {
                tools.addView(orientationWidget("pdf_landscape", settings.translate.landscape) { v ->
                    edit(true) { copy(translate = translate.copy(landscape = v)) }
                })
            }
            translationFields(item, actions)
            if (mode == Mode.BILINGUAL_TXT) content.addView(pairRow(fontSizeWidget(), mainFontWidget()))
            if (item != null) {
                val detail = when (val scope = item.scope) {
                    is Scope.Sections -> t("bi_scope_chapters_picked", scope.indices.size)
                    is Scope.Pages -> t("bi_scope_pages_picked", scope.pages.size, bilingualPageRanges(scope.pages))
                    Scope.Whole -> null
                }
                if (detail != null) {
                    val link = HcWidgets.viewAllLink(ctx, detail) { actions.openScope(item.scope is Scope.Pages) }
                    HcWidgets.viewAllLinkLabel(link)?.apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    }
                    tools.addView(link, LinearLayout.LayoutParams(-1, -2))
                }
            }
        }
    }
}

internal fun bilingualPageRanges(pages: Set<Int>, limit: Int = 8): String {
    val sorted = pages.sorted()
    val ranges = mutableListOf<String>()
    var i = 0
    while (i < sorted.size && ranges.size < limit) {
        val first = sorted[i] + 1
        while (i < sorted.lastIndex && sorted[i + 1] == sorted[i] + 1) i++
        val last = sorted[i] + 1
        ranges.add(if (first == last) "$first" else "$first–$last")
        i++
    }
    val label = ranges.joinToString(Strings.t("bi_pages_sep"))
    return if (i < sorted.size) "$label…" else label
}
