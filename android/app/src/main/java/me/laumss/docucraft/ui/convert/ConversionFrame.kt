package me.laumss.docucraft.ui.convert

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import android.widget.FrameLayout

/** Leave the transparent host visible on entry, or hold the old document until its replacement is ready. */
internal class ConversionFrame(
    ctx: Context,
    private val back: () -> Unit,
    private val resize: (Boolean) -> Unit,
) : FrameLayout(ctx) {
    private var pending = false
    private var ready: (() -> Unit)? = null

    fun whenReady(action: () -> Unit) {
        if (pending && alpha == 0f) ready = action else action()
    }

    val holding get() = pending && alpha == 1f

    init { setBackgroundColor(Color.WHITE) }

    fun awaitPreview(keepDocument: Boolean) {
        pending = true
        alpha = if (keepDocument) 1f else 0f
    }

    fun reveal(): Boolean {
        if (!pending) return false
        pending = false
        alpha = 1f
        val notify = ready
        ready = null
        notify?.invoke()
        return true
    }

    override fun dispatchTouchEvent(ev: MotionEvent) = pending || super.dispatchTouchEvent(ev)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) back()
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) resize(w > h)
    }
}

internal fun configLandscape(ctx: Context, rootView: android.view.View?): Boolean {
    val rot = runCatching {
        rootView?.display?.rotation
            ?: (ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as? WindowManager)?.let { wm ->
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.rotation
            }
    }.getOrNull()
    if (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270) return true
    if (ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) return true
    val dm = ctx.resources.displayMetrics
    return dm.widthPixels > dm.heightPixels
}
