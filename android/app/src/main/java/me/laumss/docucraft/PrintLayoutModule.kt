package me.laumss.docucraft

import android.os.Handler
import android.os.Looper
import com.facebook.react.bridge.*
import com.facebook.react.module.annotations.ReactModule
import com.facebook.react.modules.core.DeviceEventManagerModule
import me.laumss.docucraft.common.*
import me.laumss.docucraft.host.*
import me.laumss.docucraft.mosaic.MosaicLink
import me.laumss.docucraft.notipal.NotipalLink
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.translate.NotipalTranslate
import me.laumss.docucraft.ui.convert.ConversionPanel
import me.laumss.docucraft.ui.picker.PickerCovers
import me.laumss.docucraft.ui.print.PrintPanel
import me.laumss.docucraft.ui.settings.SettingsPanel

@ReactModule(name = "PrintLayout")
class PrintLayoutModule(private val context: ReactApplicationContext) :
    ReactContextBaseJavaModule(context), SurfaceOwner {
    private external fun hasOcr(): Boolean
    companion object {
        const val DOCUMENT_PRINT_BUTTON_EVENT = "docucraft_document_print_button"
        const val PAGE_GRID_BUTTON_EVENT = "docucraft_page_grid_button"
        init { System.loadLibrary("docucraft_jni") }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var disposed = false

    override val panelHost = PanelSurfaceHost(
        context, { emit(PAGE_GRID_BUTTON_EVENT, it) },
        onDocumentPrintButton = { emit(DOCUMENT_PRINT_BUTTON_EVENT, it) },
    ) { workflow, canvas, module ->
        when (workflow) {
            PanelWorkflow.CONVERSION -> ConversionPanel(context,module,canvas)
            PanelWorkflow.PRINTING -> PrintPanel(context,module,canvas)
            PanelWorkflow.SETTINGS -> SettingsPanel(context,module,canvas)
            PanelWorkflow.PAGE_GRID -> error("Page grid is owned by PanelSurfaceHost")
        }
    }

    private val renderer = panelHost.sdkBridge::exportRasterPage
    private val convertRequest: () -> Unit = { externalOpen() }
    private val closeRequest: () -> Unit = { panelHost.sdkBridge.closePluginView() }
    private val exportRequest: (NotipalLink.ExportRequest) -> Unit = { request ->
        fun reply(ok: Boolean, message: String?) {
            fun deliver() = NotipalLink.exportDone(context, request.id, ok, message)
            if (request.closeView) panelHost.sdkBridge.closePluginView { deliver() } else deliver()
        }
        panelHost.ensureDocumentFilePermissions { allowed ->
            if (!allowed) reply(false,Strings.t("need_rw_perm"))
            else {
                val prefs = AppSettings.load(context).print
                val colors = intArrayOf(prefs.black,prefs.deepGray,prefs.lightGray)
                panelHost.exportEditableAnnotationPdf(request.input,request.output,colors,::reply)
            }
        }
    }

    /** Mosaic's print: its PDF alone in the print panel. */
    private val printRequest: (MosaicLink.PrintRequest) -> Unit = { request ->
        if (!disposed) panelHost.openExternalPrint(request)
    }

    override fun initialize() {
        super.initialize()
        if (!hasOcr()) AppLog.w("DocuCraft","OCR unavailable")
        main.post {
            if (disposed) return@post
            PickerCovers.noteRenderer = renderer
            NotipalLink.onConvert = convertRequest
            NotipalLink.onExportAnnotated = exportRequest
            NotipalLink.onCloseView = closeRequest
            NotipalLink.ensureRegistered(context)
            MosaicLink.onPrint = printRequest
            MosaicLink.ensureRegistered(context)
            NotipalTranslate.ensureRegistered(context)
        }
    }

    private fun emit(event: String, enabled: Boolean) {
        if (disposed || !context.hasActiveReactInstance()) return
        context.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
            .emit(event,Arguments.createMap().apply { putBoolean("enabled",enabled) })
    }

    /** Notipal's convert: the conversion panel on the current document. */
    private fun externalOpen() {
        if (disposed) return
        (panelHost.conversion as? ConversionPanel)?.selectCurrentOnOpen()
        if (panelHost.panelSurface() != null) panelHost.openPanel(1)
        else panelHost.sdkBridge.showPluginView { shown ->
            if (shown && !disposed) panelHost.openPanel(1)
        }
    }

    override fun invalidate() {
        disposed = true
        main.post {
            if (PickerCovers.noteRenderer === renderer) PickerCovers.noteRenderer = null
            if (NotipalLink.onConvert === convertRequest) NotipalLink.onConvert = null
            if (NotipalLink.onExportAnnotated === exportRequest) NotipalLink.onExportAnnotated = null
            if (NotipalLink.onCloseView === closeRequest) NotipalLink.onCloseView = null
            if (MosaicLink.onPrint === printRequest) MosaicLink.onPrint = null
            (panelHost.conversion as? ConversionPanel)?.dispose()
            panelHost.invalidate()
        }
        super.invalidate()
    }

    override fun getName() = "PrintLayout"
    // Older JS bundles read this flag before registering the NOTE button.
    override fun getConstants(): Map<String, Any> = mapOf("printingEnabled" to true)

    @ReactMethod fun showDocumentPrint(promise: Promise) = panelHost.openPanel(PanelRoute.DOCUMENT_PRINT_SECTION, promise)
    @ReactMethod fun showPanel(promise: Promise) = panelHost.showPanel(promise)
    @ReactMethod fun showDocumentConversion(promise: Promise) {
        main.post {
            (panelHost.conversion as? ConversionPanel)?.selectCurrentOnOpen()
            panelHost.showDocumentConversion(promise)
        }
    }
    @ReactMethod fun showPageGrid(promise: Promise) = panelHost.showPageGrid(promise)
    @ReactMethod fun showSettings(promise: Promise) = panelHost.showSettings(promise)
    @ReactMethod fun setLocale(loc: String) = Strings.setLocale(loc)
    @ReactMethod fun onPluginLifeState(state: Int) = panelHost.onPluginLifeState(state)
}
