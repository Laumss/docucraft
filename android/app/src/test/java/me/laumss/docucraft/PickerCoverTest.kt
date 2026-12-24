package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import me.laumss.docucraft.ui.picker.PickerCovers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PickerCoverTest {
    private val ctx = RuntimeEnvironment.getApplication()
    private fun load(file: File) = PickerCovers.load(ctx, file.path, 180, 240)

    @Test fun ebookAndFontCardsRequestPreviews() {
        for (ext in listOf("mobi", "AZW3", "kf8", "prc", "docx", "txt", "md", "markdown", "ttf", "ttc", "otf", "otc"))
            assertTrue(ext, PickerCovers.supports(ext))
    }

    @Test fun wordUsesEmbeddedThumbnailAndIgnoresBodyImages() {
        val doc = File(ctx.filesDir, "example.docx")
        ZipOutputStream(doc.outputStream()).use { zip ->
            for ((name, color) in listOf("word/media/image1.png" to Color.BLACK, "docProps/thumbnail.png" to Color.RED)) {
                zip.putNextEntry(ZipEntry(name))
                val image = Bitmap.createBitmap(360, 480, Bitmap.Config.ARGB_8888)
                image.eraseColor(color)
                image.compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
        val cover = load(doc)
        assertNotNull(cover)
        assertEquals(Color.RED, cover!!.getPixel(80, 100))
        assertTrue(cover.width <= 180 && cover.height <= 240)
    }

    @Test fun wordResolvesPackageThumbnailRelationship() {
        val doc = File(ctx.filesDir, "linked.docx")
        ZipOutputStream(doc.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("_rels/.rels"))
            zip.write("""<Relationships>
                <Relationship Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/thumbnail"
                    Target="/previews/front%20page.png" Id="rId1"/>
                </Relationships>""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("previews/front page.png"))
            val image = Bitmap.createBitmap(180, 240, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.BLUE)
            image.compress(Bitmap.CompressFormat.PNG, 100, zip)
            zip.closeEntry()
        }
        assertEquals(Color.BLUE, load(doc)!!.getPixel(80, 100))
    }

    @Test fun plainTextCardShowsStructureWithoutReproducingTheOpeningWords() {
        fun card(dir: String, body: String): Bitmap? {
            val file = File(File(ctx.filesDir, dir).apply { mkdirs() }, "Notes.txt")
            file.writeText(body)
            return load(file)
        }
        val a = card("a", "Private note\nMore content")
        assertNotNull(a)
        assertTrue(a!!.sameAs(card("b", "Another note\nLess content")))
        assertFalse(a.sameAs(card("c", "Short\n\nMore content\nExtra details")))
    }

    @Test fun fontCardsRenderActualGlyphsAndRejectDamagedFiles() {
        val bad = File(ctx.filesDir, "broken.ttf").apply { writeText("not a font") }
        assertNull(load(bad))
        val dir = File(requireNotNull(System.getProperty("robolectric.nativeruntime.fontdir")))
        val regular = load(File(dir, "Roboto-Regular.ttf"))
        val italic = load(File(dir, "Roboto-Italic.ttf"))
        assertNotNull(regular)
        assertNotNull(italic)
        assertFalse(regular!!.sameAs(italic))
    }
}
