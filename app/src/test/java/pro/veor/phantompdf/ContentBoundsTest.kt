package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class ContentBoundsTest {
    private val white=0xFFFFFFFF.toInt()
    private val black=0xFF202020.toInt()
    @Test fun fitsInkWithoutRemovingSafetyBorder() {
        val pixels=IntArray(100*160){white}
        for(y in 30..129)for(x in 20..79)pixels[y*100+x]=black
        val b=whiteMarginBounds(pixels,100,160)!!
        assertTrue(b.left<.2f&&b.right>.8f)
        assertTrue(b.top<.1875f&&b.bottom>.8125f)
        val z=contentFitZoom(300f,480f,300f,480f,b)
        assertTrue(z>1.2f&&z<=2.5f)
        assertTrue(z*b.width<=1.0001f&&z*b.height<=1.0001f)
    }
    @Test fun whitePageAndFullBleedAreNotCropped() {
        assertNull(whiteMarginBounds(IntArray(10000){white},100,100))
        assertNull(whiteMarginBounds(IntArray(10000){black},100,100))
    }
    @Test fun retainsPeripheralMarks() {
        val pixels=IntArray(10000){white}
        for(y in 20..79)for(x in 20..79)pixels[y*100+x]=black
        pixels[50*100]=black
        val b=whiteMarginBounds(pixels,100,100)!!
        assertEquals(0f,b.left,0f)
    }
    @Test fun invalidDimensionsUseOriginalSize() {
        assertNull(whiteMarginBounds(IntArray(5),100,100))
        assertEquals(1f,contentFitZoom(0f,100f,100f,100f,ContentBounds(0f,0f,1f,1f)),0f)
    }
}
