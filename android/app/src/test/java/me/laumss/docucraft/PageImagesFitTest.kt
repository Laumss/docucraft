package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import me.laumss.docucraft.grid.ImagesSource
import me.laumss.docucraft.grid.PageImages
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageImagesFitTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun spreadGridShowsTheUpperLeafInTheOverlap() {
        val id = "a".repeat(32)
        val dir = File(PageImages.rootDir(RuntimeEnvironment.getApplication()), "book-$id").apply { mkdirs() }
        try {
            val pdf = temp.newFile("book.pdf").apply { writeText("trailer\n<</ID[<$id><$id>]>>\n") }
            listOf(Color.BLACK, Color.WHITE).forEachIndexed { index, color ->
                File(dir, "p000${index + 1}.jpg").outputStream().use { out ->
                    val image = Bitmap.createBitmap(100, 120, Bitmap.Config.ARGB_8888)
                    image.eraseColor(color)
                    image.compress(Bitmap.CompressFormat.JPEG, 90, out)
                    image.recycle()
                }
            }
            for (left in listOf(true, false)) {
                File(dir, "manifest.json").writeText(
                    """{"status":"complete","sheetCount":1,"leavesPerSheet":2,"leafWidth":100,""" +
                        """"leafHeight":120,"spreadGap":-20,"spreadLeftOnTop":$left}""")
                val folder = requireNotNull(PageImages.find(pdf))
                val sheet = requireNotNull(PageImages.decodeSheet(folder, 0, null, 180, 120))
                assertEquals(left, Color.red(sheet.getPixel(95, 60)) < 100)
                assertEquals(left, Color.red(sheet.getPixel(85, 60)) < 100)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Comic PDFs keep each image's own size: the grid fits every page whole instead of stretching it. */
    @Test fun pagesOfMixedSizeFitWholeIntoTheirCells() {
        val id = "c".repeat(32)
        val dir = File(PageImages.rootDir(RuntimeEnvironment.getApplication()), "manga-$id").apply { mkdirs() }
        try {
            fun page(name: String, w: Int, h: Int) = File(dir, name).outputStream().use { out ->
                val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                image.eraseColor(Color.BLACK)
                image.compress(Bitmap.CompressFormat.JPEG, 90, out)
                image.recycle()
            }
            page("p0001.jpg", 30, 40)
            page("p0002.jpg", 80, 40)
            File(dir, "manifest.json").writeText(
                """{"status":"complete","sheetCount":2,"leavesPerSheet":1,"leafWidth":30,""" +
                    """"leafHeight":40,"leafSizesVary":true,"reversePages":true}""")
            val pdf = temp.newFile("manga.pdf").apply { writeText("trailer\n<</ID[<$id><$id>]>>\n") }

            val folder = requireNotNull(PageImages.find(pdf))
            assertTrue(folder.leafSizesVary)
            assertTrue(folder.reversed)
            val source = ImagesSource(folder, null, 0.75f)

            val wide = requireNotNull(source.decode(1, 60, 80))
            assertEquals(Rect(0, 25, 60, 55), wide.content)
            assertTrue(Color.red(wide.bitmap.getPixel(30, 10)) > 200)
            assertTrue(Color.red(wide.bitmap.getPixel(30, 40)) < 60)

            val tall = requireNotNull(source.decode(0, 60, 80))
            assertEquals(Rect(0, 0, 60, 80), tall.content)
        } finally {
            dir.deleteRecursively()
        }
    }
}
