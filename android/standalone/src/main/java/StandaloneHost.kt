package me.laumss.docucraft.host

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import me.laumss.docucraft.StandaloneActivity
import java.io.File

typealias PanelContext = StandaloneActivity
internal const val STANDALONE = true
internal fun PanelContext.panelActivity() = this
internal fun PanelContext.ownsOrientation() = true
internal fun PanelContext.canCaptureReader() = false
internal fun PanelSurfaceHost.exportDirectory() = File(reactApplicationContext.cacheDir, "output").apply { mkdirs() }
internal fun PanelSurfaceHost.forgetPages(ids: List<String>) = Unit

class LocalSurface(context: Context) : FrameLayout(context) {
    fun layoutContentNow() = requestLayout()
}

/** Host the conversion panel using system file selection and private working storage. */
class PanelSurfaceHost(val reactApplicationContext: StandaloneActivity) {
    private val activity get() = reactApplicationContext
    private var panel: Panel? = null
    val surface = LocalSurface(activity)
    val folderResults = mutableSetOf<String>()
    val sdkBridge get() = this
    fun panelSurface(): LocalSurface? = surface.takeUnless { activity.isDestroyed }
    fun onPanelShown(owner: Panel) { panel = owner }
    fun onPanelHidden(owner: Panel) { if (panel === owner) panel = null }
    fun onPanelClosed(owner: Panel) { activity.finish() }
    fun onPanelVisibilityChanged(owner: Panel) {
        if (!owner.isSuspended) requestConversionResult()
    }
    fun requestPanelClose(close: () -> Unit) {
        if (panel?.hasActiveJob == true) activity.moveTaskToBack(true) else close()
    }
    fun requestConversionResult() { surface.post { panel?.presentPendingOutput() } }
    fun requestCurrentDocument(id: Int, owner: Panel) = owner.onCurrentFilePath(id, "")
    fun ensureDocumentFilePermissions(done: (Boolean) -> Unit) = done(!activity.isDestroyed)
    fun hasDeletePermission(done: (Boolean) -> Unit) = done(false)
    fun ensureInternetPermission(done: (Boolean) -> Unit) = done(false)
    fun invalidateDocumentFilePermissions() = Unit
    fun refreshTopPull() = Unit
    fun switchPanel(index: Int) = Unit
    fun readPreviewPosition(path: String, done: (Int?, Int?) -> Unit) = done(null, null)
    fun showErrorTip(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    fun showConfirmDialog(message: String, cancel: String, confirm: String, done: (Boolean) -> Unit) {
        AlertDialog.Builder(activity).setMessage(message)
            .setNegativeButton(cancel) { _, _ -> done(false) }
            .setPositiveButton(confirm) { _, _ -> done(true) }
            .setOnCancelListener { done(false) }.show()
    }
    fun openResultFile(path: String, owner: Panel, page: Int) = activity.save(File(path)) {}
    fun openGeneratedFile(path: String, owner: Panel, done: () -> Unit) = activity.save(File(path), done)
}

// Leave screen refresh to Android without calling vendor services.
internal object PenGuard {
    fun reassert() = Unit
}
internal object EinkRefresh {
    const val MODE_A2 = 0
    fun setFullUiAuto(ctx: Context, on: Boolean, owner: String) = false
    fun setUiRegal(ctx: Context, on: Boolean, owner: String) = false
    fun apply(ctx: Context, view: View?, mode: Int, owner: String) = false
    fun reset(owner: String) = false
}
