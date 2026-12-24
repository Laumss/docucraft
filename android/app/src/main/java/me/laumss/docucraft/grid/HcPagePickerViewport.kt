package me.laumss.docucraft.grid

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.host.HcScale

class HcPagePickerViewport(
    ctx: Context,
    private val onDragStart: ((Int) -> Unit)? = null,
    private val onPinch: ((step: Int, focusX: Float, focusY: Float) -> Unit)? = null,
    private val penSwipe: Boolean = false,
    private val onSwipe: (Int) -> Unit,
) : FrameLayout(ctx) {
    private companion object {
        const val TAG = "HcPagePicker"
        const val PINCH_SPREAD_RATIO = 1.25f
        const val PINCH_CLOSE_RATIO = 0.8f
        const val PINCH_OPPOSED_COS = -0.5f
        const val MAX_TRACKED = 16
    }

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private val turnDistance = HcScale.dp(ctx, 48).toFloat().coerceAtLeast(slop * 2)
    private val pinchDistance = HcScale.dp(ctx, 32).toFloat().coerceAtLeast(slop * 2)
    private val pinchFingerMove = HcScale.dp(ctx, 20).toFloat().coerceAtLeast(slop)
    private var downX = 0f
    private var downY = 0f
    private var eligible = false
    private var dragging = false
    private val startX = FloatArray(MAX_TRACKED)
    private val startY = FloatArray(MAX_TRACKED)
    private val lastX = FloatArray(MAX_TRACKED)
    private val lastY = FloatArray(MAX_TRACKED)
    private val tracked = BooleanArray(MAX_TRACKED)
    private var twoFingers = false
    private var pinchFired = false
    private var pairA = -1
    private var pairB = -1
    private var pairAX = 0f
    private var pairAY = 0f
    private var pairBX = 0f
    private var pairBY = 0f
    private var pinchStart = 1f
    private var pinchMin = 1f
    private var pinchMax = 1f
    private var pinchX = 0f
    private var pinchY = 0f
    private var maxPointers = 0
    private var pinchSkipLogged = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (onPinch != null) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                maxPointers = 0
                pinchSkipLogged = false
            }
            trackFingers(event)
            maxPointers = maxOf(maxPointers, event.pointerCount)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                AppLog.i(TAG, "touch end action=${event.actionMasked} maxPointers=$maxPointers")
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                eligible = event.pointerCount == 1 && (penSwipe || !isPen(event, 0))
                dragging = false
                twoFingers = false
                pinchFired = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    eligible = false
                    if (beginTwoFingers(event, "move")) return true
                } else {
                    val dx = abs(event.x - downX)
                    val dy = abs(event.y - downY)
                    if (eligible && !dragging && dx > slop && dx > dy * 1.3f) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        onDragStart?.invoke(if (event.x < downX) 1 else -1)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                eligible = false
                if (beginTwoFingers(event, "pointer-down")) return true
            }
            MotionEvent.ACTION_CANCEL -> resetGesture()
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (handleTwoFingers(event)) return true
        if (!eligible) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) resetGesture()
            return super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                val dx = event.x - downX
                val dy = event.y - downY
                val turn = abs(dx) >= turnDistance && abs(dx) > abs(dy) * 1.3f
                resetGesture()
                if (turn) onSwipe(if (dx < 0) 1 else -1)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> resetGesture()
        }
        return true
    }

    private fun trackFingers(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> tracked.fill(false)
            MotionEvent.ACTION_POINTER_DOWN -> {
                val id = event.getPointerId(event.actionIndex)
                if (id in tracked.indices) tracked[id] = false
            }
        }
        for (i in 0 until event.pointerCount) {
            val id = event.getPointerId(i)
            if (id !in tracked.indices || isPen(event, i)) continue
            if (!tracked[id]) {
                tracked[id] = true
                startX[id] = event.getX(i)
                startY[id] = event.getY(i)
            }
            lastX[id] = event.getX(i)
            lastY[id] = event.getY(i)
        }
    }

    private fun beginTwoFingers(event: MotionEvent, via: String): Boolean {
        if (onPinch == null || twoFingers || event.pointerCount < 2) return false
        val fingers = (0 until event.pointerCount)
            .filter { !isPen(event, it) }
            .map { event.getPointerId(it) }
            .filter { it in tracked.indices && tracked[it] }
        if (fingers.size < 2) {
            if (!pinchSkipLogged) {
                pinchSkipLogged = true
                AppLog.i(TAG, "pinch skipped via=$via tools=${event.getToolType(0)},${event.getToolType(1)}")
            }
            return false
        }
        twoFingers = true
        pinchFired = false
        eligible = false
        pairA = fingers[0]
        pairB = fingers[1]
        pairAX = lastX[pairA]
        pairAY = lastY[pairA]
        pairBX = lastX[pairB]
        pairBY = lastY[pairB]
        pinchStart = pairSpread().coerceAtLeast(1f)
        pinchMin = pinchStart
        pinchMax = pinchStart
        pinchX = (pairAX + pairBX) / 2f
        pinchY = (pairAY + pairBY) / 2f
        parent?.requestDisallowInterceptTouchEvent(true)
        AppLog.i(TAG, "pinch begin via=$via pointers=${event.pointerCount} " +
            "tools=${event.getToolType(0)},${event.getToolType(1)} spread=${pinchStart.toInt()}")
        return true
    }

    private fun handleTwoFingers(event: MotionEvent): Boolean {
        if (onPinch == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> beginTwoFingers(event, "pointer-down")
            MotionEvent.ACTION_MOVE -> {
                if (!twoFingers && event.pointerCount >= 2) beginTwoFingers(event, "move")
                if (twoFingers) followTwoFingers()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (twoFingers) {
                endTwoFingers(event.actionMasked)
                return true
            }
        }
        return twoFingers
    }

    private fun followTwoFingers() {
        if (pinchFired) return
        val now = pairSpread()
        pinchMin = minOf(pinchMin, now)
        pinchMax = maxOf(pinchMax, now)
        val ax = lastX[pairA] - pairAX
        val ay = lastY[pairA] - pairAY
        val bx = lastX[pairB] - pairBX
        val by = lastY[pairB] - pairBY
        val moveA = hypot(ax, ay)
        val moveB = hypot(bx, by)
        val ratio = now / pinchStart
        if (moveA >= pinchFingerMove && moveB >= pinchFingerMove &&
            ax * bx + ay * by <= PINCH_OPPOSED_COS * moveA * moveB &&
            abs(now - pinchStart) >= pinchDistance &&
            (ratio >= PINCH_SPREAD_RATIO || ratio <= PINCH_CLOSE_RATIO)
        ) {
            pinchFired = true
            AppLog.i(TAG, "pinch fired spread=${pinchStart.toInt()}->${now.toInt()} " +
                "moves=${moveA.toInt()},${moveB.toInt()}")
            onPinch?.invoke(if (now > pinchStart) 1 else -1, pinchX, pinchY)
            return
        }
        if (!dragging) {
            val direction = swipeDirection(slop)
            if (direction != 0) {
                dragging = true
                onDragStart?.invoke(direction)
            }
        }
    }

    private fun endTwoFingers(action: Int) {
        val swipe = if (action == MotionEvent.ACTION_UP && !pinchFired) swipeDirection(turnDistance) else 0
        AppLog.i(TAG, "pinch end action=$action fired=$pinchFired swipe=$swipe start=${pinchStart.toInt()} " +
            "min=${pinchMin.toInt()} max=${pinchMax.toInt()} need=${pinchDistance.toInt()}")
        resetGesture()
        if (swipe != 0) onSwipe(swipe)
    }

    private fun swipeDirection(minDx: Float): Int {
        var bestDx = 0f
        var bestDy = 0f
        var towardsLeft = false
        var towardsRight = false
        for (id in tracked.indices) {
            if (!tracked[id]) continue
            val dx = lastX[id] - startX[id]
            val dy = lastY[id] - startY[id]
            if (dx <= -pinchFingerMove) towardsLeft = true
            if (dx >= pinchFingerMove) towardsRight = true
            if (abs(dx) > abs(bestDx)) {
                bestDx = dx
                bestDy = dy
            }
        }
        if (towardsLeft && towardsRight) return 0
        if (abs(bestDx) < minDx || abs(bestDx) <= abs(bestDy) * 1.3f) return 0
        return if (bestDx < 0) 1 else -1
    }

    private fun isPen(event: MotionEvent, index: Int): Boolean {
        val tool = event.getToolType(index)
        return tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
    }

    private fun pairSpread(): Float =
        hypot(lastX[pairB] - lastX[pairA], lastY[pairB] - lastY[pairA])

    private fun resetGesture() {
        eligible = false
        dragging = false
        twoFingers = false
        pinchFired = false
        parent?.requestDisallowInterceptTouchEvent(false)
    }
}
