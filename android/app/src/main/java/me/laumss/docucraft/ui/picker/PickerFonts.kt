package me.laumss.docucraft.ui.picker

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.common.PluginIdentity
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.HcScale
import java.io.File
import java.util.concurrent.Executor

/** A separate row stays above folder navigation, including when the storage grid is empty. */
internal fun pinnedFonts(
    ctx: Context, current: String, files: List<String>, executor: Executor, select: (String) -> Unit,
): LinearLayout {
    fun dp(n: Int) = HcScale.dp(ctx, n)
    val row = LinearLayout(ctx).apply { setPadding(dp(18), dp(6), dp(18), dp(8)) }
    val main = android.os.Handler(ctx.mainLooper)
    val paths = listOf("") + files
    for (path in paths) {
        val active = path == current
        val label = if (path.isEmpty()) Strings.t("system_default") else File(path).nameWithoutExtension
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = dp(72)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            isSelected = active
            contentDescription = label
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(HcScale.px(ctx, if (active) 5 else 2), if (active) Color.BLACK else Color.GRAY)
            }
            setOnClickListener { select(path) }
        }
        if (path.isNotEmpty()) {
            val sample = TextView(ctx).apply {
                gravity = Gravity.CENTER
                textSize = HcScale.sp(ctx, 24f)
                setTextColor(Color.BLACK)
                maxLines = 1
            }
            cell.addView(sample)
            executor.execute {
                PluginIdentity.claim()
                val face = runCatching { Typeface.Builder(File(path)).build() }.getOrNull() ?: return@execute
                main.post {
                    sample.typeface = face
                    sample.text = "永 Aa"
                }
            }
        }
        cell.addView(TextView(ctx).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = HcScale.sp(ctx, if (path.isEmpty()) 16f else 12.5f)
            setTextColor(Color.BLACK)
            if (active) typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        })
        row.addView(cell, LinearLayout.LayoutParams(0, -1, 1f).apply {
            if (row.childCount > 0) marginStart = dp(8)
        })
    }
    return row
}

/** Render the first face just like the converter. A failed load leaves the extension visible. */
internal fun fontSpecimen(file: File, width: Int, height: Int): Bitmap? {
    val face = Typeface.Builder(file).build() ?: return null
    val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.drawColor(Color.WHITE)
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = face
        textAlign = Paint.Align.CENTER
    }
    fun line(sample: String, size: Float, y: Float) {
        ink.textSize = width * size
        val length = ink.measureText(sample)
        if (length > width * .86f) ink.textSize *= width * .86f / length
        canvas.drawText(sample, width / 2f, y * height - (ink.ascent() + ink.descent()) / 2, ink)
    }
    line("Aa", .49f, .29f)
    line("山水入画", .195f, .61f)
    line("0123456789", .135f, .81f)
    return result
}
