package me.laumss.docucraft.common

import android.os.Looper
import java.lang.reflect.Method

/**
 * Restore DocuCraft's identity only on threads carrying another plugin's ID. Leave the main thread
 * and untagged host threads alone.
 */
internal object PluginIdentity {
    private const val TAG = "DocuCraftIdentity"

    /** The pluginID from PluginConfig.json. */
    const val PLUGIN_ID = "ih0tyg5dw2caehtg"

    private class Api(val instance: Any, val get: Method?, val set: Method)

    private val api: Api? by lazy {
        try {
            val cls = Class.forName("android.os.PluginSecurityManager")
            val instance = cls.getMethod("getInstance").invoke(null)
                ?: throw IllegalStateException("getInstance returned null")
            val get = runCatching { cls.getMethod("getCurrentPluginId") }.getOrNull()
            val set = cls.getMethod("setCurrentPluginId", String::class.java)
            Api(instance, get, set)
        } catch (e: Throwable) {
            AppLog.i(TAG, "no PluginSecurityManager: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    @Volatile private var failureLogged = false

    /** Without getCurrentPluginId, use non-inheritable thread-local state to set the ID once per thread. */
    private val setHere = ThreadLocal<Boolean>()

    /** Call before running work on a worker thread. */
    fun claim() {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        val a = api ?: return
        try {
            val getter = a.get
            if (getter == null) {
                if (setHere.get() == true) return
                a.set.invoke(a.instance, PLUGIN_ID)
                setHere.set(true)
                return
            }
            val current = getter.invoke(a.instance) as? String
            if (current.isNullOrEmpty() || current == PLUGIN_ID) return
            a.set.invoke(a.instance, PLUGIN_ID)
            AppLog.i(TAG, "thread '${Thread.currentThread().name}' was plugin $current, now DocuCraft")
        } catch (e: Throwable) {
            if (!failureLogged) {
                failureLogged = true
                val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                AppLog.w(TAG, "cannot set the thread's plugin id: ${cause.javaClass.simpleName}: ${cause.message}")
            }
        }
    }
}
