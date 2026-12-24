package me.laumss.docucraft

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import me.laumss.docucraft.grid.HcPagePickerPager
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class,manifest=Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageLabelTest {
    @Test fun pageCountIsVisibleBetweenTheNavigationArrows() {
        val pager = HcPagePickerPager(RuntimeEnvironment.getApplication()) {}
        pager.update(22,450)
        pager.measure(View.MeasureSpec.makeMeasureSpec(1000,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120,View.MeasureSpec.EXACTLY))
        pager.layout(0,0,1000,120)
        val image = Bitmap.createBitmap(1000,120,Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.WHITE)
        pager.draw(Canvas(image))
        assertTrue((470..530).any { x -> (0..119).any { y -> Color.red(image.getPixel(x,y)) < 200 } })
        image.recycle()
    }

    @Test fun navigationButtonsDrawAtBothEndsAndRespectPageLimits() {
        val clicks = mutableListOf<Int>()
        val pager = HcPagePickerPager(RuntimeEnvironment.getApplication()) { clicks.add(it) }
        val nav = pager.getChildAt(0) as android.view.ViewGroup
        val buttons = (0 until nav.childCount).map(nav::getChildAt).filter { it.isClickable }
        org.junit.Assert.assertEquals(4, buttons.size)
        fun darkest(button: View): Int {
            val image = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.WHITE)
                button.draw(Canvas(image))
                return (0 until image.width).minOf { x ->
                    (0 until image.height).minOf { y -> Color.red(image.getPixel(x,y)) }
                }
            } finally { image.recycle() }
        }
        pager.update(0, 7)
        pager.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
        pager.layout(0, 0, 1000, 120)
        assertTrue(darkest(buttons.first()) in 100..220)
        assertTrue(darkest(buttons.last()) < 100)
        buttons.forEach { it.performClick() }
        pager.update(6, 7)
        assertTrue(darkest(buttons.last()) in 100..220)
        assertTrue(darkest(buttons.first()) < 100)
        buttons.forEach { it.performClick() }
        org.junit.Assert.assertEquals(listOf(1,6,0,5), clicks)
    }

    @Test fun selectionMarkIsVisibleOverPageThumbnailsAndStaysInBounds() {
        val image = Bitmap.createBitmap(96,96,Bitmap.Config.ARGB_8888)
        try {
            fun draw(checked: Boolean): Int {
                image.eraseColor(Color.GRAY)
                me.laumss.docucraft.ui.widgets.HcSelectionArtwork.draw(
                    Canvas(image), checked, android.graphics.RectF(16f,16f,80f,80f))
                org.junit.Assert.assertEquals(Color.GRAY, image.getPixel(14,45))
                return (16..79).sumOf { x -> (16..79).count { y -> Color.red(image.getPixel(x,y)) < 90 } }
            }
            val outline = draw(false)
            assertTrue(outline > 100)
            assertTrue(draw(true) > outline + 200)
        } finally { image.recycle() }
    }
}
