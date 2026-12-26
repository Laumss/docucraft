package me.laumss.docucraft.ui.widgets

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.host.HcScale

/** Place the QR code on the left and the title, description and address on the right. */
object QrLinkCard {

    /** Scale by an integer factor to keep QR edges sharp on e-ink. */
    fun build(ctx: Context, payload: String, title: String, desc: String, link: String): View {
        fun dp(v: Int) = HcScale.dp(ctx, v)
        fun sp(v: Float) = HcScale.sp(ctx, v)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(20), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#BBBBBB"))
                cornerRadius = dp(6).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
        }
        val qr = QrCode.encode(payload)
        if (qr != null) {
            val target = dp(150)
            val scale = maxOf(2, target / (qr.size + 4))
            val bmp = qr.toBitmap(scale, quiet = 2)
            card.addView(ImageView(ctx).apply {
                setImageBitmap(bmp)
                scaleType = ImageView.ScaleType.CENTER
                layoutParams = LinearLayout.LayoutParams(bmp.width, bmp.height).apply { rightMargin = dp(20) }
            })
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(TextView(ctx).apply {
            text = title
            textSize = sp(18f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.BLACK)
        })
        col.addView(TextView(ctx).apply {
            text = desc
            textSize = sp(14f)
            setTextColor(Color.parseColor("#666666"))
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        col.addView(TextView(ctx).apply {
            text = link
            textSize = sp(14f)
            setTextColor(Color.BLACK)
            setPadding(0, dp(10), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        card.addView(col)
        return card
    }
}
