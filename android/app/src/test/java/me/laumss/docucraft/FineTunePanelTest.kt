package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import android.view.View
import android.widget.LinearLayout
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.ui.convert.FullscreenPreviewOverlay
import org.robolectric.util.ReflectionHelpers.getField
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
class FineTunePanelTest : ConversionPanelFixture() {
    private fun enterDetail() {
        root.tap(Strings.t("fine_tune"))
        layout()
    }

    @Test fun customLayoutEffectsChangeOnlyAfterSaving() {
        open("md")
        root.tap("＋ " + Strings.t("preset_save_current"))
        root.tap(Strings.t("preset_save_current"))
        fun current() = me.laumss.docucraft.settings.AppSettings.load(ctx).convert
        val title = current().customStyles.single().name
        fun edit() {
            val tile = split().presetHost.labels().single { it.text == title }.parent as View
            assertTrue(tile.performLongClick())
        }
        edit()
        root.tap(Strings.t("preset_vertical"))
        root.tap(Strings.t("cancel"))
        assertFalse(current().vertical)
        edit()
        root.tap(Strings.t("preset_vertical"))
        root.tap(Strings.t("preset_save_current"))
        assertTrue(current().vertical)
        edit()
        root.tap(Strings.t("preset_spread"))
        root.tap(Strings.t("preset_save_current"))
        assertFalse(current().vertical)
        assertTrue(current().split)
        enterDetail()
        root.tap(Strings.t("spread_gap"))
        layout()
        val controls = split().controls.content.getChildAt(0) as LinearLayout
        assertTrue((0 until controls.childCount).none { controls.getChildAt(it) is android.widget.TextView })
        assertTrue("0%" in controls.labels().map { it.text.toString() })
        root.tap(Strings.t("spread_top"))
        root.tap(Strings.t("note_left"))
        assertTrue(current().spreadLeftOnTop)
    }

    @Test fun noteControlsMoveTheWritingArea() {
        open("md")
        root.tap(Strings.t("preset_note"))
        enterDetail()
        root.tap(Strings.t("note_side"))
        assertTrue(Strings.t("note_auto_hint") in texts())
        root.tap(Strings.t("note_left"))
        root.tap(Strings.t("note_size"))
        assertTrue(Strings.t("note_percent") in texts())
        assertTrue(Strings.t("note_gap") in texts())
        root.tap("33%")
        assertTrue(Strings.t("note_gap") in texts())
        root.tap("2%")
        val prefs = me.laumss.docucraft.settings.AppSettings.load(ctx).convert
        assertEquals("left", prefs.noteSide)
        assertEquals(33, prefs.notePercent)
        assertEquals(2, prefs.noteGap)
    }

    private fun checkPortraitGrid(fonts: Boolean) {
        val split = split()
        val matrix = split.controls.content.getChildAt(0) as LinearLayout
        val rows = if (fonts) 4 else 5
        assertEquals(rows + 1, matrix.childCount)
        repeat(rows) { index ->
            val row = matrix.getChildAt(index) as LinearLayout
            assertEquals(2, row.childCount)
            repeat(2) { assertTrue(row.getChildAt(it).isClickable) }
        }
        val tools = split.fullscreenButton.parent as LinearLayout
        val visible = (0 until tools.childCount).map(tools::getChildAt).filter { it.visibility == View.VISIBLE }
        assertEquals(if (fonts) 3 else 2, visible.size)
        assertSame(split.loupeButton, visible[0])
        assertSame(split.fullscreenButton, visible[1])
        if (fonts) assertEquals(Strings.t("font_adjust"), visible.last().contentDescription)
        assertEquals(rect(split.preview).right, rect(visible.last()).right)
    }

    @Test fun portraitPdfHasFiveRowsAndRightAlignedTools() {
        open("pdf")
        enterDetail()
        checkPortraitGrid(fonts = false)
    }

    @Test fun portraitReflowHasFourRowsAndSeparateFontTool() {
        open("md")
        enterDetail()
        checkPortraitGrid(fonts = true)
    }

