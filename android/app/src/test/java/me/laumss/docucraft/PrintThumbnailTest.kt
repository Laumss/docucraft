package me.laumss.docucraft

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.widget.FrameLayout
import com.facebook.react.bridge.BridgeReactContext
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import me.laumss.docucraft.grid.*
import me.laumss.docucraft.host.*
import me.laumss.docucraft.ui.picker.HcPagePickerCell
import me.laumss.docucraft.ui.print.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrintThumbnailTest {
    @Test fun landscapeCellFitsWideAndTallPagesWithoutCropping() {
        val ctx = RuntimeEnvironment.getApplication()
        val geometry = me.laumss.docucraft.ui.picker.PagePickerGridGeometry.fit(
            1920, 1080, 4, 3, HcPagePickerCell.inset(ctx), HcPagePickerCell.footerHeight(ctx),
            HcPagePickerCell.bottomInset(ctx), HcPagePickerCell.topInset(ctx))
        val cell = HcPagePickerCell(ctx, geometry, "1")
        fun exact(n: Int) = android.view.View.MeasureSpec.makeMeasureSpec(n, android.view.View.MeasureSpec.EXACTLY)
        cell.measure(exact(480), exact(360))
        cell.layout(0, 0, 480, 360)
        val view = cell.image
        assertEquals(480 - 2 * HcPagePickerCell.inset(ctx), view.width)
        assertTrue(view.bottom <= cell.pageLabel.top)
        val w = view.width - view.paddingLeft - view.paddingRight
        val h = view.height - view.paddingTop - view.paddingBottom
        for ((x, y) in listOf(400 to 200, 200 to 400)) {
            val bitmap = Bitmap.createBitmap(x, y, Bitmap.Config.ARGB_8888)
            view.setImageBitmap(bitmap)
            val rect = android.graphics.RectF(view.drawable.bounds)
            view.imageMatrix.mapRect(rect)
            val scale = minOf(w.toFloat() / x, h.toFloat() / y)
            assertEquals(x * scale, rect.width(), 1f)
            assertEquals(y * scale, rect.height(), 1f)
            assertEquals(w / 2f, rect.centerX(), 1f)
            assertEquals(h / 2f, rect.centerY(), 1f)
            view.setImageDrawable(null)
            bitmap.recycle()
        }
    }

    @Test fun busyHostStillDeliversCachedNoteAndPdf() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val root = FrameLayout(controller.get())
        controller.get().setContentView(root)
        val called = mutableListOf<String>()
        val thumbs = PrintThumbnails(host) { path, _, _, _, _, _ -> called.add(File(path).name) }
        val cache = ThumbnailStore(ctx.cacheDir.path)
        val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        try {
            val waiting = android.widget.ImageView(root.context)
            root.addView(waiting)
            thumbs.load(PrintSource(File(ctx.filesDir, "busy.note").path, 1, 0), 0, waiting, 128)
            val views = listOf("first.note", "second.pdf").map { name ->
                val file = PrintSource(File(ctx.filesDir, name).path, 1, 0)
                ThumbnailCodec.write(image, cache.pageFile(file.path, 0, file.pdf, 128))
                android.widget.ImageView(root.context).also {
                    root.addView(it)
                    thumbs.load(file, 0, it, 128)
                }
            }
            shadowOf(Looper.getMainLooper()).idle()
            val executor = getStaticField<ExecutorService>(PrintThumbnails::class.java, "io")
            repeat(3) { drain(executor) }
            assertTrue(thumbs.hasVisibleWork)
            assertEquals(listOf("busy.note"), called)
            views.forEach { assertNotNull(it.drawable) }
        } finally {
            image.recycle()
            thumbs.invalidate()
            controller.pause().stop().destroy()
            host.invalidate()
        }
    }

    @Test fun timeoutAdvancesQueueAndLateCallbackCannotReplaceNewPage() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val root = FrameLayout(controller.get())
        controller.get().setContentView(root)
        val cache = ThumbnailStore(ctx.cacheDir.path)
        val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        val calls = mutableListOf<Pair<File, (Boolean, String) -> Unit>>()
        val thumbs = PrintThumbnails(host) { _, _, path, _, _, done -> calls.add(File(path) to done) }
        val io = getStaticField<ExecutorService>(PrintThumbnails::class.java, "io")
        val pdf = getStaticField<ExecutorService>(PrintThumbnails::class.java, "pdf")
        val main = shadowOf(Looper.getMainLooper())
        val note = PrintSource(File(ctx.filesDir, "slow.note").path, 1, 0)
        val doc = PrintSource(File(ctx.filesDir, "test.pdf").path, 1, 0)
        val view = android.widget.ImageView(root.context)
        root.addView(view)
        try {
            thumbs.load(note, 0, view, 128)
            main.idle()
            drain(io)
            assertEquals(1, calls.size)
            ThumbnailCodec.write(image, cache.pageFile(doc.path, 0, false, 128))
            thumbs.load(doc, 0, view, 128)
            main.idle()
            drain(io)
            drain(pdf)
            val base = view.drawable
            assertNotNull(base)
            assertEquals(1, calls.size)
            // The test ReactContext has no native queue for the unrelated 3 s page-grid poll.
            callInstanceMethod<Unit>(host, "stopPageGridWarmup")
            main.idleFor(13, TimeUnit.SECONDS)
            assertEquals(2, calls.size)
            calls.first().first.writeBytes(ThumbnailCodec.encode(image))
            calls.first().second(true, "")
            main.idle()
            drain(io)
            assertSame(base, view.drawable)
            assertFalse(calls.first().first.exists())
            calls.last().second(false, "cache busy")
            main.idle()
            drain(io)
            assertSame(base, view.drawable)
            assertFalse(thumbs.hasVisibleWork)
            assertFalse(cache.pageFile(doc.path, 0, true, 128).exists())
            thumbs.load(doc, 0, view, 128)
            main.idle()
            drain(io)
            drain(pdf)
            assertEquals(3, calls.size)
            image.eraseColor(Color.WHITE)
            calls.last().first.writeBytes(ThumbnailCodec.encode(image))
            calls.last().second(true, "")
            main.idle()
            drain(io)
            assertFalse(thumbs.hasVisibleWork)
            assertTrue(cache.pageFile(doc.path, 0, true, 128).length() > 0)
            assertEquals(Color.WHITE, (view.drawable as android.graphics.drawable.BitmapDrawable).bitmap.getPixel(10, 10))
        } finally {
            image.recycle()
            thumbs.invalidate()
            controller.pause().stop().destroy()
            host.invalidate()
        }
    }

    @Test fun printPickerKeepsThreeRowsOfFourAndPaginatesTheRemainder() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val root = FrameLayout(controller.get())
        controller.get().setContentView(root)
        // This test exercises pagination without the device's native thumbnail renderer.
        val thumbs = PrintThumbnails(host) { _, _, _, _, _, _ -> }
        val file = PrintSource("sample.note", 32, 0)
        val section = PrintSourceSection(ctx, root, false, thumbs, {}, {}, listOf(file), android.widget.TextView(ctx))
        root.addView(section.view)
        try {
            section.show(file)
            shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS)
            val grid = getField<android.widget.LinearLayout>(section, "grid")
            val cells = getField<Map<Int, HcPagePickerCell>>(section, "visible")
            assertEquals(3, grid.childCount)
            for (i in 0..2) assertEquals(4, (grid.getChildAt(i) as android.widget.LinearLayout).childCount)
            assertEquals((0..11).toSet(), cells.keys)
            cells.getValue(11).performClick()
            callInstanceMethod<Unit>(section, "moveTo", ClassParameter.from(Int::class.javaPrimitiveType, 2))
            assertEquals((24..31).toSet(), cells.keys)
            assertEquals(setOf(0, 11), file.selected)
        } finally {
            thumbs.invalidate()
            section.destroy()
            controller.pause().stop().destroy()
            host.invalidate()
        }
    }

    @Test fun notePickerLoadsAllThreeCachedPagesAfterBecomingVisible() {
        val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
        val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }
        val file = PrintSource(File(ctx.filesDir, "picker.note").path, 3, 0)
        val cache = ThumbnailStore(ctx.cacheDir.path)
        val image = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        for (page in 0..2) for (width in 128..512 step 64)
            ThumbnailCodec.write(image, cache.pageFile(file.path, page, false, width))
        image.recycle()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val thumbs = PrintThumbnails(host)
        val section = PrintSourceSection(ctx, root, false, thumbs, {}, {}, listOf(file), android.widget.TextView(ctx))
        root.addView(section.view)
        activity.setContentView(root)
        val main = shadowOf(Looper.getMainLooper())
        val cells = getField<Map<Int, HcPagePickerCell>>(section, "visible")
        try {
            section.show(file)
            main.idleFor(80, TimeUnit.MILLISECONDS)
            assertEquals(3, cells.size)
            val executor = getStaticField<ExecutorService>(PrintThumbnails::class.java, "io")
            // Drain cache reads and UI deliveries.
            repeat(4) { drain(executor) }
            cells.forEach { (index, cell) ->
                assertTrue(cell.image.width > 0 && cell.image.height > 0)
                assertNotNull("page $index", cell.image.drawable)
            }
        } finally {
            thumbs.invalidate()
            section.destroy()
            controller.pause().stop().destroy()
            host.invalidate()
        }
    }
}
