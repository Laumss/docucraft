package me.laumss.docucraft.common

import android.graphics.Matrix
import android.media.ExifInterface

/** Bitmap.createBitmap normalizes the transformed bounds, including negative coordinates. */
internal object ExifTransform {
    fun matrix(orientation: Int): Matrix? = values(orientation)?.let { Matrix().apply { setValues(it) } }

    fun values(orientation: Int): FloatArray? = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform(-1, 0, 0, 1)
        ExifInterface.ORIENTATION_ROTATE_180 -> transform(-1, 0, 0, -1)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform(1, 0, 0, -1)
        // 5 and 7 are rotations of +90 and -90 followed by horizontal reflection.
        ExifInterface.ORIENTATION_TRANSPOSE -> transform(0, 1, 1, 0)
        ExifInterface.ORIENTATION_ROTATE_90 -> transform(0, -1, 1, 0)
        ExifInterface.ORIENTATION_TRANSVERSE -> transform(0, -1, -1, 0)
        ExifInterface.ORIENTATION_ROTATE_270 -> transform(0, 1, -1, 0)
        else -> null
    }

    private fun transform(a: Int, b: Int, c: Int, d: Int) =
        floatArrayOf(a.toFloat(), b.toFloat(), 0f, c.toFloat(), d.toFloat(), 0f, 0f, 0f, 1f)
}