    @Test fun detailKeepsPageBoundsWhileWaitingForCompanionAndAfterZoom() {
        open("md")
        val first = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val second = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        setField(state(), "shown", PreviewSheet(first, pages = 2))
        enterDetail()
        val split = split()
        val before = rect(split.image)
        assertTrue(before.right <= rect(split.preview).centerX())
        assertFalse(state().isShowingTwoPages())
        setField(state(), "shown", PreviewSheet(first, pages = 2, secondBitmap = second))
        state().bind()
        layout()
        assertTrue(state().isShowingTwoPages())
        assertEquals(before, rect(split.image))
        assertTrue(rect(split.secondImage).left > before.right)
        split.loupeButton.performClick()
        assertEquals(View.VISIBLE, split.loupe.visibility)
        assertTrue(state().wantsTwoPages())
        assertFalse(state().isShowingTwoPages())
        setField(state(), "shown", PreviewSheet(first, pages = 1))
        split.loupeButton.performClick()
        layout()
        assertEquals(before, rect(split.image))
        assertFalse(state().isShowingTwoPages())
        second.recycle()
    }

    @Test fun portraitFullscreenStepsOnePageWhileDetailKeepsItsPair() {
        open("md")
        enterDetail()
        val first = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        val second = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888)
        setField(state(), "shown", PreviewSheet(first, pages = 2, secondBitmap = second))
        state().bind()
        layout()
        val before = rect(split().image)
        split().fullscreenButton.performClick()
        layout()
        assertFalse(state().isShowingTwoPages())
        assertTrue(callInstanceMethod<Boolean>(panel, "closeOverlay"))
        layout()
        assertTrue(state().isShowingTwoPages())
        assertEquals(before, rect(split().image))
    }

    @Test fun enteringDetailFromLoupeStartsInPageView() {
        open("pdf")
        split().loupeButton.performClick()
        enterDetail()
        assertEquals(View.GONE, split().loupe.visibility)
        assertTrue(state().wantsTwoPages())
    }

    @Test fun widePagesStackInPortraitAndLoupePlacesDetailAboveOverview() {
        open("pdf")
        val controller = state()
        controller.reset()
        setField(panel, "boundDocumentPath", "")
        val queue = WorkQueue("wide-pages")
        val requests = mutableListOf<Int>()
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String) =
                """{"kind":"pages","landscape":true,"units":[{},{},{},{},{}]}"""
            override fun page(input: String, options: String, job: String, unit: Int, page: Int, bitmap: Bitmap, fitted: IntArray): Int {
                requests += unit
                bitmap.eraseColor(Color.rgb(unit, 0, 0))
                return 1
            }
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(controller, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        fun settle() {
            repeat(2) { drain(getField(queue, "executor")) }
            layout()
        }
        controller.refresh()
        settle()
        val split = split()
        fun checkStack() {
            assertTrue(controller.isShowingTwoPages())
            val top = rect(split.image)
            val bottom = rect(split.secondImage)
            assertTrue(top.height() > 0 && top.bottom < bottom.top)
            assertEquals(top.width(), bottom.width())
            assertEquals(top.left, bottom.left)
        }
        checkStack()
        assertEquals(listOf(0, 1), requests)
        controller.stepNext(twoPageStep = controller.isShowingTwoPages())
        settle()
        assertEquals(listOf(0, 1, 2, 3), requests)
        assertTrue("第 3–4 页" in texts())
        split.loupeButton.performClick()
        layout()
        val loupe = split.loupe
        assertEquals(View.VISIBLE, loupe.visibility)
        assertTrue(rect(loupe.detailPane).height() > 0)
        assertTrue(rect(loupe.detailPane).bottom < rect(loupe.overviewPane).top)
        assertEquals(rect(loupe.detailPane).width(), rect(loupe.overviewPane).width())
        split.loupeButton.performClick()
        layout()
        checkStack()
        assertEquals(4, requests.size)
        val firstBitmap = controller.currentBitmap()
        root.tap("${Strings.t("more_params")} ›")
        settle()
        assertFalse(controller.isShowingTwoPages())
        assertEquals(View.GONE, split.secondImage.visibility)
        assertSame(firstBitmap, controller.currentBitmap())
        assertEquals(4, requests.size)
        val singleThumb = rect(split.image)
        assertTrue(singleThumb.width() > rect(split.preview).width() * .9)

        // Magnifier in More Parameters overlays the magnified detail pane on the right over the full thumbnail.
        split.loupeButton.performClick()
        layout()
        assertEquals(View.VISIBLE, loupe.visibility)
        val overviewRect = rect(loupe.overviewPane)
        val detailRect = rect(loupe.detailPane)
        assertEquals(singleThumb.width(), overviewRect.width())
        assertEquals(singleThumb.height(), overviewRect.height())
        assertTrue(android.graphics.Rect.intersects(overviewRect, detailRect))
        assertTrue(detailRect.left >= overviewRect.centerX() - 16)
        assertTrue(detailRect.right <= overviewRect.right)
        assertTrue(detailRect.top >= overviewRect.top && detailRect.bottom <= overviewRect.bottom)
        // Overlay crop matches ~2x magnification relative to the full thumbnail width.
        val vp = loupe.currentViewport()
        assertTrue("Expected overlay crop narrower than half page, got ${vp.width}", vp.width < 0.45f)

        // Rotating to landscape in More Parameters keeps single thumbnail and right-side overlay loupe.
        setField(panel, "surfaceLandscape", true)
        split.orient(true)
        controller.rerenderCurrent()
        repeat(2) { drain(getField(queue, "executor")) }
        layout(2048, 1536)
        assertFalse(controller.isShowingTwoPages())
        assertEquals(View.GONE, split.secondImage.visibility)
        val landOverview = rect(loupe.overviewPane)
        val landDetail = rect(loupe.detailPane)
        assertTrue(android.graphics.Rect.intersects(landOverview, landDetail))
        assertTrue(landDetail.left >= landOverview.centerX() - 16)
        assertTrue(landDetail.right <= landOverview.right)

        // Exiting More Parameters in landscape uses non-overlapping side-by-side loupe.
        root.tap("‹ ${Strings.t("back")}")
        repeat(2) { drain(getField(queue, "executor")) }
        layout(2048, 1536)
        split.loupeButton.performClick()
        layout(2048, 1536)
        assertFalse(android.graphics.Rect.intersects(rect(loupe.overviewPane), rect(loupe.detailPane)))
        assertTrue(rect(loupe.overviewPane).right <= rect(loupe.detailPane).left)
    }

    @Test fun differentlyCroppedSpreadSheetsKeepEqualFramesOutsideAndSingleInMoreOptions() {
        open("pdf")
        root.tap(Strings.t("pdf_preset_spread"))
        val first = Bitmap.createBitmap(810, 474, Bitmap.Config.ARGB_8888)
        val second = Bitmap.createBitmap(610, 492, Bitmap.Config.ARGB_8888)
        setField(state(), "shown", PreviewSheet(first, 1, secondBitmap = second, secondUnit = 1, secondPages = 1))
        state().bind()
        layout(1535, 2047)
        val split = split()
        val upper = rect(split.image)
        val lower = rect(split.secondImage)
        assertTrue(upper.bottom < lower.top && lower.height() > 0)
        assertEquals(upper.width(), lower.width())
        assertEquals(upper.height(), lower.height())
        for (v in listOf(split.image, split.secondImage)) {
            val canvas = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(canvas))
            val border = getField<android.graphics.RectF>(v, "boundsRect")
            assertEquals(v.width / 2f, border.centerX(), .01f)
            assertEquals(v.height / 2f, border.centerY(), .01f)
            canvas.recycle()
        }
        assertEquals(getField<android.graphics.RectF>(split.image, "boundsRect"),
            getField<android.graphics.RectF>(split.secondImage, "boundsRect"))
        root.tap("${Strings.t("more_params")} ›")
        layout(1535, 2047)
        assertEquals(View.GONE, split.secondImage.visibility)
        assertTrue(rect(split.image).width() > rect(split.preview).width() * .9)
    }

    @Test fun scanControlsHaveIndependentSlidersAndPersistByPreset() {
        open("pdf")
        enterDetail()
        for ((key, steps) in listOf("scan_clarity" to 2, "scan_clean" to 3)) {
            root.tap(Strings.t(key))
            layout()
            val matrix = split().controls.content.getChildAt(0) as LinearLayout
            val slider = matrix.getChildAt(matrix.childCount - 1) as LinearLayout
            val plus = (0 until slider.childCount).map(slider::getChildAt)
                .single { it.contentDescription == Strings.t("increase") }
            repeat(steps) { plus.performClick() }
        }
        val saved = me.laumss.docucraft.settings.AppSettings.load(ctx)
        val opts = saved.options(Mode.PDF_RASTER)
        assertEquals(8, opts.getInt("pdfScanClarity"))
        assertEquals(8, opts.getInt("pdfScanClean"))
        assertFalse(saved.options(Mode.REFLOW).has("pdfScanClean"))
    }

    @Test fun pictureCanBeLightenedAndInkReachesSixteen() {
        fun step(key: String, action: String, count: Int) {
            root.tap(Strings.t(key))
            layout()
            val controls = split().controls.content.getChildAt(0) as LinearLayout
            val slider = controls.getChildAt(controls.childCount - 1) as LinearLayout
            val button = (0 until slider.childCount).map(slider::getChildAt)
                .single { it.contentDescription == Strings.t(action) }
            repeat(count) { button.performClick() }
            assertFalse(button.isEnabled)
        }
        open("pdf")
        enterDetail()
        step("image_contrast", "decrease", 10)
        step("pdf_contrast", "increase", 13)
        val pdf = me.laumss.docucraft.settings.AppSettings.load(ctx).options(Mode.PDF_RASTER)
        assertEquals(-.5, pdf.getDouble("pdfImageContrast"), .001)
        assertEquals(2.6, pdf.getDouble("pdfContrast"), .001)
        open("md")
        enterDetail()
        step("image_contrast", "decrease", 10)
        val text = me.laumss.docucraft.settings.AppSettings.load(ctx).options(Mode.REFLOW)
        assertEquals(-.5, text.getDouble("imageContrastBoost"), .001)
    }

    @Test fun singleWideSheetUsesFullPreviewWidth() {
        open("pdf")
        root.tap(Strings.t("pdf_preset_spread"))
        enterDetail()
        assertEquals(View.GONE, split().secondImage.visibility)
        assertTrue(rect(split().image).width() > rect(split().preview).width() * .9)
    }

    @Test fun detailPagerBackfillsLastPageAndKeepsItFocusedInPortraitFullscreen() {
        open("pdf")
        val controller = state()
        controller.reset()
        setField(panel, "boundDocumentPath", "")
        val queue = WorkQueue("detail-end")
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String) =
                """{"kind":"pages","units":[{},{},{},{},{}]}"""
            override fun page(input: String, options: String, job: String, unit: Int, page: Int,
                              bitmap: android.graphics.Bitmap, fitted: IntArray): Int {
                bitmap.eraseColor(Color.rgb(unit, 0, 0))
                return 1
            }
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(controller, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        fun settle() {
            repeat(2) { drain(getField(queue, "executor")) }
            layout()
        }
        controller.refresh()
        settle()
        controller.stepNextUnit()
        settle()
        root.tap(Strings.t("fine_tune"))
        settle()
        fun page(v: android.widget.ImageView) =
            Color.red((v.drawable as android.graphics.drawable.BitmapDrawable).bitmap.getPixel(0, 0)) + 1
        assertEquals(4, page(split().image))
        assertEquals(5, page(split().secondImage))
        assertTrue("第 4–5 页" in texts())
        val pager = split().detailPager
        val label = pager.labels().single()
        assertTrue(label.layout.width <= label.width)
        assertTrue(rect(pager).right <= rect(split().loupeButton).left)
        assertFalse(controller.fullscreenNavState().canNextPage)
        split().fullscreenButton.performClick()
        layout()
        val fs = getField<FullscreenPreviewOverlay>(panel, "fullscreen")
        assertEquals(5, page(fs.pageImage))
        assertEquals("第 5 页", controller.fullscreenNavState().label)
        callInstanceMethod<Boolean>(panel, "closeOverlay")
        layout()
        pager.getChildAt(1).performClick()
        settle()
        assertTrue("第 2–3 页" in texts())
        pager.getChildAt(0).performClick()
        settle()
        controller.stepNext(true)
        settle()
        controller.stepNext(true)
        settle()
        assertTrue("第 4–5 页" in texts())
        controller.stepPrevious(true)
        settle()
        assertTrue("第 3–4 页" in texts())
    }
}
