package me.laumss.docucraft

import android.app.Application
import java.io.File
import java.io.IOException
import java.nio.file.Files
import me.laumss.docucraft.convert.DocConverter
import me.laumss.docucraft.grid.PageImages
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class PageImageCleanupTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun abandonedRunningAndBrokenManifestsCanBeCleared() {
        for ((index, manifest) in listOf("""{"status":"running","sheetCount":0}""", "{", null).withIndex()) {
            val id = index.toString().repeat(32)
            val dir = temp.newFolder("output-$id")
            if (manifest != null) dir.resolve("manifest.json").writeText(manifest)
            val saved = PageImages.Saved(dir, id, "output", 0, 0L, true, 0L)
            assertTrue(PageImages.delete(saved))
            assertFalse(dir.exists())
        }
    }

    @Test fun nextBatchOnlyRemovesAbandonedPageCaches() {
        val root = temp.newFolder("pages")
        val id = "a".repeat(32)
        val valid = root.resolve("book-$id").apply { mkdir() }
        valid.resolve("manifest.json").writeText("""{"status":"complete","sheetCount":3}""")
        val pdf = temp.newFile("book.pdf").apply { writeText("original") }
        val unknown = root.resolve("other").apply { mkdir() }
        val abandoned = root.resolve(".pending-123").apply { mkdir() }
        val link = abandoned.resolve("outside")
        Files.createSymbolicLink(link.toPath(), pdf.toPath())
        val broken = listOf("""{"status":"running","sheetCount":0}""",
            """{"status":"incomplete","sheetCount":2}""", """{"status":"complete","sheetCount":0}""",
            "{", null).mapIndexed { n, manifest ->
            root.resolve("book-" + n.toString().repeat(32)).apply {
                mkdir()
                if (manifest != null) resolve("manifest.json").writeText(manifest)
            }
        }
        assertTrue(PageImages.list(root).none { it.running })
        assertEquals(5, PageImages.cleanupFailed(root).size)
        assertTrue(broken.none { it.exists() })
        assertFalse(abandoned.exists())
        assertTrue(valid.isDirectory)
        assertTrue(unknown.isDirectory)
        assertEquals("original", pdf.readText())
        assertTrue(PageImages.cleanupFailed(root).isEmpty())
    }

    @Test fun liveStagingIsProtectedUntilConversionExits() {
        val root = temp.newFolder("pages")
        val options = JSONObject().put("pageImageDir", root.path)
        val dest = temp.root.resolve("sample.pdf")
        var stage: File? = null
        assertThrows(IOException::class.java) {
            DocConverter.publish(dest, options, { false }) { _, scoped ->
                val dir = File(scoped.getString("pageImageDir"))
                stage = dir
                dir.resolve("partial").writeText("saving")
                val live = PageImages.list(root).single()
                assertTrue(live.running)
                assertEquals("sample", live.name)
                val stale = PageImages.Saved(dir, live.id, live.name, 0, 0L, false, 0L)
                assertFalse(PageImages.delete(stale))
                assertTrue(PageImages.cleanupFailed(root).isEmpty())
                assertEquals("saving", dir.resolve("partial").readText())
                throw IOException("interrupted")
            }
        }
        assertFalse(dest.exists())
        val abandoned = requireNotNull(stage)
        assertFalse(abandoned.exists())
        abandoned.mkdir()
        assertFalse(PageImages.list(root).single().running)
        PageImages.cleanupFailed(root)
        assertFalse(abandoned.exists())
    }
}
