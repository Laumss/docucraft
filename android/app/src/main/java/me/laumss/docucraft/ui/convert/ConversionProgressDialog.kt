package me.laumss.docucraft.ui.convert

import me.laumss.docucraft.common.Strings

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.widgets.HcWidgets

/** Shared progress dialog for conversion, printing and export. */
class ConversionProgressDialog(
    private val ctx: Context,
    private val parent: FrameLayout,
) {
    private var overlay: FrameLayout? = null
    private var titleView: TextView? = null
    private var statusView: TextView? = null
    private var actionBtn: TextView? = null
    private var keepBtn: TextView? = null
    private var retryBtn: TextView? = null
    private var onChoice: ((Boolean) -> Unit)? = null
    private var onFailureClosed: (() -> Unit)? = null
    private var running = false
    private var onCancel: (() -> Unit)? = null

    private fun dp(v: Int) = HcScale.dp(ctx, v)
    private fun sp(v: Float) = HcScale.sp(ctx, v)

    fun attach() {
        if (overlay != null) return
        val bg = FrameLayout(ctx).apply {
            // The dialog card is modal; the full-screen host must stay transparent.
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
            visibility = View.INVISIBLE
            setOnClickListener { /* Ignore outside taps while conversion is running. */ }
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            HcWidgets.applyPanelCard(this)
            layoutParams = FrameLayout.LayoutParams(
                dp(480), LinearLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            setOnClickListener { /* consume */ }
        }
        titleView = HcWidgets.panelTitle(ctx, "")
        card.addView(titleView)
        card.addView(HcWidgets.divider(ctx))
        statusView = TextView(ctx).apply {
            textSize = sp(15f)
            setTextColor(Color.BLACK)
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }
        card.addView(statusView)
        card.addView(HcWidgets.divider(ctx))
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(28), dp(20), dp(28), dp(20))
        }
        actionBtn = HcWidgets.outlinedButton(ctx, Strings.t("cancel")) { requestCancel() }
        bar.addView(actionBtn)
        // Show the keep-original and retry actions only while waiting for a decision.
        keepBtn = HcWidgets.outlinedButton(ctx, "") { choose(false) }.apply {
            visibility = View.GONE
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(16)
        }
        bar.addView(keepBtn)
        retryBtn = HcWidgets.filledButton(ctx, "") { choose(true) }.apply {
            visibility = View.GONE
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(16)
        }
        bar.addView(retryBtn)
        card.addView(bar)
        bg.addView(card)
        overlay = bg
        parent.addView(bg)
    }

    val isShowing: Boolean get() = overlay?.visibility == View.VISIBLE

    fun show(status: String, title: String = Strings.t("converting_title"), onCancel: () -> Unit) {
        attach()
        titleView?.text = title
        onFailureClosed = null
        this.onCancel = onCancel
        running = true
        clearChoice()
        actionBtn?.text = Strings.t("cancel")
        setStatus(status)
        overlay?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }
    }

    fun setStatus(status: String) {
        statusView?.text = status
    }

    /** Ask for a choice during a running job, such as when a paragraph lacks a translation. */
    fun ask(message: String, retryLabel: String, keepLabel: String, onChoice: (retry: Boolean) -> Unit) {
        attach()
        this.onChoice = onChoice
        setStatus(message)
        retryBtn?.apply { text = retryLabel; visibility = View.VISIBLE }
        keepBtn?.apply { text = keepLabel; visibility = View.VISIBLE }
        overlay?.apply {
            visibility = View.VISIBLE
            bringToFront()
        }
    }

    private fun choose(retry: Boolean) {
        val cb = onChoice ?: return
        clearChoice()
        cb(retry)
    }

    private fun clearChoice() {
        onChoice = null
        retryBtn?.visibility = View.GONE
        keepBtn?.visibility = View.GONE
    }

    fun markFailed(title: String? = null, onClose: (() -> Unit)? = null) {
        if (title != null) titleView?.text = title
        onFailureClosed = onClose
        clearChoice()
        running = false
        actionBtn?.text = Strings.t("close")
    }

    fun dismissIfRunning() {
        if (running) dismiss()
    }

    fun requestCancel() {
        if (running) {
            val cancel = onCancel
            running = false
            dismiss()
            cancel?.invoke()
        } else {
            dismiss()
        }
    }

    fun dismiss() {
        clearChoice()
        overlay?.visibility = View.INVISIBLE
        running = false
        onCancel = null
        val closed = onFailureClosed
        onFailureClosed = null
        closed?.invoke()
    }

    fun destroy() {
        onFailureClosed = null
        dismiss()
        overlay?.let { parent.removeView(it) }
        overlay = null
        titleView = null
        statusView = null
        actionBtn = null
        keepBtn = null
        retryBtn = null
    }
}
