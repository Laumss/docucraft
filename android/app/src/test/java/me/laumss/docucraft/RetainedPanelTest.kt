package me.laumss.docucraft

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.facebook.react.bridge.BridgeReactContext
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.host.*
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.ui.convert.*
import me.laumss.docucraft.ui.print.PrintPanel
import me.laumss.docucraft.ui.print.PrintSource
import me.laumss.docucraft.ui.widgets.HcWidgets
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.*
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

internal fun mount(panel: Panel): FrameLayout {
    val root = callInstanceMethod<FrameLayout>(panel, "buildContent")
    setField(panel, "rootView", root)
    return root
}

internal fun View.labels(): List<TextView> = when {
    visibility != View.VISIBLE -> emptyList()
    this is TextView -> listOf(this)
    this is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).labels() }
    else -> emptyList()
}

internal fun View.tap(text: String) {
    var target: View = labels().last { it.text.toString() == text || it.contentDescription == text }
    while (!target.isClickable) target = target.parent as View
    assertTrue(target.performClick())
}

internal fun View.selectExportFormat(format: String) {
    labels().filter { it.text == Strings.t("bi_output") }.mapNotNull {
        (it.parent as? android.widget.LinearLayout)?.let(HcWidgets::selectFieldRefs)
    }.single().list.tap(format)
}

internal fun drain(worker: ExecutorService) {
    worker.submit {}.get(5, TimeUnit.SECONDS)
    shadowOf(Looper.getMainLooper()).idle()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], manifest=Config.NONE, application=Application::class)
class RetainedPanelTest {
    private val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
    private val host = PanelSurfaceHost(ctx,{}) { _,_,_ -> error("Unexpected panel") }
    private val panel = ConversionPanel(ctx,host,PanelHost.DOCUMENT)
    private val source = File(ctx.filesDir, "first.pdf").apply { writeText("sample") }

    @Before fun setup() = Strings.setLocale("en")
    @After fun teardown() {
        panel.dispose()
        host.invalidate()
    }

    private fun waitSelection() {
        val queue = getField<WorkQueue>(panel, "selection")
        drain(getField(queue, "executor"))
    }

