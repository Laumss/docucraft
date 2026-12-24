package me.laumss.docucraft

import android.app.Application
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import com.facebook.react.bridge.BridgeReactContext
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.host.*
import me.laumss.docucraft.ui.convert.ConversionLayout
import me.laumss.docucraft.ui.convert.ConversionPanel
import me.laumss.docucraft.ui.convert.ConversionPreviewController
import org.junit.*
import org.robolectric.RuntimeEnvironment
import org.robolectric.util.ReflectionHelpers.*
import java.io.File

abstract class ConversionPanelFixture {
    internal val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
    private val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
    internal val panel = ConversionPanel(ctx, host, PanelHost.DOCUMENT)
    internal lateinit var root: FrameLayout

    @Before fun before() {
        Strings.setLocale("zh")
        root = mount(panel)
    }

    @After fun after() {
        panel.dispose()
        host.invalidate()
    }

    internal fun open(ext: String) {
        panel.selectCurrentOnOpen()
        val file = File(ctx.filesDir, "sample.$ext").apply { writeText("placeholder") }
        panel.onCurrentFilePath(getField(panel, "currentFileRequestId"), file.path)
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        layout()
    }

    internal fun layout(width: Int = 1536, height: Int = 2048) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, width, height)
    }

    internal fun rect(view: View, container: View = root) = Rect().also {
        view.getDrawingRect(it)
        (container as android.view.ViewGroup).offsetDescendantRectToMyCoords(view, it)
    }

    internal fun split() = getField<ConversionLayout>(panel, "layout")
    internal fun state() = getField<ConversionPreviewController>(panel, "preview")
    internal fun texts() = root.labels().map { it.text.toString() }
}
