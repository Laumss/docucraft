package me.laumss.docucraft

import me.laumss.docucraft.common.WorkQueue
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WorkQueueTest {
    @Test fun lateAndQueuedWorkDiscarded() {
        val results = mutableListOf<Int>()
        val start = CountDownLatch(1)
        val finish = CountDownLatch(2)
        val release = CountDownLatch(1)
        val posted = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
        WorkQueue("test", { posted.add(it); finish.countDown() }, {}).use { q ->
            q.submit(0, { start.countDown(); release.await(); 1 }) { results.add(it) }
            assertTrue(start.await(3, TimeUnit.SECONDS))
            q.submit(80, { 2 }) { results.add(it) }
            q.submit(0, { 3 }) { results.add(it) }
            release.countDown()
            assertTrue(finish.await(3, TimeUnit.SECONDS))
            posted.forEach { it() }
            assertEquals(listOf(3),results)
            q.invalidate()
            posted.forEach { it() }
            assertEquals(listOf(3),results)
        }
    }

    @Test fun closeRunsLastWorkAfterInFlightAndDropsPending() {
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val start = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val q = WorkQueue("test", { it() }, {})
        q.submit(0, { start.countDown(); release.await(); order.add("running") }) { order.add("delivered") }
        assertTrue(start.await(3, TimeUnit.SECONDS))
        q.submit(0, { order.add("pending") }) {}
        q.close { order.add("last"); done.countDown() }
        release.countDown()
        assertTrue(done.await(3, TimeUnit.SECONDS))
        assertEquals(listOf("running", "last"), order.toList())
        q.submit(0, { order.add("after close") }) {}
        Thread.sleep(50)
        assertEquals(listOf("running", "last"), order.toList())
    }
}
