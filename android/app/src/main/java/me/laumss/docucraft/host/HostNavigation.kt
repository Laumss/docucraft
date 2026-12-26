package me.laumss.docucraft.host

import android.os.Handler
import android.os.Looper
import com.facebook.react.bridge.Callback
import com.facebook.react.bridge.PromiseImpl
import java.io.File
import me.laumss.docucraft.common.AppLog
import me.laumss.docucraft.common.Strings

private const val TAG = "HostNavigation"
private val handler by lazy { Handler(Looper.getMainLooper()) }

internal fun PanelSurfaceHost.openGeneratedFile(
    path: String,
    currentPanel: Panel,
    onDismissed: () -> Unit = {},
) {
    val resultType = File(path).extension.uppercase().ifEmpty { Strings.t("file") }
    // Open bilingual TXT output in the file manager because the document reader cannot open it.
    val inFileManager = File(path).extension.equals("txt", ignoreCase = true) || folderResults.remove(path)
    sdkBridge.showOpenResultDialog(
        resultType,
        if (inFileManager) Strings.t("show_in_files") else null,
    ) { shouldOpen, dialogError ->
        onDismissed()
        if (dialogError != null || shouldOpen != true) {
            currentPanel.resumeAfterHostUi()
            if (!currentPanel.isShowing) {
                val section = currentPanel.entrySection
                sdkBridge.showPluginView { success ->
                    if (success) openPanel(section, PromiseImpl(Callback {}, Callback {}))
                }
            }
            if (dialogError != null) sdkBridge.showErrorTip(Strings.t("open_result", dialogError))
        } else if (inFileManager) {
            showResultInFileManager(path, currentPanel)
        } else {
            openResultFile(path, currentPanel)
        }
    }
}

/** Open the folder containing [path]. On failure, return to the panel and report the error. */
private fun PanelSurfaceHost.showResultInFileManager(path: String, currentPanel: Panel) {
    val folder = File(path).parent ?: path
    currentPanel.hide(notifyHost = false, preserveDocumentSource = true) {
        sdkBridge.openInFileManager(folder) { success, error ->
            AppLog.i(TAG, "result in file manager: $folder ok=$success")
            if (success) {
                sdkBridge.closePluginView()
            } else {
                handler.post {
                    try { currentPanel.show() } catch (error: Throwable) { AppLog.d("HostNavigation", "Optional operation failed", error) }
                    sdkBridge.showErrorTip(Strings.t("open_result", error ?: Strings.t("host_empty")))
                }
            }
        }
    }
}

internal fun PanelSurfaceHost.openResultFile(
    path: String,
    currentPanel: Panel,
    page: Int = -1,
) {
    currentPanel.hide(notifyHost = false, preserveDocumentSource = true) {
        sdkBridge.openFile(
            path,
            page = page,
            onSubmitted = { sdkBridge.closePluginView() },
        ) { success, openError ->
            if (!success) {
                handler.post {
                    try { currentPanel.show() } catch (error: Throwable) { AppLog.d("HostNavigation", "Optional operation failed", error) }
                    sdkBridge.showErrorTip(Strings.t("open_result", openError ?: Strings.t("host_empty")))
                }
            }
        }
    }
}

/** Dismiss the grid before asking the reader to jump to [page0]. */
internal fun PanelSurfaceHost.jumpToDocumentPage(page0: Int, currentPanel: Panel) {
    currentPanel.hide(notifyHost = false, preserveDocumentSource = true) {
        sdkBridge.jumpToPage(
            page0,
            onSubmitted = { sdkBridge.closePluginView() },
        ) { success, error ->
            AppLog.i(TAG, "page grid jump p${page0 + 1} ok=$success error=$error")
            if (!success) {
                handler.post {
                    try { currentPanel.show() } catch (error: Throwable) { AppLog.d("HostNavigation", "Optional operation failed", error) }
                    sdkBridge.showErrorTip(Strings.t("page_grid_jump_failed", error ?: Strings.t("host_empty")))
                }
            }
        }
    }
}
