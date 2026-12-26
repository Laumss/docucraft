package me.laumss.docucraft

import me.laumss.docucraft.convert.ImagePdfConverter
import me.laumss.docucraft.common.Dirs
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class ImagePdfConverterCancelTest {
    @Test fun abortAtPageBoundaryOrCopy() {
        val root = Files.createTempDirectory("publish").toFile()
        try {
            val old = File(root,"book.pdf").apply { writeText("original") }
            val output = File(root,"new.pdf")
            var n = 0
            assertThrows(CancellationException::class.java) {
                Dirs.publish(output, { n == 2 }) { stage ->
                    ImagePdfConverter.pages(listOf("1","2","3"), { n == 2 }) { _, name ->
                        n++
                        stage.appendText(name)
                    }
                }
            }
            assertEquals(2,n)
            assertThrows(CancellationException::class.java) {
                Dirs.publish(output, { root.listFiles()!!.any { it.extension == "part" && it.length() > 0 } }) { it.writeBytes(ByteArray(2_000_000)) }
            }
            assertTrue(runCatching { Dirs.publish(old) { it.writeText("new") } }.isFailure)
            assertEquals("original", old.readText())
            assertEquals(listOf(old),root.listFiles()!!.toList())
        } finally { root.deleteRecursively() }
    }
    @Test fun cropBothAxes() {
        assertEquals(listOf(50,0,150,100), ImagePdfConverter.crop(200,100,100,100))
        assertEquals(listOf(0,25,100,175), ImagePdfConverter.crop(100,200,100,150))
    }

    @Test fun publicStageChecksCleanupBeforeCreatingPartAndReportsDeletionFailure() {
        val root = Files.createTempDirectory("destination").toFile()
        try {
            val output = File(root,"new.pdf")
            val source = File(root,"private").apply { writeBytes(ByteArray(400000)) }
            assertThrows(SecurityException::class.java) {
                Dirs.transfer(source,output,{ false }) {
                    assertEquals(listOf(source),root.listFiles()!!.toList())
                    throw SecurityException("denied")
                }
            }
            assertEquals(listOf(source),root.listFiles()!!.toList())
            // Simulate a filesystem refusing cleanup after a grant was revoked mid-copy.
            val failure = assertThrows(Dirs.CleanupFailure::class.java) {
                Dirs.transfer(source,output,{
                    val part = root.listFiles()!!.firstOrNull { it.extension == "part" }
                    if (part != null) {
                        part.delete()
                        part.mkdir()
                        File(part,"busy").writeText("occupied")
                        true
                    } else false
                }) { Unit }
            }
            assertTrue(failure.message.orEmpty().contains(".part"))
            assertTrue(failure.suppressed.single() is CancellationException)
            assertFalse(output.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun exifTransposeAndTransverseMapAllFourDistinctCorners() {
        // Coordinates of the four corners of a 3 by 2 source, in clockwise order.
        val corners = listOf(0 to 0, 2 to 0, 2 to 1, 0 to 1)
        fun oriented(tag: Int): List<Pair<Int,Int>> {
            val m = me.laumss.docucraft.common.ExifTransform.values(tag)!!
            val mapped = corners.map { (x,y) ->
                (m[0]*x+m[1]*y).toInt() to (m[3]*x+m[4]*y).toInt()
            }
            // Bitmap.createBitmap normalizes the transformed bounds.
            return mapped.map { (x,y) -> x - mapped.minOf { it.first } to y - mapped.minOf { it.second } }
        }
        assertEquals(listOf(0 to 0, 0 to 2, 1 to 2, 1 to 0),oriented(5))
        assertEquals(listOf(1 to 2, 1 to 0, 0 to 0, 0 to 2),oriented(7))
    }

    @Test fun sharedStorageNeedsAuthorizationOnlyAtDelivery() {
        for (prefix in listOf("/storage/emulated/0", "/sdcard", "/mnt/media_rw/usb")) {
            assertTrue(Dirs.isPublic(File(prefix, "book.pdf")))
        }
        assertFalse(Dirs.isPublic(File("/data/user/0/host/files/test.pdf")))
        assertNull(Dirs.publicWriteAccessRef.get())
        // Execution must stop before creating a directory or file on shared storage.
        assertThrows(SecurityException::class.java) {
            Dirs.publish(File("/storage/emulated/0/docucraft_ungranted.pdf")) { it.writeText("private") }
        }
    }
}
