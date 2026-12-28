package me.laumss.docucraft.host

import com.facebook.react.bridge.ReactApplicationContext
import me.laumss.docucraft.MainActivity
import me.laumss.docucraft.grid.PageGridCache
import java.io.File

typealias PanelContext = ReactApplicationContext
internal const val STANDALONE = false
internal fun PanelContext.panelActivity() = currentActivity
internal fun PanelContext.canCaptureReader() = hasActiveReactInstance()
internal fun PanelContext.ownsOrientation() = currentActivity is MainActivity
internal fun PanelSurfaceHost.exportDirectory() = File(PanelSurfaceHost.OUT_DIR)
internal fun PanelSurfaceHost.forgetPages(ids: List<String>) {
    ids.forEach(PageGridCache::forget)
    onPageImagesDeleted()
}
