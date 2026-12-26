package me.laumss.docucraft.host

/** Top edge and trigger distances are physical pixels, independent of Android density. */
internal class LauncherPullGesture(private val touchSlop: Float) {
    data class Result(
        val started: Boolean = false,
        val finished: Boolean = false,
        val cancelChildren: Boolean = false,
        val consume: Boolean = false,
        val close: Boolean = false,
    )

    private var start = Float.NaN
    private var captured = false

    fun reset() {
        start = Float.NaN
        captured = false
    }

    // After cancelling the child, consume the remainder of this finger stream.
    fun onPenNear(): Result = interrupt(end = false)

    private fun interrupt(end: Boolean): Result {
        val result = Result(finished = start.isFinite(), consume = captured)
        start = Float.NaN
        if (end) captured = false
        return result
    }

    fun onTouch(action: Int, y: Float, pointers: Int, finger: Boolean, childScrolling: Boolean = false): Result {
        if (action == DOWN) {
            reset()
            if (pointers == 1 && finger && !childScrolling && y >= 0f && y < 120f) start = y
            return Result(started = start.isFinite())
        }
        if (action == CANCEL || pointers != 1 || !finger || childScrolling ||
            action == POINTER_DOWN || action == POINTER_UP) return interrupt(action == UP || action == CANCEL)
        val distance = y - start
        if (action == UP) {
            val fire = distance > 180f
            val result = Result(finished = start.isFinite(), cancelChildren = fire && !captured,
                consume = captured || fire, close = fire)
            reset()
            return result
        }
        val capture = action == MOVE && !captured && distance > touchSlop
        if (capture) captured = true
        return Result(cancelChildren = capture, consume = captured)
    }

    private companion object {
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val CANCEL = 3
        const val POINTER_DOWN = 5
        const val POINTER_UP = 6
    }
}
