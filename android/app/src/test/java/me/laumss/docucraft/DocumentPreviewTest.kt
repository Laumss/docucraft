package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.settings.AppSettings
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], manifest=Config.NONE, application=Application::class)
class DocumentPreviewTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val device = 1404 to 1872

    private class FakeNative : PreviewNative {
        var outlineJson = """{"kind":"sections","units":[]}"""
        var pageResult: (String, Int, Int) -> Int = { _, _, _ -> 1 }
        var onCancel: (String) -> Unit = {}
        var sizeForUnit: (Int, IntArray) -> Unit = { _, _ -> }
        val calls = CopyOnWriteArrayList<String>()
        val options = CopyOnWriteArrayList<String>()
        val pages = CopyOnWriteArrayList<Int>()
        val cancelled = CopyOnWriteArrayList<String>()
        val releases = AtomicInteger()
        val released = CountDownLatch(1)
        override fun outline(input: String, options: String, job: String): String {
            calls += "outline"
            this.options += options
            return outlineJson
        }
        override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray): Int {
            sizeForUnit(unit, fitted)
            calls += "page"
            this.options += options
            pages += page
            return pageResult(job, unit, page)
        }
        override fun cancel(job: String) {
            cancelled += job
            onCancel(job)
        }
        override fun release() {
            releases.incrementAndGet()
            released.countDown()
        }
    }

    /** Collects posted callbacks so a test decides when, and whether, they run. */
    private class Posts {
        val list = CopyOnWriteArrayList<() -> Unit>()
        private val count = Semaphore(0)
        fun queue() = WorkQueue("test", { list.add(it); count.release() }, {})
        fun await(n: Int) = assertTrue(count.tryAcquire(n, 3, TimeUnit.SECONDS))
        fun run() = list.forEach { it() }
    }

    private fun file(ext: String) = File.createTempFile("doc", ".$ext", ctx.cacheDir).apply { writeText("x") }

    @Test fun previewLogsIncludeSourcePageAndCompanionFailureWithoutFileNames() {
        ShadowLog.clear()
        val posts = Posts()
        val fake = FakeNative().apply { pageResult = { _, unit, _ -> if (unit == 1) 1 else -4 } }
        val source = file("cbz")
        val item = ConversionItem(listOf(source.path), Mode.COMIC)
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            preview.render(item, AppSettings(), PreviewPosition(1, 0), twoPages = true, unitCount = 3) {
                val sheet = it.getOrThrow()
                assertNotNull(sheet.bitmap)
                assertNull(sheet.secondBitmap)
            }
            posts.await(1)
            posts.run()
        }
        val logs = ShadowLog.getLogsForTag("DocuCraftPreview").map { it.msg }
        if (!BuildConfig.DEBUG) {
            assertTrue(logs.isEmpty())
            return
        }
        assertTrue(logs.any { "mode=COMIC" in it && "unit=2" in it })
        assertTrue(logs.any { "unit=3" in it && "status=4" in it && "job=" in it })
        assertTrue(logs.any { "companion" in it && "fallback=single" in it })
        assertTrue(logs.none { source.name in it || source.parent!! in it })
    }

    @Test fun emptyComicPageIsLoggedEvenWhenTheCallSucceeds() {
        ShadowLog.clear()
        val posts = Posts()
        val fake = FakeNative().apply { pageResult = { _, _, _ -> 0 } }
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("cbz").path), Mode.COMIC)
            preview.render(item, AppSettings(), PreviewPosition(4, 0)) { assertNull(it.getOrThrow().bitmap) }
            posts.await(1)
            posts.run()
        }
        val logs = ShadowLog.getLogsForTag("DocuCraftPreview")
        if (BuildConfig.DEBUG) assertTrue(logs.any { "unit=5" in it.msg && "pages=0" in it.msg })
        else assertTrue(logs.isEmpty())
    }

    @Test fun defaultsFollowDecisions() {
        val s = { c: List<Int> -> PreviewOutline(false, c.map { PreviewUnit("",1,it) }) }
        val p = { n: Int -> PreviewOutline(true, List(n) { PreviewUnit("",1,0) }) }
        assertEquals(PreviewPosition(2,0), PreviewDefaults.position(s(listOf(10,30,800,900)), Mode.REFLOW, null))
        assertEquals(PreviewPosition(0,0), PreviewDefaults.position(s(listOf(10,30)), Mode.REFLOW, null))
        assertEquals(PreviewPosition(1,0,.5), PreviewDefaults.position(s(listOf(500,500)), Mode.REFLOW, 75, 100))
        assertEquals(PreviewPosition(12,0), PreviewDefaults.position(p(50), Mode.PDF_RASTER, 12))
        assertEquals(PreviewPosition(0,0), PreviewDefaults.position(p(50), Mode.PDF_RASTER, null))
        assertEquals(PreviewPosition(1,0), PreviewDefaults.position(p(5), Mode.COMIC, null))
        assertEquals(PreviewPosition(165,0), PreviewDefaults.position(p(166), Mode.COMIC, 165))
        assertEquals(PreviewPosition(0,0), PreviewDefaults.position(p(1), Mode.COMIC, null))
        // Book-spread sheets hold two source pages: host page 12 (0-based) is on sheet 6.
        val sheets = PreviewOutline(true, List(25) { PreviewUnit("",1,0) }, pagesPerUnit = 2, sourcePages = 50)
        assertEquals(PreviewPosition(6,0), PreviewDefaults.position(sheets, Mode.PDF_RASTER, 12))
        assertEquals(PreviewPosition(24,0), PreviewDefaults.position(sheets, Mode.PDF_RASTER, 49))
    }

    @Test fun staleResultIsDropped() {
        val posts = Posts()
        val fake = FakeNative()
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        var first: String? = null
        fake.pageResult = { job, _, _ ->
            if (first == null) {
                first = job
                entered.countDown()
                gate.await(3, TimeUnit.SECONDS)
            }
            2
        }
        fake.onCancel = { gate.countDown() }
        val delivered = CopyOnWriteArrayList<Int>()
        val item = ConversionItem(listOf(file("txt").path), Mode.REFLOW)
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            preview.render(item, AppSettings(), PreviewPosition(0,0)) { delivered += 1 }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            preview.render(item, AppSettings(), PreviewPosition(0,1)) { delivered += 2 }
            posts.await(2)
            posts.run()
            assertEquals(listOf(2), delivered.toList())
            assertEquals(listOf(first), fake.cancelled.toList())
        }
    }

    @Test fun callbackAfterCloseIsIgnored() {
        val posts = Posts()
        val fake = FakeNative()
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        fake.pageResult = { _, _, _ ->
            entered.countDown()
            gate.await(3, TimeUnit.SECONDS)
            1
        }
        fake.onCancel = { gate.countDown() }
        var called = false
        val preview = DocumentPreview(ctx, device, fake, posts.queue())
        preview.render(ConversionItem(listOf(file("txt").path), Mode.REFLOW), AppSettings(), PreviewPosition(0,0)) {
            called = true
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        preview.close()
        posts.await(1)
        posts.run()
        assertTrue(fake.released.await(3, TimeUnit.SECONDS))
        assertFalse(called)
        assertEquals(1, fake.releases.get())
        assertEquals(1, fake.cancelled.size)
    }

    @Test fun missingFileShowsError() {
        val posts = Posts()
        val fake = FakeNative()
        var result: Result<PreviewSheet>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(File(ctx.cacheDir, "gone.txt").path), Mode.REFLOW)
            preview.render(item, AppSettings(), PreviewPosition(0,0)) { result = it }
            posts.await(1)
            posts.run()
        }
        assertEquals(Strings.t("preview_source_missing"), result!!.exceptionOrNull()!!.message)
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun drmOutlineShowsMessage() {
        val posts = Posts()
        val fake = FakeNative().apply { outlineJson = """{"error":9}""" }
        var result: Result<PreviewOutline>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            preview.outline(ConversionItem(listOf(file("epub").path), Mode.REFLOW), AppSettings()) { result = it }
            posts.await(1)
            posts.run()
        }
        val expected = runCatching { DocConverter.checkCode(DocConverter.INK_ERR_DRM_PROTECTED) }.exceptionOrNull()!!.message
        assertEquals(expected, result!!.exceptionOrNull()!!.message)
    }

    @Test fun textlessPageHasNote() {
        val posts = Posts()
        val fake = FakeNative().apply { pageResult = { _, _, _ -> 0 } }
        var result: Result<PreviewSheet>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("pdf").path), Mode.REFLOW, ocr = false)
            preview.render(item, AppSettings(), PreviewPosition(0,0)) { result = it }
            posts.await(1)
            posts.run()
        }
        val sheet = result!!.getOrThrow()
        assertEquals(0, sheet.pages)
        assertNull(sheet.bitmap)
        assertEquals(Strings.t("preview_needs_ocr"), sheet.note)
    }

    @Test fun bilingualPdfImagePageOffersOcrEvenForTextOutput() {
        val pdf = file("pdf")
        val settings = AppSettings()
        for (mode in listOf(Mode.BILINGUAL_TXT, Mode.BILINGUAL_PDF)) {
            val item = ConversionItem(listOf(pdf.path), mode)
            me.laumss.docucraft.translate.BilingualSource.load(ctx, pdf, item.options(settings, device),
                ConversionSession.Ticket()) { _, dir, _, _, _ ->
                File(dir, "source.json").writeText("""{"blocks":[{"kind":"image","sourcePage":0},
                    {"kind":"paragraph","sourcePage":1,"text":"Body"}]}""")
            }
            val posts = Posts()
            DocumentPreview(ctx, device, FakeNative(), posts.queue()).use { preview ->
                preview.render(item, settings, PreviewPosition(0,0)) {
                    val page = it.getOrThrow()
                    assertEquals(0, page.pages)
                    assertEquals(Strings.t("preview_needs_ocr"), page.note)
                }
                posts.await(1)
                posts.run()
            }
        }
    }

    @Test fun comicPdfLocatesHostPageWhenEarlierPagesHaveMultipleImages() {
        val posts = Posts()
        val fake = FakeNative().apply {
            outlineJson = """{"kind":"pages","units":[{"sourcePage":0},{"sourcePage":0},{"sourcePage":1}]}"""
        }
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            preview.outline(ConversionItem(listOf(file("pdf").path), Mode.COMIC), AppSettings()) {
                assertEquals(PreviewPosition(2, 0), PreviewDefaults.position(it.getOrThrow(), Mode.COMIC, 1))
            }
            posts.await(1)
            posts.run()
        }
    }

    @Test fun outlineParsesUnitsAndPageKind() {
        val posts = Posts()
        val fake = FakeNative().apply {
            outlineJson = """{"kind":"pages","units":[{"title":"","level":1,"chars":0},{"title":"二","level":2,"chars":7}]}"""
        }
        var result: Result<PreviewOutline>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            preview.outline(ConversionItem(listOf(file("pdf").path), Mode.PDF_RASTER), AppSettings()) { result = it }
            posts.await(1)
            posts.run()
        }
        assertEquals(PreviewOutline(true, listOf(PreviewUnit("",1,0), PreviewUnit("二",2,7))), result!!.getOrThrow())
    }

    @Test fun optionsUsePreviewCachesAndSourceIdentity() {
        val posts = Posts()
        val fake = FakeNative()
        val pdf = file("pdf")
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            preview.render(ConversionItem(listOf(pdf.path), Mode.REFLOW, ocr = true), AppSettings(), PreviewPosition(0,0)) {}
            posts.await(1)
        }
        val options = JSONObject(fake.options.single())
        assertTrue(options.getBoolean("pdfOcr"))
        assertEquals(DocConverter.sourceIdentity(pdf), options.getString("sourceIdentity"))
        assertTrue(options.getString("ocrCacheDir").endsWith("/ocr"))
        assertTrue(options.getString("previewOcrCacheDir").endsWith("/preview/ocr"))
    }

    @Test fun lastPageRendersFinalPage() {
        val posts = Posts()
        val fake = FakeNative().apply { pageResult = { _, _, _ -> 5 } }
        var result: Result<PreviewSheet>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("txt").path), Mode.REFLOW)
            preview.render(item, AppSettings(), PreviewPosition(3, PreviewPosition.LAST_PAGE)) { result = it }
            posts.await(1)
            posts.run()
        }
        assertEquals(listOf(0, 4), fake.pages.toList())
        assertEquals(5, result!!.getOrThrow().pages)
        assertEquals(4, result!!.getOrThrow().page)
    }

    @Test fun twoPagesRendersCompanionBitmapWhenAvailable() {
        val posts = Posts()
        val fake = FakeNative().apply { pageResult = { _, _, _ -> 3 } }
        var result: Result<PreviewSheet>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("txt").path), Mode.REFLOW)
            preview.render(item, AppSettings(), PreviewPosition(0, 0), twoPages = true, unitCount = 1) { result = it }
            posts.await(1)
            posts.run()
        }
        val sheet = result!!.getOrThrow()
        assertEquals(listOf(0, 1), fake.pages.toList())
        assertNotNull(sheet.bitmap)
        assertNotNull(sheet.secondBitmap)
    }

    @Test fun detailBackfillsLastSubpageButNeverDuplicatesASinglePage() {
        for (count in listOf(1, 4)) {
            val posts = Posts()
            val fake = FakeNative().apply { pageResult = { _, _, _ -> count } }
            var result: Result<PreviewSheet>? = null
            DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
                val item = ConversionItem(listOf(file("txt").path), Mode.REFLOW)
                preview.render(item, AppSettings(), PreviewPosition(0, count - 1),
                    twoPages = true, unitCount = 1, detail = true) { result = it }
                posts.await(1)
                posts.run()
            }
            val sheet = result!!.getOrThrow()
            assertEquals(count - 1, sheet.page)
            assertEquals(count > 1, sheet.companionBefore)
            if (count == 1) assertNull(sheet.secondBitmap)
            else {
                assertNotNull(sheet.secondBitmap)
                assertEquals(2, sheet.secondPage)
                assertEquals(0, sheet.secondUnit)
            }
        }
    }

    @Test fun noteWindowDrawsOnlyVisiblePairAndUsesExactCountForLastPage() {
        val posts = Posts()
        val fake = FakeNative().apply { pageResult = { _, _, _ -> 30 } }
        val base = AppSettings()
        val note = base.copy(convert = base.convert.copy(preset = "note", noteEnabled = true))
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("md").path), Mode.REFLOW)
            preview.render(item, note, PreviewPosition(0, 12), twoPages = true) { it.getOrThrow() }
            posts.await(1); posts.run()
            assertEquals(listOf(12, 13), fake.pages.toList())
            assertTrue(fake.options.all { JSONObject(it).getBoolean("previewNoteWindow") })
            preview.render(item, note, PreviewPosition(0, PreviewPosition.LAST_PAGE)) { it.getOrThrow() }
            posts.await(1); posts.run()
            assertEquals(29, fake.pages.last())
            assertFalse(JSONObject(fake.options.last()).optBoolean("previewNoteWindow"))
        }
    }

    @Test fun twoPagesPairsAcrossUnitBoundaryInReflow() {
        val posts = Posts()
        val fake = FakeNative().apply {
            pageResult = { _, unit, _ -> if (unit == 42) 1 else 2 }
        }
        var result: Result<PreviewSheet>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("pdf").path), Mode.REFLOW)
            preview.render(item, AppSettings(), PreviewPosition(42, 0), twoPages = true, unitCount = 50) { result = it }
            posts.await(1)
            posts.run()
        }
        val sheet = result!!.getOrThrow()
        assertNotNull(sheet.bitmap)
        assertNotNull(sheet.secondBitmap)
        assertEquals(43, sheet.secondUnit)
        assertEquals(0, sheet.secondPage)
        assertEquals(2, sheet.secondPages)
    }

    @Test fun rasterSpreadUsesActualPaperBoundsForEachThumbnail() {
        val posts = Posts()
        val fake = FakeNative().apply {
            sizeForUnit = { unit, size ->
                if (unit == 0) size[0] = 504 else size[1] = 310
            }
        }
        val settings = AppSettings().let { it.copy(pdf = it.pdf.copy(split = true)) }
        var result: Result<PreviewSheet>? = null
        DocumentPreview(ctx, 480 to 640, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("pdf").path), Mode.PDF_RASTER)
            preview.render(item, settings, PreviewPosition(0, 0), twoPages = true, unitCount = 2) { result = it }
            posts.await(1); posts.run()
        }
        val sheet = result!!.getOrThrow()
        assertEquals(504 to 480, sheet.bitmap!!.let { it.width to it.height })
        assertEquals(720 to 310, sheet.secondBitmap!!.let { it.width to it.height })
    }

    @Test fun landscapePdfRasterPreservesAspectWhenPairing() {
        val posts = Posts()
        val fake = FakeNative().apply {
            outlineJson = """{"kind":"pages","landscape":true,"units":[{"title":"","level":1,"chars":0},{"title":"","level":1,"chars":0}]}"""
            pageResult = { _, _, _ -> 1 }
        }
        var outlineResult: Result<PreviewOutline>? = null
        var rasterResult: Result<PreviewSheet>? = null
        var reflowResult: Result<PreviewSheet>? = null
        DocumentPreview(ctx, 1920 to 2560, fake, posts.queue()).use { preview ->
            val pdf = file("pdf")
            val rasterItem = ConversionItem(listOf(pdf.path), Mode.PDF_RASTER)
            preview.outline(rasterItem, AppSettings()) { outlineResult = it }
            posts.await(1); posts.run()
            val outline = outlineResult!!.getOrThrow()
            assertTrue(outline.landscape)

            // PDF_RASTER with sourceLandscape=true renders exact landscape dimensions (2560x1920) for each requested page.
            preview.render(rasterItem, AppSettings(), PreviewPosition(0, 0),
                twoPages = true, unitCount = 2, sourceLandscape = outline.landscape) { rasterResult = it }
            posts.await(1); posts.run()
            val rasterSheet = rasterResult!!.getOrThrow()
            assertEquals(2560, rasterSheet.bitmap!!.width)
            assertEquals(1920, rasterSheet.bitmap!!.height)
            assertEquals(2560, rasterSheet.secondBitmap!!.width)
            assertEquals(1920, rasterSheet.secondBitmap!!.height)
            assertEquals(1, rasterSheet.secondUnit)
            val options = JSONObject(fake.options.last())
            assertFalse(options.getBoolean("pdfAutoOrientation"))
            assertEquals(2560, options.getInt("pageWidth"))

            // Mode.REFLOW on the same landscape PDF still reflows into portrait pages and pairs 2 pages in landscape.
            val reflowItem = ConversionItem(listOf(pdf.path), Mode.REFLOW)
            preview.render(reflowItem, AppSettings(), PreviewPosition(0, 0),
                twoPages = true, unitCount = 2, sourceLandscape = outline.landscape) { reflowResult = it }
            posts.await(1); posts.run()
            val reflowSheet = reflowResult!!.getOrThrow()
            assertEquals(1920, reflowSheet.bitmap!!.width)
            assertEquals(2560, reflowSheet.bitmap!!.height)
            assertNotNull(reflowSheet.secondBitmap)
        }
    }

    @Test fun outOfRangePageClampsInsteadOfFailingWithError7() {
        val posts = Posts()
        val fake = FakeNative().apply {
            pageResult = { _, _, page -> if (page >= 3) -DocConverter.INK_ERR_INVALID_OPTIONS else 3 }
        }
        var result: Result<PreviewSheet>? = null
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            val item = ConversionItem(listOf(file("txt").path), Mode.REFLOW)
            preview.render(item, AppSettings(), PreviewPosition(0, 5)) { result = it }
            posts.await(1)
            posts.run()
        }
        val sheet = result!!.getOrThrow()
        assertEquals(3, sheet.pages)
        assertEquals(2, sheet.page)
        assertNotNull(sheet.bitmap)
    }

    @Test fun fastDocumentSwitchSkipsIntermediateOutline() {
        val posts = Posts()
        val fake = FakeNative()
        val delivered = mutableListOf<Int>()
        DocumentPreview(ctx, device, fake, posts.queue()).use { preview ->
            fun request(i: Int) {
                val item = ConversionItem(listOf(file("txt").path), Mode.REFLOW)
                preview.outline(item, AppSettings()) { delivered += i }
            }
            request(0)
            posts.await(1)
            posts.run()
            posts.list.clear()
            request(1)
            Thread.sleep(50)
            request(2)
            posts.await(1)
            posts.run()
        }
        assertEquals(listOf(0, 2), delivered)
        assertEquals(listOf("outline", "outline"), fake.calls)
    }

    @Test fun indexedBookOpensFirstNamedChapterWhenHostHasNoPosition() {
        val outline = PreviewOutline(false, listOf(PreviewUnit("",1,-1), PreviewUnit("Start",1,-1)))
        assertEquals(PreviewPosition(1,0), PreviewDefaults.position(outline, Mode.BILINGUAL_PDF, null))
    }
}
