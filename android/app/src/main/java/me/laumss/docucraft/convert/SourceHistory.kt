package me.laumss.docucraft.convert

import android.content.Context
import me.laumss.docucraft.settings.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class SourceHistory(context: Context) {
    private val store = AppSettings.store(context)
    data class Source(val paths: List<String>, val mode: Mode) {
        fun available() = paths.isNotEmpty() && paths.all { File(it).isFile }
    }
    private fun key(path: String) = "source:" + path.replace(Regex("^/(sdcard|storage/self/primary)(?=/|$)"),"/storage/emulated/0")
    private fun modeKey(path: String) = when (Modes.ext(path)) {
        "pdf" -> "mode.pdf"
        "epub" -> if (EpubLayoutProbe.isFixedLayout(path)) "mode.fixed" else "mode.flow"
        in Modes.images -> "mode.image"
        // Kindle books always start with content-based detection.
        else -> null
    }

    fun rememberMode(path: String, mode: Mode) {
        val key = modeKey(path) ?: return
        if (mode in Modes.choices(path)) store.edit().putString(key,mode.name).apply()
    }

    fun preference(path: String): Mode? {
        val key = modeKey(path) ?: return null
        val saved = store.getString(key,null) ?: return null
        return Modes.choices(path).firstOrNull { it.name == saved }
    }

    fun record(output: File, inputs: List<String>, mode: Mode) {
        if (!output.isFile || inputs.isEmpty()) return
        val json = JSONObject().put("inputs",JSONArray(inputs)).put("mode",mode.name).toString()
        store.edit().putString(key(output.path),json).putString("lastSource",json).apply()
    }
    fun previous(path: String): Source? = runCatching {
        val json = JSONObject(store.getString(key(path), null) ?: store.getString("lastSource",null) ?: return null)
        val inputs = json.getJSONArray("inputs")
        Source(List(inputs.length()) { inputs.getString(it) }, Mode.valueOf(json.getString("mode")))
    }.getOrNull()
}
