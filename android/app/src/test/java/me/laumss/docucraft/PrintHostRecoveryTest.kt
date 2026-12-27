package me.laumss.docucraft

import android.app.Application
import android.graphics.BitmapFactory
import android.os.Looper
import com.facebook.react.bridge.BridgeReactContext
import com.ratta.supernote.pluginlib.api.HostCommonAPI.App
import com.ratta.supernote.pluginlib.api.HostCommonAPI.Response
import java.util.concurrent.TimeUnit
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.host.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrintHostRecoveryTest {
    @get:Rule val files = TemporaryFolder()
    private val app = App()
    private val main = shadowOf(Looper.getMainLooper())
    private val sdk = SupernoteSdkBridge(object : BridgeReactContext(RuntimeEnvironment.getApplication()) {
        override fun runOnNativeModulesQueueThread(runnable: Runnable) = runnable.run()
    }).apply { setField(this, "pluginAppCache", app) }

    @After fun close() = sdk.shutdown()

    private val results = mutableListOf<String?>()
    private fun request(path: String, current: () -> Boolean = { true }) {
        sdk.enqueueElements(path, 2, highPriority = true, isCurrent = current) { elements, error, release ->
            results.add(if (elements == null) error ?: "missing" else null)
            release()
        }
    }

    @Test fun nullDecodeRequestsAFreshFileBeforeTheNextDocument() {
        app.decode = { if (it == "temp-1") null else emptyList<Any>() }
        request("one.pdf.mark")
        request("two.note")
        main.idleFor(1, TimeUnit.SECONDS)
        assertEquals(listOf("one.pdf.mark", "one.pdf.mark", "two.note"), app.requests.map { it.first })
        assertEquals(listOf("temp-1", "temp-2", "temp-3"), app.reads)
        assertEquals(listOf(null, null), results)
    }

    @Test fun repeatedNullFailsOnceAndReleasesQueueForTheNextDocument() {
        app.decode = { if (app.requests.last().first == "bad.note") null else emptyList<Any>() }
        request("bad.note")
        request("next.pdf.mark")
        main.idleFor(5, TimeUnit.SECONDS)
        assertEquals(listOf(Strings.t("elements_deser_empty"), null), results)
        assertEquals(3, app.reads.size)
    }

    @Test fun staleRequestIsDroppedBeforeRetry() {
        var current = true
        app.decode = { null }
        request("old.note") { current }
        current = false
        app.sentinel = true
        request("new.note")
        main.idleFor(1, TimeUnit.SECONDS)
        assertEquals(listOf("temp-1"), app.reads)
        assertEquals(listOf(null), results)
    }

    @Test fun emptySentinelAndMalformedListAreDistinct() {
        app.sentinel = true
        request("blank.note")
        app.sentinel = false
        app.decode = { listOf(null) }
        request("damaged.pdf.mark")
        main.idleFor(1, TimeUnit.SECONDS)
        assertEquals(listOf(null, Strings.t("elements_deser_empty")), results)
        assertEquals(listOf("temp-2"), app.reads)
    }

    @Test fun lostPreviewCallbackCannotBlockLaterPrintOrDeliverTwice() {
        app.holdNext = true
        sdk.enqueueElements("slow.pdf.mark", 0, highPriority = true, preview = true) { _, error, release ->
            results.add(error)
            release()
        }
        request("print.note")
        main.idleFor(13, TimeUnit.SECONDS)
        assertEquals(listOf(Strings.t("elements_timeout"), null), results)
        app.held!!.onResponse(Response("stale"))
        main.idleFor(1, TimeUnit.MINUTES)
        assertEquals(listOf("temp-2"), app.reads)
        assertEquals(2, results.size)
    }

    @Test fun slowPrintHasMoreTimeThanPreviewButCannotBlockForever() {
        app.holdNext = true
        request("slow.note")
        request("later.pdf.mark")
        main.idleFor(13, TimeUnit.SECONDS)
        assertTrue(results.isEmpty())
        main.idleFor(1, TimeUnit.MINUTES)
        assertEquals(listOf(Strings.t("elements_timeout"), null), results)
    }

    @Test fun malformedExportIndexCannotSilentlyDiscardInk() {
        app.index = Response(listOf(0, null))
        sdk.collectDocumentAnnotations("marked.pdf") { pages, error ->
            results.add(if (pages == null) error else null)
        }
        assertEquals(listOf(Strings.t("read_ann_failed")), results)
        assertTrue(app.requests.isEmpty())
    }

    @Test fun exportReadsOnlyDistinctIndexedPagesFromTheMatchingSidecar() {
        val pdf = files.newFile("book.PDF")
        val mark = files.newFile("book.PDF.mark")
        app.index = Response(listOf(3, 1, 1))
        app.sentinel = true
        val exported = mutableListOf<Int>()
        sdk.collectDocumentAnnotations(pdf.path) { pages, error ->
            results.add(error)
            pages?.forEach { exported.add(it.pageIndex) }
        }
        main.idle()
        assertEquals(listOf(1, 3), exported)
        assertEquals(listOf(mark.path to 1, mark.path to 3), app.requests)
        assertEquals(listOf(null), results)
        assertEquals(2, app.sizeCalls)
    }

    @Test fun exportDenialDiffersFromConfirmedEmptyIndex() {
        val denied = "not allowed to use this API"
        for (index in listOf(Response(null, denied), Response(emptyList<Int>()))) {
            app.index = index
            sdk.collectDocumentAnnotations("book.pdf") { pages, error ->
                results.add(if (pages == null) error else "empty=${pages.isEmpty()}")
            }
        }
        assertEquals(listOf(denied, "empty=true"), results)
        assertTrue(app.requests.isEmpty())
    }

    @Test fun thumbnailWithUnknownIndexUsesExistingSidecarAndRecoversFromNull() {
        val pdf = files.newFile("linked.pdf")
        val mark = files.newFile("linked.pdf.mark")
        val png = files.newFile("thumb.png")
        app.current = Response(pdf.path)
        app.size = Response(android.util.SizeF(400f, 200f))
        app.index = Response(null, "not allowed to use this API")
        app.decode = { if (it == "temp-1") null else emptyList<Any>() }
        sdk.exportPdfPageWithAnnotations(pdf.path, 0, png.path, { ok, message ->
            results.add(if (ok) null else message)
        }, targetWidth = 200, thumbnail = true)
        sdk.renderExecutor.submit {}.get(10, TimeUnit.SECONDS)
        main.idleFor(1, TimeUnit.SECONDS)
        sdk.renderExecutor.submit {}.get(10, TimeUnit.SECONDS)
        main.idle()
        assertEquals(listOf(mark.path to 0, mark.path to 0), app.requests)
        assertEquals(listOf(null), results)
        assertTrue(png.length() > 0)
    }

    @Test fun rejectedReaderCallsReachLocalFallbackWithoutForegroundRetries() {
        val pdf = files.newFile("invalid.pdf")
        val denied = "not allowed to use this API"
        for (current in listOf(Response(null, denied), Response(pdf.path))) {
            results.clear()
            app.current = current
            app.imageError = denied
            sdk.renderPdfBasePngWithTextMarks(pdf.path, 0, files.newFile().path, 400, 200, 200) {
                results.add(it)
            }
            sdk.renderExecutor.submit {}.get(10, TimeUnit.SECONDS)
            main.idle()
            assertEquals(1, results.size)
            assertNotNull(results.single())
        }
    }

    @Test fun landscapeArtworkAndTextMarksFitTheSameInkCanvas() {
        val corners = floatArrayOf(0f, 0f, 1200f, 837f)
        pdfToInkCanvas(1200, 837, 2400, 1800).mapPoints(corners)
        assertArrayEquals(floatArrayOf(0f, 63f, 2400f, 1737f), corners, 0.01f)
    }

    @Test fun unmarkedLandscapePageGetsItsSizeFromThePdf() {
        val pdf = files.newFile("landscape.pdf")
        files.newFile("landscape.pdf.mark")
        app.current = Response(pdf.path)
        app.index = Response(listOf(6))
        sdk.exportPdfPageWithAnnotations(pdf.path, 0, files.newFile().path, { _, _ -> }, targetWidth = 200)
        assertEquals(pdf.path, app.sizePath)
        assertTrue(app.requests.isEmpty())
    }

    @Test fun rejectedOptionalMetadataStillRendersCurrentPageWithoutWaiting() {
        val pdf = files.newFile("wide.pdf")
        app.current = Response(pdf.path)
        val png = files.newFile("render.png")
        app.index = Response(null, "not allowed to use this API")
        sdk.exportPdfPageWithAnnotations(pdf.path, 0, png.path, { ok, message ->
            results.add(if (ok) null else message)
        }, targetWidth = 200)
        repeat(3) {
            sdk.renderExecutor.submit {}.get(10, TimeUnit.SECONDS)
            main.idle()
        }
        assertEquals(listOf(null), results)
        assertTrue(app.requests.isEmpty())
        assertEquals(1, app.sizeCalls)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(png.path, bounds)
        assertEquals(200, bounds.outWidth)
        assertEquals(100, bounds.outHeight)
    }
}
