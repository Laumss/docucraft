package me.laumss.docucraft

import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.convert.*
import me.laumss.docucraft.ui.convert.SourceNotices
import org.junit.Assert.*
import org.junit.Test

class SourceNoticesTest {
    private var active: ConversionItem? = null
    private val prompts = mutableListOf<String>()
    private var answer: (Boolean) -> Unit = { fail() }
    private var action = ""
    private val notices = SourceNotices(
        current = { active },
        confirm = { _, _, button, callback -> prompts += button; answer = callback },
        enableOcr = { action = "ocr" }, switchComic = { action = "comic" }, changeFile = { action = "pick" },
    )
    private fun use(path: String, mode: Mode, ocr: Boolean = false) =
        ConversionItem(listOf(path), mode, ocr = ocr).also { active = it }

    private val empty = PreviewOutline(false, listOf(PreviewUnit("", 1, 0)))

    @Test fun mixedBookIsAllowedAndComicSwitchRequiresConsent() {
        val item = use("comic.mobi", Mode.REFLOW)
        notices.outlined(item, empty.copy(units = empty.units + PreviewUnit("body", 1, 20)))
        assertTrue(prompts.isEmpty())
        notices.outlined(item, empty)
        answer(false)
        notices.outlined(item, empty)
        assertEquals(1, prompts.size)
        assertEquals("", action)
        notices.outlined(use("other.epub", Mode.REFLOW), empty)
        answer(true)
        assertEquals("comic", action)
    }

    @Test fun pdfOnlyPromptsOnMissingPageTextAndIgnoresStaleConfirmation() {
        val pdf = use("scan.pdf", Mode.REFLOW)
        notices.outlined(pdf, empty.copy(pages = true))
        notices.rendered(pdf, PreviewSheet(null, 1))
        assertTrue(prompts.isEmpty())
        notices.rendered(pdf, PreviewSheet(null, 0))
        assertEquals(listOf(Strings.t("preview_enable_ocr")), prompts)
        use("other.pdf", Mode.REFLOW)
        answer(true)
        assertEquals("", action)
        notices.rendered(use("scan.pdf", Mode.REFLOW, true), PreviewSheet(null, 0))
        notices.rendered(use("scan.pdf", Mode.PDF_RASTER), PreviewSheet(null, 0))
        assertEquals(1, prompts.size)
        notices.rendered(use("scan.pdf", Mode.BILINGUAL_TXT), PreviewSheet(null, 0))
        answer(true)
        assertEquals("ocr", action)
    }

    @Test fun emptyTranslationOffersAnotherFile() {
        notices.outlined(use("image.mobi", Mode.BILINGUAL_PDF), empty)
        answer(true)
        assertEquals("pick", action)
    }

    @Test fun emptyExportIsReportedAndOffersOcrAfterDismissedPreview() {
        val item = use("scan.pdf", Mode.BILINGUAL_PDF)
        notices.rendered(item, PreviewSheet(null, 0))
        answer(false)
        val result = ConversionBatch.execute(listOf(item), ConversionSession.Ticket()) { _, src ->
            throw me.laumss.docucraft.translate.NoTranslationText(src.scope)
        }
        assertTrue(result.emptyTranslation)
        assertNull(result.pendingOutput())
        notices.emptyTranslation(item)
        assertEquals(2, prompts.size)
        answer(true)
        assertEquals("ocr", action)
    }
}
