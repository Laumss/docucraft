package me.laumss.docucraft.print

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.util.SizeF
import android.view.Surface
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.host.Element

/** Identify the coordinate space of the page's ink contours (Element.contoursSrc). */
object PageContourFrame {
    private const val TAG = "PageContourFrame"
    private const val SNAP_TOLERANCE = 0.03
    private const val MIN_SPREAD_PX = 48f

    data class Scale(val x: Float, val y: Float, val source: String) {
        val identity: Boolean get() = x == 1f && y == 1f

        companion object {
            val IDENTITY = Scale(1f, 1f, "page")
        }
    }

    fun resolve(ctx: Context, elements: List<Element>, pageW: Int, pageH: Int, label: String): Scale {
        if (pageW <= 1 || pageH <= 1) return Scale.IDENTITY
        val display = expectedDisplay(ctx, pageW.toFloat(), pageH.toFloat())
        val displayScale = Scale(pageW / display.width, pageH / display.height, "display")

        // Fit page = k × contour by least squares through the origin, allowing for pen width.
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0; var syx = 0.0
        var measured = 0
        var minPx = Float.POSITIVE_INFINITY; var maxPx = Float.NEGATIVE_INFINITY
        var minPy = Float.POSITIVE_INFINITY; var maxPy = Float.NEGATIVE_INFINITY
        val pointBounds = Bounds()
        val contourBounds = Bounds()
        for (el in elements) {
            if (el.type != Element.TRAIL_TYPE_STROKE) continue
            val p = Bounds()
            val raw: Any? = el.stroke?.points
            when (raw) {
                is IntArray -> for (i in 0 until raw.size / 2) p.add(raw[i * 2].toFloat(), raw[i * 2 + 1].toFloat())
                is FloatArray -> for (i in 0 until raw.size / 2) p.add(raw[i * 2], raw[i * 2 + 1])
            }
            if (p.empty) continue
            val c = Bounds()
            el.contoursSrc?.forEach { ring ->
                for (i in 0 until ring.size / 2) c.add(ring[i * 2], ring[i * 2 + 1])
            }
            if (c.empty) continue
            val pcx = p.cx; val pcy = p.cy; val ccx = c.cx; val ccy = c.cy
            sxx += ccx.toDouble() * ccx; sxy += ccx.toDouble() * pcx
            syy += ccy.toDouble() * ccy; syx += ccy.toDouble() * pcy
            minPx = min(minPx, pcx); maxPx = max(maxPx, pcx)
            minPy = min(minPy, pcy); maxPy = max(maxPy, pcy)
            pointBounds.add(p); contourBounds.add(c)
            measured++
        }

        val redraw = elements.firstOrNull { it.contoursSrc?.any { ring -> ring.isNotEmpty() } == true }
            ?.let { "${it.redrawWidth}x${it.redrawHeight}" } ?: "none"
        val spreadOk = measured > 0 && sxx > 0.0 && syy > 0.0 &&
            (maxPx - minPx >= MIN_SPREAD_PX || maxPy - minPy >= MIN_SPREAD_PX || measured == 1)
        val result: Scale
        var fit = "none"
        if (!spreadOk) {
            result = Scale.IDENTITY
        } else {
            val kx = (sxy / sxx).toFloat()
            val ky = (syx / syy).toFloat()
            fit = "%.4f,%.4f".format(kx, ky)
            fun offBy(s: Scale): Double = max(abs(ln(kx / s.x.toDouble())), abs(ln(ky / s.y.toDouble())))
            val best = listOf(Scale.IDENTITY, displayScale).minByOrNull { offBy(it) }!!
            result = if (offBy(best) <= SNAP_TOLERANCE) best
            else if (kx.isFinite() && ky.isFinite() && kx > 0f && ky > 0f) Scale(kx, ky, "measured")
            else Scale.IDENTITY
        }
        AppLog.i(TAG, "[$label] contour frame=${result.source} scale=${result.x},${result.y} " +
            "page=${pageW}x$pageH displayRule=${display.width.toInt()}x${display.height.toInt()} " +
            "redraw=$redraw fit=$fit strokes=$measured points=$pointBounds contours=$contourBounds" +
            if (result.source == "measured") " MISMATCH: fitted scale matches neither page nor display frame" else "")
        return result
    }

    /** Use the page orientation to choose the host's reference dimensions. */
    fun expectedDisplay(ctx: Context, pageW: Float, pageH: Float): SizeF {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val (w, h) = try {
            if (wm != null && Build.VERSION.SDK_INT >= 30) {
                wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
            } else if (wm != null) {
                @Suppress("DEPRECATION")
                Point().also { wm.defaultDisplay.getRealSize(it) }.let { it.x to it.y }
            } else {
                ctx.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
            }
        } catch (_: Exception) {
            ctx.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        }
        val rotation = try {
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
        val screenLandscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val short = min(w, h).toFloat().coerceAtLeast(1f)
        val long = max(w, h).toFloat().coerceAtLeast(1f)
        val pageLandscape = pageW > pageH
        val base = if (pageLandscape) SizeF(long, short) else SizeF(short, long)
        if (pageLandscape == screenLandscape) return base
        val grow = long / short
        return SizeF(base.width * grow, base.height * grow)
    }

    private class Bounds {
        var l = Float.POSITIVE_INFINITY; var t = Float.POSITIVE_INFINITY
        var r = Float.NEGATIVE_INFINITY; var b = Float.NEGATIVE_INFINITY
        val empty: Boolean get() = l > r
        val cx: Float get() = (l + r) / 2f
        val cy: Float get() = (t + b) / 2f

        fun add(x: Float, y: Float) {
            if (!x.isFinite() || !y.isFinite()) return
            l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y)
        }

        fun add(o: Bounds) {
            if (o.empty) return
            add(o.l, o.t); add(o.r, o.b)
        }

        override fun toString(): String =
            if (empty) "none" else "[${l.toInt()},${t.toInt()},${r.toInt()},${b.toInt()}]"
    }
}
