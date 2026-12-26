package me.laumss.docucraft.host

import android.os.Handler
import android.os.Looper
import com.facebook.react.bridge.Callback
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.PromiseImpl
import com.facebook.react.bridge.ReactApplicationContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Dirs
import me.laumss.docucraft.common.Strings

/** While-in-use file grants expire when a picker or another app becomes active. */
open class PluginPermissions(private val context: ReactApplicationContext) {
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger()
    @Volatile private var grantedAt = -1

    companion object {
        internal const val READ = "plugin.permission.FILE:READ"
        internal const val WRITE = "plugin.permission.FILE:WRITE"
        internal const val DELETE = "plugin.permission.FILE:DELETE"
        internal const val INTERNET = "plugin.permission.INTERNET"

        internal fun granted(status: Any?) = when (status) {
            is Number -> status.toInt() in 1..2
            is String -> status.toIntOrNull() in 1..2
            else -> false
        }
    }

    fun invalidateDocumentFilePermissions() { generation.incrementAndGet() }

    internal fun requestFileAccess(isCurrent: () -> Boolean, done: (String?) -> Unit) {
        val token = generation.get()
        // Reuse storage access while no picker or external app has invalidated it.
        if (token == grantedAt) {
            done(null)
            return
        }
        request(READ) { read ->
            if (!isCurrent()) return@request
            if (!read) done(Strings.t("need_file_read"))
            else request(WRITE) { write ->
                if (isCurrent()) {
                    if (write && token == generation.get()) grantedAt = token
                    done(if (write) null else Strings.t("need_file_write"))
                }
            }
        }
    }

    fun ensureDocumentFilePermissions(onResult: (Boolean) -> Unit) {
        main.post {
            val token = generation.get()
            if (token == grantedAt) {
                onResult(true)
                return@post
            }
            var remaining = 2
            var pass = true
            fun received(ok: Boolean) {
                pass = pass && ok
                if (--remaining != 0) return
                if (pass && token == generation.get()) grantedAt = token
                onResult(pass && token == generation.get())
            }
            request(READ, done = ::received)
            request(WRITE, done = ::received)
        }
    }

    /** Only the worker copying a completed result to shared storage waits for DELETE. */
    internal fun verifyPublicWrite(cancelled: () -> Boolean) {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Publish files on a worker" }
        val complete = CountDownLatch(1)
        var denied: String? = null
        request(WRITE) { write ->
            if (!write || cancelled()) {
                denied = "need_file_write"
                complete.countDown()
            } else {
                ensureDeletePermission { delete ->
                    if (!delete) denied = "perm_file_delete"
                    complete.countDown()
                }
            }
        }
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2)
        while (!complete.await(100, TimeUnit.MILLISECONDS)) {
            Dirs.checkActive(cancelled)
            if (System.nanoTime() >= deadline) throw SecurityException(Strings.t("perm_file_delete"))
        }
        Dirs.checkActive(cancelled)
        denied?.let { throw SecurityException(Strings.t(it)) }
    }

    fun ensureInternetPermission(onResult: (Boolean) -> Unit) = request(INTERNET, done = onResult)
    fun ensureDeletePermission(onResult: (Boolean) -> Unit) = request(DELETE, done = onResult)
    fun hasDeletePermission(onResult: (Boolean) -> Unit) = request(DELETE, false, onResult)

    @Suppress("DEPRECATION")
    private fun request(permission: String, prompt: Boolean = true, done: (Boolean) -> Unit) {
        val settled = AtomicBoolean()
        fun finish(result: Boolean) {
            if (settled.compareAndSet(false, true)) main.post { done(result) }
        }
        fun invoke(ask: Boolean, result: (Boolean) -> Unit) {
            main.post {
                if (settled.get()) return@post
                try {
                    val manager = requireNotNull(context.catalystInstance.getNativeModule("NativePluginManager"))
                    val name = if (ask) "requestPermission" else "hasPermission"
                    val method = manager.javaClass.methods.first {
                        val types = it.parameterTypes
                        it.name == name && (types.size == 2 || (ask && types.size == 3 && types[1] == String::class.java)) &&
                            types[0] == String::class.java && Promise::class.java.isAssignableFrom(types.last())
                    }
                    val promise = PromiseImpl(
                        Callback { args -> result(granted(args.firstOrNull())) },
                        Callback { args ->
                            AppLog.w("Permissions", "$name rejected for $permission ${args.joinToString()}")
                            result(false)
                        },
                    )
                    if (method.parameterCount == 2) method.invoke(manager, permission, promise)
                    else {
                        val reason = when (permission) {
                            INTERNET -> "perm_internet"
                            DELETE -> "perm_file_delete"
                            else -> "perm_file_rw"
                        }
                        method.invoke(manager, permission, Strings.t(reason), promise)
                    }
                } catch (error: Exception) {
                    AppLog.w("Permissions", "Cannot verify $permission", error)
                    finish(false)
                }
            }
        }
        invoke(false) { already ->
            if (already || !prompt) finish(already) else invoke(true, ::finish)
        }
    }
}
