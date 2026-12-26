package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import com.facebook.react.bridge.BridgeReactContext
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.PanelRoute
import me.laumss.docucraft.host.PanelHost
import me.laumss.docucraft.host.PanelSurfaceHost
import me.laumss.docucraft.settings.PrintPrefs
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.ui.print.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrintLayoutTest {
    private val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
    private val root = FrameLayout(ctx)

    @Before fun setup() = Strings.setLocale("zh")

    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(1536, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2048, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1536, 2048)
    }

    private fun bounds(key: String) = Rect().also {
        val view = root.labels().firstOrNull { v -> v.text == Strings.t(key) } ?: error("Missing $key")
        view.getDrawingRect(it)
        root.offsetDescendantRectToMyCoords(view, it)
    }

    private fun sameRow(left: String, right: String) {
        val a = bounds(left)
        val b = bounds(right)
        assertTrue("$left $a, $right $b", a.right <= b.left && a.centerY() in b.top..b.bottom)
    }

    @Test fun notePrinterPrecedesIllustratedLayoutsAndPaperIsBesideSides() {
        val options = PrintOptionsSection(ctx, root, PrintPrefs(), false, true, {}, {}, {}, {})
        root.addView(options.view, FrameLayout.LayoutParams(-1, -1))
        val printer = PrinterSelectDialog(ctx, root)
        options.attachPrinter(printer.buildEmbedded({ true }, {}, {}))
        options.summarize(listOf(PrintSource("note.note", 3, 1)))
        layout()
        assertTrue(bounds("select_printer").bottom < bounds("header_layout").top)
        sameRow("header_layout", "paper_style")
        assertFalse(root.labels().any { it.text == Strings.t("ink_hd") })
        val labels = listOf("arr_single", "arr_4up", "arr_2up", "arr_2upr", "arr_noteblank")
        labels.zipWithNext().forEach { (left, right) -> sameRow(left, right) }
        fun selected() = labels.filter { key ->
            val label = root.labels().single { it.text == Strings.t(key) }
            (label.parent as View).isSelected
        }
        assertEquals(listOf("arr_single"), selected())
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            fun art(key: String): IntArray {
                val label = bounds(key)
                val top = bounds("header_layout").bottom
                val height = label.top - top
                assertTrue(height > 180)
                // Include the left edge where the two-up cards show their page numbers.
                val width = 184
                return IntArray(height * width).also {
                    bitmap.getPixels(it, 0, width, label.centerX() - width / 2, top, width, height)
                }
            }
            val pictures = labels.map { art(it).contentHashCode() }
            assertEquals(pictures.toString(), labels.size, pictures.toSet().size)
        } finally {
            bitmap.recycle()
        }
        sameRow("header_sides", "header_paper")
        assertTrue(bounds("header_paper").bottom < bounds("header_margin").top)
        for (field in listOf("paper", "margin")) {
            val dropdown = getField<View>(options, field)
            assertEquals(me.laumss.docucraft.host.HcScale.dp(ctx, 230), dropdown.width)
            assertEquals(bounds("header_paper").left, dropdown.left + (dropdown.parent as View).let {
                val box = Rect()
                it.getDrawingRect(box)
                root.offsetDescendantRectToMyCoords(it, box)
                box.left
            })
        }
        assertTrue(bounds("sides_one").bottom <= bounds("sides_duplex").top)
        assertTrue(bounds("sides_duplex").bottom <= bounds("sides_tumble").top)
        root.tap(Strings.t("arr_noteblank"))
        assertEquals(listOf("arr_noteblank"), selected())
        assertTrue(options.prefs.noteBlank)
        assertFalse(root.labels().any { it.text == Strings.t("header_margin") })
        root.tap(Strings.t("arr_4up"))
        assertEquals(4, options.prefs.perSheet)
        assertFalse(options.prefs.noteBlank)
        assertTrue(root.labels().any { it.text == Strings.t("header_margin") })
        options.destroy()
        printer.destroy()
    }

    @Test fun documentSourceAndPageActionsShareTheirHeadingsAndOnlyOneHelpTextIsVisible() {
        val options = PrintOptionsSection(ctx, root, PrintPrefs(), true, false, {}, {}, {}, {})
        root.addView(options.view, FrameLayout.LayoutParams(-1, -1))
        options.summarize(listOf(PrintSource("doc.pdf", 100, 21)))
        layout()
        sameRow("doc_source", "document_style")
        assertTrue(bounds("mode_editable").bottom <= bounds("mode_print").top)
        assertTrue(root.labels().any { it.text == "doc.pdf" })
        assertTrue(root.labels().any { it.text == Strings.t("export_help_editable") })
        root.tap(Strings.t("mode_print"))
        layout()
        assertFalse(root.labels().any { it.text == Strings.t("export_help_editable") })
        assertTrue(bounds("export_help_print").bottom < bounds("header_print_pages").top)
        sameRow("header_print_pages", "choose_pages")
        val copies = getField<android.widget.LinearLayout>(options, "copies")
        val slider = (copies.tag as me.laumss.docucraft.ui.widgets.StepperRefs).slider
        assertTrue(slider.width > 0)
        assertTrue(bounds("copies_label").right <= bounds("rotate_page").left)
        copies.viewWithDescription(Strings.t("increase")).performClick()
        assertEquals(2, options.prefs.copies)
        assertEquals(1, slider.progress)
        assertEquals(bounds("header_sides").left, bounds("copies_label").left)
        root.tap(Strings.t("arr_4up"))
        layout()
        assertFalse(root.labels().any { it.text == Strings.t("rotate_page") })
        assertEquals(bounds("header_sides").left, bounds("copies_label").left)
        assertFalse(root.labels().any { it.text == Strings.t("ink_hd") })
        assertTrue(root.labels().any { it.text == Strings.t("selected_n_of_m", 1, 100) })
        assertTrue(bounds("header_print_pages").bottom < bounds("header_layout").top)
        sameRow("arr_2up", "arr_2upr")
        sameRow("header_sides", "header_paper")
        options.destroy()
    }

    @Test fun documentPrintShortcutSelectsPrintOnColdAndRetainedPanels() {
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.DOCUMENT)
        fun shortcut() = callInstanceMethod<Unit>(panel, "prepareEntry",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(Int::class.javaObjectType, PanelRoute.DOCUMENT_PRINT_SECTION))
        try {
            AppSettings(print = PrintPrefs(perSheet = 4, copies = 11, duplex = "two-sided-short-edge",
                pdfLandscape = true, pdfMarginMm = 10)).save(ctx)
            shortcut()
            root.addView(mount(panel))
            val opts = getField<PrintOptionsSection>(getField<Any>(panel, "ui"), "options")
            assertEquals(PrintPrefs(pdfMarginMm = 10), opts.prefs)
            root.tap(Strings.t("rotate_page"))
            root.tap(Strings.t("arr_2upr"))
            root.tap(Strings.t("sides_duplex"))
            opts.view.viewWithDescription(Strings.t("increase")).performClick()
            layout()
            assertTrue(root.labels().any { it.text == Strings.t("export_help_print") })
            root.tap(Strings.t("mode_editable"))
            assertTrue(root.labels().any { it.text == Strings.t("export_help_editable") })
            shortcut()
            assertEquals(PrintPrefs(pdfMarginMm = 10), opts.prefs)
            assertTrue(root.labels().any { it.text == Strings.t("export_help_print") })
        } finally {
            panel.hide(notifyHost = false)
            host.invalidate()
        }
    }

    @Test fun documentPickerExplainsFlatteningAndOnlyCommitsOnConfirm() {
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.DOCUMENT)
        try {
            root.addView(mount(panel))
            val file = PrintSource("doc.pdf", 10, 2)
            val sources = getField<MutableList<PrintSource>>(panel, "sources")
            sources.add(file)
            setField(panel, "active", file)
            root.tap(Strings.t("mode_print"))
            layout()
            assertTrue(root.labels().any { it.text == Strings.t("printer") && it.isEnabled })
            assertFalse(root.labels().any { it.text == Strings.t("generate_pdf") })
            root.tap(Strings.t("choose_pages"))
            layout()
            assertFalse(root.labels().any { it.text == Strings.t("per_page_copies") })
            sameRow(Strings.t("print_dock_current", 1, 10), "sides_one")
            root.tap(Strings.t("sides_one"))
            assertTrue(bounds("include_sn_annotations").bottom <= bounds("picker_ann_hint").top)
            root.tap(Strings.t("include_sn_annotations"))
            root.tap(Strings.t("picker_select_all"))
            root.tap(Strings.t("cancel"))
            assertEquals(setOf(2), sources.single().selected)
            assertTrue(sources.single().includeAnnotations)
            root.tap(Strings.t("choose_pages"))
            assertTrue(root.labels().any { it.text == Strings.t("sides_one") })
            root.tap(Strings.t("sides_one"))
            root.tap(Strings.t("include_sn_annotations"))
            root.tap(Strings.t("picker_select_all"))
            root.tap(Strings.t("confirm"))
            assertFalse(sources.single().includeAnnotations)
            assertEquals(10, sources.single().selected.size)
            val options = getField<PrintOptionsSection>(getField<Any>(panel, "ui"), "options")
            assertEquals("two-sided-long-edge", options.prefs.duplex)
            assertTrue(root.labels().none { it.text == Strings.t("picker_ann_hint") })
            root.tap(Strings.t("mode_editable"))
            assertTrue(root.labels().any { it.text == Strings.t("export_pdf") && it.isEnabled })
            setField(panel, "busy", true)
            callInstanceMethod<Unit>(panel, "applyBusyChrome")
            assertTrue(root.labels().any { it.text == Strings.t("processing") && !it.isEnabled })
        } finally {
            panel.hide(notifyHost = false)
            host.invalidate()
        }
    }

    @Test fun noteEntryStartsFreshAndKeepsDocumentPrintSettings() {
        val saved = PrintPrefs(paper = "A5", copies = 12, perSheet = 2, reverse = true, noteBlank = true,
            duplex = "two-sided-short-edge", noteLandscape = true, pdfLandscape = true, noteMarginMm = 8)
        AppSettings(print = saved).save(ctx)
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.NOTE)
        try {
            repeat(2) {
                val picker = mount(panel)
                val options = getField<PrintOptionsSection>(getField<Any>(panel, "ui"), "options")
                assertEquals(saved.copy(copies = 1, perSheet = 1, reverse = false, noteBlank = false,
                    duplex = "one-sided", noteLandscape = false), options.prefs)
                assertTrue(picker.labels().any { it.text == Strings.t("sides_one") })
                val source = PrintSource("sample.note", 3, 0)
                getField<MutableList<PrintSource>>(panel, "sources").add(source)
                setField(panel, "active", source)
                getField<PrintSourceSection>(getField<Any>(panel, "ui"), "pages").show(source)
                picker.tap(Strings.t("confirm"))
                assertTrue((options.view.labels().single { it.text == Strings.t("arr_single") }.parent as View).isSelected)
                options.view.tap(Strings.t("rotate_page"))
                options.view.tap(Strings.t("arr_4up"))
                options.view.tap(Strings.t("sides_duplex"))
                options.view.viewWithDescription(Strings.t("increase")).performClick()
                assertEquals(2, options.prefs.copies)
                assertTrue(options.prefs.noteLandscape)
                panel.hide(notifyHost = false)
                val stored = AppSettings.load(ctx).print
                assertEquals(saved.duplex, stored.duplex)
                assertEquals(saved.copies, stored.copies)
                assertEquals(saved.perSheet, stored.perSheet)
                assertTrue(stored.reverse && stored.pdfLandscape)
            }
        } finally {
            host.invalidate()
        }
    }

    @Test fun printerReceiptStaysInSettingsWhenReturningToThumbnails() {
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.NOTE)
        try {
            root.addView(mount(panel))
            val screen = getField<Any>(panel, "ui")
            val file = PrintSource("sample.note", 32, 0)
            getField<MutableList<PrintSource>>(panel, "sources").add(file)
            setField(panel, "active", file)
            getField<PrintSourceSection>(screen, "pages").show(file)
            root.tap(Strings.t("confirm"))
            val sent = Strings.t("sent_printer", "test")
            callInstanceMethod<Unit>(panel, "status",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, sent))
            assertTrue(root.labels().any { it.text == sent })
            root.tap(Strings.t("choose_pages"))
            assertEquals(View.GONE, getField<View>(screen, "footer").visibility)
            assertFalse(root.labels().any { it.text == sent })
            root.tap(Strings.t("confirm"))
            assertTrue(root.labels().any { it.text == sent })
        } finally {
            panel.hide(notifyHost = false)
            host.invalidate()
        }
    }

    @Test fun notePagePickerSharesDuplexButCopiesStayInPrintSettings() {
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val panel = PrintPanel(ctx, host, PanelHost.NOTE)
        try {
            val picker = mount(panel)
            root.addView(picker)
            val screen = getField<Any>(panel, "ui")
            val options = getField<PrintOptionsSection>(screen, "options")
            val pages = getField<PrintSourceSection>(screen, "pages")
            val file = PrintSource("sample.note", 10, 1)
            getField<MutableList<PrintSource>>(panel, "sources").add(file)
            setField(panel, "active", file)
            pages.show(file)
            layout()
            assertFalse(root.labels().any { it.text == Strings.t("picker_ann_hint") })
            sameRow("sample", "print_document_scope")
            assertFalse(picker.labels().any { it.text == Strings.t("per_page_copies") })
            assertFalse(picker.labels().any { it.text == Strings.t("add_note_or_doc") })
            picker.tap(Strings.t("print_document_scope"))
            assertTrue(picker.labels().any { it.text == Strings.t("add_note_or_doc") })
            callInstanceMethod<Unit>(panel, "back")
            val viewport = getField<View>(pages, "viewport")
            assertTrue(viewport.height > root.height / 2)
            sameRow(Strings.t("print_dock_current", 1, 10), "sides_one")
            fun checkNoCopies(count: Int) {
                assertFalse(pages.view.labels().any { it.text == Strings.t("copies_n", count) })
                for (key in listOf("increase", "decrease")) {
                    val matches = arrayListOf<View>()
                    pages.view.findViewsWithText(matches, Strings.t(key), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    assertTrue(matches.isEmpty())
                }
            }
            checkNoCopies(1)
            picker.tap(Strings.t("sides_one"))
            assertEquals("two-sided-long-edge", options.prefs.duplex)
            picker.tap(Strings.t("confirm"))
            assertTrue(picker.labels().any { it.text == Strings.t("ready") })
            layout()
            assertTrue(picker.labels().any { it.text == Strings.t("copies_n", 1) })
            assertFalse(picker.labels().any { it.text == Strings.t("generate_pdf") })
            assertEquals(bounds("header_sides").left, bounds("copies_label").left)
            assertTrue(bounds("copies_label").right <= bounds("rotate_page").left)
            val controls = getField<android.widget.LinearLayout>(options, "copies")
            val slider = (controls.tag as me.laumss.docucraft.ui.widgets.StepperRefs).slider
            assertTrue(slider.width > 0)
            val trackWidth = slider.width
            assertEquals(0, slider.progress)
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val ev = android.view.MotionEvent.obtain(0L, 10L, action, slider.width / 2f, slider.height / 2f, 0)
                slider.dispatchTouchEvent(ev)
                ev.recycle()
            }
            assertEquals(50, options.prefs.copies)
            controls.viewWithDescription(Strings.t("increase")).performClick()
            assertEquals(51, options.prefs.copies)
            assertEquals(50, slider.progress)
            layout()
            assertEquals(trackWidth, slider.width)
            controls.viewWithDescription(Strings.t("decrease")).performClick()
            assertEquals(50, options.prefs.copies)
            assertEquals(49, slider.progress)
            options.view.tap(Strings.t("sides_tumble"))
            picker.tap(Strings.t("choose_pages"))
            assertFalse(picker.labels().any { it.text == Strings.t("ready") })
            assertTrue(picker.labels().any { it.text == Strings.t("sides_tumble") })
            checkNoCopies(50)
            picker.tap(Strings.t("confirm"))
            assertEquals(50, options.prefs.copies)
            assertTrue(options.view.labels().any { it.text == Strings.t("copies_n", 50) })
        } finally {
            panel.hide(notifyHost = false)
            host.invalidate()
        }
    }

    private fun View.viewWithDescription(description: String) = ArrayList<View>().also {
        findViewsWithText(it, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
    }.single()
}
