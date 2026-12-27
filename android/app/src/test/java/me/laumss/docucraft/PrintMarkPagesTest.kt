package me.laumss.docucraft

import java.io.File
import me.laumss.docucraft.host.markPageIndex
import me.laumss.docucraft.host.pdfElementPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrintMarkPagesTest {
    @get:Rule val files = TemporaryFolder()

    private fun markFile(name: String, footer: String): File {
        val file = files.newFile(name)
        java.io.DataOutputStream(file.outputStream()).use { out ->
            out.writeBytes("markSN_FILE_VER_20260016")
            fun block(s: String) {
                out.writeInt(Integer.reverseBytes(s.length))
                out.writeBytes(s)
            }
            block("<FILE_TYPE:MARK>")
            block("<PAGESTYLE:none>")
            val offset = out.size()
            block(footer)
            out.writeBytes("tail")
            out.writeInt(Integer.reverseBytes(offset))
        }
        return file
    }

    @Test fun unavailableHostIndexOnlyReadsPagesPresentInTheActiveMarkFooter() {
        val pdf = files.newFile("wide.pdf")
        val mark = markFile("wide.pdf.mark", "<PAGE7:44><DIRTY:1><FILE_FEATURE:24>")
        for (page in 0..5) assertNull(pdfElementPath(pdf.path, page, null))
        assertEquals(mark.path, pdfElementPath(pdf.path, 6, null))
        assertEquals(mark.path, pdfElementPath(pdf.path, 0, setOf(0)))
        assertNull(pdfElementPath(pdf.path, 6, emptySet()))
    }

    @Test fun unknownOrDamagedPageTableDoesNotSilentlyDropInk() {
        for ((i, footer) in listOf("<PAGE7:44>", "<PAGE7:9999><FILE_FEATURE:24>",
            "<PAGE7:44><PAGE1:bad><FILE_FEATURE:24>", "<OTHER:44><FILE_FEATURE:24>").withIndex()) {
            val pdf = files.newFile("bad$i.pdf")
            val mark = markFile("bad$i.pdf.mark", footer)
            assertEquals(mark.path, pdfElementPath(pdf.path, 0, null))
        }
    }

    @Test fun unavailableIndexDoesNotSendAnUnopenedPdfToTheElementReader() {
        val pdf = files.newFile("unopened.pdf")
        assertNull(pdfElementPath(pdf.path, 0, null))
    }

    @Test fun switchingDocumentsRechecksTheSidecarAndHostIndex() {
        val plain = files.newFile("plain.pdf")
        val marked = files.newFile("marked.pdf")
        val mark = File("$marked.mark").apply { writeText("ink") }
        assertEquals(mark.path, pdfElementPath(marked.path, 0, null))
        assertNull(pdfElementPath(plain.path, 0, null))
        assertNull(pdfElementPath(marked.path, 0, emptySet()))
        assertEquals(mark.path, pdfElementPath(marked.path, 0, setOf(0)))
        assertEquals(plain.path, pdfElementPath(plain.path, 0, setOf(0)))
    }

    @Test fun missingOrMalformedIndexStillReadsExistingHandwriting() {
        val pdf = files.newFile("marked.pdf")
        val mark = File("$pdf.mark").apply { writeText("ink") }
        for (value in listOf(null, "invalid", listOf(1, null), intArrayOf(-1), listOf(0.5))) {
            assertEquals(mark.path, pdfElementPath(pdf.path, 0, markPageIndex(value)))
        }
    }

    @Test fun confirmedIndexOnlyReadsListedPages() {
        val pdf = files.newFile("marked.pdf")
        val mark = File("$pdf.mark").apply { writeText("ink") }
        assertEquals(mark.path, pdfElementPath(pdf.path, 0, markPageIndex(intArrayOf(0, 2))))
        assertNull(pdfElementPath(pdf.path, 1, markPageIndex(listOf(0.0, 2.0))))
        assertNull(pdfElementPath(pdf.path, 0, markPageIndex(emptyArray<Int>())))
    }
}
