package me.laumss.docucraft

import android.app.Application
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.host.*
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.CustomLayoutStyle
import me.laumss.docucraft.settings.LayoutSnapshot
import me.laumss.docucraft.settings.layoutPresets
import me.laumss.docucraft.ui.convert.ConversionLayout
import me.laumss.docucraft.ui.convert.ConversionPanel
import me.laumss.docucraft.ui.convert.FullscreenPreviewOverlay
import me.laumss.docucraft.ui.convert.LoupeGeometry
import me.laumss.docucraft.ui.convert.PanelActions
import me.laumss.docucraft.ui.convert.PresetGlyph
import me.laumss.docucraft.ui.convert.PreviewLocator
import me.laumss.docucraft.ui.convert.PreviewLoupeView
import me.laumss.docucraft.ui.convert.Tab
import me.laumss.docucraft.ui.convert.next
import me.laumss.docucraft.ui.convert.previous
import me.laumss.docucraft.ui.widgets.DrawnStepperButton
import me.laumss.docucraft.ui.widgets.HcPanelBar
import me.laumss.docucraft.ui.widgets.HcSwitchMark
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers.*
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
class ConversionLayoutTest : ConversionPanelFixture() {
    @Test fun primaryPreviewFillsTheAvailableSpaceWithoutCrowdingTheSidebar() {
        open("pdf")
        for ((width, height) in listOf(1536 to 2048, 2048 to 1536)) {
            layout(width, height)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val wide = width > height
            val split = split()
            split.showSecondPage(wide)
            layout(width, height)
            val page = rect(split.image)
            val paperWidth = minOf(page.width(), page.height() * 3 / 4)
            assertTrue("Page $page on $width × $height", paperWidth >= width * (if (wide) .38f else .72f))
            if (!wide) assertTrue(rect(split.presetHost).width() >= width * .23f)
            assertTrue(rect(split.presetHost).left >= rect(split.preview).right)
            val save = root.labels().first { it.text.toString() == "＋ ${Strings.t("preset_save_current")}" }
            assertTrue(rect(save).bottom <= rect(split.presetHost).bottom)
            assertTrue(rect(save).bottom <= rect(split.loupeButton).top)
            assertEquals(width, rect(split.bottomBarHost).width())
            assertTrue(rect(split.preview).bottom <= rect(split.bottomBarHost).top)
            assertTrue(rect(root.labels().first { it.text == Strings.t("pdf_footer_cut") }).left >= rect(split.preview).right)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun landscapeRangeAndStackedRailToolsFitAlongsidePreviewTools() {
        val settings = AppSettings()
        setField(panel, "storedPrefs", settings)
        setField(panel, "surfaceLandscape", true)
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        val split = split()
        val locator = PreviewLocator(ctx, {}, {})
        locator.bind(PreviewOutline(true, List(200) { PreviewUnit("", 1, 0) }),
            PreviewPosition(187, 0), 1, secondUnit = 188)
        split.footer.addView(locator.view)
        layout(2048, 1536)
        val range = locator.view.labels().single()
        assertEquals(1, range.lineCount)
        assertFalse(Rect.intersects(rect(range), rect(split.loupeButton)))
        assertEquals(0, range.layout.getEllipsisCount(0))
        val fontSizeLabel = split.primaryTools.labels().first { it.text == Strings.t("font_size") }
        val qualityLabel = split.primaryTools.labels().first { it.text == Strings.t("image_quality") }
        val resolutionLabel = split.primaryTools.labels().first { it.text == Strings.t("screen_resolution") }
        assertTrue(rect(split.primaryTools).contains(rect(fontSizeLabel)))
        assertTrue(rect(split.primaryTools).contains(rect(qualityLabel)))
        assertTrue(rect(split.primaryTools).contains(rect(resolutionLabel)))
        assertEquals(LinearLayout.VERTICAL, (fontSizeLabel.parent as LinearLayout).orientation)
        assertEquals(LinearLayout.VERTICAL, (qualityLabel.parent as LinearLayout).orientation)
        assertEquals(LinearLayout.VERTICAL, (resolutionLabel.parent as LinearLayout).orientation)
    }

    @Test fun savePresetIsCenteredFromFirstLayoutAndAfterRotation() {
        open("pdf")
        root.tap("＋ ${Strings.t("preset_save_current")}")
        val dialog = getField<me.laumss.docucraft.ui.convert.SavePresetDialog>(panel, "savePresetDialog")
        for ((width, height) in listOf(1536 to 2048, 2048 to 1536, 960 to 780)) {
            layout(width, height)
            val card = rect(dialog.view.getChildAt(0))
            assertTrue(kotlin.math.abs(width / 2 - card.centerX()) <= 1)
            assertTrue(kotlin.math.abs(height / 2 - card.centerY()) <= 1)
            assertTrue(card.left > 0 && card.right < width)
            assertTrue(card.contains(rect(dialog.confirmButton)))
        }
    }

    @Test fun sevenStylePositionsStayAlignedAcrossModesAndSaving() {
        open("pdf")
        fun rows(expected: Int): List<Rect> {
            val rail = split().presetHost
            val buttons = rail.labels().mapNotNull { label ->
                generateSequence<View>(label) { it.parent as? View }
                    .takeWhile { it !== rail }.firstOrNull { it.isClickable }
            }.distinct().map { rect(it) }
            assertEquals(expected, buttons.size)
            for ((left, right) in buttons.take(6).chunked(2)) {
                assertEquals(left.top, right.top)
                assertEquals(left.bottom, right.bottom)
                assertTrue(left.right < right.left)
            }
            assertTrue(buttons[1].bottom < buttons[2].top && buttons[3].bottom < buttons[4].top)
            assertTrue(buttons[5].bottom < buttons[6].top)
            for (i in 6 until buttons.size) {
                assertEquals(buttons[0].left, buttons[i].left)
                assertEquals(buttons[1].right, buttons[i].right)
                if (i > 6) assertTrue(buttons[i - 1].bottom < buttons[i].top)
            }
            return buttons
        }
        val original = rows(7)
        assertTrue(original.last().bottom <= rect(split().loupeButton).top)
        val tools = rect(split().loupeButton)
        root.tap("＋ ${Strings.t("preset_save_current")}")
        val dialog = getField<me.laumss.docucraft.ui.convert.SavePresetDialog>(panel, "savePresetDialog")
        dialog.nameInput.setText("报刊")
        dialog.confirmButton.performClick()
        layout()
        val afterPdfSave = rows(8)
        assertEquals(original.take(6), afterPdfSave.take(6))
        val saved = root.labels().first { it.text == "报刊" }
        assertTrue(afterPdfSave[6].contains(rect(saved)))
        assertTrue("＋ ${Strings.t("preset_save_current")}" in texts())
        tab("tab_reflow")
        assertEquals(original, rows(7))
        assertEquals(tools, rect(split().fullscreenButton))
        repeat(5) { n ->
            assertTrue("＋ ${Strings.t("preset_save_current")}" in texts())
            root.tap("＋ ${Strings.t("preset_save_current")}")
            getField<me.laumss.docucraft.ui.convert.SavePresetDialog>(panel, "savePresetDialog").confirmButton.performClick()
            layout()
            val expectedCount = if (n < 4) 7 + n + 1 else 11
            assertEquals(original.take(6), rows(expectedCount).take(6))
        }
        assertFalse("＋ ${Strings.t("preset_save_current")}" in texts())
        fun wideRows(expected: Int): List<Rect> {
            layout(2048, 1536)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            layout(2048, 1536)
            return rows(expected)
        }
        val wide = wideRows(11).take(6)
        layout(1872, 1404)
        val compact = rows(11).take(6)
        root.tap(Strings.t("tab_raster"))
        layout(1872, 1404)
        assertEquals(compact, rows(8).take(6))
        assertEquals(wide, wideRows(8).take(6))
    }

    @Test fun savedReflowStylesDisplayIndividuallyAlongsideSaveButton() {
        open("md")
        val prefs = AppSettings()
        val saved = (1..3).map { CustomLayoutStyle("r$it", "Book $it", LayoutSnapshot()) }
        setField(panel, "storedPrefs", prefs.copy(convert = prefs.convert.copy(customStyles = saved)))
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        assertTrue("＋ ${Strings.t("preset_save_current")}" in texts())
        for (n in 1..3) assertTrue("Book $n" in texts())
        root.tap("Book 2")
        assertEquals("r2", AppSettings.load(ctx).convert.preset)
        root.tap("Book 1")
        assertEquals("r1", AppSettings.load(ctx).convert.preset)
        assertEquals(3, AppSettings.load(ctx).convert.customStyles.size)
    }

    @Test fun portraitMaximizesPreviewAndScrollsTallControls() {
        open("txt")
        val split = split()
        val preview = rect(split.preview)
        assertTrue(preview.bottom <= rect(split.controls.view).top)
        // Preview expands into remaining space above compact primary controls (> 45% of workspace height).
        assertTrue("preview height ratio was ${preview.height().toFloat() / split.view.height}",
            preview.height().toFloat() / split.view.height >= 0.45f)
        // Right preset strip sits to the right of the preview.
        assertTrue(preview.right <= rect(split.presetHost).left)
        // Very tall controls are capped and scrollable so the preview is never crushed.
        split.controls.content.addView(View(ctx), LinearLayout.LayoutParams(1, 6000))
        layout()
        val cappedPreview = rect(split.preview)
        assertTrue(cappedPreview.height().toFloat() / split.view.height >= 0.30f)
        split.controls.restoreScrollOffset(2000)
        layout()
        assertEquals(cappedPreview, rect(split.preview))
    }

    @Test fun landscapeGivesTwoPagesMostOfTheWidthAndKeepsDetailBarFullWidth() {
        val split = ConversionLayout(ctx).apply {
            bottomBarHost.addView(View(ctx), FrameLayout.LayoutParams(250, 100))
            setMode(detail = false, showPresets = true)
            orient(true)
        }
        split.view.measure(
            View.MeasureSpec.makeMeasureSpec(2048, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1536, View.MeasureSpec.EXACTLY)
        )
        split.view.layout(0, 0, 2048, 1536)
        val previewRect = rect(split.preview, split.view)
        val controlsRect = rect(split.controls.view, split.view)
        val bottomRect = rect(split.bottomBarHost, split.view)
        assertEquals(HcScale.dp(ctx, 6), previewRect.left)
        assertTrue(previewRect.right <= rect(split.presetHost, split.view).left)
        assertTrue(previewRect.width() >= 2048 * .78f)
        assertTrue(controlsRect.top >= previewRect.bottom)
        assertTrue(controlsRect.bottom <= bottomRect.top)
        assertEquals(2048, bottomRect.width())

        // Level 2 (detail) in landscape keeps double-page preview on left (70%) and 1-column options on right (30%),
        // while keeping bottomBarHost full-width at the bottom.
        split.setMode(detail = true, showPresets = false)
        split.view.measure(
            View.MeasureSpec.makeMeasureSpec(2048, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1536, View.MeasureSpec.EXACTLY)
        )
        split.view.layout(0, 0, 2048, 1536)
        val detailPreview = rect(split.preview, split.view)
        val detailControls = rect(split.controls.view, split.view)
        val detailBottom = rect(split.bottomBarHost, split.view)
        assertEquals(0.70f, detailPreview.width() / 2048f, 0.02f)
        assertTrue(detailPreview.right <= detailControls.left)
        assertEquals(2048, detailBottom.width())
        assertTrue(detailBottom.top >= detailPreview.bottom)
    }

    @Test fun rotationKeepsPreviewPositionAndUsesDoublePageInLandscape() {
        open("txt")
        val split = split()
        // Portrait: Level 1 single-page.
        assertFalse(state().wantsTwoPages())
        setField(state(), "position", PreviewPosition(3, 1))
        RuntimeEnvironment.setQualifiers("+land")
        callInstanceMethod<Unit>(panel, "onOrientationOrDensityChanged")
        layout(2048, 1536)
        assertSame(split, split())
        assertTrue(split.isLandscapeLayout)
        assertEquals(PreviewPosition(3, 1), getField(state(), "position"))
        // Landscape: BOTH Level 1 and Level 2 show double-page preview.
        assertTrue(state().wantsTwoPages())
        root.tap(Strings.t("fine_tune"))
        layout(2048, 1536)
        assertTrue(state().wantsTwoPages())
        assertEquals(View.VISIBLE, split.rightFooterHost.visibility)
    }

    @Test fun landscapeDetectedFromSurfaceSizeEvenWhenConfigSaysPortrait() {
        // Supernote host plugin container may report ORIENTATION_PORTRAIT in resources even when rotated.
        open("md")
        assertFalse(split().isLandscapeLayout)
        layout(2560, 1920)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        layout(2560, 1920)
        assertTrue(split().isLandscapeLayout)
        assertTrue(state().wantsTwoPages())
        val previewRect = rect(split().preview)
        val controlsRect = rect(split().controls.view)
        assertTrue(previewRect.bottom <= controlsRect.top)
        // Entering detail mode in landscape keeps double-page left + 1-col options & pinned slider right + full-width bottom bar.
        root.tap(Strings.t("fine_tune"))
        layout(2560, 1920)
        assertTrue(state().wantsTwoPages())
        assertEquals(View.VISIBLE, split().rightFooterHost.visibility)
        val detailPreview = rect(split().preview)
        val detailControls = rect(split().controls.view)
        val detailBottom = rect(split().bottomBarHost)
        assertTrue(detailPreview.right <= detailControls.left)
        assertEquals(2560, detailBottom.width())
        assertTrue(detailBottom.top >= detailPreview.bottom)
    }

    @Test fun batchHeaderKeepsActionsInLineAndRemovesOnlyTheSelectedItem() {
        open("md")
        val first = items().single()
        val longName = "very-long-document-name-".repeat(7) + ".md"
        val file = File(ctx.filesDir, longName).apply { writeText("middle") }
        val middle = ConversionItem(listOf(file.path), Mode.REFLOW)
        val last = ConversionItem(listOf(File(ctx.filesDir, "last.txt").apply { writeText("last") }.path), Mode.REFLOW)
        setField(panel, "items", listOf(first, middle, last))
        setField(panel, "previous", SourceHistory.Source(listOf("earlier.md"), Mode.REFLOW))
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        layout()
        val header = split().fileHeaderHost
        header.tap("›")
        layout()
        val views = listOf(longName, "‹", "2 / 3", "›", Strings.t("remove_doc"),
            Strings.t("use_previous_conversion_source"), Strings.t("change_file")).map { name ->
            header.labels().single { it.text == name }
        }
        val bounds = views.map { rect(it) }
        assertTrue(views.first().width > 0 && views.first().maxLines == 1)
        assertTrue(bounds.zipWithNext().all { (a,b) -> a.right <= b.left && a.top < b.bottom && a.bottom > b.top })
        assertTrue(bounds.last().right <= rect(header).right)
        header.tap(Strings.t("remove_doc"))
        layout()
        assertEquals(listOf(first, last), items())
        assertTrue(file.isFile)
        assertTrue("2 / 2" in texts())
        header.tap(Strings.t("remove_doc"))
        layout()
        assertSame(first, items().single())
        assertEquals(0, getField<Int>(panel, "index"))
        assertFalse(Strings.t("remove_doc") in texts())
    }

    @Test fun linksFollowU18() {
        val earlier = File(ctx.filesDir, "earlier.txt").apply { writeText("earlier") }
        setField(panel, "last", File(ctx.filesDir, "result.pdf"))
        open("txt")
        // Without a previous conversion source, none of the legacy/previous links appear.
        val shownNoPrev = texts()
        for (text in listOf("打开最近结果", "自动识别", Strings.t("use_previous_conversion_source"))) {
            assertFalse(text, text in shownNoPrev)
        }
        // Source actions share a single line and never crowd the preview toolbar.
        setField(panel, "previous", SourceHistory.Source(listOf(earlier.path), Mode.REFLOW))
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        layout()
        assertTrue(Strings.t("use_previous_conversion_source") in texts())
        val changeBtn = root.labels().first { it.text.toString() == Strings.t("change_file") }
        val prevLink = root.labels().first { it.text.toString() == Strings.t("use_previous_conversion_source") }
        assertEquals(rect(changeBtn).centerY(), rect(prevLink).centerY())
        assertEquals(1, prevLink.lineCount)
        assertTrue(rect(split().loupeButton).top >= rect(prevLink).bottom)
        assertTrue(rect(split().fullscreenButton).top >= rect(prevLink).bottom)
        assertFalse("打开最近结果" in texts())
        // When previous matches the already selected file, the link stays hidden.
        val currentPath = items().single().source.path
        setField(panel, "previous", SourceHistory.Source(listOf(currentPath), Mode.REFLOW))
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        assertFalse(Strings.t("use_previous_conversion_source") in texts())
    }

    @Test fun noFileUsesSampleAndDisablesGenerate() {
        panel.onCurrentFileError(getField(panel, "currentFileRequestId"), "empty")
        layout()
        val shown = texts()
        for (key in listOf("tab_reflow", "tab_raster", "tab_comic", "tab_images", "tab_bilingual")) {
            assertTrue(key, Strings.t(key) in shown)
        }
        assertNotNull(getField<SamplePreview?>(state(), "sample"))
        assertNull(getField<DocumentPreview?>(state(), "documents"))
        assertFalse(getField<HcPanelBar.Handle>(panel, "bar").actionButton.isEnabled)
    }

    private fun tab(key: String) {
        root.tap(Strings.t(key))
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        if (getField<Boolean>(root, "pending")) {
            shadowOf(android.os.Looper.getMainLooper())
                .idleFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        layout()
    }

    private fun items() = getField<List<ConversionItem>>(panel, "items")

    @Test fun switchingBackToComicKeepsTheSelectedMobiAfterPreviewFailure() {
        val source = File(ctx.filesDir, "comic.mobi").apply { writeText("placeholder") }
        setField(panel, "items", PanelActions.select(listOf(source.path), false) { true })
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        tab("tab_reflow")
        assertEquals(Mode.REFLOW, items().single().mode)
        callInstanceMethod<Unit>(state(), "fail", ClassParameter.from(Throwable::class.java, IllegalStateException()))
        tab("tab_comic")
        assertEquals(listOf(source), items().map { it.source })
        assertEquals(Mode.COMIC, items().single().mode)
        assertNull(getField<SamplePreview?>(state(), "sample"))
        assertTrue(getField<HcPanelBar.Handle>(panel, "bar").actionButton.isEnabled)
    }

    @Test fun reflowPrimaryShowsOutlinedSelectedTileAndBottomPreviewTools() {
        open("md")
        val shown = texts()
        for (key in listOf("preset_web", "preset_publish", "preset_fresh", "preset_vertical", "preset_note", "preset_spread")) {
            assertTrue(key, Strings.t(key) in shown)
        }
        assertTrue(Strings.t("font_size") in shown)
        assertTrue("44px" in shown)
        assertFalse(Strings.t("main_font") in shown)
        assertTrue(Strings.t("image_quality") in shown)
        assertTrue(Strings.t("screen_resolution") in shown)
        assertTrue(Strings.t("fine_tune") in shown)
        assertTrue(Strings.t("fine_tune_default") in shown)
        assertTrue("${Strings.t("more_params")} ›" in shown)
        assertEquals(root.width, split().bottomBarHost.width)
        assertFalse(Strings.t("margin_h") in shown)
        // The preview tools and text settings sit below Save in both orientations.
        val activeLabel = root.labels().first { it.text.toString() == Strings.t("preset_publish") }
        val save = "＋ ${Strings.t("preset_save_current")}"
        val fontSize = Strings.t("font_size")
        val quality = Strings.t("image_quality")
        val resolution = Strings.t("screen_resolution")
        for ((width, height) in listOf(1536 to 2048, 2048 to 1536)) {
            layout(width, height)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            layout(width, height)
            fun bounds(label: String) = rect(root.labels().first { it.text == label })
            val rail = rect(split().presetHost)
            assertTrue(bounds(save).bottom <= rail.bottom)
            assertTrue(rail.bottom <= rect(split().loupeButton).top)
            assertTrue(bounds(resolution).bottom <= rect(split().fullscreenButton).top)
            assertTrue(bounds(fontSize).bottom <= bounds("44px").top)
            assertTrue(bounds("44px").bottom <= bounds(quality).top)
            assertTrue(bounds(quality).bottom <= bounds("90%").top)
            assertTrue(bounds("90%").bottom <= bounds(resolution).top)
            for (field in listOf(fontSize, quality, resolution)) {
                assertTrue(bounds(field).left >= rect(split().preview).right)
                assertTrue(bounds(field).bottom <= rect(split().bottomBarHost).top)
            }
        }
        assertEquals(Color.BLACK, activeLabel.currentTextColor)
        assertTrue((activeLabel.parent as View).isSelected)
        // Tapping image quality cycles 90% -> 95% -> 100% -> 85%.
        root.tap("90%")
        assertEquals(95, AppSettings.load(ctx).convert.quality)
        root.tap(resolution)
        assertEquals(2, AppSettings.load(ctx).convert.resolution)
        root.tap("${Strings.t("more_params")} ›")
        layout(2048, 1536)
        assertTrue("‹ ${Strings.t("back")}" in texts())
    }

    @Test fun pdfSpreadPresetRegroupsTheCurrentSourcePageAndRestoresItOnExit() {
        open("pdf")
        val controller = state()
        controller.reset()
        // Navigate in the preview independently of the host reader.
        setField(panel, "boundDocumentPath", "")
        val queue = WorkQueue("pdf-spread-test")
        val outlines = mutableListOf<Int>()
        val requests = mutableListOf<Int>()
        val native = object : PreviewNative {
            override fun outline(input: String, options: String, job: String): String {
                val per = if (org.json.JSONObject(options).getBoolean("splitLandscape")) 2 else 1
                outlines += per
                val units = List(166 / per) { "{}" }.joinToString()
                return """{"kind":"pages","units":[$units],"pagesPerUnit":$per,"sourcePages":166}"""
            }
            override fun page(input: String, options: String, job: String, unit: Int, page: Int,
                              bitmap: android.graphics.Bitmap, fitted: IntArray): Int {
                requests += unit
                val split = org.json.JSONObject(options).getBoolean("splitLandscape")
                return if (split && unit >= 83) -7 else 1
            }
            override fun release() = Unit
            override fun cancel(job: String) = Unit
        }
        setField(controller, "documents", DocumentPreview(ctx, 480 to 640, native, queue))
        fun settle() = repeat(2) { drain(getField(queue, "executor")) }
        controller.refresh()
        settle()
        controller.stepNextUnit()
        settle()
        assertEquals(165, requests.last())
        root.tap(Strings.t("pdf_preset_spread"))
        settle()
        assertEquals(82, requests.last())
        assertEquals(83, getField<PreviewOutline>(controller, "outline").units.size)
        assertNull(controller.currentStatusMessage())
        root.tap(Strings.t("pdf_preset_darken"))
        settle()
        assertEquals(165, requests.last())
        root.tap(Strings.t("pdf_preset_clear"))
        settle()
        assertEquals(listOf(1, 2, 1), outlines)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun builtInTilesHaveDistinctDrawingsAndMoveTheSelection() {
        open("pdf")
        fun checkTiles(keys: List<String>, active: String) {
            layout()
            val labels = split().presetHost.labels()
            val drawings = keys.map { key ->
                val label = labels.single { it.text == Strings.t(key) }
                val tile = label.parent as LinearLayout
                assertEquals(key, key == active, tile.isSelected)
                val glyph = tile.getChildAt(0) as PresetGlyph
                assertTrue(glyph.width > 0 && glyph.height > 0)
                assertTrue(rect(tile).contains(rect(label)))
                val bitmap = android.graphics.Bitmap.createBitmap(glyph.width, glyph.height,
                    android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    glyph.draw(android.graphics.Canvas(bitmap))
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    assertTrue(key, pixels.any { it != 0 })
                    pixels
                } finally {
                    bitmap.recycle()
                }
            }
            for (i in keys.indices) for (j in 0 until i) {
                assertFalse("Same icon for ${keys[i]} and ${keys[j]}", drawings[i].contentEquals(drawings[j]))
            }
        }
        val pdf = listOf("pdf_preset_clear", "pdf_preset_darken", "pdf_preset_columns",
            "pdf_preset_invert", "pdf_preset_spread", "pdf_preset_compact")
        checkTiles(pdf, "pdf_preset_clear")
        root.tap(Strings.t("pdf_preset_invert"))
        checkTiles(pdf, "pdf_preset_invert")
        tab("tab_reflow")
        checkTiles(listOf("preset_web", "preset_publish", "preset_fresh",
            "preset_vertical", "preset_note", "preset_spread"), "preset_publish")
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun englishLandscapeFitsBesideSwitch() {
        Strings.setLocale("en")
        open("pdf")
        val caption = split().primaryTools.labels().single { it.text == "Landscape" }
        val row = caption.parent as LinearLayout
        assertEquals(LinearLayout.HORIZONTAL, row.orientation)
        assertEquals(1, caption.lineCount)
        assertEquals(0, caption.layout.getEllipsisCount(0))
        val mark = row.getChildAt(row.childCount - 1)
        assertTrue(rect(caption).right <= rect(mark).left)
        assertTrue(rect(mark).centerY() in rect(caption).top..rect(caption).bottom)
    }

    @Test fun pdfLandscapeIsAPrimaryOptionExceptForSpreads() {
        open("pdf")
        val label = Strings.t("pdf_landscape")
        assertTrue(split().primaryTools.labels().any { it.text == label })
        root.tap(label)
        val saved = AppSettings.load(ctx)
        assertTrue(saved.pdf.landscape)
        assertTrue(saved.options(Mode.PDF_RASTER).getBoolean("pdfLandscape"))
        assertEquals(2560 to 1920, saved.previewPageSize(Mode.PDF_RASTER, 1920 to 2560))
        root.tap(Strings.t("pdf_preset_spread"))
        assertFalse(label in texts())
        assertFalse(AppSettings.load(ctx).pdf.landscape)
        root.tap(Strings.t("pdf_preset_clear"))
        assertTrue(label in texts())
        assertTrue(AppSettings.load(ctx).pdf.landscape)
        root.tap(Strings.t("fine_tune"))
        assertFalse(label in texts())
        root.tap(Strings.t("fine_tune_reset"))
        assertTrue(AppSettings.load(ctx).pdf.landscape)
    }

    @Test fun pdfRasterPrimaryShowsHeaderFooterCutAndSixPresets() {
        // Switching from a reflow document (e.g. md/epub) to a PDF always resets the active tab back to Original (PDF_RASTER),
        // even if REFLOW was previously selected on an earlier PDF.
        open("pdf")
        tab("tab_reflow")
        assertEquals(Mode.REFLOW, items().single().mode)
        open("md")
        assertEquals(Mode.REFLOW, items().single().mode)
        open("pdf")
        assertEquals(Mode.PDF_RASTER, items().single().mode)
        val shown = texts()
        for (key in listOf("pdf_preset_clear", "pdf_preset_darken", "pdf_preset_columns", "pdf_preset_invert",
            "pdf_preset_spread", "pdf_preset_compact", "pdf_header_cut", "pdf_footer_cut")) {
            assertTrue(key, Strings.t(key) in shown)
        }
        // Auto-trim / OCR / Ignore text / Black-bg-white-text live in Export Options.
        assertFalse(Strings.t("pdf_trim_white") in shown)
        assertFalse(Strings.t("pdf_ocr") in shown)
        root.tap(Strings.t("pdf_preset_spread"))
        assertTrue(AppSettings.load(ctx).pdf.split)
        root.tap(Strings.t("pdf_preset_darken"))
        assertEquals(listOf(5, 6, 3, 1), AppSettings.load(ctx).pdf.let { listOf(it.weight, it.ink, it.scanClarity, it.scanClean) })
        assertFalse(AppSettings.load(ctx).pdf.split)
        // PDF Raster also offers Save custom style dialog (copies active Darken preset with custom name + description).
        assertTrue("＋ ${Strings.t("preset_save_current")}" in texts())
        root.tap("＋ ${Strings.t("preset_save_current")}")
        layout()
        val dialog = getField<me.laumss.docucraft.ui.convert.SavePresetDialog?>(panel, "savePresetDialog")
        assertNotNull(dialog)
        assertTrue(Strings.t("preset_copy_from", Strings.t("pdf_preset_darken")) in texts())
        // Same card style as the copies dialog: rounded outline card, no close ×.
        assertFalse("×" in texts())
        val presetCard = (dialog!!.view.getChildAt(0).background as android.graphics.drawable.GradientDrawable)
        assertTrue(presetCard.cornerRadius > 0f)
        dialog.nameInput.setText("老书加深")
        dialog.descInput.setText("重墨留白")
        dialog.confirmButton.performClick()
        layout()
        assertNull(getField<Any?>(panel, "savePresetDialog"))
        val savedPdf = AppSettings.load(ctx).pdf
        assertEquals(1, savedPdf.customStyles.size)
        assertEquals("老书加深", savedPdf.customStyles.single().name)
        assertEquals("重墨留白", savedPdf.customStyles.single().desc)
        assertEquals(listOf(5, 6, 3, 1), listOf(savedPdf.weight, savedPdf.ink, savedPdf.scanClarity, savedPdf.scanClean))
        assertTrue("老书加深" in texts() && "重墨留白" in texts())
        // Paper columns and two-up spread are preset-only and must not appear as toggles in More options.
        root.tap(Strings.t("fine_tune"))
        layout()
        val detailTexts = texts()
        assertFalse(Strings.t("pdf_columns") in detailTexts)
        assertFalse(Strings.t("split_landscape") in detailTexts)
    }

    @Test fun pdfRasterAndReflowCustomStylesStayIndependentWhileBilingualSharesReflow() {
        open("pdf")
        assertEquals(Mode.PDF_RASTER, items().single().mode)
        for (i in 1..5) {
            root.tap("＋ ${Strings.t("preset_save_current")}")
            layout()
            val dialog = getField<me.laumss.docucraft.ui.convert.SavePresetDialog>(panel, "savePresetDialog")
            dialog.nameInput.setText("Scan $i")
            dialog.confirmButton.performClick()
            layout()
        }
        val afterPdf = AppSettings.load(ctx)
        assertEquals(5, afterPdf.pdf.customStyles.size)
        assertTrue(afterPdf.convert.customStyles.isEmpty())
        assertFalse("＋ ${Strings.t("preset_save_current")}" in texts())

        tab("tab_reflow")
        assertEquals(Mode.REFLOW, items().single().mode)
        val reflowTexts = texts()
        for (i in 1..5) assertFalse("Scan $i" in reflowTexts)
        assertTrue("＋ ${Strings.t("preset_save_current")}" in reflowTexts)

        root.tap("＋ ${Strings.t("preset_save_current")}")
        layout()
        val reflowDialog = getField<me.laumss.docucraft.ui.convert.SavePresetDialog>(panel, "savePresetDialog")
        reflowDialog.nameInput.setText("Reflow 1")
        reflowDialog.confirmButton.performClick()
        layout()
        assertEquals(1, AppSettings.load(ctx).convert.customStyles.size)
        assertEquals(5, AppSettings.load(ctx).pdf.customStyles.size)
        assertTrue("Reflow 1" in texts())

        tab("tab_raster")
        assertEquals(Mode.PDF_RASTER, items().single().mode)
        val backToRasterTexts = texts()
        assertFalse("Reflow 1" in backToRasterTexts)
        for (i in 1..5) assertTrue("Scan $i" in backToRasterTexts)
    }

    @Test fun comicPrimary() {
        open("cbz")
        val shown = texts()
        for (key in listOf("comic_direction", "comic_handling", "comic_rtl", "comic_ltr", "comic_handling_keep", "comic_handling_merge", "comic_handling_split", "image_quality")) {
            assertTrue(key, Strings.t(key) in shown)
        }
        fun tile(key: String) = rect(split().presetHost.labels().single { it.text == Strings.t(key) }.parent as View)
        assertEquals(tile("comic_rtl").top, tile("comic_ltr").top)
        val handling = listOf("keep", "merge", "split").map { tile("comic_handling_$it") }
        assertTrue(handling.all { it.width() > tile("comic_rtl").width() })
        assertTrue(handling.zipWithNext().all { (a, b) -> a.bottom < b.top })
        root.tap(Strings.t("comic_handling_merge"))
        root.tap(Strings.t("comic_rtl"))
        assertEquals(2, AppSettings.load(ctx).comic.spread)
    }

    @Test fun bilingualPrimaryAndExportFormatSelection() {
        open("txt")
        tab("tab_bilingual")
        assertEquals(Mode.BILINGUAL_PDF, items().single().mode)
        val shown = texts()
        assertTrue(Strings.t("bi_target") in shown)
        assertTrue(Strings.t("bi_scope") in shown)
        assertEquals(1, shown.count { it == "44px" })
        assertEquals(0, shown.count { it == Strings.t("main_font") })
        assertFalse(Strings.t("bi_output") in shown)
        // Clicking Generate opens pre-export sheet with only PDF / TXT.
        root.tap(Strings.t("gen_action_bilingual"))
        layout()
        val sheetTexts = texts()
        assertFalse(sheetTexts.any { it.startsWith("PDF · ") })
        for (text in listOf(Strings.t("export_options_title"), Strings.t("bi_output"),
            "PDF")) {
            assertTrue(text, text in sheetTexts)
        }
        root.selectExportFormat("TXT")
        layout()
        assertEquals(Mode.BILINGUAL_TXT, items().single().mode)
    }

    @Test fun imagePrimary() {
        open("png")
        assertEquals(Mode.IMAGE_PDF, items().single().mode)
        val shown = texts()
        assertTrue(Strings.t("screen_resolution") in shown && Strings.t("rotate_page") in shown)
        assertTrue(rect(split().primaryTools).left >= rect(split().preview).right)
        root.tap(Strings.t("rotate_page"))
        assertTrue(AppSettings.load(ctx).convert.landscape)
        assertFalse(Strings.t("fine_tune") in shown)
        assertEquals(View.GONE, split().presetHost.visibility)
    }

    @Test fun bottomSummaryTracksLiveEditsAndResetsWithoutOpeningDetail() {
        open("md")
        val size = split().primaryTools.labels().single { it.text == "44px" }
        (size.parent as LinearLayout).getChildAt(2).performClick()
        layout()
        val bar = split().bottomBarHost
        assertTrue(bar.labels().any { it.text == Strings.t("fine_tune_modified", 1) })
        assertTrue(bar.labels().any { it.text.contains(Strings.t("font_size")) })
        bar.tap(Strings.t("fine_tune_reset"))
        layout()
        assertEquals(44, AppSettings.load(ctx).convert.fontSize)
        assertTrue("44px" in texts())
        assertTrue(Strings.t("fine_tune_default") in texts())
        assertFalse(Strings.t("fine_tune_reset") in texts())
        root.tap(Strings.t("fine_tune"))
        layout()
        val slider = root.findViewByType(SeekBar::class.java)!!
        shadowOf(slider).onSeekBarChangeListener.onProgressChanged(slider, 80, true)
        assertTrue(bar.labels().any { it.text.contains(Strings.t("margin_h")) })
    }

    private fun <T : View> View.findViewByType(type: Class<T>): T? {
        if (type.isInstance(this)) return type.cast(this)
        if (this is android.view.ViewGroup) for (i in 0 until childCount)
            getChildAt(i).findViewByType(type)?.let { return it }
        return null
    }

    @Test fun manyChangesKeepActionsAndDetailPresetVisible() {
        open("md")
        root.tap(Strings.t("preset_fresh"))
        val prefs = AppSettings.load(ctx)
        prefs.copy(convert = prefs.convert.copy(fontSize = 48, fontPath = "A.ttf", kai = "K.ttf",
            sans = "S.ttf", marginH = 22f, marginV = 14f, contrast = .8f, lineHeight = 2.5f)).save(ctx)
        callInstanceMethod<Unit>(panel, "loadSettings")
        layout()
        val bar = split().bottomBarHost
        assertTrue(bar.labels().any { it.text == Strings.t("fine_tune_modified", 8) })
        val reset = bar.labels().single { it.text == Strings.t("fine_tune_reset") }
        val summary = bar.labels().single { it.text.contains(Strings.t("main_font")) }
        assertTrue(rect(summary).right <= rect(reset).left && summary.lineCount == 1)
        bar.tap(Strings.t("fine_tune"))
        layout()
        assertTrue(bar.labels().any { it.text == Strings.t("preset_fresh") })
        bar.tap(Strings.t("fine_tune_reset"))
        assertEquals(44, AppSettings.load(ctx).convert.fontSize)
        assertEquals("", AppSettings.load(ctx).convert.fontPath)
    }

    @Test fun fontPickerCanClearCurrentFontWithoutBrowsingStorage() {
        open("md")
        val prefs = AppSettings.load(ctx)
        prefs.copy(convert = prefs.convert.copy(fontPath = "Local.ttf")).save(ctx)
        callInstanceMethod<Unit>(panel, "loadSettings")
        layout()
        split().fontButton.performClick()
        layout()
        root.tap("Local")
        val picker = getField<Any>(panel, "picker")
        val pinned = getField<FrameLayout>(picker, "topHost")
        assertTrue(pinned.labels().any { it.text == Strings.t("system_default") })
        pinned.tap(Strings.t("system_default"))
        assertEquals("", AppSettings.load(ctx).convert.fontPath)
    }

    @Test fun detailModeHidesTopBarOpensFontModalAndResetsActivePreset() {
        open("md")
        root.tap(Strings.t("preset_fresh"))
        root.tap(Strings.t("fine_tune"))
        layout()
        // Level 2 hides top bar, topChrome, and locator footer.
        assertEquals(View.GONE, getField<HcPanelBar.Handle>(panel, "bar").view.visibility)
        assertEquals(View.GONE, split().topChrome.visibility)
        assertEquals(View.GONE, split().footer.visibility)
        val detailTexts = texts()
        assertTrue(Strings.t("margin_h") in detailTexts)
        assertFalse(Strings.t("font_adjust") in detailTexts)
        assertTrue("‹ ${Strings.t("back")}" in detailTexts)
        assertTrue(Strings.t("fine_tune_reset") in detailTexts)
        // Font size and main font are NOT in the fine-tune matrix.
        assertFalse(Strings.t("font_size") in detailTexts)

        // Open FontAdjustDialog: transparent backdrop (no shadow), 3 font buttons, Kai in zh / Mono in en.
        val fonts = split().fontButton
        assertEquals(Strings.t("font_adjust"), fonts.contentDescription)
        assertTrue(fonts.performClick())
        layout()
        val modalTextsZh = texts()
        assertTrue(Strings.t("main_font") in modalTextsZh)
        assertTrue("黑体" in modalTextsZh)
        assertTrue("楷体" in modalTextsZh)
        val modalView = getField<Any>(panel, "fontModal").let { getField<FrameLayout>(it, "view") }
        assertEquals(Color.TRANSPARENT, (modalView.background as ColorDrawable).color)
        // Verify English localization uses "Mono" for font_kai_mono.
        Strings.setLocale("en")
        assertEquals("Mono", Strings.t("font_kai_mono"))
        Strings.setLocale("zh")
        // Close font modal and verify per-preset reset.
        callInstanceMethod<Unit>(panel, "closeFontModal")
        val tuned = AppSettings.load(ctx).let { it.copy(convert = it.convert.copy(lineHeight = 2.5f)) }
        tuned.save(ctx)
        callInstanceMethod<Unit>(panel, "loadSettings")
        layout()
        assertTrue(Strings.t("fine_tune_modified", 1) in texts())
        root.tap(Strings.t("fine_tune_reset"))
        val reset = AppSettings.load(ctx).convert
        assertEquals(layoutPresets.getValue("fresh").line, reset.lineHeight)
        assertEquals("fresh", reset.preset)
        assertTrue(Strings.t("fine_tune_default") in texts())
    }

    @Test fun exportSheetShowsReflowAndPdfRasterExportOptions() {
        open("md")
        root.tap(Strings.t("generate_pdf"))
        layout()
        val reflowExport = texts()
        for (key in listOf("bookmarks", "footer_progress", "page_background", "white_text", "zh_convert", "ruling")) {
            assertTrue(key, Strings.t(key) in reflowExport)
        }
        // Same card style as the copies dialog: transparent backdrop, no dimming.
        val sheetView = getField<Any>(panel, "exportSheet").let { getField<FrameLayout>(it, "view") }
        assertEquals(Color.TRANSPARENT, (sheetView.background as ColorDrawable).color)
        root.tap(Strings.t("export_back"))
        layout()

        open("pdf")
        if (items().single().mode != Mode.PDF_RASTER) tab("tab_raster")
        root.tap(Strings.t("generate_pdf"))
        layout()
        val pdfExport = texts()
        for (key in listOf("pdf_ocr", "pdf_ignore_text", "white_text", "bookmarks")) {
            assertTrue(key, Strings.t(key) in pdfExport)
        }
    }

    @Test fun verboseLegacyClutterRemainsAbsent() {
        val removed = listOf(
            "保留原图灰阶", "第一页（封面）单独成张",
            "横向的双页扫描图从中间切成两张竖页，竖屏阅读时每页满屏显示",
            "每页按这个质量重新编码",
            "提取 PDF 的文字与内嵌图片，按当前阅读设置重新排版并输出 PDF。",
            "样张预览"
        )
        for (tab in Tab.entries) {
            root.tap(Strings.t(tab.label))
            layout()
            for (text in removed) assertFalse("$tab: $text", text in texts())
        }
    }

    @Test fun foregroundLossEndsSliderDrag() {
        open("md")
        root.tap(Strings.t("fine_tune"))
        layout()
        val views = generateSequence(listOf<View>(root)) { level ->
            level.flatMap { v -> if (v is android.view.ViewGroup) (0 until v.childCount).map(v::getChildAt) else emptyList() }
                .ifEmpty { null }
        }.flatten().toList()
        // Shared slider preserves original Supernote circular stepper buttons.
        assertTrue(views.count { it is DrawnStepperButton } >= 2)
        val bar = views.filterIsInstance<SeekBar>().first()
        shadowOf(bar).onSeekBarChangeListener.onStartTrackingTouch(bar)
        assertTrue(getField<Boolean>(state(), "dragging"))
        panel.setForegroundActive(false)
        assertFalse(getField<Boolean>(state(), "dragging"))
    }

    @Test fun switchesUseOriginalSupernoteStyle() {
        open("png")
        val imageViews = generateSequence(listOf<View>(root)) { level ->
            level.flatMap { v -> if (v is android.view.ViewGroup) (0 until v.childCount).map(v::getChildAt) else emptyList() }
                .ifEmpty { null }
        }.flatten().toList()
        assertTrue(imageViews.any { it is HcSwitchMark })
        assertTrue("OFF" in texts() || "ON" in texts())

        open("pdf")
        if (items().single().mode != Mode.PDF_RASTER) tab("tab_raster")
        val primaryViews = generateSequence(listOf<View>(split().primaryTools)) { level ->
            level.flatMap { v -> if (v is android.view.ViewGroup) (0 until v.childCount).map(v::getChildAt) else emptyList() }
                .ifEmpty { null }
        }.flatten().toList()
        assertTrue(primaryViews.any { it is HcSwitchMark })
        assertFalse("OFF" in texts() || "ON" in texts())

        open("md")
        root.tap(Strings.t("generate_pdf"))
        layout()
        val exportViews = generateSequence(listOf<View>(root)) { level ->
            level.flatMap { v -> if (v is android.view.ViewGroup) (0 until v.childCount).map(v::getChildAt) else emptyList() }
                .ifEmpty { null }
        }.flatten().toList()
        assertTrue(exportViews.count { it is HcSwitchMark } >= 3)
        assertTrue("ON" in texts() && "OFF" in texts())
    }

    @Test fun loupeMagnifierCyclesHidesPresetsAndClampsViewport() {
        // Pure geometry clamping check (3x crop inside 1440x1920).
        val edge = LoupeGeometry.compute(1440, 1920, 600, 900, 3f, 0f, 0f)
        assertEquals(0f, edge.left, 1e-4f)
        assertEquals(0f, edge.top, 1e-4f)
        assertEquals(1f / 3f, edge.width, 1e-3f)
        val rect = edge.toBitmapRect(1440, 1920)
        assertEquals(0, rect.left)
        assertEquals(480, rect.width())

        open("md")
        val split = split()
        assertEquals(View.VISIBLE, split.presetHost.visibility)
        assertEquals(View.GONE, split.loupe.visibility)

        // Tapping zoom enters the 2× split loupe and replaces the plus icon with a minus.
        assertFalse(split.loupeIcon.zoomOut)
        val loupeBefore = rect(split.loupeButton)
        val fsBefore = rect(split.fullscreenButton)
        split.loupeButton.performClick()
        layout()
        assertEquals(View.VISIBLE, split.loupe.visibility)
        assertTrue(split.loupeIcon.zoomOut)
        assertEquals(loupeBefore.top, rect(split.loupeButton).top)
        assertEquals(fsBefore.top, rect(split.fullscreenButton).top)
        assertFalse(Strings.t("preview_loupe_n", 2) in texts())
        assertFalse(Strings.t("preview_loupe_n", 3) in texts())

        // Tap zoom-out icon -> back to normal with plus icon in the same position.
        split.loupeButton.performClick()
        layout()
        assertEquals(View.GONE, split.loupe.visibility)
        assertEquals(View.VISIBLE, split.presetHost.visibility)
        assertFalse(split.loupeIcon.zoomOut)
        assertEquals(loupeBefore.top, rect(split.loupeButton).top)

        // Tap-to-jump updates viewport center cleanly.
        val bmp = android.graphics.Bitmap.createBitmap(1440, 1920, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val loupe = PreviewLoupeView(ctx) {}
            loupe.setBitmap(bmp)
            loupe.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
            loupe.layout(0, 0, 1200, 900)
            loupe.setCenter(0.95f, 0.95f)
            val (cx, cy) = loupe.viewportCenter()
            assertTrue(cx < 0.95f && cy < 0.95f)
        } finally {
            bmp.recycle()
        }
    }

    @Test fun fullscreenPreviewOpensBindsBitmapShowsRattaPagerAndClosesWithBack() {
        open("md")
        val bmp1 = android.graphics.Bitmap.createBitmap(600, 800, android.graphics.Bitmap.Config.ARGB_8888)
        val bmp2 = android.graphics.Bitmap.createBitmap(600, 800, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            val outline = PreviewOutline(false, listOf(PreviewUnit("一", 1, 600), PreviewUnit("二", 1, 600)))
            // Guard LAST_PAGE against Int.MAX_VALUE + 1 overflow (which caused error 7).
            assertEquals(PreviewPosition(1, 0), outline.next(PreviewPosition(0, PreviewPosition.LAST_PAGE), 4))
            assertEquals(PreviewPosition(0, 2), outline.previous(PreviewPosition(0, PreviewPosition.LAST_PAGE), 4))

            getField<DocumentPreview?>(state(), "documents")?.close()
            setField(state(), "documents", null)
            setField(state(), "key", "test-fullscreen")
            setField(state(), "outlining", false)
            setField(state(), "outline", outline)
            setField(state(), "position", PreviewPosition(0, 0))
            setField(state(), "shown", PreviewSheet(bmp1, pages = 2, page = 0, secondBitmap = bmp2,
                secondUnit = 0, secondPage = 1, secondPages = 2))
            // Outer preview supports direct left/right swipe paging without flanking side arrow buttons.
            var outerNext = 0
            var outerPrev = 0
            val outerLayout = ConversionLayout(ctx, onPrevPage = { outerPrev++ }, onNextPage = { outerNext++ }).apply {
                orient(false)
                setPageNav(visible = true, canPrev = true, canNext = true)
            }
            outerLayout.view.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
            outerLayout.view.layout(0, 0, 1200, 900)
            val oDown = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 700f, 300f, 0)
            val oMove = android.view.MotionEvent.obtain(0, 20, android.view.MotionEvent.ACTION_MOVE, 500f, 305f, 0)
            val oUp = android.view.MotionEvent.obtain(0, 40, android.view.MotionEvent.ACTION_UP, 300f, 308f, 0)
            outerLayout.stageBox.dispatchTouchEvent(oDown)
            outerLayout.stageBox.dispatchTouchEvent(oMove)
            outerLayout.stageBox.dispatchTouchEvent(oUp)
            oDown.recycle(); oMove.recycle(); oUp.recycle()
            assertEquals(1, outerNext)
            assertEquals(0, outerPrev)

            // Stepping next in 2-page mode past a 2-subpage unit (0,0)+(0,1) jumps directly to unit (1,0), not (0,1).
            state().stepNext(twoPageStep = true)
            assertEquals(PreviewPosition(1, 0), getField<PreviewPosition>(state(), "position"))
            state().stepPrevious(twoPageStep = true)
            assertEquals(PreviewPosition(0, 0), getField<PreviewPosition>(state(), "position"))

            assertNull(getField<Any?>(panel, "fullscreen"))
            split().fullscreenButton.performClick()
            layout()
            val fs = getField<FullscreenPreviewOverlay?>(panel, "fullscreen")
            assertNotNull(fs)
            assertNotNull(fs!!.pageImage.drawable)
            // Portrait fullscreen shows 1 page; landscape fullscreen shows 2 pages side-by-side.
            assertEquals(View.GONE, fs.secondPageImage.visibility)
            // Tapping the page does not zoom or hide the bottom pager bar.
            assertFalse(fs.pageImage.hasOnClickListeners())
            layout(2560, 1920)
            shadowOf(android.os.Looper.getMainLooper()).idle()
            layout(2560, 1920)
            assertEquals(View.VISIBLE, fs.secondPageImage.visibility)
            assertNotNull(fs.secondPageImage.drawable)

            // Horizontal finger swipe left triggers next page, swipe right triggers previous page.
            var nextCount = 0
            var prevCount = 0
            val swipeFs = FullscreenPreviewOverlay(ctx, onPrevPage = { prevCount++ }, onNextPage = { nextCount++ },
                onPrevUnit = {}, onNextUnit = {}, onClose = {})
            swipeFs.bind(
                bmp1, null, null,
                me.laumss.docucraft.ui.convert.FullscreenNavState(
                    visible = true, label = "2/4", canPrevPage = true, canNextPage = true,
                ),
                showTwoPages = false,
            )
            swipeFs.view.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY))
            swipeFs.view.layout(0, 0, 1000, 1400)
            assertTrue(1400 - rect(swipeFs.prevSideButton, swipeFs.view).bottom >= me.laumss.docucraft.host.HcScale.dp(ctx, 42))
            assertTrue(rect(swipeFs.prevSideButton, swipeFs.view).right <= rect(swipeFs.pageImage, swipeFs.view).left)
            assertTrue(rect(swipeFs.pageImage, swipeFs.view).right <= rect(swipeFs.nextSideButton, swipeFs.view).left)
            val downLeft = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 700f, 500f, 0)
            val moveLeft = android.view.MotionEvent.obtain(0, 25, android.view.MotionEvent.ACTION_MOVE, 500f, 505f, 0)
            val upLeft = android.view.MotionEvent.obtain(0, 50, android.view.MotionEvent.ACTION_UP, 300f, 510f, 0)
            swipeFs.view.dispatchTouchEvent(downLeft)
            swipeFs.view.dispatchTouchEvent(moveLeft)
            swipeFs.view.dispatchTouchEvent(upLeft)
            downLeft.recycle(); moveLeft.recycle(); upLeft.recycle()
            assertEquals(1, nextCount)
            assertEquals(0, prevCount)
            val downRight = android.view.MotionEvent.obtain(100, 100, android.view.MotionEvent.ACTION_DOWN, 300f, 500f, 0)
            val moveRight = android.view.MotionEvent.obtain(100, 125, android.view.MotionEvent.ACTION_MOVE, 500f, 495f, 0)
            val upRight = android.view.MotionEvent.obtain(100, 150, android.view.MotionEvent.ACTION_UP, 700f, 490f, 0)
            swipeFs.view.dispatchTouchEvent(downRight)
            swipeFs.view.dispatchTouchEvent(moveRight)
            swipeFs.view.dispatchTouchEvent(upRight)
            downRight.recycle(); moveRight.recycle(); upRight.recycle()
            assertEquals(1, nextCount)
            assertEquals(1, prevCount)

            Strings.setLocale("en")
            assertEquals("Dark mode", Strings.t("white_text"))
            Strings.setLocale("zh")
            assertTrue(callInstanceMethod<Boolean>(panel, "closeOverlay"))
            assertNull(getField<Any?>(panel, "fullscreen"))
        } finally {
            bmp1.recycle()
            bmp2.recycle()
        }
    }
}
