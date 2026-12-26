package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale

/** DocuCraft panel bar using the Inkling layout. */
object HcPanelBar {

    class BottomTrayHandle(
        val view: View,
        private val actionButton: TrayIconButton,
        private val divider: View,
    ) {
        /** [label] is kept as the accessibility description; [count] shows as a badge on the check. */
        fun setAction(label: String, visible: Boolean, enabled: Boolean = true, count: Int = 0) {
            actionButton.contentDescription = label
            actionButton.count = count
            actionButton.visibility = if (visible) View.VISIBLE else View.GONE
            divider.visibility = if (visible) View.VISIBLE else View.GONE
            actionButton.isEnabled = enabled
        }
    }

    /** Draw tray icons directly to avoid device-specific vector rendering issues. */
    class TrayIconButton(ctx: Context, private val glyph: Glyph) : View(ctx) {
        enum class Glyph { BACK, CHECK }

        var count = 0
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val path = Path()
        private val badgeRect = RectF()

        init {
            isClickable = true
        }

        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val color = if (isEnabled) Color.BLACK else Color.rgb(158, 158, 158)
            // Glyphs are authored on a 24-unit grid centred in the button.
            val size = minOf(width, height) * 0.56f
            val s = size / 24f
            val ox = (width - size) / 2f
            val oy = (height - size) / 2f
            strokePaint.color = color
            strokePaint.strokeWidth = 2.6f * s
            path.reset()
            when (glyph) {
                Glyph.BACK -> {
                    path.moveTo(ox + 19.5f * s, oy + 12f * s)
                    path.lineTo(ox + 4.5f * s, oy + 12f * s)
                    path.moveTo(ox + 11f * s, oy + 5.5f * s)
                    path.lineTo(ox + 4.5f * s, oy + 12f * s)
                    path.lineTo(ox + 11f * s, oy + 18.5f * s)
                }
                Glyph.CHECK -> {
                    path.moveTo(ox + 4f * s, oy + 12.5f * s)
                    path.lineTo(ox + 9.5f * s, oy + 18f * s)
                    path.lineTo(ox + 20f * s, oy + 6.5f * s)
                }
            }
            canvas.drawPath(path, strokePaint)
            if (count > 0) drawBadge(canvas, color, ox + size + 1.5f * s, oy + 2.5f * s, s)
        }

