package me.laumss.docucraft

import android.app.Application
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.settings.AppSettings
import me.laumss.docucraft.settings.CustomPdfStyle
import me.laumss.docucraft.settings.PdfSnapshot
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.*
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
class PdfPanelTest : ConversionPanelFixture() {
    @Test fun longPressEditsCustomStyleWithoutSelectingIt() {
        open("pdf")
        val prefs = AppSettings()
        val saved = CustomPdfStyle("p1", "Paper", PdfSnapshot(header = 2), slot = 0)
        setField(panel, "storedPrefs", prefs.copy(pdf = prefs.pdf.copy(customStyles = listOf(saved))))
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        (root.labels().single { it.text == "Paper" }.parent as android.view.View).performLongClick()
        val input = root.labels().filterIsInstance<android.widget.EditText>().singleOrNull { it.text.toString() == "Paper" }
        assertNotNull(input)
        assertTrue(Strings.t("delete") in texts())
        input!!.setText("Renamed")
        root.tap("保存")
        val pdf = AppSettings.load(ctx).pdf
        assertEquals("Renamed", pdf.customStyles.single().name)
        assertEquals(2, pdf.customStyles.single().current.header)
        assertEquals(prefs.pdf.preset, pdf.preset)
    }

    @Test fun successfulConversionKeepsFileHeaderHeightAndStillOffersResult() {
        open("pdf")
        val before = rect(split().fileHeaderHost)
        val ticket = getField<ConversionSession>(panel, "session").start()
        val outcome = ConversionBatch.Outcome(listOf(File(ctx.filesDir, "output.pdf")), emptyList(), false)
        callInstanceMethod<Unit>(panel, "complete",
            ClassParameter.from(ConversionSession.Ticket::class.java, ticket),
            ClassParameter.from(Int::class.javaPrimitiveType, 1),
            ClassParameter.from(ConversionBatch.Outcome::class.java, outcome))
        layout()
        assertEquals(before, rect(split().fileHeaderHost))
        assertTrue(panel.hasPendingOutput || panel.isResultShowing)
    }

    @Test fun compactPresetSwitchesBothCutControls() {
        open("pdf")
        fun cuts() = split().primaryTools.labels().map { it.text.toString() }
        assertEquals(2, cuts().count { it == "0%" })
        root.tap(Strings.t("pdf_preset_compact"))
        layout()
        assertEquals(2, cuts().count { it == Strings.t("cut_auto") })
        assertTrue(AppSettings.load(ctx).options(Mode.PDF_RASTER).getBoolean("pdfTrim"))
        root.tap(Strings.t("generate_pdf"))
        layout()
        root.tap(Strings.t("pdf_trim_white"))
        assertFalse(AppSettings.load(ctx).pdf.trim)
        root.tap(Strings.t("export_back"))
        root.tap(Strings.t("pdf_preset_clear"))
        layout()
        assertEquals(2, cuts().count { it == "0%" })
    }

    @Test fun savedPdfStylesDisplayIndividuallyWithoutLosingTheirCuts() {
        open("pdf")
        val prefs = AppSettings()
        val saved = (1..2).map { CustomPdfStyle("p$it", "Paper $it", PdfSnapshot(header = it), slot = it - 1) }
        setField(panel, "storedPrefs", prefs.copy(pdf = prefs.pdf.copy(customStyles = saved)))
        callInstanceMethod<Unit>(panel, "redraw", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
        assertTrue("＋ ${Strings.t("preset_save_current")}" in texts())
        root.tap("Paper 2")
        val pdf = AppSettings.load(ctx).pdf
        assertEquals("p2", pdf.preset)
        assertEquals(2, pdf.header)
        assertEquals(2, pdf.customStyles.size)
    }
}
