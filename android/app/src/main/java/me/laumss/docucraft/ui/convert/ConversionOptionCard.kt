package me.laumss.docucraft.ui.convert

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.HcWidgets

/** Shared dialog frame matching InkColorDialog. Only the body scrolls when height is limited. */
internal fun conversionOptionCard(
    ctx: Context,
    title: String,
    body: LinearLayout,
    onDismiss: () -> Unit,
    actionLabel: String,
    onAction: () -> Unit,
    backLabel: String? = null,
): FrameLayout {
    fun dp(v: Int) = HcScale.dp(ctx, v)
    fun dismiss() {
        HcWidgets.dismissAllSelectPopups()
        onDismiss()
    }
    val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        HcWidgets.applyPanelCard(this)
        addView(HcWidgets.panelTitle(ctx, title))
        addView(HcWidgets.divider(ctx))
        addView(ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            body.setPadding(dp(28), dp(10), dp(28), dp(10))
            addView(body)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(HcWidgets.divider(ctx))
        addView(LinearLayout(ctx).apply {
            gravity = Gravity.END
            setPadding(dp(28), dp(10), dp(28), dp(12))
            if (backLabel != null) addView(HcWidgets.textLink(ctx, backLabel, ::dismiss))
            addView(HcWidgets.textLink(ctx, actionLabel) {
                HcWidgets.dismissAllSelectPopups()
                onAction()
            }, LinearLayout.LayoutParams(-2, -2).apply { if (backLabel != null) marginStart = dp(28) })
        })
    }
    return FrameLayout(ctx).apply {
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { dismiss() }
        addView(card, FrameLayout.LayoutParams(dp(600), -2, Gravity.CENTER).apply {
            topMargin = dp(60)
            bottomMargin = dp(60)
        })
    }
}
