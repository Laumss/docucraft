package me.laumss.docucraft.ui.convert

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Navigation state for the fullscreen bottom pager bar. */
internal data class FullscreenNavState(
    val visible: Boolean,
    val label: String = "",
    val canPrevUnit: Boolean = false,
    val canPrevPage: Boolean = false,
    val canNextPage: Boolean = false,
    val canNextUnit: Boolean = false,
)

/** Canvas-drawn Ratta pagination arrow (`|<`, `<`, `>`, `>|`) matching the Loominary/Ratta bottom pager style. */
internal class FullscreenPagerArrow(ctx: Context, key: String) : View(ctx) {
    private val direction = if (key == "first" || key == "pre") -1f else 1f
    private val edge = key == "first" || key == "last"
    private val path = Path()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.6f
    }

    override fun onDraw(canvas: Canvas) {
        val scale = minOf(width, height) / 32f
        val saved = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(direction * scale, scale)
        pen.color = if (isEnabled) Color.BLACK else Color.rgb(169, 169, 169)
        if (edge) {
            canvas.drawLine(10f, -10f, 10f, 10f, pen)
            canvas.translate(-3f, 0f)
        }
        path.rewind()
        path.moveTo(-5f, -10f)
        path.lineTo(5f, 0f)
        path.lineTo(-5f, 10f)
        canvas.drawPath(path, pen)
        canvas.restoreToCount(saved)
    }
}

/**
 * Top-right close button, same as the Mosaic whiteboard's (`chrome/Toolbar.kt` CloseButton): a transparent 64dp
 * touch area, 8dp from the top and 24dp from the right, with a white-filled black circle and a thin cross drawn in
 * the middle 56% (24-unit glyph: circle r 8.6, cross 8.7–15.3, stroke 2dp × 0.65). Sizes use plain density, as Mosaic does.
 */
private class FullscreenCloseButton(ctx: Context) : View(ctx) {
    companion object {
        const val SIZE_DP = 64f
        const val TOP_MARGIN_DP = 8f
        const val RIGHT_MARGIN_DP = 24f
        private const val GLYPH_FILL = 0.56f
        private const val STROKE_DP = 2f * 0.65f
    }

    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.BLACK
        strokeWidth = STROKE_DP * ctx.resources.displayMetrics.density
    }
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        val s = (minOf(width, height) * GLYPH_FILL).toInt().coerceAtLeast(1).toFloat()
        val left = ((width - s) / 2).toInt().toFloat()
        val top = ((height - s) / 2).toInt().toFloat()
        fun u(v: Float) = v / 24f * s
        canvas.drawCircle(left + u(12f), top + u(12f), u(8.6f), paper)
        canvas.drawCircle(left + u(12f), top + u(12f), u(8.6f), pen)
        canvas.drawLine(left + u(8.7f), top + u(8.7f), left + u(15.3f), top + u(15.3f), pen)
        canvas.drawLine(left + u(15.3f), top + u(8.7f), left + u(8.7f), top + u(15.3f), pen)
    }
}

/**
 * Full-screen preview overlay:
 * - Portrait shows 1 full page; Landscape shows 2 pages side-by-side when available.
 * - Supports horizontal left/right finger swipe to turn pages, plus the clean 4-arrow Ratta/Loominary bottom pager bar.
 * - No tap-to-zoom or tap-to-hide surprises; top-right × or Back exits cleanly.
 */
