package me.laumss.docucraft.translate

import android.content.Context
import me.laumss.docucraft.common.AppLog as Log

/** Query the host PluginManager by reflection to check for another plugin. */
internal object PluginProbe {
    private const val TAG = "DocuCraftPluginProbe"
    private const val HOST_PLUGIN_MANAGER_CLASS = "com.ratta.supernote.pluginhost.manager.PluginManager"

    const val NOTIPAL = "19uq35yjd3tr3zjr"

    /** Return null if the host lacks this API, leaving the decision to the caller. */
    fun installed(context: Context, pluginId: String): Boolean? = try {
        val managerClass = Class.forName(HOST_PLUGIN_MANAGER_CLASS, false, context.classLoader)
        val manager = managerClass.methods.firstOrNull { it.name == "getInstance" && it.parameterCount == 0 }
            ?.invoke(null)
        val getPluginApp = managerClass.methods.firstOrNull {
            it.name == "getPluginApp" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        }
        if (manager == null || getPluginApp == null) {
            Log.w(TAG, "host plugin manager unavailable")
            null
        } else {
            getPluginApp.invoke(manager, pluginId) != null
        }
    } catch (e: Throwable) {
        Log.w(TAG, "probe $pluginId failed: ${e.message}")
        null
    }
}
