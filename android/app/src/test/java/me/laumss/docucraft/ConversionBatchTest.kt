package me.laumss.docucraft

import me.laumss.docucraft.convert.*
import me.laumss.docucraft.settings.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ConversionBatchTest {
    @Test fun bilingualTextUsesTheSameDefaultLocationAndDateAsPdf() {
        val item = ConversionItem(listOf("/Document/Book.epub"), Mode.BILINGUAL_TXT)
        val output = item.destination(File("/EXPORT"), org.json.JSONObject())
        assertEquals(File("/Document"), output.parentFile)
        assertTrue(output.name.matches(Regex("[0-9]{8}_Book[.]bilingual[.]txt")))
    }

    @Test fun exportRulesPreserveSourcesAndDisambiguateRepeatedNames() {
        val root = Files.createTempDirectory("export-options").toFile()
        try {
            val src = File(root, "Paper.pdf").apply { writeText("source") }
            val export = File(root, "EXPORT").apply { mkdirs() }
            val original = GeneralPrefs(exportName = ExportName.ORIGINAL)
            val pdf = ConversionItem(listOf(src.path), Mode.PDF_RASTER)
            val options = pdf.options(AppSettings())
            assertEquals(File(root, "Paper_1.pdf"), pdf.destination(export, options, original))
            assertEquals("source", src.readText())
            File(export, "Paper.pdf").writeText("existing")
            assertEquals(File(export, "Paper_1.pdf"), pdf.destination(export, options, original.copy(exportFolder = true)))
            assertEquals(File(export, "Paper_1.pdf"), original.outputFile(src, export, "pdf", temporary = true))
            val last = original.copy(exportName = ExportName.DATE_LAST)
            val images = ConversionItem(listOf("images/Page_20250101.png", "images/B.jpg"), Mode.IMAGE_PDF)
            assertTrue(images.destination(export, options, last).name.matches(Regex("Page_[0-9]{8}_x2[.]pdf")))
            val previous = File(root, "20240101_20250101_Paper.pdf")
            assertTrue(GeneralPrefs().outputFile(previous, export, "pdf").name.matches(Regex("[0-9]{8}_Paper[.]pdf")))
            assertEquals(GeneralPrefs(), AppSettings.decode("""{"general":{"exportName":"unknown"}}""").general)
        } finally { root.deleteRecursively() }
    }
    @Test fun cancelProtectsCompletedFiles() {
        val root = Files.createTempDirectory("selection").toFile()
        try {
            val session = ConversionSession()
            val ticket = session.start()
            val files = List(4) { File(root, "file$it.pdf") }
            var seen = 0
            val result = ConversionBatch.execute(files,ticket) { _, file ->
                if (++seen == 3) session.cancel()
                if (!ticket.cancelled()) file.writeText("ok")
                file
            }
            assertTrue(result.cancelled)
            assertEquals(files.take(2),result.files)
            assertEquals(3,seen)
            assertEquals(result.files.toSet(),root.listFiles()!!.toSet())
        } finally { root.deleteRecursively() }
    }

    @Test fun rightToLeftComicsBecomeLabelledPdfsAndOthersStayCbz() {
        val root = Files.createTempDirectory("comic-dest").toFile()
        try {
            val item = ConversionItem(listOf(File(root, "manga.cbz").path), Mode.COMIC)
            val base = me.laumss.docucraft.settings.AppSettings()
            val rtl = base.copy(comic = base.comic.copy(rtl = true))
            val ltr = base.copy(comic = base.comic.copy(rtl = false))
            val reversed = item.options(rtl)
            assertTrue(reversed.getBoolean("reversePages"))
            assertEquals("pdf", item.destination(root, reversed).extension)
            val forward = item.options(ltr)
            assertFalse(forward.optBoolean("reversePages", false))
            assertEquals("cbz", item.destination(root, forward).extension)
        } finally { root.deleteRecursively() }
    }

    @Test fun sourceFlagsNeverLeakToAnotherPdfExtractionOrDefault() {
        val settings = me.laumss.docucraft.settings.AppSettings()
        for (mode in listOf(Mode.REFLOW, Mode.PDF_RASTER, Mode.BILINGUAL_PDF, Mode.BILINGUAL_TXT)) {
            val scanned = ConversionItem(listOf("scanned.PDF"), mode, ocr = true, ignoreText = true)
            val original = ConversionItem(listOf("original.pdf"), mode)
            val options = scanned.options(settings)
            assertTrue(options.getBoolean("pdfOcr"))
            assertTrue(options.getBoolean("pdfIgnoreText"))
            assertFalse(original.options(settings).getBoolean("pdfOcr"))
            assertFalse(original.options(settings).getBoolean("pdfIgnoreText"))
            assertFalse(settings.options(mode).getBoolean("pdfOcr"))
        }
    }

    @Test fun onlyDeliveredPdfsCommitCompletePageSets() {
        val root = Files.createTempDirectory("page-stage").toFile()
        try {
            val output = File(root,"a.pdf")
            val pages = File(root,"pages").apply { mkdir() }
            val previous = File(pages,"old").apply { writeText("keep") }
            val options = org.json.JSONObject().put("pageImageDir",pages.path)
            val name = "a-" + "1".repeat(32)
            fun render(pdf: File, actual: org.json.JSONObject) {
                val staged = File(actual.getString("pageImageDir"))
                assertNotEquals(pages,staged)
                val completed = File(staged,name).apply { mkdirs() }
                File(completed,"manifest.json").writeText("""{"status":"complete","sheetCount":1}""")
                File(completed,"p0001.jpg").writeText("page")
                File(staged,"unfinished").mkdirs()
                pdf.writeBytes(ByteArray(500000))
                assertFalse(File(pages,name).exists())
            }
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                DocConverter.publish(output, options, {
                    root.listFiles()!!.any { it.extension == "part" && it.length() > 0 }
                }, ::render)
            }
            assertFalse(output.exists())
            assertEquals(listOf(previous),pages.listFiles()!!.toList())
            DocConverter.publish(output, options, { false }, ::render)
            assertEquals(pages.path,options.getString("pageImageDir"))
            assertTrue(output.isFile)
            assertEquals("page",File(pages,"$name/p0001.jpg").readText())
            assertEquals(2,pages.listFiles()!!.size)
            assertEquals("keep",previous.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun cleanupErrorRemainsVisibleWhenBatchCancelled() {
        val session = ConversionSession()
        val ticket = session.start()
        val result = ConversionBatch.execute(listOf(1, 2), ticket) { _, _ ->
            session.cancel()
            throw me.laumss.docucraft.common.Dirs.CleanupFailure(File("new.part"), SecurityException())
        }
        assertTrue(result.cancelled)
        assertTrue(result.errors.single().contains("new.part"))
        assertTrue(result.files.isEmpty())
    }

    @Test fun blockedPageImageDirectoryStillDeliversPdfWithoutChangingOptions() {
        val root = Files.createTempDirectory("blocked-pages").toFile()
        try {
            val blocked = File(root, "images").apply { writeText("existing") }
            val options = org.json.JSONObject().put("pageImageDir", blocked.path).put("pageWidth", 1024)
            val output = File(root, "book.pdf")
            DocConverter.publish(output, options, { false }) { pdf, scoped ->
                assertFalse(scoped.has("pageImageDir"))
                assertEquals(1024, scoped.getInt("pageWidth"))
                pdf.writeText("complete")
            }
            assertEquals("complete", output.readText())
            assertEquals("existing", blocked.readText())
            assertEquals(blocked.path, options.getString("pageImageDir"))
        } finally { root.deleteRecursively() }
    }

    @Test fun optionalPageFallbackPreservesCancellationAndRenderingFailures() {
        val root = Files.createTempDirectory("blocked-pages").toFile()
        try {
            val blocked = File(root, "images").apply { writeText("existing") }
            val options = org.json.JSONObject().put("pageImageDir", blocked.path)
            val output = File(root, "book.pdf")
            var cancelled = false
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                DocConverter.publish(output, options, { cancelled }) { pdf, _ ->
                    pdf.writeText("incomplete")
                    cancelled = true
                }
            }
            val error = java.io.IOException("render failed")
            var attempts = 0
            val thrown = assertThrows(java.io.IOException::class.java) {
                DocConverter.publish(output, options, { false }) { _, _ ->
                    attempts++
                    throw error
                }
            }
            assertSame(error, thrown)
            assertEquals(1, attempts)
            assertEquals(listOf(blocked), root.listFiles()!!.toList())
        } finally { root.deleteRecursively() }
    }
}
