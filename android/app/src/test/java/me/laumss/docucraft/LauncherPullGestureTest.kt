package me.laumss.docucraft

import me.laumss.docucraft.host.LauncherPullGesture
import org.junit.Assert.*
import org.junit.Test

class LauncherPullGestureTest {
    private val gesture = LauncherPullGesture(12f)
    private fun down() = gesture.onTouch(0, 10f, 1, true)
    private fun move() = gesture.onTouch(2, 230f, 1, true)
    private fun up() = gesture.onTouch(1, 230f, 1, true)

    @Test fun cancelAfterThresholdReleasesLauncherAndDoesNotDispatch() {
        assertTrue(down().started)
        assertTrue(move().cancelChildren)
        assertFalse(move().cancelChildren)
        val cancel = gesture.onTouch(3, 230f, 1, true)
        assertTrue(cancel.finished && cancel.consume)
        assertFalse(cancel.close)
        assertFalse(up().close)
        assertTrue(down().started)
        assertTrue(up().close)
    }

    @Test fun hoverSecondPointerOrChildScrollInvalidateUntilNewDown() {
        down()
        move()
        assertTrue(gesture.onPenNear().finished)
        assertFalse(up().close)
        down()
        assertTrue(gesture.onTouch(5, 10f, 2, true).finished)
        assertFalse(up().close)
        assertFalse(gesture.onTouch(0, 10f, 1, true, childScrolling = true).started)
        assertFalse(up().close)
        assertFalse(gesture.onTouch(0, 10f, 1, false).started)
        assertFalse(gesture.onTouch(0, 120f, 1, true).started)
        down()
        assertFalse(gesture.onTouch(1, 190f, 1, true).close)
    }
}
