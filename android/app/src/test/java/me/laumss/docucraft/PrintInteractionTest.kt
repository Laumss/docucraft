package me.laumss.docucraft

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.facebook.react.bridge.BridgeReactContext
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.PanelHost
import me.laumss.docucraft.host.PanelRoute
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.mosaic.MosaicLink
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.PrintPrefs
import me.laumss.docucraft.ui.print.CopiesDialog
import me.laumss.docucraft.ui.print.PrintOptionsSection
import me.laumss.docucraft.ui.print.PrintPanel
import me.laumss.docucraft.ui.print.PrintSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class PrintInteractionTest {
    private fun views(view: View): List<View> {
        if (view.visibility != View.VISIBLE) return emptyList()
        return listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) }
            else emptyList()
    }

    private fun click(root: View, key: String) {
        val label = Strings.t(key)
        val control = views(root).last {
            it.contentDescription == label || it is TextView && it.text.toString() == label
        }
        var target = control
        while (!target.isClickable) target = target.parent as View
        assertTrue(target.performClick())
    }

    @Test fun bothPrintHostsUseConversionProgressAndCancelTheActiveJob() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        try {
            for (canvas in listOf(PanelHost.NOTE, PanelHost.DOCUMENT)) {
                val panel = PrintPanel(ctx, host, canvas)
                val root = mount(panel)
                setField(panel, "sendingToPrinter", true)
                callInstanceMethod<Int>(panel, "beginJob", ClassParameter.from(Boolean::class.javaPrimitiveType, canvas == PanelHost.DOCUMENT))
                callInstanceMethod<Unit>(panel, "status", ClassParameter.from(String::class.java, "Page 2/3"))
                assertTrue(root.labels().any { it.text == Strings.t("printing_title") })
                assertEquals(1, root.labels().count { it.text == "Page 2/3" })
                click(root, "cancel")
                assertFalse(panel.hasActiveJob)
                assertFalse(root.labels().any { it.text == Strings.t("printing_title") })
                assertTrue(root.labels().any { it.text == Strings.t("print_cancel_requested") })
                panel.hide(notifyHost = false)
            }
        } finally {
            host.invalidate()
        }
    }

    @Test fun failedPrintShowsErrorOnceAndCloseDoesNotCancel() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.DOCUMENT)
        try {
            val root = mount(panel)
            setField(panel, "sendingToPrinter", true)
            val id = callInstanceMethod<Int>(panel, "beginJob", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
            callInstanceMethod<Unit>(panel, "fail",
                ClassParameter.from(Int::class.javaPrimitiveType, id),
                ClassParameter.from(Throwable::class.java, IllegalStateException("No paper")),
                ClassParameter.from(String::class.java, "print_failed"))
            assertFalse(panel.hasActiveJob)
            assertFalse(root.labels().any { it.text == Strings.t("printing_title") })
            assertTrue(root.labels().any { it.text == Strings.t("print_failed") })
            assertEquals(1, root.labels().count { "No paper" in it.text })
            click(root, "close")
            assertFalse(root.labels().any { it.text == Strings.t("print_cancel_requested") })
            assertTrue(root.labels().any { "No paper" in it.text })
        } finally {
            panel.hide(notifyHost = false)
            host.invalidate()
        }
    }

    @Test fun documentPrintControlsAreShownForPrintingOnlyAndCancelRollsBackStyle() {
        Strings.setLocale("en")
        val ctx = RuntimeEnvironment.getApplication()
        val root = FrameLayout(ctx)
        var pages = 0
        val options = PrintOptionsSection(ctx, root, PrintPrefs(), true, false, { pages++ }, {}, {}, {})
        root.addView(options.view)
        options.summarize(listOf(PrintSource("doc.pdf", 100, 21)))
        assertTrue(options.editable)
        assertFalse(views(root).filterIsInstance<TextView>().any { it.text == Strings.t("choose_pages") })
        click(root, "mode_print")
        assertFalse(options.editable)
        click(root, "choose_pages")
        assertEquals(1, pages)
        assertFalse(options.prefs.pdfLandscape)
        click(root, "rotate_page")
        click(root, "sides_duplex")
        click(root, "arr_2upr")
        assertEquals(2, options.prefs.perSheet)
        assertEquals("two-sided-long-edge", options.prefs.duplex)
        assertTrue(options.prefs.pdfLandscape && !options.prefs.noteLandscape && options.prefs.reverse)
        assertFalse(views(root).filterIsInstance<TextView>().any { it.text == Strings.t("send_pc") })
        click(root, "document_style")
        click(root, "ink_hd")
        assertTrue(options.dismissDialog())
        assertFalse(options.prefs.highQuality)
        click(root, "document_style")
        click(root, "ink_hd")
        click(root, "confirm")
        assertTrue(options.prefs.highQuality)
        options.destroy()
    }

    @Test fun noteOrientationOnlyChangesByManualChoice() {
        val ctx = RuntimeEnvironment.getApplication()
        val options = PrintOptionsSection(ctx, FrameLayout(ctx), PrintPrefs(), false, true, {}, {}, {}, {})
        assertFalse(options.prefs.noteLandscape)
        click(options.view, "rotate_page")
        assertTrue(options.prefs.noteLandscape)
        assertFalse(options.prefs.pdfLandscape)
        options.destroy()
    }

    @Test fun perPageCopiesOnlyCommitOnDone() {
        Strings.setLocale("en")
        val ctx = RuntimeEnvironment.getApplication()
        val root = FrameLayout(ctx)
        val file = PrintSource("sample.note", 25, 1)
        val dialog = CopiesDialog(ctx, root)
        fun show() = dialog.show(file.name, file.selected.toList(), file::count, onCopiesChanged = file::copies)
        show()
        click(root, "increase")
        dialog.dismiss()
        assertEquals(1, file.count(1))
        show()
        click(root, "increase")
        click(root, "done")
        assertEquals(2, file.count(1))
        dialog.destroy()
    }

    private fun entry(panel: PrintPanel, section: Int) = callInstanceMethod<Unit>(panel, "prepareEntry",
        ClassParameter.from(Int::class.javaObjectType, section))

    private fun hostFile(panel: PrintPanel, path: String) =
        panel.onCurrentFilePath(getField(panel, "currentFileRequestId"), path)

    /**
     * Follow openExternalPrint order. Record the request, let the panel consume it, then deliver the
     * host file.
     */
    private fun openExternal(host: PanelSurfaceHost, panel: PrintPanel, request: MosaicLink.PrintRequest, section: Int): View {
        setField(host, "externalPrint", request)
        entry(panel, section)
        val root = mount(panel)
        // Stub a three-page PDF because PdfRenderer is unavailable in unit tests.
        val countPages: (String, (Int) -> Unit) -> Unit = { _, done -> done(3) }
        setField(panel, "countExternalPages", countPages)
        hostFile(panel, "/x/当前.note")
        return root
    }

    @Test fun externalPdfIsTheOnlySourceWithEveryPageSelected() {
        Strings.setLocale("en")
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        AppSettings(print = PrintPrefs(copies = 5, duplex = "two-sided-long-edge", noteLandscape = true,
            pdfLandscape = true)).save(ctx)
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        try {
            for ((canvas, section) in listOf(PanelHost.NOTE to 0, PanelHost.DOCUMENT to PanelRoute.DOCUMENT_PRINT_SECTION)) {
                val panel = PrintPanel(ctx, host, canvas)
                val request = MosaicLink.PrintRequest("print-$section", "/x/board-selection.pdf", "Board")
                val root = openExternal(host, panel, request, section)
                assertSame(request, panel.externalSource)
                assertNull(getField<MosaicLink.PrintRequest?>(host, "externalPrint"))
                val source = getField<List<PrintSource>>(panel, "sources").single()
                assertEquals(request.input, source.path)
                assertTrue(source.included)
                assertFalse(source.includeAnnotations)
                assertEquals(setOf(0, 1, 2), source.selected)
                assertEquals("", panel.boundDocument())
                assertTrue(root.labels().any { it.text.toString() == "Board" })
                val prefs = getField<PrintOptionsSection>(getField<Any>(panel, "ui"), "options").prefs
                assertEquals(1, prefs.copies)
                assertEquals("one-sided", prefs.duplex)
                assertFalse(if (canvas == PanelHost.DOCUMENT) prefs.pdfLandscape else prefs.noteLandscape)
                panel.hide(notifyHost = false)
            }
        } finally {
            host.invalidate()
        }
    }

    @Test fun externalSourceIgnoresHostFileAndClearsOnClose() {
        Strings.setLocale("en")
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.NOTE)
        try {
            // Fall back to the filename when the request has no title.
            val root = openExternal(host, panel, MosaicLink.PrintRequest("print-1", "/x/board-selection.pdf", ""), 0)
            assertTrue(root.labels().any { it.text.toString() == "board-selection" })
            val sources = getField<MutableList<PrintSource>>(panel, "sources")
            val source = sources.single()
            hostFile(panel, "/x/当前.note")
            assertSame(source, sources.single())
            assertEquals(setOf(0, 1, 2), source.selected)
            assertEquals("", panel.boundDocument())
            panel.hide(notifyHost = false)
            assertNull(panel.externalSource)
            assertTrue(sources.isEmpty())
            // A normal open binds the current host file. Disable the SDK bridge so page-count
            // requests cannot call back.
            host.sdkBridge.shutdown()
            entry(panel, 0)
            mount(panel)
            hostFile(panel, "/x/当前.note")
            assertNull(panel.externalSource)
            assertEquals("/x/当前.note", panel.boundDocument())
            assertTrue(getField<Boolean>(panel, "loading"))
            assertTrue(sources.isEmpty())
        } finally {
            panel.hide(notifyHost = false)
            host.invalidate()
        }
    }

    @Test fun externalRequestNobodyTakesExpires() {
        Strings.setLocale("en")
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.NOTE)
        val main = shadowOf(Looper.getMainLooper())
        try {
            // Disable the SDK bridge to simulate a missing host during grid polling and page-count requests.
            host.sdkBridge.shutdown()
            val request = MosaicLink.PrintRequest("print-1", "/x/board-selection.pdf", "Board")
            // Record the request and entry 0, then simulate a visible plugin window whose Surface never attaches.
            callInstanceMethod<Unit>(host, "holdExternalPrint",
                ClassParameter.from(MosaicLink.PrintRequest::class.java, request),
                ClassParameter.from(Int::class.javaPrimitiveType, 0))
            main.idleFor(Duration.ofSeconds(9))
            assertSame(request, getField<MosaicLink.PrintRequest?>(host, "externalPrint"))
            assertEquals(0, getField<Int?>(host, "requestedEntrySection"))
            // The timeout is ten seconds.
            main.idleFor(Duration.ofSeconds(2))
            assertNull(getField<MosaicLink.PrintRequest?>(host, "externalPrint"))
            assertNull(getField<Int?>(host, "requestedEntrySection"))
            // A subsequent normal print action uses the current host file.
            entry(panel, 0)
            mount(panel)
            hostFile(panel, "/x/当前.note")
            assertNull(panel.externalSource)
            assertEquals("/x/当前.note", panel.boundDocument())
            assertTrue(getField<List<PrintSource>>(panel, "sources").isEmpty())
        } finally {
            panel.hide(notifyHost = false)
            host.invalidate()
        }
    }
}
