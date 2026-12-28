package me.laumss.docucraft.ui.picker

import android.view.View
import me.laumss.docucraft.StandaloneActivity

internal class HcFilePickerDialog(private val activity: StandaloneActivity, root: View) {
    companion object {
        fun prewarm(images: Set<String>, documents: Set<String>) = Unit
    }
    val isShowing get() = activity.picking
    fun dismiss() = activity.cancelPick()
    fun destroy() = dismiss()
    fun handleBack() = dismiss()
    fun onForegroundChanged(active: Boolean) = Unit
    fun showFonts(current: String, done: (String) -> Unit) =
        activity.pick(PickerFormats.fonts, 1, true) { done(it.single()) }
    fun show(title: String, imageExtensions: Set<String>, docExtensions: Set<String>,
             allowImageMulti: Boolean = false, allowDocMulti: Boolean = false,
             pickOnTap: Boolean = false, emptyHint: String, onPicked: (List<String>) -> Unit) =
        activity.pick(imageExtensions + docExtensions, if (allowImageMulti) 30 else 1, false, onPicked)
}
