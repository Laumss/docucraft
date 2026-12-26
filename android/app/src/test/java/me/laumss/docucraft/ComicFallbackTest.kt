package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.ui.widgets.HcPanelBar
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
class ComicFallbackTest : ConversionPanelFixture() {
    private fun tab(key: String) {
        root.tap(Strings.t(key))
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        layout()
    }

    private fun items() = getField<List<ConversionItem>>(panel, "items")

    private fun attachFakePreview(outlineJson: (String) -> String): WorkQueue {
        val controller = state()
        controller.reset()
        setField(panel, "boundDocumentPath", "")
        val queue = WorkQueue("comic-fallback-test")
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String) = outlineJson(options)
            override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray) = 1
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(controller, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        return queue
    }

    @Test fun switchingImagelessPdfToComicClearsDocumentAndShowsSampleComic() {
        open("pdf")
        val pdfPath = items().single().source.path
        val queue = attachFakePreview { options ->
            if (JSONObject(options).optBoolean("comicMode", false)) """{"kind":"pages","units":[]}"""
            else """{"kind":"pages","units":[{}]}"""
        }
        root.tap(Strings.t("tab_comic"))
        drain(getField(queue, "executor"))
        layout()
        assertTrue(items().isEmpty())
        assertEquals(Mode.COMIC, state().sampleMode)
        assertFalse(getField<HcPanelBar.Handle>(panel, "bar").actionButton.isEnabled)
        assertTrue(Strings.t("no_doc_yet") in texts())
        assertTrue(Strings.t("pick_doc_or_image") in texts())
        assertTrue(Strings.t("comic_no_images") in texts())
        assertNotEquals(Mode.COMIC, SourceHistory(ctx).preference(pdfPath))
        // Switching to another sample tab clears the notice.
        tab("tab_reflow")
        assertFalse(Strings.t("comic_no_images") in texts())
    }

    @Test fun switchingComicPdfToComicKeepsDocumentAndRemembersMode() {
        open("pdf")
        val pdfPath = items().single().source.path
        val queue = attachFakePreview { """{"kind":"pages","units":[{"sourcePage":0},{"sourcePage":1}]}""" }
        root.tap(Strings.t("tab_comic"))
        repeat(2) { drain(getField(queue, "executor")) }
        layout()
        assertEquals(listOf(pdfPath), items().map { it.source.path })
        assertEquals(Mode.COMIC, items().single().mode)
        assertTrue(getField<HcPanelBar.Handle>(panel, "bar").actionButton.isEnabled)
        assertFalse(Strings.t("comic_no_images") in texts())
        assertEquals(Mode.COMIC, SourceHistory(ctx).preference(pdfPath))
    }
}
