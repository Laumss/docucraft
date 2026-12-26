package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale

object HcWidgets {

    /** Action label with its underline below the glyphs. */
    private class UnderlinedActionLabel(ctx: Context) : TextView(ctx) {
        private val underlinePaint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val textLayout = layout ?: return
            if (textLayout.lineCount == 0 || text.isEmpty()) return
            underlinePaint.color = currentTextColor
            underlinePaint.strokeWidth = HcScale.px(context, 2).toFloat().coerceAtLeast(1f)
            val y = baseline + paint.fontMetrics.descent + HcScale.px(context, 4)
            canvas.drawLine(
                compoundPaddingLeft + textLayout.getLineLeft(0), y,
                compoundPaddingLeft + textLayout.getLineRight(0), y,
                underlinePaint,
            )
        }
    }

    /** Draw plus and minus controls as in [textStepperRow]. */
    fun stepperButton(ctx: Context, plus: Boolean, onClick: () -> Unit): View =
        DrawnStepperButton(ctx, plus).apply {
            contentDescription = Strings.t(if (plus) "increase" else "decrease")
            setOnClickListener { if (isEnabled) onClick() }
        }

    /** Invalidate custom buttons after enabled-state changes so onDraw reflects the new state. */
    fun setDrawnEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.invalidate()
    }

    /** Reuse the [ArrowRightView] path for page navigation. */
    private class ChevronButton(ctx: Context, private val left: Boolean) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = HcScale.px(ctx, 4).toFloat()
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = if (isEnabled) Color.BLACK else Color.rgb(158, 158, 158)
            val size = HcScale.px(context, 40).toFloat().coerceAtMost(minOf(width, height).toFloat())
            val s = size / 32f
            val ox = (width - size) / 2f
            val oy = (height - size) / 2f
            fun x(v: Float) = ox + (if (left) 32f - v else v) * s
            path.reset()
            path.moveTo(x(10f), oy + 28f * s)
            path.lineTo(x(22f), oy + 16f * s)
            path.lineTo(x(10f), oy + 4f * s)
            canvas.drawPath(path, paint)
        }
    }

    fun chevronButton(ctx: Context, left: Boolean, description: String, onClick: () -> Unit): View =
        ChevronButton(ctx, left).apply {
            contentDescription = description
            setOnClickListener { if (isEnabled) onClick() }
        }

    /** Match [radioRow] and store the dot in the view tag. */
    fun radioMark(ctx: Context): FrameLayout {
        fun d(v: Int) = HcScale.dp(ctx, v)
        val dot = View(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(d(10), d(10), Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            visibility = View.INVISIBLE
        }
        return FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(d(2), Color.BLACK)
            }
            addView(dot)
            tag = dot
        }
    }

    fun setRadioMarkChecked(mark: View, checked: Boolean) {
        (mark.tag as? View)?.visibility = if (checked) View.VISIBLE else View.INVISIBLE
    }

    /** Rounded white panel base with a 1 dp black outline. */
    fun applyPanelCard(view: View, radiusDp: Int = 12) {
        val cr = HcScale.dp(view.context, radiusDp).toFloat()
        view.background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(HcScale.dp(view.context, 1), Color.BLACK)
            cornerRadius = cr
        }
        if (cr > 0f) {
            view.clipToOutline = true
            view.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, cr)
                }
            }
        }
    }

    /** Scale the 23 sp panel title by ScreenScale.factor. */
    fun panelTitle(ctx: Context, title: String): TextView {
        return TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, HcScale.titleSp(ctx, 23f))
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(
                HcScale.dp(ctx, 16),
                HcScale.dp(ctx, 22),
                HcScale.dp(ctx, 16),
                HcScale.dp(ctx, 22),
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    /** Pair a radio indicator with a label as in the native email dialog. */
    fun radioRow(ctx: Context, label: String, onClick: () -> Unit): LinearLayout {
        fun d(v: Int) = HcScale.dp(ctx, v)
        val ring = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(d(22), d(22)).apply { marginEnd = d(9) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(d(2), Color.BLACK)
            }
        }
        val dot = View(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(d(10), d(10), Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
            }
            visibility = View.INVISIBLE
        }
        ring.addView(dot)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, d(7), d(12), d(7))
            minimumHeight = d(44)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            addView(ring)
            addView(TextView(ctx).apply {
                text = label
                textSize = HcScale.sp(ctx, 15.5f)
                setTextColor(Color.BLACK)
            })
            tag = dot
            setOnClickListener { onClick() }
        }
    }

    fun setRadioChecked(row: LinearLayout, checked: Boolean) {
        (row.tag as? View)?.visibility = if (checked) View.VISIBLE else View.INVISIBLE
    }

    /** Place the label and pill switch on one row. */
    fun checkRow(ctx: Context, label: String, onClick: () -> Unit): LinearLayout {
        fun d(v: Int) = HcScale.dp(ctx, v)
        // Match the dimensions of SupernoteNote's SideBarSwitch.
        val toggle = HcSwitchMark(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(HcScale.px(ctx, 120), HcScale.px(ctx, 60))
        }
        val stateText = TextView(ctx).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, HcScale.px(ctx, 30).toFloat())
            setTextColor(Color.BLACK)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // Reserve space for the wider OFF label so the switch stays fixed.
            minWidth = kotlin.math.ceil(paint.measureText("OFF")).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = HcScale.px(ctx, 16) }
        }
        toggle.stateLabel = stateText
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // Align the field's right edge with the plus button below.
            setPadding(0, 0, d(40), 0)
            minimumHeight = d(42)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            addView(TextView(ctx).apply {
                text = label
                textSize = HcScale.sp(ctx, 15.5f)
                setTextColor(Color.BLACK)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
            })
            addView(stateText)
            addView(toggle)
            tag = toggle
            setOnClickListener { onClick() }
        }
    }

    fun setCheckChecked(row: LinearLayout, checked: Boolean) {
        (row.tag as? HcSwitchMark)?.checked = checked
    }

    /** Use discrete minus and plus steps for e-ink. */
    fun stepperRow(
        ctx: Context,
        label: String,
        onMinus: () -> Unit,
        onPlus: () -> Unit,
    ): LinearLayout {
        fun d(v: Int) = HcScale.dp(ctx, v)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, d(4), 0, d(4))
        }
        row.addView(TextView(ctx).apply {
            text = label
            textSize = HcScale.sp(ctx, 15.5f)
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        fun smallBtn(t: String, cb: () -> Unit) = outlinedButton(ctx, t, cb).apply {
            minWidth = d(36); minHeight = d(32); textSize = HcScale.sp(ctx, 14f)
        }
        row.addView(smallBtn("−", onMinus))
        val value = TextView(ctx).apply {
            textSize = HcScale.sp(ctx, 13f)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            minWidth = d(56)
            setPadding(d(6), 0, d(6), 0)
        }
        row.addView(value)
        row.addView(smallBtn("＋", onPlus))
        row.tag = value
        return row
    }

    fun stepperValueLabel(row: LinearLayout): TextView? = when (val tag = row.tag) {
        is StepperRefs -> tag.value
        is TextView -> tag
        else -> null
    }

    /** Update the slider position without invoking the row's adjustment callbacks. */
    fun setStepperProgress(row: LinearLayout?, progress: Int) {
        val slider = (row?.tag as? StepperRefs)?.slider ?: return
        slider.progress = progress.coerceIn(0, slider.max)
    }

    /** Place the label and value above the slider. */
    fun textStepperRow(
        ctx: Context,
        label: String = "",
        onMinus: () -> Unit,
        onPlus: () -> Unit,
        onSliderProgress: ((Int) -> Unit)? = null,
        onTracking: ((Boolean) -> Unit)? = null,
    ): LinearLayout = buildTextStepper(ctx, label, onMinus, onPlus, onSliderProgress, onTracking)

    /** Action row with a circled plus. */
    fun plusRow(ctx: Context, label: String, onClick: () -> Unit): LinearLayout {
        fun d(v: Int) = HcScale.dp(ctx, v)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, d(7), d(8), d(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { onClick() }
            minimumHeight = d(44)
        }
        row.addView(TextView(ctx).apply {
            text = "＋"
            textSize = HcScale.sp(ctx, 15f)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(HcScale.dp(ctx, 2), Color.BLACK)
            }
            layoutParams = LinearLayout.LayoutParams(d(26), d(26)).apply { marginEnd = d(12) }
        })
        val labelView = UnderlinedActionLabel(ctx).apply {
            text = label
            textSize = HcScale.noteSp(ctx, 34)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, 0, 0, HcScale.px(ctx, 10))
        }
        row.addView(labelView)
        row.tag = labelView
        return row
    }

    fun plusRowLabel(row: LinearLayout): TextView? = row.tag as? TextView

    /** Bold black section title. */
    fun colHeader(ctx: Context, text: String): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = HcScale.sp(ctx, 16f)
            setTextColor(Color.BLACK)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, HcScale.dp(ctx, 10))
        }

    /** Bold text button using the shared sp_px_34 size. */
    fun textLink(ctx: Context, label: String, onClick: () -> Unit): TextView =
        buildTextLink(ctx, label, onClick, false)

    fun underlinedTextLink(ctx: Context, label: String, onClick: () -> Unit): TextView =
        buildTextLink(ctx, label, onClick, true)

    private fun buildTextLink(ctx: Context, label: String, onClick: () -> Unit, underlined: Boolean): TextView =
        (if (underlined) UnderlinedActionLabel(ctx) else TextView(ctx)).apply {
            text = label
            textSize = HcScale.noteSp(ctx, 34)
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, HcScale.px(ctx, 10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { onClick() }
        }

    /** Navigation link styled like the note app's View All action. */
    fun viewAllLink(ctx: Context, label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(linkLabel(ctx, label))
            addView(ArrowRightView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    HcScale.px(ctx, 36), HcScale.px(ctx, 36),
                ).apply { marginStart = HcScale.px(ctx, 15) }
            })
            setOnClickListener { onClick() }
        }

    /** Add variant of [viewAllLink] with an underlined label and plus icon. */
    fun plusLink(ctx: Context, label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = HcScale.dp(ctx, 44)
            addView(linkLabel(ctx, label))
            addView(DrawnStepperButton(ctx, plus = true).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(HcScale.px(ctx, 44), HcScale.px(ctx, 44)).apply {
                marginStart = HcScale.px(ctx, 12)
            })
            contentDescription = label
            setOnClickListener { onClick() }
        }

    private fun linkLabel(ctx: Context, label: String): TextView =
        UnderlinedActionLabel(ctx).apply {
            text = label
            textSize = HcScale.sp(ctx, 15f)   // Slightly smaller than the 16f colHeader title.
            setTextColor(Color.BLACK)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, 0, 0, HcScale.px(ctx, 10))
            maxLines = 1
        }

    /** Expose the text in [viewAllLink] so callers can update it. */
    fun viewAllLinkLabel(link: View?): TextView? =
        (link as? LinearLayout)?.getChildAt(0) as? TextView

    /** Toggle interaction and opacity for the label and arrow together. */
    fun setLinkEnabled(link: View?, enabled: Boolean) {
        link ?: return
        setEnabledTree(link, enabled)
        link.alpha = if (enabled) 1f else 0.4f
    }

    /** Place [colHeader] on the left and optional actions on the right. */
    fun sectionHeader(
        ctx: Context,
        title: String,
        action: View? = null,
        bottomPad: Int = HcScale.dp(ctx, 10),
    ): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, bottomPad)
            addView(colHeader(ctx, title).apply {
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (action != null) addView(action)
        }

    /** Draw the note app's right arrow in a 32-unit viewport. */
    private class ArrowRightView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = HcScale.px(ctx, 4).toFloat()
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val s = width / 32f
            path.reset()
            path.moveTo(10f * s, 28f * s)
            path.lineTo(22f * s, 16f * s)
            path.lineTo(10f * s, 4f * s)
            canvas.drawPath(path, paint)
        }
    }

    fun outlinedButton(ctx: Context, label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            textSize = HcScale.sp(ctx, 17f)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            minWidth = HcScale.dp(ctx, 106)
            minHeight = HcScale.dp(ctx, 44)
            setPadding(HcScale.dp(ctx, 16), 0, HcScale.dp(ctx, 16), 0)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(HcScale.dp(ctx, 1), Color.BLACK)
                cornerRadius = 0f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    fun filledButton(ctx: Context, label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            textSize = HcScale.sp(ctx, 17f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minWidth = HcScale.dp(ctx, 106)
            minHeight = HcScale.dp(ctx, 44)
            setPadding(HcScale.dp(ctx, 16), 0, HcScale.dp(ctx, 16), 0)
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = 0f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }

    fun setEnabled(btn: TextView, enabled: Boolean) {
        btn.isEnabled = enabled
        btn.alpha = if (enabled) 1f else 0.4f
    }

    fun setEnabledTree(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                setEnabledTree(view.getChildAt(index), enabled)
            }
        }
    }

    fun divider(ctx: Context, dark: Boolean = false): View =
        View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1
            )
            setBackgroundColor(if (dark) Color.BLACK else Color.parseColor("#555555"))
        }

    /** Use dark gray (#555555) for section dividers. */
    fun sectionDivider(ctx: Context, spacing: Int = HcScale.dp(ctx, 26)): View =
        View(ctx).apply {
            setBackgroundColor(Color.parseColor("#555555"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                HcScale.px(ctx, 1),
            ).apply {
                topMargin = spacing
                bottomMargin = spacing
            }
        }

    fun emptyView(ctx: Context, title: String, hint: String): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(HcScale.dp(ctx, 30), HcScale.dp(ctx, 60), HcScale.dp(ctx, 30), 0)
            addView(TextView(ctx).apply {
                text = title
                textSize = HcScale.sp(ctx, 15f)
                setTextColor(Color.parseColor("#999999"))
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
            })
            addView(TextView(ctx).apply {
                text = hint
                textSize = HcScale.sp(ctx, 12f)
                setTextColor(Color.parseColor("#BBBBBB"))
                gravity = Gravity.CENTER
                setPadding(HcScale.dp(ctx, 20), HcScale.dp(ctx, 8), HcScale.dp(ctx, 20), 0)
            })
        }

    fun sectionLabel(ctx: Context, title: String): TextView =
        TextView(ctx).apply {
            text = title
            textSize = HcScale.sp(ctx, 13f)
            setTextColor(Color.parseColor("#666666"))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(HcScale.dp(ctx, 28), HcScale.dp(ctx, 12), HcScale.dp(ctx, 28), HcScale.dp(ctx, 4))
        }

    // Outlined dropdown fields

    class SelectFieldRefs(
        val box: LinearLayout,
        val value: TextView,
        val caret: TextView,
        val list: LinearLayout,
        val dots: List<View>,
        val options: List<String>,
        var selected: Int,
        var popup: PopupWindow? = null,
    )

    /** Track active dropdowns for dismissal on panel close or switch. */
    fun dismissAllSelectPopups() = dismissSelectPopups()

    fun selectField(
        ctx: Context,
        label: String,
        options: List<String>,
        selected: Int,
        listLabels: List<String>? = null,
        listDetails: List<String>? = null,
        onSelect: (Int) -> Unit,
    ): LinearLayout = buildSelectField(ctx, label, options, selected, listLabels, listDetails, onSelect)

    fun selectFieldRefs(field: LinearLayout): SelectFieldRefs? =
        field.tag as? SelectFieldRefs

    fun setSelectFieldValue(field: LinearLayout, selected: Int) {
        val refs = selectFieldRefs(field) ?: return
        refs.selected = selected
        val index = selected.coerceIn(0, (refs.options.size - 1).coerceAtLeast(0))
        refs.dots.forEachIndexed { i, dot ->
            dot.visibility = if (i == index) View.VISIBLE else View.INVISIBLE
        }
        refs.options.getOrNull(index)?.let { refs.value.text = it }
    }

    /** Set the display label directly when the current value is absent from the options. */
    fun setSelectFieldText(field: LinearLayout, text: String) {
        val refs = selectFieldRefs(field) ?: return
        refs.value.text = text
        refs.selected = -1
        refs.dots.forEach { it.visibility = View.INVISIBLE }
    }

    fun collapseSelectField(field: LinearLayout) {
        selectFieldRefs(field)?.popup?.dismiss()
    }

    class ToggleRowRefs(
        val chips: List<LinearLayout>,
        var selected: Int,
    )

    /** Lay out mutually exclusive choices in a single row. */
    fun toggleRow(
        ctx: Context,
        options: List<String>,
        selected: Int,
        onSelect: (Int) -> Unit,
    ): LinearLayout {
        val chips = ArrayList<LinearLayout>(options.size)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        options.forEachIndexed { index, option ->
            val chip = radioRow(ctx, option) {
                if (index == toggleRowValue(row)) return@radioRow
                setToggleRowValue(row, index)
                onSelect(index)
            }
            chips.add(chip)
            row.addView(chip, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            ))
        }
        row.tag = ToggleRowRefs(chips, selected)
        setToggleRowValue(row, selected)
        return row
    }

    fun setToggleRowValue(row: LinearLayout, selected: Int) {
        val refs = row.tag as? ToggleRowRefs ?: return
        val index = selected.coerceIn(0, (refs.chips.size - 1).coerceAtLeast(0))
        refs.selected = index
        refs.chips.forEachIndexed { i, chip -> setRadioChecked(chip, i == index) }
    }

    fun toggleRowValue(row: LinearLayout): Int =
        (row.tag as? ToggleRowRefs)?.selected ?: 0

    /** Arrange mutually exclusive [radioRow] choices in [columns] columns. */
    fun toggleGrid(
        ctx: Context,
        options: List<String>,
        selected: Int,
        columns: Int,
        onSelect: (Int) -> Unit,
    ): LinearLayout {
        val chips = ArrayList<LinearLayout>(options.size)
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val colCount = columns.coerceAtLeast(1)
        options.chunked(colCount).forEachIndexed { rowIndex, rowOptions ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            rowOptions.forEachIndexed { col, option ->
                val index = rowIndex * colCount + col
                val chip = radioRow(ctx, option) {
                    if (index == toggleRowValue(grid)) return@radioRow
                    setToggleRowValue(grid, index)
                    onSelect(index)
                }
                chips.add(chip)
                row.addView(chip, LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                ))
            }
            repeat(colCount - rowOptions.size) {
                row.addView(View(ctx), LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                ))
            }
            grid.addView(row)
        }
        grid.tag = ToggleRowRefs(chips, selected)
        setToggleRowValue(grid, selected)
        return grid
    }

    /** Display folders as a row of chips. */
    class FolderChips(
        private val ctx: Context,
        private val keys: List<String>,
        private val onSelect: (String) -> Unit,
    ) {
        private var selected: String? = null
        private var container: LinearLayout? = null

        fun createView(): View {
            val row = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
            }
            container = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(26), d(12), d(26), d(6))
            }
            rebuild()
            row.addView(container)
            return row
        }

        fun setSelection(key: String?) {
            if (selected == key) return
            selected = key
            refreshSelection()
        }

        fun getSelection(): String? = selected

        private fun rebuild() {
            val c = container ?: return
            c.removeAllViews()
            (c.parent as? HorizontalScrollView)?.scrollTo(0, 0)
            keys.forEachIndexed { index, key ->
                val active = selected == key
                c.addView(TextView(ctx).apply {
                    text = key
                    textSize = HcScale.sp(ctx, 14f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(if (active) Color.WHITE else Color.BLACK)
                    gravity = Gravity.CENTER
                    setPadding(d(14), d(8), d(14), d(8))
                    background = GradientDrawable().apply {
                        setColor(if (active) Color.BLACK else Color.WHITE)
                        setStroke(2, Color.BLACK)
                        cornerRadius = d(53).toFloat()
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { if (index > 0) marginStart = d(20) }
                    setOnClickListener {
                        if (selected == key) return@setOnClickListener
                        selected = key
                        refreshSelection()
                        onSelect(key)
                    }
                })
            }
        }

        private fun refreshSelection() {
            val row = container ?: return
            keys.forEachIndexed { index, key ->
                val chip = row.getChildAt(index) as? TextView ?: return@forEachIndexed
                val active = selected == key
                chip.setTextColor(if (active) Color.WHITE else Color.BLACK)
                (chip.background as? GradientDrawable)?.setColor(if (active) Color.BLACK else Color.WHITE)
            }
        }

        private fun d(v: Int) = HcScale.dp(ctx, v)
    }

    /**
     * File-picker format filters.  Unlike [FolderChips], these chips are a
     * multi-select set: selecting more than one format keeps files matching
     * any selected extension, while the current folder remains the scope.
     * With no chips selected the picker shows every allowed format.
     */
    class FormatChips(
        private val ctx: Context,
        keys: List<String>,
        private val onChange: (Set<String>) -> Unit,
    ) {
        private var keys: List<String> = keys.distinct()
        private val selected = LinkedHashSet<String>()
        private var container: LinearLayout? = null

        fun createView(): View {
            val row = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
            }
            container = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // Leave a little air below the bubbles before the file grid.
                setPadding(d(26), d(12), d(26), d(16))
            }
            rebuild()
            row.addView(container)
            return row
        }

        fun setKeys(next: List<String>) {
            val normalized = next.distinct()
            if (normalized == keys) return
            keys = normalized
            selected.retainAll(keys.toSet())
            rebuild()
        }

        fun clearSelection() {
            if (selected.isEmpty()) return
            selected.clear()
            refreshSelection()
        }

        fun getSelection(): Set<String> = selected.toSet()

        private fun rebuild() {
            val c = container ?: return
            c.removeAllViews()
            (c.parent as? HorizontalScrollView)?.scrollTo(0, 0)
            keys.forEachIndexed { index, key ->
                val active = key in selected
                c.addView(TextView(ctx).apply {
                    text = key.uppercase(java.util.Locale.ROOT)
                    textSize = HcScale.sp(ctx, 14f)
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    setTextColor(if (active) Color.WHITE else Color.BLACK)
                    gravity = Gravity.CENTER
                    setPadding(d(14), d(8), d(14), d(8))
                    background = GradientDrawable().apply {
                        setColor(if (active) Color.BLACK else Color.WHITE)
                        setStroke(2, Color.BLACK)
                        cornerRadius = d(53).toFloat()
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { if (index > 0) marginStart = d(20) }
                    setOnClickListener {
                        if (!selected.add(key)) selected.remove(key)
                        refreshSelection()
                        onChange(selected.toSet())
                    }
                })
            }
        }

        private fun refreshSelection() {
            val row = container ?: return
            keys.forEachIndexed { index, key ->
                val chip = row.getChildAt(index) as? TextView ?: return@forEachIndexed
                val active = key in selected
                chip.setTextColor(if (active) Color.WHITE else Color.BLACK)
                (chip.background as? GradientDrawable)?.setColor(if (active) Color.BLACK else Color.WHITE)
            }
        }

        private fun d(v: Int) = HcScale.dp(ctx, v)
    }
}
