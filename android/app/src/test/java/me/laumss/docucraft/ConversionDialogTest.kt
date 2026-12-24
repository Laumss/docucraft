package me.laumss.docucraft

import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ScrollView
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.convert.ConversionItem
import me.laumss.docucraft.convert.Mode
import me.laumss.docucraft.settings.*
import me.laumss.docucraft.host.HcScale
import me.laumss.docucraft.ui.picker.HcFilePickerDialog
import me.laumss.docucraft.ui.widgets.HcPanelBar
import me.laumss.docucraft.ui.convert.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
class ConversionDialogTest : ConversionPanelFixture() {
    @Test fun pickerRootDefersZipAndRaisesLargeSelectionTray() {
        val picker = HcFilePickerDialog(ctx, root)
        fun scanTypes(): Set<String> {
            val main = shadowOf(Looper.getMainLooper())
            repeat(200) {
                layout()
                main.idle()
                if (!getField<Boolean>(picker, "scanning")) {
                    val listing = getField<Any>(picker, "listing")
                    return getField(listing, "allowedTypes")
                }
                Thread.sleep(5)
            }
            error("Timed out waiting for picker listing")
        }
        try {
            picker.show("Files", docExtensions = setOf("txt", "zip"), allowDocMulti = true) {}
            assertEquals(setOf("txt"), scanTypes())
            root.tap("ZIP")
            assertEquals(setOf("txt", "zip"), scanTypes())
            root.tap("ZIP")
            assertEquals(setOf("txt"), scanTypes())
            val tray = getField<HcPanelBar.BottomTrayHandle>(picker, "bottomTray")
            tray.setAction("Confirm", true, count = 5)
            layout()
            val bounds = rect(tray.view)
            assertTrue(kotlin.math.abs(root.width / 2 - bounds.centerX()) <= 1)
            assertTrue(bounds.width() >= HcScale.px(ctx, 336))
            assertTrue(bounds.height() >= HcScale.px(ctx, 128))
            assertEquals(HcScale.dp(ctx, 40), root.height - bounds.bottom)
        } finally {
            picker.destroy()
        }
    }

    @Test fun pickerRefreshesOnWriteAndWhenReturningToForeground() {
        val dir = java.io.File(ctx.filesDir, "incoming").apply { mkdirs() }
        val picker = me.laumss.docucraft.ui.picker.HcFilePickerDialog(ctx, root)
        val main = shadowOf(Looper.getMainLooper())
        fun awaitListing(count: Int) {
            repeat(200) {
                main.idle()
                if (!getField<Boolean>(picker, "scanning") &&
                    getField<List<*>>(picker, "items").size == count) return
                Thread.sleep(5)
            }
            fail("Expected $count files")
        }
        try {
            picker.show("Files", docExtensions = setOf("txt"), allowDocMulti = true) {}
            callInstanceMethod<Unit>(picker, "navigateTo", ClassParameter.from(String::class.java, dir.path))
            awaitListing(0)
            val watches = getField<Map<String, android.os.FileObserver>>(picker, "watches")
            java.io.File(dir, "first.txt").writeText("first")
            watches.getValue(dir.path).onEvent(android.os.FileObserver.CLOSE_WRITE, "first.txt")
            main.idleFor(700, java.util.concurrent.TimeUnit.MILLISECONDS)
            awaitListing(1)
            picker.onForegroundChanged(false)
            assertTrue(watches.isEmpty())
            java.io.File(dir, "next.txt").writeText("next")
            picker.onForegroundChanged(true)
            main.idleFor(700, java.util.concurrent.TimeUnit.MILLISECONDS)
            awaitListing(2)
        } finally {
            picker.destroy()
        }
    }

    private fun tap(key: String) {
        root.tap(Strings.t(key))
        layout()
    }

