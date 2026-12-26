package me.laumss.docucraft.grid

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import java.io.File
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.print.PrintSession

/**
 * Picker thumbnails: grayscale baseline JPEG files sized to the grid cell.
 * Encoding goes through libdocucraft_jni (the same fast-DCT baseline encoder as
 * the raster PDF pages); Bitmap.compress(JPEG) is the fallback.
 */
object ThumbnailCodec {
    private const val TAG = "ThumbnailCodec"
    const val JPEG_QUALITY = 85

    private val nativeReady: Boolean by lazy {
        try {
            System.loadLibrary("docucraft_jni")
            true
        } catch (t: Throwable) {
            AppLog.w(TAG, "native JPEG encoder unavailable, using Bitmap.compress", t)
            false
        }
    }

    @JvmStatic
    private external fun nativeEncodeGrayJpeg(bitmap: Bitmap, quality: Int): ByteArray?

    /** Thumbnail width for a view [viewWidth] px wide: next multiple of 64, 128..[max]. */
    fun widthFor(viewWidth: Int, max: Int = PrintSession.THUMBNAIL_TARGET_WIDTH): Int =
        ((viewWidth + 63) / 64 * 64).coerceIn(128, max.coerceAtLeast(128))

    fun encode(bitmap: Bitmap): ByteArray {
        if (nativeReady && bitmap.config == Bitmap.Config.ARGB_8888) {
            runCatching { nativeEncodeGrayJpeg(bitmap, JPEG_QUALITY) }
                .onFailure { AppLog.w(TAG, "native JPEG encode failed: ${it.message}") }
                .getOrNull()?.let { return it }
        }
        val out = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) { "JPEG encode failed" }
        return out.toByteArray()
    }

    /** Encodes [bitmap] into [target] through a temp file, so readers never see half a file. */
    fun write(bitmap: Bitmap, target: File) {
        val bytes = encode(bitmap)
        synchronized(ThumbnailCodec::class.java) {
            val directory = requireNotNull(target.parentFile)
            directory.mkdirs()
            val temp = File.createTempFile("thumb-", ".tmp", directory)
            try {
                temp.writeBytes(bytes)
                check(temp.renameTo(target)) { "Could not commit thumbnail" }
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * Decodes [source] (any format BitmapFactory reads) scaled to [width] px,
     * composited on white (host PNGs of .mark layers are transparent), and
     * writes it to [target] as JPEG.
     */
    fun transcode(source: String, target: File, width: Int) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { Strings.t("thumb_decode_failed") }
        val decoded = BitmapFactory.decodeFile(
            source, BitmapFactory.Options().apply { inSampleSize = sampleFor(bounds.outWidth, width) },
        ) ?: error(Strings.t("thumb_decode_failed"))
        try {
            val outW = width.coerceAtMost(decoded.width)
            val outH = Math.round(outW * decoded.height.toFloat() / decoded.width).coerceAtLeast(1)
            val page = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            try {
                page.eraseColor(Color.WHITE)
                Canvas(page).drawBitmap(decoded, null, Rect(0, 0, outW, outH),
                    Paint(Paint.FILTER_BITMAP_FLAG))
                write(page, target)
            } finally {
                page.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

    /** Decodes a thumbnail for display in a view about [reqWidth] px wide. */
    fun decodeForView(path: String, reqWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0) return null
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, reqWidth)
            // Gray pages: RGB_565 halves the memory of ARGB_8888 with no visible loss.
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }

    /** Largest power-of-two sample that keeps the decoded width >= [reqWidth]. */
    private fun sampleFor(sourceWidth: Int, reqWidth: Int): Int {
        var sample = 1
        while (sourceWidth / (sample * 2) >= reqWidth.coerceAtLeast(1)) sample *= 2
        return sample
    }
}
