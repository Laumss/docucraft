package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import me.laumss.docucraft.host.HcScale

internal data class StepperRefs(val value: TextView, val slider: SeekBar)

/** Match the settings slider's active appearance while dragging. */
private class HistorySeekBar(ctx: Context) : SeekBar(ctx) {
    private var changing = false

    fun setProgressStatus(isChanging: Boolean) {
        if (changing == isChanging) return
        changing = isChanging
        thumb = thumbDrawable(isChanging)
        invalidate()
    }

    private fun thumbDrawable(isChanging: Boolean = false): Drawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(if (isChanging) Color.BLACK else Color.WHITE)
        if (!isChanging) {
            setStroke(HcScale.px(context, 2).coerceAtLeast(1), Color.BLACK)
        }
        // Keep the same 26dp diameter before, during, and after dragging.
        val size = HcScale.dp(context, 26)
        setSize(size, size)
    }
}

/** Draw the increment and decrement controls directly for consistent rendering. */
internal class DrawnStepperButton(ctx: Context, private val plus: Boolean) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = HcScale.px(ctx, if (plus) 4 else 5).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val color = if (isEnabled) Color.BLACK else Color.rgb(158, 158, 158)
        paint.color = color
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) * 0.44f
        canvas.drawCircle(cx, cy, radius, paint)
        if (plus) {
            canvas.drawLine(cx, cy - radius * .36f, cx, cy + radius * .36f, paint)
        }
        canvas.drawLine(cx - radius * .36f, cy, cx + radius * .36f, cy, paint)
    }
}

internal fun buildTextStepper(
    ctx: Context,
    label: String = "",
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onSliderProgress: ((Int) -> Unit)? = null,
    /** True when a slider drag starts, false when it ends. */
    onTracking: ((Boolean) -> Unit)? = null,
    maxProgress: Int = 100,
): LinearLayout {
    fun d(v: Int) = HcScale.dp(ctx, v)
    val row = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        minimumHeight = d(80)
    }
    val header = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            d(20),
        )
    }
    if (label.isNotEmpty()) {
        header.addView(TextView(ctx).apply {
            text = label
            textSize = HcScale.sp(ctx, 15.5f)
            setTextColor(Color.BLACK)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
        })
    }
    val value = TextView(ctx).apply {
        textSize = HcScale.sp(ctx, 16f)
        setTextColor(Color.BLACK)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        gravity = Gravity.CENTER
        minWidth = d(64)
        setPadding(d(8), 0, d(8), 0)
    }
    row.addView(header)
    val controls = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            d(60),
        )
    }
    fun stepButton(plus: Boolean, action: () -> Unit) =
        HcWidgets.stepperButton(ctx, plus, action).apply {
            layoutParams = LinearLayout.LayoutParams(d(26), d(26))
        }
    val minusButton = stepButton(false, onMinus)
    val plusButton = stepButton(true, onPlus)
    controls.addView(minusButton)
    val slider = HistorySeekBar(ctx).apply {
        max = maxProgress
        progress = 0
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
            setLayerHeight(0, HcScale.dp(ctx, 9).coerceAtLeast(1))
            setLayerGravity(0, Gravity.CENTER_VERTICAL or Gravity.FILL_HORIZONTAL)
        }
        thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(HcScale.px(ctx, 2).coerceAtLeast(1), Color.BLACK)
            val size = HcScale.dp(ctx, 26)
            setSize(size, size)
        }
        layoutParams = LinearLayout.LayoutParams(0, d(36), 1f).apply {
            marginStart = d(8)
            marginEnd = d(8)
        }
        var last = progress
        fun updateButton(view: View, enabled: Boolean) {
            view.isEnabled = enabled
            view.invalidate()
        }
        fun updateEndpointButtons(value: Int) {
            updateButton(minusButton, value > 0)
            updateButton(plusButton, value < maxProgress)
        }
        updateEndpointButtons(progress)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                updateEndpointButtons(progress)
                if (!fromUser) {
                    // A model refresh updates this row's own baseline only.
                    // Without this, the next drag replays a stale delta.
                    last = progress
                    return
                }
                if (progress == last) return
                if (onSliderProgress != null) {
                    onSliderProgress(progress)
                } else {
                    val direction = if (progress > last) 1 else -1
                    repeat(kotlin.math.abs(progress - last)) {
                        if (direction > 0) onPlus() else onMinus()
                    }
                }
                // The callback may round to a discrete model step and
                // refresh this row synchronously. Keep the actual visual
                // position as the next drag baseline.
                last = seekBar.progress
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {
                setProgressStatus(true)
                onTracking?.invoke(true)
            }
            override fun onStopTrackingTouch(seekBar: SeekBar) {
                setProgressStatus(false)
                last = progress
                updateEndpointButtons(progress)
                onTracking?.invoke(false)
            }
        })
    }
    controls.addView(slider)
    controls.addView(plusButton)
    controls.addView(value)
    row.addView(controls)
    row.tag = StepperRefs(value, slider)
    return row
}
