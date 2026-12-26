package me.laumss.docucraft.grid

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import me.laumss.docucraft.host.HcScale

/** Show the grid scrub indicator on the side of the active slider. */
internal class PageGridScrubBar(ctx: Context) : View(ctx) {
    /** Draw on the same side as the slider. */
    var rightSide = true

    private var pageCount = 1
    private var first = 0
    private var last = 0
    private var origin: Int? = null
    private var history: List<Int> = emptyList()
    private var chapters: List<PageImages.Chapter> = emptyList()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rangePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        typeface = Typeface.DEFAULT_BOLD
        textSize = spPx(20f)
    }
    private val chapterPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = spPx(15f)
    }
    private val rect = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    fun setDocument(pageCount: Int, chapters: List<PageImages.Chapter>, origin: Int?, history: List<Int>) {
        this.pageCount = pageCount.coerceAtLeast(1)
        this.chapters = chapters
        this.origin = origin
        this.history = history
        invalidate()
    }

    /** Zero-based page indices for the visible screen. */
    fun setRange(first: Int, last: Int) {
        this.first = first
        this.last = last.coerceAtLeast(first)
        invalidate()
    }

    private fun dp(v: Int): Float = HcScale.dp(context, v).toFloat()

    private fun spPx(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, HcScale.sp(context, v), resources.displayMetrics)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val line = HcScale.px(context, 2).coerceAtLeast(1).toFloat()
        val dir = if (rightSide) 1f else -1f
        val trackX = if (rightSide) w - dp(30) else dp(30)
        val top = dp(40)
        val bottom = h - dp(40)
        val trackH = (bottom - top).coerceAtLeast(1f)
        // The track runs from the first page at the top to the last at the bottom.
        fun y(page: Float) = top + trackH * page / pageCount

        val half = dp(9) / 2f
        rect.set(trackX - half, top, trackX + half, bottom)
        val radius = HcScale.px(context, 8).toFloat()
        fill.color = Color.WHITE
        canvas.drawRoundRect(rect, radius, radius, fill)
        stroke.color = Color.BLACK
        stroke.strokeWidth = line
        rect.inset(line / 2f, line / 2f)
        canvas.drawRoundRect(rect, radius, radius, stroke)

        // Place small markers for the starting page and jump history outside the track near the screen edge.
        val dotX = trackX + dir * dp(19)
        val dotR = dp(4)
        for (page in history) {
            val cy = y(page + 0.5f)
            fill.color = Color.WHITE
            canvas.drawCircle(dotX, cy, dotR, fill)
            canvas.drawCircle(dotX, cy, dotR - line / 2f, stroke)
        }
        origin?.let {
            fill.color = Color.BLACK
            canvas.drawCircle(dotX, y(it + 0.5f), dotR, fill)
        }

        val thumbY = y((first + last + 1) / 2f)
        fill.color = Color.BLACK
        canvas.drawCircle(trackX, thumbY, dp(26) / 2f, fill)

        drawLabel(canvas, thumbY, trackX, line)
    }

    private fun drawLabel(canvas: Canvas, centerY: Float, trackX: Float, line: Float) {
        val range = if (first == last) "${first + 1} / $pageCount" else "${first + 1}–${last + 1} / $pageCount"
        val chapter = chapters.lastOrNull { it.page <= last }?.title
        val pad = dp(12)
        val gap = dp(6)
        val inner = if (rightSide) trackX - dp(13) - dp(12) else width - (trackX + dp(13) + dp(12))
        val maxW = minOf(dp(440), inner - dp(8))
        if (maxW <= pad * 2) return
        val title = chapter?.let {
            TextUtils.ellipsize(it, chapterPaint, maxW - pad * 2, TextUtils.TruncateAt.END).toString()
        }?.takeIf { it.isNotEmpty() }
        val textW = maxOf(rangePaint.measureText(range), title?.let { chapterPaint.measureText(it) } ?: 0f)
        val boxW = (textW + pad * 2).coerceAtMost(maxW)
        val rangeH = rangePaint.descent() - rangePaint.ascent()
        val chapterH = chapterPaint.descent() - chapterPaint.ascent()
        val boxH = pad * 2 + rangeH + if (title != null) gap + chapterH else 0f
        val left = if (rightSide) trackX - dp(13) - dp(12) - boxW else trackX + dp(13) + dp(12)
        val topY = (centerY - boxH / 2f).coerceIn(dp(8), (height - boxH - dp(8)).coerceAtLeast(dp(8)))
        rect.set(left, topY, left + boxW, topY + boxH)
        val radius = HcScale.px(context, 8).toFloat()
        fill.color = Color.WHITE
        canvas.drawRoundRect(rect, radius, radius, fill)
        stroke.color = Color.BLACK
        stroke.strokeWidth = line
        rect.inset(line / 2f, line / 2f)
        canvas.drawRoundRect(rect, radius, radius, stroke)
        val rangeBase = topY + pad - rangePaint.ascent()
        canvas.drawText(range, left + pad, rangeBase, rangePaint)
        if (title != null) {
            canvas.drawText(title, left + pad, rangeBase + rangePaint.descent() + gap - chapterPaint.ascent(), chapterPaint)
        }
    }
}
