package me.laumss.docucraft.ui.settings

import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.BuildConfig

import android.os.Build
import me.laumss.docucraft.common.AppLog as Log
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/** Community links, feedback address and version information for the About section. */
object AboutInfo {

    /** Permanent community invitation shared with Notipal. */
    const val DISCORD_URL = "https://discord.gg/Z8NwyGWrbj"

    /** Leave the feedback address empty to hide email feedback. */
    const val FEEDBACK_EMAIL = "yalums@supernote.com"

    @Volatile var versionName: String = BuildConfig.VERSION_NAME
    @Volatile var versionCode: String = BuildConfig.VERSION_CODE.toString()

    /** Read the installed version from PluginConfig.json in the plugin directory. */
    fun loadVersion(pluginDir: String?) {
        if (pluginDir.isNullOrBlank() || versionName.isNotEmpty()) return
        runCatching {
            val cfg = JSONObject(File(pluginDir, "PluginConfig.json").readText().removePrefix("﻿"))
            versionName = cfg.optString("versionName")
            versionCode = cfg.optString("versionCode")
        }.onFailure { Log.w("DocuCraftAbout", "PluginConfig.json: ${it.message}") }
    }

    fun versionLabel(): String = when {
        versionName.isEmpty() -> ""
        versionCode.isEmpty() -> versionName
        else -> "$versionName ($versionCode)"
    }

    fun deviceLabel(): String = "${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.DISPLAY}"

    /** Include version information in the email opened by scanning the QR code. */
    fun feedbackMailto(): String {
        val subject = "DocuCraft ${Strings.t("about_feedback_subject")} ${versionLabel()}".trim()
        val body = "${Strings.t("about_feedback_body")}\n\n\n--\nDocuCraft ${versionLabel()}\n${deviceLabel()}"
        return "mailto:$FEEDBACK_EMAIL?subject=${encode(subject)}&body=${encode(body)}"
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
