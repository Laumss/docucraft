package me.laumss.docucraft.host

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.facebook.react.bridge.ReactApplicationContext
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import me.laumss.docucraft.common.AppLog

/** Set the refresh mode on the host's plugin container and restore the host mode when finished. */
object EinkRefresh {
    private const val TAG = "DocuCraftEink"
    private const val HWC_CMD = 1020
    private const val HWC_REGAL = 9

    /** A2 gives the fastest refresh using only black and white. */
    const val MODE_A2 = 4

    private var modeView: WeakReference<View>? = null
    private var owner: String? = null
    private var activeMode: Int? = null

    /** Use the single-argument enableFullUiAuto for automatic full-screen refresh. */
    fun setFullUiAuto(ctx: Context, on: Boolean, owner: String): Boolean = try {
        val eink = ctx.getSystemService("eink") ?: throw NoSuchMethodException("eink service")
        enableFullUiAuto(eink, on)
        AppLog.i(TAG, "fullUiAuto=$on owner=$owner")
        true
    } catch (e: Exception) {
        AppLog.w(TAG, "fullUiAuto=$on owner=$owner failed: ${e.cause?.message ?: e.message}")
        false
    }

    /** Toggle UI Regal with sendHwcCmd(1020, {9, 1 or 0}). */
    fun setUiRegal(ctx: Context, on: Boolean, owner: String): Boolean = try {
        val eink = ctx.getSystemService("eink") ?: throw NoSuchMethodException("eink service")
        val method = einkMethod(eink, "sendHwcCmd", Int::class.javaPrimitiveType!!, IntArray::class.java)
            ?: throw NoSuchMethodException("sendHwcCmd")
        method.invoke(eink, HWC_CMD, intArrayOf(HWC_REGAL, if (on) 1 else 0))
        AppLog.i(TAG, "uiRegal=$on owner=$owner")
        true
    } catch (e: Exception) {
        AppLog.w(TAG, "uiRegal=$on owner=$owner failed: ${e.cause?.message ?: e.message}")
        false
    }

    internal fun enableFullUiAuto(eink: Any, on: Boolean) {
        val method = einkMethod(eink, "enableFullUiAuto", Boolean::class.javaPrimitiveType!!)
            ?: throw NoSuchMethodException("enableFullUiAuto")
        method.invoke(eink, on)
    }

    private fun einkMethod(service: Any, name: String, vararg types: Class<*>): Method? =
        service.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.contentEquals(types) }

    fun apply(ctx: ReactApplicationContext, fallback: View?, mode: Int, owner: String): Boolean {
        val target = pluginContainer(ctx) ?: fallback ?: ctx.currentActivity?.window?.decorView
        if (target == null) {
            AppLog.w(TAG, "mode=$mode owner=$owner: no target view")
            return false
        }
        val previous = modeView?.get()
        if (this.owner == owner && activeMode == mode && previous === target) return true
        return try {
            // Restore the old view before targeting a rebuilt plugin container.
            if (previous != null && previous !== target) resetView(previous)
            View::class.java.getMethod("setEinkUpdateMode", Int::class.javaPrimitiveType).invoke(target, mode)
            modeView = WeakReference(target)
            this.owner = owner
            activeMode = mode
            AppLog.i(TAG, "refreshMode=$mode owner=$owner view=${target.javaClass.simpleName}")
            true
        } catch (e: Exception) {
            AppLog.w(TAG, "setEinkUpdateMode($mode) failed: ${e.cause?.message ?: e.message}")
            false
        }
    }

    fun reset(owner: String): Boolean {
        if (this.owner != owner) return true
        val target = modeView?.get()
        this.owner = null
        activeMode = null
        modeView = null
        if (target == null) return true
        return try {
            resetView(target)
            AppLog.i(TAG, "refreshMode=reset owner=$owner view=${target.javaClass.simpleName}")
            true
        } catch (e: Exception) {
            AppLog.w(TAG, "resetEinkUpdateMode failed: ${e.cause?.message ?: e.message}")
            false
        }
    }

    private fun resetView(view: View) {
        View::class.java.getMethod("resetEinkUpdateMode").invoke(view)
        view.postInvalidateOnAnimation()
    }

    @Suppress("DEPRECATION")
    private fun pluginContainer(ctx: ReactApplicationContext): ViewGroup? {
        if (!ctx.hasCatalystInstance()) return null
        return try {
            val manager = ctx.catalystInstance?.getNativeModule("NativePluginManager")
            val pluginApp = manager?.let { field(it, "pluginApp") }
            pluginApp?.let { field(it, "pluginView") } as? ViewGroup
        } catch (e: Exception) {
            AppLog.w(TAG, "plugin container lookup failed: ${e.message}")
            null
        }
    }

    private fun field(obj: Any, name: String): Any? {
        var type: Class<*>? = obj.javaClass
        while (type != null) {
            type.declaredFields.firstOrNull { it.name == name }?.let {
                it.isAccessible = true
                return it.get(obj)
            }
            type = type.superclass
        }
        return null
    }
}