        private fun drawBadge(canvas: Canvas, color: Int, cx: Float, cy: Float, s: Float) {
            val label = if (count > 99) "99+" else count.toString()
            badgeTextPaint.textSize = 9.5f * s
            val radius = 7.5f * s
            val halfWidth = maxOf(radius, badgeTextPaint.measureText(label) / 2f + 4f * s)
            badgeRect.set(cx - halfWidth, cy - radius, cx + halfWidth, cy + radius)
            badgePaint.color = Color.WHITE
            val ring = 1.5f * s
            canvas.drawRoundRect(
                badgeRect.left - ring, badgeRect.top - ring, badgeRect.right + ring, badgeRect.bottom + ring,
                radius + ring, radius + ring, badgePaint,
            )
            badgePaint.color = color
            canvas.drawRoundRect(badgeRect, radius, radius, badgePaint)
            val baseline = cy - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
            canvas.drawText(label, cx, baseline, badgeTextPaint)
        }
    }

    /** Floating bottom dock used by picker/editor surfaces. */
    fun buildBottomBackTray(
        ctx: Context,
        onBack: () -> Unit,
        onAction: () -> Unit,
    ): BottomTrayHandle {
        // Use the Supernote white fill and three-unit black border.
        val buttonW = HcScale.px(ctx, 168)
        val buttonH = HcScale.px(ctx, 128)
        val tray = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(HcScale.px(ctx, 16), HcScale.px(ctx, 6), HcScale.px(ctx, 16), HcScale.px(ctx, 6))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(HcScale.px(ctx, 3), Color.BLACK)
                cornerRadius = HcScale.px(ctx, 76).toFloat()
            }
        }
        tray.addView(TrayIconButton(ctx, TrayIconButton.Glyph.BACK).apply {
            contentDescription = Strings.t("back_portrait")
            setOnClickListener { onBack() }
        }, LinearLayout.LayoutParams(buttonW, buttonH))
        val action = TrayIconButton(ctx, TrayIconButton.Glyph.CHECK).apply {
            contentDescription = Strings.t("select")
            visibility = View.GONE
            setOnClickListener { onAction() }
        }
        val divider = View(ctx).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(HcScale.px(ctx, 2), HcScale.px(ctx, 68)).apply {
                leftMargin = HcScale.px(ctx, 6)
                rightMargin = HcScale.px(ctx, 6)
            }
            visibility = View.GONE
        }
        tray.addView(divider)
        tray.addView(action, LinearLayout.LayoutParams(buttonW, buttonH))
        return BottomTrayHandle(tray, action, divider)
    }

    /** Match the AIRelay header's back arrow. */
    private class BackChevronDrawable(private val color: Int, private val size: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        init {
            setBounds(0, 0, size, size)
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val s = b.width() / 24f
            paint.color = color
            paint.strokeWidth = 2f * s
            path.reset()
            path.moveTo(b.left + 16.5f * s, b.top + 21f * s)
            path.lineTo(b.left + 7.5f * s, b.top + 12f * s)
            path.lineTo(b.left + 16.5f * s, b.top + 3f * s)
            canvas.drawPath(path, paint)
        }

        override fun getIntrinsicWidth(): Int = size
        override fun getIntrinsicHeight(): Int = size
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun applyBackIcon(button: TextView, color: Int, description: String) {
        val size = HcScale.px(button.context, 56)
        button.text = ""
        button.contentDescription = description
        button.setCompoundDrawablesRelative(BackChevronDrawable(color, size), null, null, null)
    }

    class Handle(
        val view: View,
        private val underlines: List<View>,
        private val bar: View,
        private val tabs: View,
        private val titleView: TextView,
        private val tabViews: List<View>,
        private val separators: List<View>,
        private val closeButton: TextView,
        val actionButton: TextView,
        private val closeLabel: String,
        private val advancedCloseLabel: String,
        private val onClose: () -> Unit,
        private val onAdvancedClose: (() -> Unit)?,
    ) {
        private var singleTitle: String? = null
        private var advancedMode = false

        fun setSingleTitle(label: String?) {
            if (singleTitle == label) return
            singleTitle = label
            titleView.text = label.orEmpty()
            setAdvancedMode(advancedMode)
        }

        fun setActiveTab(index: Int) {
            underlines.forEachIndexed { i, line ->
                line.visibility = if (i == index) View.VISIBLE else View.INVISIBLE
            }
        }

        /** Hide tabs that do not apply to the current host. */
        fun setTabVisible(index: Int, visible: Boolean) {
            tabViews.getOrNull(index)?.visibility = if (visible) View.VISIBLE else View.GONE
            separators.forEachIndexed { i, sep ->
                val left = tabViews.getOrNull(i)?.visibility != View.GONE
                val right = tabViews.getOrNull(i + 1)?.visibility != View.GONE
                sep.visibility = if (left && right) View.VISIBLE else View.GONE
            }
        }

        fun setAction(label: String, visible: Boolean, enabled: Boolean = true) {
            actionButton.text = label
            actionButton.visibility = if (visible) View.VISIBLE else View.GONE
            actionButton.isEnabled = enabled
            actionButton.alpha = if (enabled) 1f else 0.4f
        }

        /** Use white labels on black for the custom layout header. */
        fun setAdvancedMode(enabled: Boolean) {
            advancedMode = enabled
            val dark = enabled || singleTitle != null
            val background = if (dark) Color.BLACK else Color.WHITE
            val foreground = if (dark) Color.WHITE else Color.BLACK
            bar.setBackgroundColor(background)
            closeButton.setTextColor(foreground)
            actionButton.setTextColor(foreground)
            tabs.visibility = if (enabled || singleTitle != null) View.GONE else View.VISIBLE
            titleView.setTextColor(foreground)
            titleView.visibility = if (singleTitle != null) View.VISIBLE else View.GONE
            // Use the same back arrow for close, cancel and return actions.
            applyBackIcon(closeButton, foreground, if (enabled) advancedCloseLabel else closeLabel)
            closeButton.setOnClickListener {
                if (enabled) (onAdvancedClose ?: onClose).invoke() else onClose()
            }
        }
    }

    fun buildTabs(
        ctx: Context,
        labels: List<String>,
        onSelect: (Int) -> Unit,
        onClose: () -> Unit,
        onAction: () -> Unit,
        closeLabel: String = Strings.t("close"),
        actionLabel: String = "",
        actionVisible: Boolean = false,
        advancedCloseLabel: String = Strings.t("back_portrait"),
        onAdvancedClose: (() -> Unit)? = null,
        closeVisible: Boolean = true,
        tabsGravity: Int = Gravity.CENTER,
        showSeparators: Boolean = true,
        /** Header height in the 1920×2560 design coordinate system. */
        barHeightDesignPx: Int = 135,
    ): Handle {
        val barHeight = HcScale.px(ctx, barHeightDesignPx)
        // Match the horizontal inset of the Inkling inbox header.
        val horizontalPad = HcScale.px(ctx, 52)
        val underlines = mutableListOf<View>()
        val tabViews = mutableListOf<View>()
        val separators = mutableListOf<View>()

        fun textPx(v: Int): Float = HcScale.px(ctx, v).toFloat()

        fun makeTab(label: String, index: Int): View {
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(HcScale.px(ctx, 55), 0, HcScale.px(ctx, 55), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                )
            }
            col.addView(TextView(ctx).apply {
                text = label
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx(40))
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    0,
                    1f,
                )
            })
            val underline = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    HcScale.px(ctx, 4),
                )
                setBackgroundColor(Color.BLACK)
                visibility = if (index == 0) View.VISIBLE else View.INVISIBLE
            }
            underlines.add(underline)
            col.addView(underline)
            col.setOnClickListener {
                underlines.forEachIndexed { i, line ->
                    line.visibility = if (i == index) View.VISIBLE else View.INVISIBLE
                }
                onSelect(index)
            }
            return col
        }

        val bar = FrameLayout(ctx).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                barHeight,
            )
        }

        val closeButton = TextView(ctx).apply {
            text = closeLabel
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx(40))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(horizontalPad, 0, horizontalPad, 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.START or Gravity.CENTER_VERTICAL,
            )
            setOnClickListener { onClose() }
        }
        applyBackIcon(closeButton, Color.BLACK, closeLabel)
        closeButton.visibility = if (closeVisible) View.VISIBLE else View.GONE
        bar.addView(closeButton)

        val tabs = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                tabsGravity,
            )
            labels.forEachIndexed { index, label ->
                if (index > 0 && showSeparators) {
                    val sep = View(ctx).apply {
                        setBackgroundColor(Color.BLACK)
                        layoutParams = LinearLayout.LayoutParams(
                            HcScale.px(ctx, 2),
                            HcScale.px(ctx, 40),
                        ).apply { gravity = Gravity.CENTER_VERTICAL }
                    }
                    separators.add(sep)
                    addView(sep)
                }
                val tab = makeTab(label, index)
                tabViews.add(tab)
                addView(tab)
            }
        }
        bar.addView(tabs)
        val titleView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx(44))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            )
        }
        bar.addView(titleView)

        val actionButton = TextView(ctx).apply {
            text = actionLabel
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx(40))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setHorizontallyScrolling(false)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(horizontalPad, 0, horizontalPad, 0)
            // Reserve both conversion labels before the first frame so PDF -> CBZ
            // keeps the same one-line text area during the host's deferred layout.
            minWidth = kotlin.math.ceil(listOf(
                Strings.t("generate_pdf"),
                Strings.t("generate_cbz"),
            ).maxOf { paint.measureText(it) }).toInt() + horizontalPad * 2
            visibility = if (actionVisible) View.VISIBLE else View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL,
            )
            setOnClickListener { onAction() }
        }
        bar.addView(actionButton)

        val wrapper = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar)
            addView(View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1,
                )
                setBackgroundColor(Color.BLACK)
            })
        }
        return Handle(wrapper, underlines, bar, tabs, titleView, tabViews, separators,
            closeButton, actionButton, closeLabel, advancedCloseLabel, onClose, onAdvancedClose)
    }
}
