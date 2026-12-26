package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.ui.convert.Tab
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class ConversionLoadingTest : ConversionPanelFixture() {
    @Test fun lateReaderPageStartsAt76WithoutRenderingTheCover() {
        open("pdf")
        val controller = state()
        controller.reset()
        val path = getField<String>(panel, "boundDocumentPath")
        val queue = WorkQueue("reader-page")
        val units = mutableListOf<Int>()
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String): String {
                val per = if (org.json.JSONObject(options).getBoolean("splitLandscape")) 2 else 1
                val entries = List((507 + per - 1) / per) { "{}" }.joinToString()
                return """{"kind":"pages","units":[$entries],"pagesPerUnit":$per,"sourcePages":507}"""
            }
            override fun page(input: String, options: String, job: String, unit: Int, page: Int,
                              bitmap: Bitmap, fitted: IntArray): Int {
                units += unit
                return 1
            }
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(controller, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        var attempts = 0
        controller.captureReader(path) { done ->
            attempts++
            if (attempts == 1) done(null, null) else done(75, null)
        }
        controller.refresh()
        drain(getField(queue, "executor"))
        assertTrue(units.isEmpty())
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(180, java.util.concurrent.TimeUnit.MILLISECONDS)
        drain(getField(queue, "executor"))
        assertEquals(listOf(75), units)
        root.tap(Strings.t("pdf_preset_spread"))
        repeat(2) { drain(getField(queue, "executor")) }
        assertEquals(listOf(75, 37, 38), units)
        root.tap(Strings.t("pdf_preset_clear"))
        repeat(2) { drain(getField(queue, "executor")) }
        assertEquals(75, units.last())
        assertEquals(2, attempts)
    }

    @Test fun coldOpenWaitsForDocumentAndReleasesOnHostError() {
        panel.selectCurrentOnOpen()
        assertEquals(0f, root.alpha)
        panel.onCurrentFileError(getField(panel, "currentFileRequestId"), "unavailable")
        assertEquals(1f, root.alpha)
        assertTrue(Strings.t("no_doc_yet") in texts())
    }

    @Test fun slowPreviewReleasesThePanelWithoutWaitingForPixels() {
        panel.selectCurrentOnOpen()
        assertEquals(0f, root.alpha)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(1f, root.alpha)
        assertFalse(getField<Boolean>(root, "pending"))
    }

    @Test fun switchingToBilingualWhilePreviewLoadsKeepsPanelVisible() {
        open("md")
        callInstanceMethod<Unit>(panel, "revealDocument")
        state().discardPreviousSource()
        layout()
        assertEquals(1f, root.alpha)
        val before = rect(split().topChrome)
        callInstanceMethod<Unit>(panel, "selectTab", ClassParameter.from(Tab::class.java, Tab.BILINGUAL))
        layout()
        assertEquals(1f, root.alpha)
        assertEquals(before, rect(split().topChrome))
        assertTrue("sample.md" in texts())
    }

    @Test fun unchangedHeaderRetainsBackIconWhenRefreshingControls() {
        open("md")
        callInstanceMethod<Unit>(panel, "revealDocument")
        val bar = getField<me.laumss.docucraft.ui.widgets.HcPanelBar.Handle>(panel, "bar")
        val back = getField<android.widget.TextView>(bar, "closeButton")
        val icon = back.compoundDrawablesRelative[0]
        assertNotNull(icon)
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType!!, false))
        assertSame(icon, back.compoundDrawablesRelative[0])
    }

    @Test fun tappingReflowAgainWhileReadingStillDeliversTheFirstPage() {
        open("epub")
        val preview = state()
        preview.reset()
        val queue = WorkQueue("pending-outline")
        var outlines = 0
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String): String {
                outlines++
                return """{"kind":"sections","units":[{"title":"chapter","chars":700}]}"""
            }
            override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray) = 1
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(preview, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        preview.refresh()
        repeat(2) {
            callInstanceMethod<Unit>(panel, "selectTab", ClassParameter.from(Tab::class.java, Tab.REFLOW))
        }
        repeat(2) { drain(getField(queue, "executor")) }
        assertEquals(1, outlines)
        assertNotNull(preview.currentBitmap())
        assertFalse(getField<Boolean>(preview, "outlining"))
    }

    @Test fun epubOpeningIsVisibleBeforeFullOutlineAndDoesNotLimitNavigation() {
        open("epub")
        val preview = state()
        preview.reset()
        // Deliver exactly one preview stage at a time. Draining the main looper
        // can also deliver the full outline before we inspect the opening.
        val posts = java.util.concurrent.LinkedBlockingQueue<() -> Unit>()
        val queue = WorkQueue("epub-opening", post = { posts.add(it) })
        fun deliver() = checkNotNull(posts.poll(5, java.util.concurrent.TimeUnit.SECONDS)).invoke()
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String): String {
                val early = org.json.JSONObject(options).optBoolean("previewEpubOpening")
                calls += if (early) "opening" else "full"
                return if (early) """{"partial":true,"units":[{"title":"First","chars":650}]}"""
                    else """{"units":[{"title":"First","chars":650},{"title":"Last","chars":700}]}"""
            }
            override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray): Int {
                calls += if (org.json.JSONObject(options).optBoolean("previewEpubOpening")) "first" else "final"
                return 1
            }
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(preview, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        preview.refresh()
        repeat(2) { deliver() }
        assertNotNull(preview.currentBitmap())
        assertNull(preview.currentStatusMessage())
        assertTrue(getField<Boolean>(preview, "outlining"))
        assertFalse(preview.fullscreenNavState().visible)
        repeat(2) { deliver() }
        assertEquals(listOf("opening", "first", "full", "final"), calls.toList())
        assertTrue(preview.fullscreenNavState().canNextUnit)
    }

    @Test fun epubEditsUpdateVisibleSheetWhileFullOutlineIsStillRunning() {
        open("epub")
        val preview = state()
        preview.reset()
        val queue = WorkQueue("opening-edit")
        val fullStarted = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val edited = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String): String {
                val early = org.json.JSONObject(options).optBoolean("previewEpubOpening")
                if (!early) {
                    fullStarted.countDown()
                    finish.await(10, java.util.concurrent.TimeUnit.SECONDS)
                }
                return """{"partial":$early,"units":[{"title":"First","chars":650}]}"""
            }
            override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray): Int {
                calls += if (org.json.JSONObject(options).optBoolean("previewEpubOpening")) "opening" else "final"
                if (calls.size == 2) edited.countDown()
                return 1
            }
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(preview, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        preview.refresh()
        repeat(2) { drain(getField(queue, "executor")) }
        try {
            assertTrue(fullStarted.await(3, java.util.concurrent.TimeUnit.SECONDS))
            preview.refresh()
            assertTrue(edited.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(listOf("opening", "opening"), calls.toList())
        } finally {
            finish.countDown()
        }
        repeat(2) { drain(getField(queue, "executor")) }
        assertEquals("final", calls.last())
        assertFalse(getField<Boolean>(preview, "outlining"))
    }

    @Test fun slowReplacementUnlocksAndDiscardsThePreviousDocument() {
        open("md")
        val old = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        setField(state(), "shown", PreviewSheet(old, 1))
        state().bind()
        panel.selectCurrentOnOpen()
        assertFalse(old.isRecycled)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(getField<Boolean>(root, "pending"))
        assertTrue(old.isRecycled)
        assertNull(state().currentBitmap())
    }

    @Test fun keepOldDocumentUntilTheNewSheetIsReady() {
        open("md")
        val old = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        setField(state(), "shown", PreviewSheet(old, 1))
        state().bind()
        panel.selectCurrentOnOpen()
        assertFalse(old.isRecycled)
        assertTrue("sample.md" in texts())
        val next = File(ctx.filesDir, "replacement.md").apply { writeText("replacement") }
        panel.onCurrentFilePath(getField(panel, "currentFileRequestId"), next.path)
        assertSame(old, state().currentBitmap())
        val queue = WorkQueue("replacement")
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String) =
                """{"kind":"sections","units":[{"title":"test","chars":200}]}"""
            override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray) = 1
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(state(), "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        repeat(2) { drain(getField(queue, "executor")) }
        layout()
        assertTrue(old.isRecycled)
        assertNotNull(state().currentBitmap())
        assertTrue("replacement.md" in texts())
        assertEquals(1f, root.alpha)
    }
}
