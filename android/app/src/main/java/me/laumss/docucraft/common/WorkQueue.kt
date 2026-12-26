package me.laumss.docucraft.common

import android.os.Handler
import android.os.Looper
import java.io.Closeable
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Replacing a request invalidates both queued computations and already posted UI callbacks. */
class WorkQueue(
    name: String,
    private val post: (() -> Unit) -> Unit = { Handler(Looper.getMainLooper()).post(it) },
    private val claim: () -> Unit = PluginIdentity::claim
) : Closeable {
    private val epoch = AtomicLong()
    private val executor = ScheduledThreadPoolExecutor(1) { Thread(it, name).apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    private var pending: ScheduledFuture<*>? = null

    @Synchronized fun invalidate() {
        epoch.incrementAndGet()
        pending?.cancel(false)
        pending = null
    }

    @Synchronized fun <T> submit(delay: Long, work: () -> T, deliver: (T) -> Unit) {
        if (executor.isShutdown) return
        invalidate()
        val token = epoch.get()
        pending = executor.schedule({
            if (token != epoch.get()) return@schedule
            claim()
            val value = work()
            post { if (token == epoch.get()) deliver(value) }
        }, delay, TimeUnit.MILLISECONDS)
    }

    @Synchronized override fun close() = close(null)

    /** Drops queued work and runs [last] on the worker once the computation in progress has returned. */
    @Synchronized fun close(last: (() -> Unit)?) {
        invalidate()
        if (last != null && !executor.isShutdown) executor.execute(last)
        executor.shutdown()
    }
}
