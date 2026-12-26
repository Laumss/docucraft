package me.laumss.docucraft.print

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.FileOutputStream
import me.laumss.docucraft.common.Strings

/** Map the three Supernote grayscale ink levels to user-selected colors. */
object InkColorRemap {

    /** Options are 0 original, 1 blue, 2 brown and 3 pale gray. */
    val OPTION_LABELS: List<String>
        get() = listOf(
            Strings.t("ink_original"),
            Strings.t("ink_blue"),
            Strings.t("ink_brown"),
            Strings.t("ink_gray"),
        )

    /** Opaque target colors in [OPTION_LABELS] order. */
    val TARGET_COLORS = intArrayOf(
        0,
        0xFF2775A0.toInt(),
        0xFF4E3531.toInt(),
        0xFF88979B.toInt(),
    )

    /** Source grayscale anchors for black, dark gray and light gray. */
    private val GRAY_ANCHORS = intArrayOf(0, 157, 201)

    /** Map luminance to an ink bucket. Use -1 for near-white pixels, including white pen and paper. */
    fun bucketForGray(gray: Int): Int = when {
        gray >= 230 -> -1
        gray >= 179 -> 2
        gray >= 78 -> 1
        else -> 0
    }

    /** Map the penColor grayscale value through [map] for precise rendering. */
    fun mappedTarget(gray: Int, map: IntArray?): Int? {
        if (map == null) return null
        val bucket = bucketForGray(gray)
        if (bucket < 0) return null
        val target = map.getOrElse(bucket) { 0 }
        if (target !in 1..3) return null
        return TARGET_COLORS[target]
    }

    /** Check whether any entry requests a color change. */
    fun isActive(map: IntArray?): Boolean = map != null && map.any { it in 1..3 }

    /** Recolor the PNG in place, restricting the fast path to near-neutral pixels. */
    fun remapFile(path: String, map: IntArray) {
        if (!isActive(map)) return
        editPng(path) { bitmap -> remapSplit(bitmap, emptyList(), map, null) }
    }

    /** Apply document text colors only inside PDF text line boxes. */
    fun remapFileInBoxes(path: String, map: IntArray, boxes: FloatArray) {
        if (!isActive(map) || boxes.size < 4) return
        editPng(path) { bitmap ->
            val w = bitmap.width
            val h = bitmap.height
            val rects = ArrayList<IntArray>(boxes.size / 4)
            for (i in 0 until boxes.size / 4) {
                val l = boxes[i * 4] * w
                val t = boxes[i * 4 + 1] * h
                val r = boxes[i * 4 + 2] * w
                val b = boxes[i * 4 + 3] * h
                val lineH = (b - t).coerceAtLeast(1f)
                pixelRect(l - lineH * 0.2f, t - lineH * 0.12f, r + lineH * 0.2f, b + lineH * 0.12f, w, h)
                    ?.let(rects::add)
            }
            if (rects.isNotEmpty()) remapSplit(bitmap, rects, null, map)
        }
    }

    /** Use [areas] in full-page pixel coordinates for fast note rendering. */
    fun remapFileSplit(path: String, outside: IntArray?, inside: IntArray?, areas: List<android.graphics.RectF>) {
        val out = outside?.takeIf { isActive(it) }
        val inn = inside?.takeIf { isActive(it) }
        if (out == null && inn == null) return
        editPng(path) { bitmap ->
            val rects = areas.mapNotNull { pixelRect(it.left, it.top, it.right, it.bottom, bitmap.width, bitmap.height) }
            remapSplit(bitmap, rects, out, if (rects.isEmpty()) null else inn)
        }
    }

    private fun pixelRect(l: Float, t: Float, r: Float, b: Float, w: Int, h: Int): IntArray? {
        val rect = intArrayOf(
            l.toInt().coerceIn(0, w),
            t.toInt().coerceIn(0, h),
            kotlin.math.ceil(r).toInt().coerceIn(0, w),
            kotlin.math.ceil(b).toInt().coerceIn(0, h),
        )
        return rect.takeIf { it[2] > it[0] && it[3] > it[1] }
    }

