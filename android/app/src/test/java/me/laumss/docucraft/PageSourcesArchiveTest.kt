package me.laumss.docucraft

import me.laumss.docucraft.grid.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

class PageSourcesArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun archiveUsesReaderOrderingFilteringAndTotal() {
        val names = listOf("p10.PNG", "p2.png", "p02.png", "p1.jpg", ".a.jpg", "b9/p11.tif",
            "b9/p2.JPEG", "A10.bmp", "__MACOSX/p1.gif", "Ä2.jp2", "p1.WebP", "abc.png/", "comic.xml")
        val cbz = temp.newFile("test.cbz")
        ZipOutputStream(cbz.outputStream(), Charsets.ISO_8859_1).use { out ->
            names.forEach { out.putNextEntry(ZipEntry(it)); out.closeEntry() }
        }
        val book = requireNotNull(ArchiveSource.open(cbz, "1"))
        assertEquals(listOf(".a.jpg", "A10.bmp", "b9/p2.JPEG", "b9/p11.tif", "p1.jpg", "p2.png",
            "p02.png", "p10.PNG", "__MACOSX/p1.gif", "Ä2.jp2"), book.entries)
        assertTrue(book.matchesReader(10))
        assertTrue(book.matchesReader(null))
        assertFalse(book.matchesReader(11))
    }

    @Test fun lastPdfTrailerIdSurvivesRename() {
        val pdf = temp.newFile("source.pdf")
        pdf.writeText("/ID [<" + "b".repeat(32) + ">]\n/ID[<" + "A".repeat(32) + ">]")
        val target = pdf.resolveSibling("new.pdf")
        assertTrue(pdf.renameTo(target))
        assertEquals("a".repeat(32), PageImages.pdfId(target))
    }

    @Test fun thumbnailIdentityTracksSidecarAndWidth() {
        val store = ThumbnailStore(temp.root.path)
        val source = temp.newFile("paper.pdf")
        val plain = store.pageFile(source.path, 0, false, 320)
        val annotated = store.pageFile(source.path, 0, true, 320)
        assertNotEquals(plain, annotated)
        assertNotEquals(plain, store.pageFile(source.path, 0, false, 720))
        temp.newFile("paper.pdf.mark").writeText("new")
        assertNotEquals(annotated, store.pageFile(source.path, 0, true, 320))
        assertEquals(plain, store.pageFile(source.path, 0, false, 320))
    }

    @Test fun unrecognizedDirectoryCannotBeDeletedEvenFromStaleList() {
        val dir = temp.newFolder("output")
        dir.resolve("manifest.json").writeText("""{"status":"running"}""")
        val stale = PageImages.Saved(dir, "id", "output", 1, 0L, false, 0L)
        assertFalse(PageImages.delete(stale))
        assertTrue(dir.isDirectory)
    }

    @Test fun expiryRemovesOnlyOldThumbnailVersions() {
        val store = ThumbnailStore(temp.root.path)
        val path = temp.newFile("paper.pdf").path
        val original = store.pageFile(path, 0, false, 128).apply {
            writeText("old")
            setLastModified(1000)
        }
        temp.root.resolve("paper.pdf").writeText("replaced")
        val recent = store.pageFile(path, 0, false, 128).apply { writeText("new") }
        store.cleanupExpired(System.currentTimeMillis())
        assertFalse(original.exists())
        assertEquals("new", recent.readText())
    }

    @Test fun archiveReadsReverseMetadataWithoutCountingItAsPage() {
        val cbz = temp.newFile("manga_rtl.cbz")
        ZipOutputStream(cbz.outputStream(), Charsets.ISO_8859_1).use { out ->
            for (name in listOf("0001.jpg", "0002.jpg", "0003.jpg")) {
                out.putNextEntry(ZipEntry(name))
                out.closeEntry()
            }
            out.putNextEntry(ZipEntry("docucraft.json"))
            out.write("""{"reversePages":true}""".toByteArray(Charsets.UTF_8))
            out.closeEntry()
        }
        val book = requireNotNull(ArchiveSource.open(cbz, "rev"))
        assertEquals(3, book.pageCount)
        assertTrue(book.reversed)
        assertEquals(3, ArchiveSource.countPages(cbz))
        assertEquals(2, me.laumss.docucraft.convert.ConversionBatch.lastPageIndex(cbz))

        val ltr = temp.newFile("manga_ltr.cbz")
        ZipOutputStream(ltr.outputStream(), Charsets.ISO_8859_1).use { out ->
            for (name in listOf("0001.jpg", "0002.jpg")) {
                out.putNextEntry(ZipEntry(name))
                out.closeEntry()
            }
        }
        val bookLtr = requireNotNull(ArchiveSource.open(ltr, "fwd"))
        assertEquals(2, bookLtr.pageCount)
        assertFalse(bookLtr.reversed)
        assertEquals(1, me.laumss.docucraft.convert.ConversionBatch.lastPageIndex(ltr))
    }
}
