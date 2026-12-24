package me.laumss.docucraft

import android.app.Application
import android.view.View
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.common.WorkQueue
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.ui.convert.SavePresetDialog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.getField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
class BilingualLayoutTest : ConversionPanelFixture() {
    private fun tab(key: String) {
        root.tap(Strings.t(key))
        drain(getField(getField<WorkQueue>(panel, "selection"), "executor"))
        if (getField<Boolean>(root, "pending")) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        layout()
    }

    @Test fun webTranslatorIsReadyWithoutAPhone() {
        open("txt")
        tab("tab_bilingual")
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        main.idle()
        val ping = org.robolectric.Shadows.shadowOf(app).broadcastIntents.last {
            it.action == "me.laumss.notipal.TRANSLATE_REQUEST" && it.getStringExtra("kind") == "ping"
        }
        app.sendBroadcast(android.content.Intent("me.laumss.notipal.TRANSLATE_RESULT")
            .setPackage(app.packageName)
            .putExtra("caller", "docucraft").putExtra("id", ping.getStringExtra("id"))
            .putExtra("ok", true).putExtra("phone", false).putExtra("serial", false)
            .putExtra("model", "deepseek-flash"))
        main.idle()
        layout()
        assertTrue(Strings.t("bi_notipal_ready", "deepseek-flash") in texts())
    }

    private fun checkColumns(width: Int, height: Int) {
        val s = AppSettings.load(ctx)
        val options = s.options(Mode.BILINGUAL_PDF)
        assertEquals("horizontal", options.getString("orientation"))
        assertEquals("columns", options.getString("bilingualLayout"))
        assertFalse(options.getBoolean("splitLandscape"))
        assertFalse(options.getBoolean("reversePages"))
        assertEquals(width to height, s.previewPageSize(Mode.BILINGUAL_PDF))
        assertEquals(width to height, options.getInt("pageWidth") to options.getInt("pageHeight"))
        val label = split().presetHost.labels().single { it.text == "左右对文" }
        assertTrue((label.parent as View).isSelected)
        val rows = split().primaryTools
        val fontSize = rows.labels().single { it.text == Strings.t("font_size") }
        val toggle = rows.labels().single { it.text == Strings.t("pdf_landscape") }
        assertTrue(rect(toggle).top >= rect(fontSize).bottom)
    }

    @Test fun columnsReplaceVerticalAndOnlyRotateThisBilingualLayout() {
        open("txt")
        root.tap(Strings.t("preset_vertical"))
        tab("tab_bilingual")
        assertFalse(Strings.t("preset_vertical") in texts())
        assertTrue("左右对文" in texts())
        assertFalse(Strings.t("pdf_landscape") in texts())
        root.tap("左右对文")
        layout()
        checkColumns(1920, 2560)
        root.tap(Strings.t("pdf_landscape"))
        layout()
        checkColumns(2560, 1920)
        root.tap(Strings.t("fine_tune"))
        layout()
        assertTrue("左右对文" in texts())
        assertEquals(View.GONE, split().secondImage.visibility)
        root.tap("‹ ${Strings.t("back")}")
        tab("tab_reflow")
        assertTrue(Strings.t("preset_vertical") in texts())
        assertFalse("左右对文" in texts())
        val s = AppSettings.load(ctx)
        assertEquals("vertical-rtl", s.options(Mode.REFLOW).getString("orientation"))
        assertEquals(1920 to 2560, s.pageSize(Mode.REFLOW))
        assertEquals(1920 to 2560, s.pageSize(Mode.IMAGE_PDF))
        tab("tab_bilingual")
        checkColumns(2560, 1920)
        root.tap(Strings.t("preset_web"))
        layout()
        assertFalse(Strings.t("pdf_landscape") in texts())
        assertEquals("stacked", AppSettings.load(ctx).options(Mode.BILINGUAL_PDF).getString("bilingualLayout"))
        assertEquals(1920 to 2560, AppSettings.load(ctx).pageSize(Mode.BILINGUAL_PDF))
    }

    @Test fun customStyleCopiedFromColumnsRemainsSelectableAndKeepsThePair() {
        open("txt")
        tab("tab_bilingual")
        root.tap("左右对文")
        root.tap("＋ ${Strings.t("preset_save_current")}")
        val dialog = getField<SavePresetDialog>(panel, "savePresetDialog")
        dialog.nameInput.setText("双语收藏")
        dialog.confirmButton.performClick()
        layout()
        fun checkCustom() {
            val label = split().presetHost.labels().single { it.text == "双语收藏" }
            assertTrue((label.parent as View).isSelected)
            assertTrue(AppSettings.load(ctx).translate.columns)
        }
        checkCustom()
        root.tap("左右对文")
        layout()
        checkColumns(1920, 2560)
        root.tap(Strings.t("preset_web"))
        root.tap("双语收藏")
        layout()
        checkCustom()
    }

    private fun cycleFormat() {
        root.tap(Strings.t("gen_action_bilingual"))
        root.selectExportFormat("TXT")
        layout()
        assertFalse(Strings.t("page_background") in texts())
        root.selectExportFormat("PDF")
        root.tap(Strings.t("export_back"))
        layout()
    }

    @Test fun formatSwitchPreservesColumnsLandscapeAndVerticalReflow() {
        open("txt")
        root.tap(Strings.t("preset_vertical"))
        tab("tab_bilingual")
        root.tap("左右对文")
        root.tap(Strings.t("pdf_landscape"))
        cycleFormat()
        checkColumns(2560, 1920)
        assertTrue(AppSettings.load(ctx).convert.vertical)
    }

    @Test fun formatSwitchPreservesSpread() {
        open("txt")
        tab("tab_bilingual")
        root.tap(Strings.t("preset_spread"))
        cycleFormat()
        assertTrue(AppSettings.load(ctx).usesBookSpread(Mode.BILINGUAL_PDF))
        assertFalse(Strings.t("pdf_landscape") in texts())
    }
}