    @Test fun conversionPickerConfirmsOneDocumentButKeepsOrderedImageSelection() {
        val root = mount(panel)
        val dir = File(ctx.filesDir, "picker").apply { mkdirs() }
        val names = listOf("a.txt", "b.txt", "c.png", "d.png")
        names.forEach { File(dir, it).writeText("sample") }
        val picker = getField<me.laumss.docucraft.ui.picker.HcFilePickerDialog>(panel, "picker")
        fun tapFile(name: String) {
            val item = getField<List<Any>>(picker, "items").single { getField<String>(it, "name") == name }
            callInstanceMethod<Unit>(picker, "onCellTap", ClassParameter.from(item.javaClass, item))
        }
        for (multi in listOf(false, true)) {
            if (multi) AppSettings(general = GeneralPrefs(multiDocument = true)).save(ctx)
            callInstanceMethod<Unit>(panel, "loadSettings")
            callInstanceMethod<Unit>(panel, "pick")
            var picked = emptyList<String>()
            setField(picker, "onPicked", { paths: List<String> -> picked = paths })
            callInstanceMethod<Unit>(picker, "navigateTo", ClassParameter.from(String::class.java, dir.path))
            for (attempt in 1..200) {
                root.measure(View.MeasureSpec.makeMeasureSpec(1536, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(2048, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 1536, 2048)
                shadowOf(Looper.getMainLooper()).idle()
                if (!getField<Boolean>(picker, "listingPending") && getField<List<*>>(picker, "items").size == 4) break
                Thread.sleep(5)
            }
            assertFalse(getField<Boolean>(picker, "listingPending"))
            if (!multi) {
                tapFile("d.png")
                tapFile("c.png")
                assertTrue(picked.isEmpty())
                assertEquals(listOf("d.png", "c.png"), getField<me.laumss.docucraft.ui.picker.PickerSelection>(
                    picker, "selection").paths.map { File(it).name })
            }
            tapFile("a.txt")
            if (multi) {
                assertTrue(picked.isEmpty())
                tapFile("b.txt")
                callInstanceMethod<Unit>(picker, "confirm")
            }
            assertEquals(names.take(if (multi) 2 else 1), picked.map { File(it).name })
        }
    }

    @Test fun missingTranslationReplacementInvalidatesPriorSource() {
        val root = mount(panel)
        panel.onCurrentFilePath(0,source.path)
        waitSelection()
        assertTrue(root.labels().any { it.text == source.name })
        // Bilingual mode reopens the same document for translation; it is gone by now.
        assertTrue(source.delete())
        root.tap(Strings.t("tab_bilingual"))
        panel.setForegroundActive(false) // No native host dialog on this surface.
        waitSelection()
        panel.setForegroundActive(true)
        assertTrue(root.labels().any { it.text == Strings.t("previous_source_missing") })
        assertTrue(root.labels().any { it.text == Strings.t("no_doc_yet") })
    }

    @Test fun bilingualTabTranslatesTheSameDocumentAndBack() {
        val root = mount(panel)
        panel.onCurrentFilePath(0,source.path)
        waitSelection()
        root.tap(Strings.t("tab_bilingual"))
        waitSelection()
        assertEquals(Mode.BILINGUAL_PDF,getField<List<ConversionItem>>(panel,"items").single().mode)
        assertTrue(root.labels().any { it.text == Strings.t("bi_scope") })
        assertTrue(root.labels().any { it.text == source.name })
        // Output format (PDF / TXT) lives in the pre-export sheet.
        root.tap(Strings.t("gen_action_bilingual"))
        assertTrue(root.labels().any { it.text == Strings.t("bi_output") })
        root.selectExportFormat("TXT")
        assertEquals(Mode.BILINGUAL_TXT,getField<List<ConversionItem>>(panel,"items").single().mode)
        root.tap(Strings.t("export_back"))
        root.tap(Strings.t("tab_reflow"))
        waitSelection()
        assertEquals(Mode.REFLOW,getField<List<ConversionItem>>(panel,"items").single().mode)
        assertTrue(root.labels().any { it.text == Strings.t("tab_bilingual") })
    }

    @Test fun unsupportedCurrentFileCannotRetainPriorSelection() {
        val root = mount(panel)
        panel.onCurrentFilePath(0,source.path)
        waitSelection()
        root.tap(Strings.t("tab_reflow"))
        assertTrue(root.labels().any { it.text == Strings.t("preset_web") })
        assertTrue(root.labels().any { it.text == source.name })
        panel.selectCurrentOnOpen()
        panel.onCurrentFilePath(getField(panel,"currentFileRequestId"),"note.note")
        waitSelection()
        assertTrue(root.labels().any { it.text == Strings.t("no_doc_yet") })
    }

    @Test fun reentryInvalidatesAlreadyQueuedSelectionEvenWhenHostFails() {
        val root = mount(panel)
        panel.onCurrentFilePath(0,source.path)
        panel.selectCurrentOnOpen()
        panel.onCurrentFileError(getField(panel,"currentFileRequestId"),"unavailable")
        waitSelection()
        assertTrue(root.labels().any { it.text == Strings.t("no_doc_yet") })
    }

    @Test fun conversionPanelInterceptsOnlyWhileBusy() {
        mount(panel)
        assertFalse(panel.interceptsTopPull)
        val session = getField<me.laumss.docucraft.convert.ConversionSession>(panel, "session")
        val ticket = session.start()
        assertTrue(panel.interceptsTopPull)
        session.finish(ticket, null)
        assertFalse(panel.interceptsTopPull)
    }

    @Test fun backgroundHideDuringConversionRestoresHiddenStateWithoutRereadingPreview() {
        mount(panel)
        panel.onCurrentFilePath(0, source.path)
        waitSelection()
        val preview = getField<ConversionPreviewController>(panel, "preview")
        preview.reset()
        setField(panel, "boundDocumentPath", "")
        val queue = WorkQueue("bg-restore")
        var outlines = 0
        val renderedUnits = mutableListOf<Int>()
        val native = object : me.laumss.docucraft.convert.PreviewNative {
            override fun outline(input: String, options: String, job: String): String {
                outlines++
                return """{"kind":"pages","units":[{},{},{},{},{}]}"""
            }
            override fun page(
                input: String, options: String, job: String, unit: Int, page: Int,
                bitmap: android.graphics.Bitmap, fitted: IntArray,
            ): Int {
                renderedUnits += unit
                return 1
            }
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(preview, "documents", me.laumss.docucraft.convert.DocumentPreview(ctx, 480 to 640, native, queue))
        fun settle() = repeat(2) { drain(getField(queue, "executor")) }
        preview.refresh()
        settle()
        preview.stepNext(twoPageStep = false)
        settle()
        preview.stepNext(twoPageStep = false)
        settle()
        assertEquals(1, outlines)
        assertEquals(listOf(0, 1, 2), renderedUnits)
        val hiddenBitmap = preview.currentBitmap()
        assertNotNull(hiddenBitmap)
        assertEquals(me.laumss.docucraft.convert.PreviewPosition(2, 0), getField(preview, "position"))

        // Start conversion and hide to background via top pull.
        val session = getField<me.laumss.docucraft.convert.ConversionSession>(panel, "session")
        val ticket = session.start()
        setField(panel, "status", "Converting 40%")
        panel.hide(notifyHost = false, preserveDocumentSource = true)
        assertFalse(panel.isShowing)
        assertFalse(hiddenBitmap!!.isRecycled)

        // Reopen while still converting: must not re-outline or re-render preview; restores exact page & progress.
        panel.selectCurrentOnOpen()
        val reopened = mount(panel)
        callInstanceMethod<Unit>(panel, "onContentMounted")
        panel.onCurrentFilePath(getField(panel, "currentFileRequestId"), source.path)
        settle()
        assertEquals(1, outlines)
        assertEquals(listOf(0, 1, 2), renderedUnits)
        assertSame(hiddenBitmap, preview.currentBitmap())
        assertEquals(me.laumss.docucraft.convert.PreviewPosition(2, 0), getField(preview, "position"))
        assertEquals(1f, reopened.alpha)
        val progress = getField<ConversionProgressDialog>(panel, "progress")
        assertTrue(progress.isShowing)
        assertTrue(reopened.labels().any { it.text == "Converting 40%" })

        // Hide again while still converting, then finish conversion in background before reopening.
        panel.hide(notifyHost = false, preserveDocumentSource = true)
        val outFile = File(ctx.filesDir, "done.pdf").apply { writeText("pdf") }
        callInstanceMethod<Unit>(
            panel, "complete",
            ClassParameter.from(me.laumss.docucraft.convert.ConversionSession.Ticket::class.java, ticket),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(
                me.laumss.docucraft.convert.ConversionBatch.Outcome::class.java,
                me.laumss.docucraft.convert.ConversionBatch.Outcome(listOf(outFile), emptyList(), false),
            ),
        )
        assertFalse(session.isBusy)
        assertTrue(panel.hasPendingOutput)

        // Reopening after background completion restores hidden preview without re-reading.
        panel.selectCurrentOnOpen()
        val afterDone = mount(panel)
        callInstanceMethod<Unit>(panel, "onContentMounted")
        panel.onCurrentFilePath(getField(panel, "currentFileRequestId"), source.path)
        settle()
        assertEquals(1, outlines)
        assertEquals(listOf(0, 1, 2), renderedUnits)
        assertSame(hiddenBitmap, preview.currentBitmap())
        assertEquals(me.laumss.docucraft.convert.PreviewPosition(2, 0), getField(preview, "position"))
        assertEquals(1f, afterDone.alpha)
        assertTrue(panel.hasPendingOutput)

        // Explicit close after conversion clears preserved preview normally.
        panel.hide(notifyHost = false, preserveDocumentSource = false)
        assertTrue(hiddenBitmap.isRecycled)
        assertNull(preview.currentBitmap())
    }

    @Test fun directPrintKeepsExportVisibleUntilConvertRevealsItsFirstFrame() {
        val container = FrameLayout(ctx)
        lateinit var print: PrintPanel
        lateinit var convert: ConversionPanel
        val router = PanelSurfaceHost(ctx, {}) { workflow, canvas, owner ->
            val target = if (workflow == PanelWorkflow.PRINTING)
                PrintPanel(ctx, owner, canvas).also {
                    print = it
                    setField(it, "boundDocumentPath", source.path)
                    getField<MutableList<PrintSource>>(it, "sources")
                        .add(PrintSource(source.path, 1, 0))
                }
            else ConversionPanel(ctx, owner, canvas).also { convert = it }
            container.addView(mount(target))
            target
        }
        fun route(section: Int) {
            setField(router, "panelOpening", true)
            setField(router, "requestedEntrySection", section)
            callInstanceMethod<Unit>(router, "showRoutedPanel", ClassParameter.from(PanelHost::class.java, PanelHost.DOCUMENT),
                ClassParameter.from(String::class.java, source.path))
        }
        try {
            route(PanelRoute.DOCUMENT_PRINT_SECTION)
            val export = container.getChildAt(0)
            assertTrue(export.labels().any { it.text == Strings.t("export_help_print") })
            route(1)
            val incoming = container.getChildAt(1)
            assertEquals(0f, incoming.alpha)
            assertEquals(View.VISIBLE, export.visibility)
            val preview = getField<ConversionPreviewController>(convert, "preview")
            val bitmap = android.graphics.Bitmap.createBitmap(60, 80, android.graphics.Bitmap.Config.ARGB_8888)
            callInstanceMethod<Unit>(preview, "show",
                ClassParameter.from(me.laumss.docucraft.convert.PreviewSheet::class.java,
                    me.laumss.docucraft.convert.PreviewSheet(bitmap, 1)),
                ClassParameter.from(Boolean::class.javaPrimitiveType, true))
            assertEquals(1f, incoming.alpha)
            assertEquals(View.GONE, export.visibility)
            assertFalse(print.isForegroundActive)
            assertSame(convert, router.currentPanel)
            // A later route owns the screen, even if the pending conversion finishes afterwards.
            route(PanelRoute.DOCUMENT_PRINT_SECTION)
            val frame = incoming as ConversionFrame
            frame.awaitPreview(false)
            route(1)
            route(PanelRoute.DOCUMENT_PRINT_SECTION)
            frame.reveal()
            assertSame(print, router.currentPanel)
            assertEquals(View.VISIBLE, export.visibility)
            assertEquals(View.GONE, incoming.visibility)
            convert.dispose()
        } finally { router.invalidate() }
    }

    @Test fun retainedPrintOptionsReflectCompanionToggleInBothDirections() {
        val print = PrintPanel(ctx,host,PanelHost.DOCUMENT)
        val root = mount(print)
        root.tap(Strings.t("mode_print"))
        for (enabled in listOf(true,false)) {
            print.setForegroundActive(false)
            AppSettings(general=GeneralPrefs(enableCompanion=enabled)).save(ctx)
            print.setForegroundActive(true)
            assertFalse(root.labels().any { it.text == Strings.t("generate_pdf") })
            assertEquals(enabled,root.labels().any { it.text == Strings.t("send_pc") })
        }
    }
}
