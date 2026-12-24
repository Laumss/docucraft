package me.laumss.docucraft

import me.laumss.docucraft.print.InkColorRemap
import org.junit.Assert.*
import org.junit.Test

class InkColorRemapTest {
    private val choices = intArrayOf(1, 2, 3)
    @Test fun vectorAndRasterShareGrayAnchorsAndExcludeWhiteInk() {
        assertEquals(listOf(0,0,1,1,2,2,-1,-1), listOf(0,77,78,178,179,229,230,254)
            .map(InkColorRemap::bucketForGray))
        for (anchor in listOf(0,157,201)) {
            assertEquals(InkColorRemap.mappedTarget(anchor, choices),
                InkColorRemap.remapPixel(0xff000000.toInt() or (anchor * 0x010101), choices))
        }
        assertNull(InkColorRemap.mappedTarget(254, choices))
        assertNull(InkColorRemap.mappedTarget(0, intArrayOf(99)))
    }

    @Test fun preserveColorAlphaAndUnassignedBuckets() {
        listOf(0xffa00000.toInt(), 0x1f000000, -1).forEach {
            assertEquals(it, InkColorRemap.remapPixel(it, choices))
        }
        assertEquals(0xff000000.toInt(), InkColorRemap.remapPixel(0xff000000.toInt(), intArrayOf(0)))
    }
}
