package me.laumss.docucraft

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import com.facebook.react.bridge.BridgeReactContext
import me.laumss.docucraft.grid.PageGridCache
import me.laumss.docucraft.grid.PageGridPanel
import me.laumss.docucraft.grid.PageImages
import me.laumss.docucraft.grid.PageSource
import me.laumss.docucraft.grid.Thumb
import me.laumss.docucraft.host.PanelHost
import me.laumss.docucraft.host.PanelSurfaceHost
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class, qualifiers = "w768dp-h1024dp-xhdpi")
class PageGridPanelTest {
    private val ctx = BridgeReactContext(RuntimeEnvironment.getApplication())
    private val host = PanelSurfaceHost(ctx, {}) { _, _, _ -> error("Unexpected panel") }

    private fun fakeDoc(aspect: Float, pages: Int = 20, reversed: Boolean = false): PageGridCache.Doc {
        val source = object : PageSource {
            override val id = "fake-$aspect-$reversed"
            override val pageCount = pages
            override val aspect = aspect
            override val complete = true
            override val reversed = reversed
            override val kind = "test"
            override val outline = emptyList<PageImages.Chapter>()
            override fun decode(page: Int, width: Int, height: Int): Thumb? = null
        }
        return PageGridCache.Doc("/tmp/fake.pdf", "1|100", source)
    }

    @After fun after() {
        host.invalidate()
    }

    @Test fun portraitDocInLandscapeLocksTo4x2AndBlocksPinchZoom() {
        val portraitDoc = fakeDoc(aspect = 0.75f)
        val landscapeDoc = fakeDoc(aspect = 1.333f)

        // Portrait doc in landscape viewport -> fixed 4x2 (8 per screen).
        assertTrue(PageGridCache.isFixedLandscapeGrid(2560, 1920, portraitDoc))
        assertEquals(PageGridCache.LANDSCAPE_4X2, PageGridCache.layoutFor(ctx, 2560, 1920, portraitDoc))
        val landSpec = PageGridCache.spec(ctx, 2560, 1920, portraitDoc, PageGridCache.layoutFor(ctx, 2560, 1920, portraitDoc))!!
        assertEquals(4, landSpec.columns)
        assertEquals(2, landSpec.rows)
        assertEquals(8, landSpec.perScreen)

        // Portrait doc in portrait viewport -> not locked (normal default layout).
        assertFalse(PageGridCache.isFixedLandscapeGrid(1920, 2560, portraitDoc))
        assertEquals(PageGridCache.defaultLayout(ctx), PageGridCache.layoutFor(ctx, 1920, 2560, portraitDoc))

        // Landscape doc in landscape viewport -> not locked.
        assertFalse(PageGridCache.isFixedLandscapeGrid(2560, 1920, landscapeDoc))
        assertEquals(PageGridCache.defaultLayout(ctx), PageGridCache.layoutFor(ctx, 2560, 1920, landscapeDoc))

        // In PageGridPanel, pinch/spread zoom is completely ignored for portrait doc in landscape viewport.
        val panel = PageGridPanel(ctx, host, PanelHost.DOCUMENT)
        val root = mount(panel)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(2560, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 2560, 1920)
        setField(panel, "doc", portraitDoc)
        val spec = callInstanceMethod<PageGridCache.Spec?>(panel, "currentSpec")!!
        assertEquals(4, spec.columns)
        assertEquals(2, spec.rows)
        val startLevel = getField<Int>(panel, "level")
        // Pinch out (+1) and pinch in (-1) must neither change level nor close the panel.
        callInstanceMethod<Unit>(
            panel, "zoom",
            ClassParameter.from(Int::class.javaPrimitiveType, 1),
            ClassParameter.from(Float::class.javaPrimitiveType, 500f),
            ClassParameter.from(Float::class.javaPrimitiveType, 500f),
        )
        callInstanceMethod<Unit>(
            panel, "zoom",
            ClassParameter.from(Int::class.javaPrimitiveType, -1),
            ClassParameter.from(Float::class.javaPrimitiveType, 500f),
            ClassParameter.from(Float::class.javaPrimitiveType, 500f),
        )
        assertEquals(startLevel, getField<Int>(panel, "level"))
        assertNotNull(getField<View?>(panel, "rootView"))
    }

    @Test fun reversedDocMapsLogicalDisplayPagesToPhysicalPages() {
        val rev = fakeDoc(aspect = 0.75f, pages = 10, reversed = true)
        assertTrue(rev.reversed)
        assertEquals(9, rev.physicalPage(0))
        assertEquals(0, rev.physicalPage(9))
        assertEquals(6, rev.physicalPage(3))
        assertEquals(0, rev.displayPage(9))
        assertEquals(9, rev.displayPage(0))

        val fwd = fakeDoc(aspect = 0.75f, pages = 10, reversed = false)
        assertFalse(fwd.reversed)
        assertEquals(0, fwd.physicalPage(0))
        assertEquals(9, fwd.physicalPage(9))
    }
}
