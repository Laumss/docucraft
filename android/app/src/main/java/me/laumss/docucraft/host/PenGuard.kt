package me.laumss.docucraft.host

import android.content.Context
import android.graphics.Rect
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import me.laumss.docucraft.BuildConfig
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.PluginIdentity

/** Loominary's global drawPath gate, owned by the attached Hardcopy surface. */
object PenGuard {
    private const val TAG = "HcPenGuard"
    private val APP_NAME = BuildConfig.APPLICATION_ID
    private val SERVICE_NAMES = arrayOf("service_myservice", "service.myservice")
    private const val INTERFACE_TOKEN = "android.demo.IMyService"
    private val WRITABLE = Rect(0, 0, 18888, 18888)
    private val DISABLED = Rect(0, 0, 19999, 19999)
    private const val PEN_REASSERT_MS = 300L
    private const val HOVER_HOLD_REASSERT_MS = 1000L
    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread({ PluginIdentity.claim(); runnable.run() }, TAG).apply { isDaemon = true }
    }
    private val lock = Any()
    private var generation = 0
    private var active = false
    private var lastPenReassertAt = 0L
    // Binder and gate state belong exclusively to the worker thread.
    private var binder: IBinder? = null
    private var gateClosed = false

    @Suppress("UNUSED_PARAMETER")
    fun activate(ctx: Context) = synchronized(lock) {
        active = true
        schedule(++generation, true)
    }

    fun isActive(): Boolean = synchronized(lock) { active }

    fun reassert() = synchronized(lock) {
        if (active) schedule(++generation, true)
    }

    /**
     * Stylus hover or down on the panel surface. Hosts rewrite the table on
     * rotation, resume and pen hover, after the settle writes have ended, so
     * close the gate again before the pen lands. One write that keeps the
     * generation: pending settle writes of the last state change still run.
     */
    fun onPenNear(hold: Boolean) {
        val now = SystemClock.uptimeMillis()
        val interval = if (hold) HOVER_HOLD_REASSERT_MS else PEN_REASSERT_MS
        synchronized(lock) {
            if (!active || now - lastPenReassertAt < interval) return
            lastPenReassertAt = now
            AppLog.i(TAG, "pen reassert hold=$hold generation=$generation")
            schedule(generation, true, settle = false)
        }
    }

    fun release(onReleased: (() -> Unit)? = null) = synchronized(lock) {
        if (active) {
            active = false
            schedule(++generation, false)
        }
        // This barrier runs after the writable transaction on the same worker.
        // The host may rebuild its own areas only after this transaction ends.
        if (onReleased != null) worker.execute { onReleased() }
    }

    /**
     * Stop guarding without writing the writable table, so the global block
     * stays. For panels opened over host UI that keeps needing the block after
     * we close (settings over the plugin manager): 18888 would also clear
     * PluginHost's own full-screen block. The host rewrites the table when its
     * plugin window closes, on resume and on pen hover. Pending settle writes
     * are dropped so they cannot override that rewrite.
     */
    fun handOff(onReleased: (() -> Unit)? = null) = synchronized(lock) {
        if (active) {
            active = false
            val gen = ++generation
            worker.execute {
                // The host's rewrite replaces our table: redo the full close sequence next time.
                gateClosed = false
                AppLog.i(TAG, "handoff generation=$gen keeps global disabled")
            }
        }
        if (onReleased != null) worker.execute { onReleased() }
    }

    private fun schedule(gen: Int, disabled: Boolean, settle: Boolean = disabled) {
        // Scheduled delays leave the worker available for immediate release.
        val delays = if (settle) longArrayOf(0, 400, 900, 1700) else longArrayOf(0)
        for (delay in delays) {
            worker.schedule(work@{
                if (synchronized(lock) { generation != gen }) return@work
                try {
                    val service = serviceBinder() ?: return@work
                    if (disabled) {
                        if (!gateClosed) {
                            sendAreas(service, listOf(WRITABLE))
                            sendAreas(service, listOf(DISABLED))
                            gateClosed = true
                            sendAreas(service, emptyList())
                        } else {
                            sendAreas(service, listOf(DISABLED))
                        }
                    } else {
                        sendAreas(service, listOf(WRITABLE))
                        gateClosed = false
                    }
                    AppLog.i(TAG, "global disabled=$disabled generation=$gen settle=$delay")
                } catch (error: Exception) {
                    binder = null
                    AppLog.w(TAG, "drawPath gate update failed", error)
                }
            }, delay, TimeUnit.MILLISECONDS)
        }
    }

    private fun serviceBinder(): IBinder? {
        binder?.takeIf { it.isBinderAlive }?.let { return it }
        gateClosed = false
        val manager = Class.forName("android.os.ServiceManager")
        val getService = manager.getMethod("getService", String::class.java)
        for (name in SERVICE_NAMES) {
            val service = getService.invoke(null, name) as? IBinder ?: continue
            binder = service
            return service
        }
        AppLog.w(TAG, "drawPath service awaiting registration")
        return null
    }

    private fun sendAreas(service: IBinder, rects: List<Rect>) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            // Match Loominary: the drawPath compatibility service enforces this
            // token even for INTERFACE_TRANSACTION, so use the protocol constant.
            data.writeInterfaceToken(INTERFACE_TOKEN)
            data.writeString(APP_NAME)
            data.writeInt(rects.size)
            rects.forEach { rect ->
                data.writeInt(rect.left)
                data.writeInt(rect.top)
                data.writeInt(rect.width())
                data.writeInt(rect.height())
                data.writeInt(0)
            }
            check(service.transact(1, data, reply, 0)) { "drawPath rejected disable areas" }
            AppLog.i(TAG, "sendAreas app=$APP_NAME rects=$rects")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