    @Test fun fontAndExportShareACenteredScrollableCardAndFixedActions() {
        open("md")
        tap("generate_pdf")
        val sheet = getField<ExportOptionsSheet>(panel, "exportSheet")
        val export = sheet.view.getChildAt(0) as LinearLayout
        val width = export.width
        tap("export_back")
        tap("fine_tune")
        split().fontButton.performClick()
        layout()
        val dialog = getField<FontAdjustDialog>(panel, "fontModal")
        val card = dialog.view.getChildAt(0) as LinearLayout
        assertEquals(width, card.width)
        assertEquals((export.background as GradientDrawable).cornerRadius,
            (card.background as GradientDrawable).cornerRadius, .01f)
        assertTrue(card.getChildAt(2) is ScrollView)
        assertFalse("×" in texts())
        assertTrue(card.labels().any { it.text == Strings.t("done") })
        dialog.refresh(ConvertPrefs(fontPath = "An-extremely-long-font-name".repeat(8) + ".ttf"))
        layout()
        val label = card.labels().single { it.text == Strings.t("main_font") }
        assertTrue(label.width > 0)
        tap("done")
        assertNull(getField<Any?>(panel, "fontModal"))
    }

    @Test fun backgroundHasTwoFullWidthRowsAndAlwaysOffersRestore() {
        open("md")
        val file = "Background".repeat(18) + ".png"
        AppSettings(convert = ConvertPrefs(background = "/images/generated_bg_12345.png", backgroundName = file)).save(ctx)
        callInstanceMethod<Unit>(panel, "loadSettings")
        tap("generate_pdf")
        val sheet = getField<ExportOptionsSheet>(panel, "exportSheet")
        val card = sheet.view.getChildAt(0)
        fun bounds(text: String) = rect(card.labels().single { it.text.toString() == text })
        val pick = bounds(Strings.t("page_background"))
        val restore = bounds(Strings.t("restore_white"))
        val name = bounds(file)
        assertTrue(pick.left < restore.left && pick.top < restore.bottom && restore.top < pick.bottom)
        assertTrue(name.top >= maxOf(pick.bottom, restore.bottom))
        assertTrue(name.width() > card.width * .7f)
        assertEquals(pick.left, name.left + card.labels().single { it.text == file }.paddingLeft)
        assertTrue("＋" in texts())
        tap("restore_white")
        assertTrue(Strings.t("restore_white") in texts())
        assertTrue(Strings.t("white_bg") in texts())
        assertEquals("", AppSettings.load(ctx).convert.background)
        assertEquals("", AppSettings.load(ctx).convert.backgroundName)
        tap("page_background")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(getField<me.laumss.docucraft.ui.picker.HcFilePickerDialog>(panel, "picker").isShowing)
    }

    @Test fun exportOnlyChangesExposeResetAndClearTheActivePdfsRecognitionConsent() {
        open("pdf")
        tap("generate_pdf")
        tap("pdf_ocr")
        tap("pdf_ignore_text")
        tap("bookmarks")
        tap("white_text")
        tap("export_back")
        val items = { getField<List<ConversionItem>>(panel, "items").single() }
        assertTrue(items().ocr && items().ignoreText)
        assertTrue(Strings.t("fine_tune_reset") in texts())
        tap("fine_tune_reset")
        assertFalse(items().ocr || items().ignoreText)
        assertEquals(Mode.PDF_RASTER, items().mode)
        assertTrue(AppSettings.load(ctx).convert.bookmarks)
        assertFalse(AppSettings.load(ctx).pdf.white)
        assertFalse(Strings.t("fine_tune_reset") in texts())
    }

    @Test fun bilingualTxtResetRestoresPdfAndRetainsSelectedPreset() {
        open("txt")
        tap("tab_bilingual")
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        layout()
        tap("preset_bilingual_columns")
        tap("gen_action_bilingual")
        root.selectExportFormat("TXT")
        tap("export_back")
        assertTrue(Strings.t("fine_tune_reset") in texts())
        tap("fine_tune_reset")
        assertEquals(Mode.BILINGUAL_PDF, getField<List<ConversionItem>>(panel, "items").single().mode)
        assertTrue(AppSettings.load(ctx).translate.columns)
        assertFalse(Strings.t("fine_tune_reset") in texts())
    }

