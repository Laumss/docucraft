package me.laumss.docucraft

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.host.LauncherPullGesture
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.host.PenGuard
import me.laumss.docucraft.host.SurfaceOwner

/** Host-owned native view, using Loominary's attach and manual-layout path. */
class HardcopySurfaceView(private val reactContext: ThemedReactContext) : FrameLayout(reactContext) {
    private var attached = false
    private var layoutPosted = false
    private var layingOut = false
    private var contentReady = false
    private var module: PanelSurfaceHost? = null
    private val launcherPull = LauncherPullGesture(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    private var launcherPullEnabled = false
    private var launcherLocked = false

    fun setLauncherPullEnabled(enabled: Boolean) {
        launcherPullEnabled = enabled
        if (!enabled) {
            launcherPull.reset()
            lockLauncher(false)
        }
    }

    private fun lockLauncher(locked: Boolean) {
        if (launcherLocked == locked) return
        runCatching {
            context.sendBroadcast(Intent("com.ratta.supernote.launcher.BroadcastReceiver.slidebarstatusbar")
                .putExtra("lockStatusbar", locked))
            launcherLocked = locked
        }.onFailure { AppLog.w("HardcopySurface", "lock launcher", it) }
    }

    private fun overScrollChild(view: android.view.View, x: Float, y: Float): Boolean {
        if (view.visibility != VISIBLE || x < 0 || x >= view.width || y < 0 || y >= view.height) return false
        if (view.canScrollVertically(-1) || view.canScrollVertically(1)) return true
        if (view !is android.view.ViewGroup) return false
        for (index in view.childCount - 1 downTo 0) {
            val child = view.getChildAt(index)
            if (overScrollChild(child, x + view.scrollX - child.x, y + view.scrollY - child.y)) return true
        }
        return false
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept && launcherPull.onPenNear().finished) lockLauncher(false)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lockLauncher(false)
            if (isStylus(event)) PenGuard.onPenNear(hold = false)
        }
        if (!launcherPullEnabled) return super.dispatchTouchEvent(event)
        val result = launcherPull.onTouch(event.actionMasked, event.rawY, event.pointerCount,
            event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER,
            childScrolling = event.actionMasked == MotionEvent.ACTION_DOWN &&
                overScrollChild(this, event.x, event.y))
        if (result.started) {
            AppLog.i("HardcopySurface", "launcher pull begin y=${event.rawY}")
            lockLauncher(true)
        }
        if (result.cancelChildren) {
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
        }
        if (result.finished) lockLauncher(false)
        if (result.close) {
            AppLog.i("HardcopySurface", "launcher top-pull action=${event.actionMasked} y=${event.rawY}")
            module?.closeFromLauncherPull()
        }
        return result.consume || super.dispatchTouchEvent(event)
    }

    /** Hover reaches the panel before the pen lands: close the drawPath gate first. */
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (isStylus(event) && launcherPull.onPenNear().finished) lockLauncher(false)
        if (isStylus(event)) when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER -> PenGuard.onPenNear(hold = false)
            MotionEvent.ACTION_HOVER_MOVE -> PenGuard.onPenNear(hold = true)
        }
        return super.dispatchHoverEvent(event)
    }

    private fun isStylus(event: MotionEvent): Boolean {
        val tool = event.getToolType(0)
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
    }

    init {
        // Keep the host canvas visible while the opening IPC is in flight.
        // Each workflow panel owns the white background of its completed page.
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        contentReady = false
        post { mountWhenLaidOut() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        mountWhenLaidOut()
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh) && childCount > 0) {
            post {
                layoutContentNow()
                PenGuard.reassert()
            }
        }
    }

    private fun mountWhenLaidOut() {
        if (!attached || width <= 0 || height <= 0) return
        if (module == null) {
            val nativeModule: Any? = reactContext.getNativeModule(PrintLayoutModule::class.java)
            module = (nativeModule as? SurfaceOwner)?.panelHost
        }
        requestFocus()
        module?.mountSurface(this)
    }

    /**
     * React Native leaves layout of the native subtree to us. ViewRootImpl has already scheduled a
     * traversal and installed a sync barrier. A posted layout would run after drawing, flashing a
     * blank frame on e-ink. A frame callback lays out new children before that draw.
     */
    private val layoutFrame = Choreographer.FrameCallback {
        layoutPosted = false
        layoutContentNow()
    }

    override fun requestLayout() {
        super.requestLayout()
        if (!attached || layoutPosted || layingOut || width <= 0 || height <= 0) return
        layoutPosted = true
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Choreographer.getInstance().postFrameCallback(layoutFrame)
        } else {
            post {
                layoutPosted = false
                layoutContentNow()
            }
        }
    }

    /** Finish the native subtree's layout before it is drawn. Only views whose bounds change are redrawn. */
    fun layoutContentNow() {
        if (!attached || layingOut || width <= 0 || height <= 0) return
        layingOut = true
        try {
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            layout(left, top, right, bottom)
        } finally { layingOut = false }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val ready = (0 until childCount).any {
            val child = getChildAt(it)
            child.visibility == VISIBLE && child.width > 0 && child.height > 0
        }
        // Redraw the entire surface only when it becomes empty or gains content. Otherwise
        // invalidate just the affected children.
        if (ready != contentReady) {
            contentReady = ready
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (contentReady) super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        setLauncherPullEnabled(false)
        Choreographer.getInstance().removeFrameCallback(layoutFrame)
        layoutPosted = false
        attached = false
        contentReady = false
        module?.unmountSurface(this)
        module = null
        AppLog.i("HardcopySurface", "detached")
        super.onDetachedFromWindow()
    }
}

class HardcopySurfaceViewManager : SimpleViewManager<HardcopySurfaceView>() {
    override fun getName() = "HardcopySurfaceView"
    override fun createViewInstance(reactContext: ThemedReactContext) = HardcopySurfaceView(reactContext)
}
