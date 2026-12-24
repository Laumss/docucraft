package me.laumss.docucraft

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import me.laumss.docucraft.host.Element
import me.laumss.docucraft.host.NoteLayers
import me.laumss.docucraft.print.VectorPageRenderer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PageLayersTest {
    @get:Rule val files = TemporaryFolder()

    private fun image(color: Int): String {
        val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return files.newFile().also { file ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }.path
    }

    private fun ink(left: Float, right: Float, color: Int, marker: Boolean, layer: Int = 0) =
        Element(object {
            val layerNum = layer
            val type = Element.TRAIL_TYPE_STROKE
            val stroke = object {
                val penType = if (marker) 11 else 10
                val penColor = color
            }
            val contoursSrc = listOf(floatArrayOf(left, 0f, right, 0f, right, 40f, left, 40f))
        })

    private fun picture(path: String, layer: Int = 0) = Element(object {
        val type = Element.TRAIL_TYPE_PICTURE
        val layerNum = layer
        val picture = object {
            val picturePath = path
            val rect = object {
                val left = 15f
                val right = 30f
                val top = 0f
                val bottom = 40f
            }
        }
    })

    private val elements get() = listOf(
        ink(22f, 40f, 210, false), picture(image(Color.BLUE)),
        ink(2f, 40f, 128, true), ink(10f, 40f, 128, true, 1),
    )

    private fun checkNote(bitmap: Bitmap) {
        assertEquals(Color.BLACK, bitmap.getPixel(0, 20))
        assertEquals(Color.rgb(128, 128, 128), bitmap.getPixel(5, 20))
        assertEquals(bitmap.getPixel(5, 20), bitmap.getPixel(12, 20))
        assertEquals(Color.BLUE, bitmap.getPixel(18, 20))
        assertEquals(Color.rgb(210, 210, 210), bitmap.getPixel(25, 20))
        assertEquals(Color.rgb(210, 210, 210), bitmap.getPixel(35, 20))
    }

    @Test fun bitmapMarkersCoverTemplateOnly() {
        checkNote(VectorPageRenderer.render(elements, 40, 40, image(Color.BLACK), 40))
    }

    @Test fun vectorMarkersCoverTemplateOnly() {
        val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        VectorPageRenderer.drawVectorPage(Canvas(bitmap), elements, 40, 40, image(Color.BLACK))
        checkNote(bitmap)
    }

    @Test fun documentMarkersBlendOnceBeforeHandwritingAndImages() {
        val background = image(Color.rgb(200, 200, 200))
        val vector = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        VectorPageRenderer.drawVectorPage(Canvas(vector), elements, 40, 40, background, document = true)
        val bitmap = VectorPageRenderer.render(elements, 40, 40, background, 40, document = true)
        for (page in listOf(vector, bitmap)) {
            assertEquals(Color.rgb(100, 100, 100), page.getPixel(5, 20))
            assertEquals(page.getPixel(5, 20), page.getPixel(12, 20))
            assertEquals(Color.BLUE, page.getPixel(18, 20))
            assertEquals(Color.rgb(210, 210, 210), page.getPixel(35, 20))
        }
    }

    private data class Layer(val layerId: Int, val isVisible: Boolean, val isAllowUp: Boolean = false,
                             val isAllowDown: Boolean = false)

    @Test fun hiddenLayersAreExcludedAndVisibleLayersKeepInternalOrder() {
        val layers = NoteLayers.read(listOf(Layer(1, true), Layer(0, false), Layer(3, true), Layer(-1, false)))
        val top = ink(0f, 40f, 90, false, 1)
        val bottom = ink(0f, 40f, 180, false, 3)
        val last = ink(0f, 40f, 100, false, 1)
        assertEquals(false, layers.templateVisible)
        assertEquals(listOf(bottom, top, last), layers.visibleElements(listOf(
            top, picture("hidden"), ink(0f, 40f, 128, true), last, bottom,
            Element(object { val type = Element.TRAIL_TYPE_LINK; val layerNum = 0 }),
        )))
    }

    @Test fun bottomFirstHostOrderIsRecognizedFromMoveFlags() {
        val layers = NoteLayers.read(listOf(
            Layer(-1, true), Layer(1, true, isAllowUp = true), Layer(3, true, isAllowDown = true),
        ))
        val top = ink(0f, 40f, 90, false, 3)
        val bottom = ink(0f, 40f, 180, false, 1)
        assertEquals(true, layers.templateVisible)
        assertEquals(listOf(bottom, top), layers.visibleElements(listOf(top, bottom)))
    }

    @Test fun pictureFallbackUsesItsOwnLayer() {
        val rendered = VectorPageRenderer.render(
            listOf(picture("", 3)), 40, 40, "", 40,
            layerPreviews = mapOf(0 to image(Color.RED), 3 to image(Color.GREEN)),
        )
        assertEquals(Color.GREEN, rendered.getPixel(18, 20))
    }

    @Test fun textFrameAbovePictureButBelowWriting() {
        val text = Element(object {
            val type = Element.TRAIL_TYPE_TEXT
            val textBox = object {
                val textContentFull = "x"
                val textFrameStyle = 2
                val textFrameFillColor = 77
                val textRect = object {
                    val left = 10f
                    val top = 0f
                    val right = 35f
                    val bottom = 40f
                }
            }
        })
        val page = VectorPageRenderer.render(listOf(text) + elements, 40, 40, "", 40)
        assertEquals(Color.rgb(77, 77, 77), page.getPixel(16, 20))
        assertEquals(Color.rgb(210, 210, 210), page.getPixel(25, 20))
    }

    @Test fun topMarkerReplacesLowerColorEvenAcrossLayers() {
        val layers = NoteLayers.read(listOf(Layer(0, true), Layer(3, true), Layer(-1, true)))
        val marks = layers.visibleElements(listOf(
            ink(0f, 25f, 190, true, 0), ink(10f, 40f, 80, true, 3),
        ))
        val page = VectorPageRenderer.render(marks, 40, 40, "", 80)
        assertEquals(Color.rgb(190, 190, 190), page.getPixel(40, 40))
        assertEquals(Color.rgb(80, 80, 80), page.getPixel(60, 40))
    }

    @Test(expected = IllegalStateException::class)
    fun missingLayersMustNotExposeHiddenInk() {
        NoteLayers.read(emptyList<Any>())
    }
}
