package me.laumss.docucraft

import me.laumss.docucraft.host.DragFullAuto
import me.laumss.docucraft.host.EinkRefresh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DragFullAutoTest {
    private class FakeSwitch(var opens: Boolean = true) : DragFullAuto.Switch {
        val calls = mutableListOf<String>()
        override fun fullAuto(on: Boolean): Boolean {
            calls += "auto=$on"
            return !on || opens
        }

        override fun uiRegal(on: Boolean): Boolean {
            calls += "regal=$on"
            return true
        }
    }

    private class FakeTimer {
        val pending = mutableListOf<Pair<Long, () -> Unit>>()
        fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
            val entry = delayMs to action
            pending += entry
            return { pending.remove(entry) }
        }

        fun runAll() {
            val due = pending.toList()
            pending.clear()
            due.forEach { it.second() }
        }
    }

    private val switch = FakeSwitch()
    private val timer = FakeTimer()
    private val auto = DragFullAuto(switch, timer::schedule)

    @Test fun dragOpensFullAutoThenClosesRegal() {
        auto.begin()
        auto.begin()
        assertEquals(listOf("auto=true", "regal=false"), switch.calls)
    }

    @Test fun releaseClosesAutoAfterDelayAndReopensRegal() {
        auto.begin()
        switch.calls.clear()
        auto.end()
        assertEquals(emptyList<String>(), switch.calls)
        assertEquals(listOf(DragFullAuto.RELEASE_DELAY_MS), timer.pending.map { it.first })
        timer.runAll()
        assertEquals(listOf("auto=false", "regal=true"), switch.calls)
    }

    @Test fun dragAgainBeforeCloseKeepsAutoOpen() {
        auto.begin()
        auto.end()
        auto.begin()
        assertTrue(timer.pending.isEmpty())
        auto.end()
        timer.runAll()
        assertEquals(listOf("auto=true", "regal=false", "auto=false", "regal=true"), switch.calls)
    }

    @Test fun endNowClosesAtOnceAndDropsTheDelayedClose() {
        auto.begin()
        auto.end()
        auto.endNow()
        assertTrue(timer.pending.isEmpty())
        auto.endNow()
        assertEquals(listOf("auto=true", "regal=false", "auto=false", "regal=true"), switch.calls)
    }

    class FakeEink {
        val calls = mutableListOf<String>()
        fun enableFullUiAuto(on: Boolean) { calls += "one=$on" }
        fun enableFullUiAuto(on: Boolean, fast: Boolean) { calls += "two=$on,$fast" }
    }

    // Kernel logs show that the single argument enables fast_auto and (true, false) disables it.
    @Test fun fullUiAutoUsesTheOneArgFastAuto() {
        val eink = FakeEink()
        EinkRefresh.enableFullUiAuto(eink, true)
        EinkRefresh.enableFullUiAuto(eink, false)
        assertEquals(listOf("one=true", "one=false"), eink.calls)
    }

    @Test fun failedOpenLeavesNothingToClose() {
        switch.opens = false
        auto.begin()
        auto.end()
        auto.endNow()
        assertTrue(timer.pending.isEmpty())
        assertEquals(listOf("auto=true"), switch.calls)
    }
}
