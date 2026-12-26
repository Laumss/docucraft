package me.laumss.docucraft.ui.picker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.File
import java.util.Locale

/** Only the filename is readable. For plain text, retain coarse line widths from a bounded prefix. */
internal fun documentCard(file: File, width: Int, height: Int): Bitmap {
    val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    canvas.drawColor(Color.WHITE)
    val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textSize = width * .095f
    }
    val x = width * .11f
    val right = width - x
    val format = file.extension.uppercase(Locale.ROOT)
    canvas.drawText(if (format == "MARKDOWN") "MD" else format, x, height * .16f, ink)
    canvas.drawRect(x, height * .205f, right, height * .217f, ink)

    ink.textSize = width * .145f
    val title = file.nameWithoutExtension.replace('\n', ' ')
    val layout = StaticLayout.Builder.obtain(title, 0, title.length, ink, (right - x).toInt().coerceAtLeast(1))
        .setIncludePad(false).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build()
    canvas.save()
    canvas.translate(x, height * .275f)
    layout.draw(canvas)
    canvas.restore()

    val lines = when (format) {
        "TXT", "MD", "MARKDOWN" -> openingLines(file)
        else -> listOf(1f, .85f, .55f)
    }
    ink.color = Color.GRAY
    lines.forEachIndexed { i, fraction ->
        val y = height * (.655f + .047f * i)
        if (fraction > 0) canvas.drawRect(x, y, x + (right - x) * fraction, y + height * .014f, ink)
    }
    return image
}

private fun openingLines(file: File): List<Float> {
    val prefix = CharArray(1024)
    val count = file.bufferedReader().use { it.read(prefix) }
    if (count <= 0) return emptyList()
    return buildList {
        for (line in String(prefix, 0, count).trim().lineSequence()) {
            var remaining = line.trim().length
            do {
                add(when {
                    remaining == 0 -> 0f
                    remaining <= 6 -> .35f
                    remaining <= 14 -> .65f
                    remaining <= 20 -> .85f
                    else -> 1f
                })
                if (size == 6) return@buildList
                remaining -= 24
            } while (remaining > 0)
        }
    }
}
