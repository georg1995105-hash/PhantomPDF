package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class ScanGeometryTest {
    @Test fun uniformFrameIsNotDocument() {
        assertNull(detectDocument(IntArray(96*96){180},96,96,true))
    }
    @Test fun detectsBrightRectWithinFrame() {
        val pixels=IntArray(96*96){30}
        for(y in 16..79)for(x in 20..75)pixels[y*96+x]=220
        val contour=detectDocument(pixels,96,96,true)
        assertNotNull(contour)
        val c=contour!!.corners
        assertEquals(4,c.size)
        assertTrue(c[0].x in .19f.. .25f && c[0].y in .15f.. .20f)
        assertTrue(c[2].x in .73f.. .80f && c[2].y in .79f.. .85f)
        assertTrue(contour.contrast>100)
    }
    @Test fun clippedPageDoesNotAutoCapture() {
        val pixels=IntArray(96*96){30}
        for(y in 0..75)for(x in 10..85)pixels[y*96+x]=240
        assertNull(detectDocument(pixels,96,96,true))
    }
    @Test fun badDimensionsRejected() {
        assertNull(detectDocument(IntArray(5),96,96,true))
    }

    @Test fun ignoresDisconnectedBrightNoise() {
        val p=IntArray(96*96){30}
        for(y in 16..79)for(x in 20..75)p[y*96+x]=220
        for(y in 3..6)for(x in 3..6)p[y*96+x]=255
        val c=detectDocument(p,96,96,true)!!.corners
        assertTrue(c[0].x>.19f&&c[0].y>.15f)
    }
    @Test fun detectsCompactCard() {
        val p=IntArray(96*96){30}
        for(y in 30..63)for(x in 25..70)p[y*96+x]=240
        assertNotNull(detectDocument(p,96,96,true))
    }
}
