package me.laumss.docucraft

import me.laumss.docucraft.host.*
import org.junit.Assert.*
import org.junit.Test

class HostElementsTest {
    class Trail(val uuid: String, val order: MutableList<String>) {
        companion object { const val TRAIL_TYPE_STROKE = 127 }
        val type = TRAIL_TYPE_STROKE
        @JvmField val stroke = Stroke()
        val contoursSrc = listOf(floatArrayOf(1f, 2f, 3f, 4f))
        fun recycle() { order.add("recycle$uuid") }
    }

    class Stroke {
        val points = intArrayOf(10, 15)
        @JvmField val penColor = 157
        val flagDraw = booleanArrayOf(true)
    }

    class App {
        val order = ArrayList<String>()
        fun readElementFromFile(path: String) = listOf(Trail("1", order), Trail("2", order))
        fun removeTrail(uuid: String) {
            order.add("remove$uuid")
            if (uuid == "1") error("evicted")
        }
    }

    @Test fun hostGettersFieldsAndEmptySentinelDecode() {
        val app = App()
        assertTrue(ElementFileResponse.read(app, "").isEmpty())
        val el = ElementFileResponse.read(app, "p").first()
        assertEquals(Element.TRAIL_TYPE_STROKE, el.type)
        assertEquals(157, el.stroke?.penColor)
        assertArrayEquals(floatArrayOf(10f,15f), el.stroke?.points, 0f)
        assertArrayEquals(floatArrayOf(1f,2f,3f,4f), el.contoursSrc?.single(), 0f)
    }

    @Test fun cacheEvictionStillRecyclesEveryElementInOrder() {
        val app = App()
        val elements = ElementFileResponse.read(app, "p")
        assertTrue(runCatching { ElementCacheRelease.release(app, elements) }.isFailure)
        assertEquals(listOf("remove1","recycle1","remove2","recycle2"), app.order)
    }

    class HostTrail(private val order: MutableList<String>) {
        companion object { const val TRAIL_TYPE_STROKE = 0 }
        val type = TRAIL_TYPE_STROKE
        fun getUUID() = "host-id"
        fun recycle() { order.add("recycle") }
    }

    class Both {
        val order = mutableListOf<String>()
        fun removeTrail(element: HostTrail) { order.add("element:" + element.getUUID()) }
        fun removeTrail(uuid: String) { order.add("uuid:$uuid") }
    }

    @Test fun sdkUppercaseUuidIsRemovedBeforeRecycle() {
        val app = App()
        val item = Element(HostTrail(app.order))
        ElementCacheRelease.release(app, listOf(item))
        assertEquals(listOf("removehost-id", "recycle"), app.order)
        assertEquals("host-id", item.uuid)
    }

    @Test fun elementOverloadIsPreferredWhenAvailable() {
        val app = Both()
        ElementCacheRelease.release(app, listOf(Element(HostTrail(app.order))))
        assertEquals(listOf("element:host-id", "recycle"), app.order)
    }

    class Broken(val uuid: String, private val order: MutableList<String>) {
        fun recycle() { order.add("recycle$uuid") }
    }

    class DamagedPage {
        val order = ArrayList<String>()
        fun readElementFromFile(path: String) =
            listOf(Trail("1", order), Broken("2", order), Trail("3", order))
        fun removeTrail(uuid: String) {
            order.add("remove$uuid")
            if (uuid == "2") error("evicted")
        }
    }

    @Test fun malformedMiddleEntryStillReturnsEveryRawBuffer() {
        val app = DamagedPage()
        val error = assertThrows(IllegalStateException::class.java) { ElementFileResponse.read(app, "p") }
        assertEquals("Host Element.type missing", error.message)
        assertEquals(listOf("remove1", "recycle1", "remove2", "recycle2", "remove3", "recycle3"), app.order)
        assertEquals(1, error.suppressed.size)
    }
}