    /** Apply [inside] within the union of [rects] and [outside] elsewhere, one row at a time. */
    private fun remapSplit(bitmap: Bitmap, rects: List<IntArray>, outside: IntArray?, inside: IntArray?) {
        val w = bitmap.width
        val h = bitmap.height
        val stripRows = 256
        val pixels = IntArray(w * stripRows)
        val spans = ArrayList<IntArray>()
        val merged = ArrayList<Int>()
        var y = 0
        while (y < h) {
            val rows = minOf(stripRows, h - y)
            val strip = rects.filter { it[1] < y + rows && it[3] > y }
            if (outside == null && (inside == null || strip.isEmpty())) {
                y += rows
                continue
            }
            bitmap.getPixels(pixels, 0, w, 0, y, w, rows)
            for (row in 0 until rows) {
                val py = y + row
                val base = row * w
                spans.clear()
                for (rect in strip) if (rect[1] <= py && py < rect[3]) spans += rect
                spans.sortBy { it[0] }
                merged.clear()
                for (span in spans) {
                    val last = merged.size - 1
                    if (last >= 1 && span[0] <= merged[last]) {
                        merged[last] = maxOf(merged[last], span[2])
                    } else {
                        merged += span[0]
                        merged += span[2]
                    }
                }
                var x = 0
                var k = 0
                while (k < merged.size) {
                    val start = merged[k]
                    val stop = merged[k + 1]
                    if (outside != null) for (i in x until start) pixels[base + i] = remapPixel(pixels[base + i], outside)
                    if (inside != null) for (i in start until stop) pixels[base + i] = remapPixel(pixels[base + i], inside)
                    x = stop
                    k += 2
                }
                if (outside != null) for (i in x until w) pixels[base + i] = remapPixel(pixels[base + i], outside)
            }
            bitmap.setPixels(pixels, 0, w, 0, y, w, rows)
            y += rows
        }
    }

    /** Preserve colored, near-white and translucent pixels when applying [map]. */
    internal fun remapPixel(color: Int, map: IntArray): Int {
        val alpha = color ushr 24
        if (alpha < 0x20) return color
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        // Limit changes to near-neutral pixels so colored content keeps its original appearance.
        if (maxOf(r, g, b) - minOf(r, g, b) > 24) return color
        val lum = (r * 77 + g * 150 + b * 29) shr 8
        val bucket = bucketForGray(lum)
        if (bucket < 0) return color
        val target = map.getOrElse(bucket) { 0 }
        if (target !in 1..3) return color
        val anchor = GRAY_ANCHORS[bucket]
        val span = maxOf(anchor, 255 - anchor).coerceAtLeast(1)
        val coverage = (1f - kotlin.math.abs(lum - anchor).toFloat() / span).coerceIn(0f, 1f)
        if (coverage <= 0f) return color
        val tc = TARGET_COLORS[target]
        val tr = (tc shr 16) and 0xFF
        val tg = (tc shr 8) and 0xFF
        val tb = tc and 0xFF
        val inv = 1f - coverage
        val nr = (tr * coverage + 255 * inv).toInt().coerceIn(0, 255)
        val ng = (tg * coverage + 255 * inv).toInt().coerceIn(0, 255)
        val nb = (tb * coverage + 255 * inv).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (nr shl 16) or (ng shl 8) or nb
    }

    /** Decode a mutable bitmap, apply [edit] and save the PNG to the same path. */
    private inline fun editPng(path: String, edit: (Bitmap) -> Unit) {
        // decodeFile returns an immutable bitmap. Calling setPixels on it throws IllegalStateException.
        val decoded = BitmapFactory.decodeFile(path)
            ?: throw IllegalStateException(Strings.t("ink_read_failed", path))
        val bitmap = decoded.copy(Bitmap.Config.ARGB_8888, true)
            ?: throw IllegalStateException(Strings.t("ink_copy_failed", path))
        if (decoded !== bitmap) decoded.recycle()
        try {
            edit(bitmap)
            FileOutputStream(path).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    Strings.t("ink_encode_failed")
                }
            }
        } finally {
            bitmap.recycle()
        }
    }
}