@SuppressLint("ClickableViewAccessibility")
internal class FullscreenPreviewOverlay(
    private val ctx: Context,
    private val onPrevUnit: () -> Unit,
    private val onPrevPage: () -> Unit,
    private val onNextPage: () -> Unit,
    private val onNextUnit: () -> Unit,
    private val onClose: () -> Unit,
) {
    private fun dp(v: Int) = HcScale.dp(ctx, v)

    internal val pageImage = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.WHITE)
    }

    internal val secondPageImage = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.WHITE)
        visibility = View.GONE
    }

    private val pagesRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.WHITE)
        addView(pageImage, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        addView(secondPageImage, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(8)
        })
    }

    private val textContent = TextView(ctx).apply {
        setTextColor(Color.BLACK)
        textSize = HcScale.sp(ctx, 16f)
        val pad = dp(24)
        setPadding(pad, pad, pad, pad)
    }
    private val textScroll = ScrollView(ctx).apply {
        setBackgroundColor(Color.WHITE)
        addView(textContent)
        visibility = View.GONE
    }

    private val statusText = TextView(ctx).apply {
        setTextColor(Color.BLACK)
        setBackgroundColor(Color.WHITE)
        textSize = HcScale.sp(ctx, 16f)
        gravity = Gravity.CENTER
        val pad = dp(16)
        setPadding(pad, pad, pad, pad)
        visibility = View.GONE
    }

    private val pagerButtons = mutableMapOf<String, Pair<View, FullscreenPagerArrow>>()
    private fun sideBtn(key: String, desc: String, action: () -> Unit): FrameLayout {
        val icon = FullscreenPagerArrow(ctx, key).apply { contentDescription = desc }
        val box = FrameLayout(ctx).apply {
            isClickable = true
            contentDescription = desc
            addView(icon, FrameLayout.LayoutParams(HcScale.px(ctx, 32), HcScale.px(ctx, 32), Gravity.CENTER))
            setOnClickListener { if (isEnabled) action() }
        }
        pagerButtons[key] = box to icon
        return box
    }

    internal val prevSideButton = sideBtn("pre", Strings.t("picker_previous_page"), onPrevPage)
    internal val nextSideButton = sideBtn("next", Strings.t("picker_next_page"), onNextPage)

    private val pagesWithSides = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Color.WHITE)
        addView(prevSideButton, LinearLayout.LayoutParams(dp(42), LinearLayout.LayoutParams.MATCH_PARENT))
        addView(pagesRow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        })
        addView(nextSideButton, LinearLayout.LayoutParams(dp(42), LinearLayout.LayoutParams.MATCH_PARENT))
    }

    private val pager = PreviewPager(ctx).apply { setUnitActions(onPrevUnit, onNextUnit) }
    private val pagerBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
        visibility = View.GONE
        addView(View(ctx).apply { setBackgroundColor(Color.rgb(220, 220, 220)) },
            LinearLayout.LayoutParams(-1, HcScale.px(ctx, 1).coerceAtLeast(1)))
        addView(pager, LinearLayout.LayoutParams(-1, dp(48)))
    }

    private var currentNav = FullscreenNavState(visible = false)

    val view: FrameLayout = FrameLayout(ctx).apply {
        setBackgroundColor(Color.WHITE)
        isClickable = true

        val closeBtn = FullscreenCloseButton(ctx).apply {
            contentDescription = Strings.t("close")
            setOnClickListener { onClose() }
        }

        val swipeThreshold = maxOf(ViewConfiguration.get(ctx).scaledTouchSlop * 2, dp(42)).toFloat()
        var downX = 0f
        var downY = 0f
        var trackingSwipe = false

        val stage = object : FrameLayout(ctx) {
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                val tool = ev.getToolType(0)
                if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) return false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.x
                        downY = ev.y
                        trackingSwipe = true
                    }
                    MotionEvent.ACTION_MOVE -> if (trackingSwipe) {
                        val dx = ev.x - downX
                        val dy = ev.y - downY
                        if (abs(dx) >= swipeThreshold * 0.5f && abs(dx) > abs(dy) * 1.3f) return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> trackingSwipe = false
                }
                return false
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                val tool = event.getToolType(0)
                if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        trackingSwipe = true
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (trackingSwipe) {
                            trackingSwipe = false
                            val dx = event.x - downX
                            val dy = event.y - downY
                            if (abs(dx) >= swipeThreshold && abs(dx) > abs(dy) * 1.3f) {
                                if (dx < 0 && currentNav.canNextPage) onNextPage()
                                else if (dx > 0 && currentNav.canPrevPage) onPrevPage()
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        trackingSwipe = false
                        return false
                    }
                    else -> return trackingSwipe
                }
            }
        }.apply {
            addView(pagesWithSides, FrameLayout.LayoutParams(-1, -1))
            addView(textScroll, FrameLayout.LayoutParams(-1, -1))
            addView(statusText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            val density = ctx.resources.displayMetrics.density
            val btnSz = (FullscreenCloseButton.SIZE_DP * density).roundToInt()
            addView(closeBtn, FrameLayout.LayoutParams(btnSz, btnSz, Gravity.TOP or Gravity.END).apply {
                topMargin = (FullscreenCloseButton.TOP_MARGIN_DP * density).roundToInt()
                marginEnd = (FullscreenCloseButton.RIGHT_MARGIN_DP * density).roundToInt()
            })
        }

        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(pagerBar, LinearLayout.LayoutParams(-1, -2))
        }
        addView(column, FrameLayout.LayoutParams(-1, -1))
    }

    fun bind(
        bitmap: Bitmap?,
        secondBitmap: Bitmap?,
        text: String?,
        nav: FullscreenNavState,
        showTwoPages: Boolean,
        statusMessage: String? = null,
    ) {
        currentNav = nav
        if (text != null) {
            textContent.text = text
            textScroll.visibility = View.VISIBLE
            pagesWithSides.visibility = View.GONE
        } else {
            pageImage.setImageBitmap(bitmap)
            secondPageImage.setImageBitmap(if (showTwoPages) secondBitmap else null)
            secondPageImage.visibility = if (showTwoPages && secondBitmap != null) View.VISIBLE else View.GONE
            pagesWithSides.visibility = View.VISIBLE
            textScroll.visibility = View.GONE
        }
        if (!statusMessage.isNullOrBlank()) {
            statusText.text = statusMessage
            statusText.visibility = View.VISIBLE
        } else {
            statusText.visibility = View.GONE
        }
        val sideVis = if (nav.visible && text == null) View.VISIBLE else View.GONE
        prevSideButton.visibility = sideVis
        nextSideButton.visibility = sideVis
        if (nav.visible) {
            pager.bind(nav)
            pagerBar.visibility = View.VISIBLE
            setBtnEnabled("pre", nav.canPrevPage)
            setBtnEnabled("next", nav.canNextPage)
        } else {
            pagerBar.visibility = View.GONE
        }
    }

    private fun setBtnEnabled(key: String, enabled: Boolean) {
        pagerButtons[key]?.let { (box, icon) ->
            box.isEnabled = enabled
            icon.isEnabled = enabled
            icon.invalidate()
        }
    }
}