    @Test fun homeFontButtonFollowsFullscreenForBothTextLayouts() {
        open("md")
        fun checkButton() {
            val toolbar = split()
            assertEquals(android.view.View.VISIBLE, toolbar.fontButton.visibility)
            assertTrue(toolbar.fontButton.width > 0)
            assertEquals(rect(toolbar.fullscreenButton).right, rect(toolbar.fontButton).left)
            toolbar.fontButton.performClick()
            layout()
            assertNotNull(getField<Any?>(panel, "fontModal"))
            tap("done")
        }
        checkButton()
        tap("tab_bilingual")
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        layout()
        checkButton()
    }

    @Test fun nonPdfLandscapeSharesDarkModeRowAndYieldsToSpread() {
        open("md")
        tap("generate_pdf")
        fun row(key: String) = getField<ExportOptionsSheet>(panel, "exportSheet").view.labels()
            .single { it.text == Strings.t(key) }.parent as LinearLayout
        assertEquals(rect(row("white_text")).top, rect(row("page_landscape")).top)
        assertTrue(rect(row("white_text")).right <= rect(row("page_landscape")).left)
        tap("page_landscape")
        val saved = AppSettings.load(ctx)
        val item = getField<List<ConversionItem>>(panel, "items").single()
        val opts = item.options(saved)
        assertTrue(opts.getInt("pageWidth") > opts.getInt("pageHeight"))
        val pdf = ConversionItem(listOf("source.PDF"), Mode.REFLOW).options(saved)
        assertTrue(pdf.getInt("pageWidth") < pdf.getInt("pageHeight"))
        tap("export_back")
        tap("preset_spread")
        tap("generate_pdf")
        assertFalse(row("page_landscape").isEnabled)
        val spread = item.options(AppSettings.load(ctx))
        assertTrue(spread.getBoolean("splitLandscape"))
        assertTrue(spread.getInt("pageWidth") < spread.getInt("pageHeight"))
        tap("export_back")
        tap("preset_publish")
        assertTrue(AppSettings.load(ctx).convert.textLandscape)
    }

    @Test fun pdfTrimCanBeToggledInExportSheet() {
        open("pdf")
        tap("generate_pdf")
        val sheet = getField<ExportOptionsSheet>(panel, "exportSheet").view
        fun bounds(key: String) = rect(sheet.labels().single { it.text == Strings.t(key) })
        val trim = bounds("pdf_trim_white")
        assertEquals(bounds("white_text").top, trim.top)
        assertTrue(trim.left > bounds("white_text").right)
        assertTrue(trim.width() > 0 && trim.bottom <= bounds("bookmarks").top)
        assertFalse(AppSettings.load(ctx).pdf.trim)
        tap("pdf_trim_white")
        assertTrue(AppSettings.load(ctx).pdf.trim)
        tap("export_back")
        tap("generate_pdf")
        tap("pdf_trim_white")
        assertFalse(AppSettings.load(ctx).pdf.trim)
    }

    @Test fun pdfBilingualSheetPlacesSelectorsBelowBackgroundAndFormatBesideDarkMode() {
        open("pdf")
        tap("tab_bilingual")
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        layout()
        tap("gen_action_bilingual")
        val sheet = getField<ExportOptionsSheet>(panel, "exportSheet").view
        fun bounds(key: String) = rect(sheet.labels().single { it.text == Strings.t(key) })
        assertTrue(bounds("white_bg").bottom <= bounds("zh_convert").top)
        assertEquals(bounds("zh_convert").top, bounds("ruling").top)
        assertTrue(bounds("ruling").bottom <= bounds("bookmarks").top)
        assertTrue(bounds("bookmarks").bottom <= bounds("pdf_ocr").top)
        assertTrue(bounds("pdf_ocr").bottom <= bounds("bi_output").top)
        val format = sheet.labels().single { it.text == Strings.t("bi_output") }.parent as LinearLayout
        val dark = bounds("white_text")
        assertTrue(dark.right <= rect(format).left)
        assertEquals(bounds("pdf_ocr").top - bounds("bookmarks").top, dark.top - bounds("pdf_ocr").top)
        assertTrue(dark.centerY() in rect(format).top..rect(format).bottom)
    }
}
