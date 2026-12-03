package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class DocumentBoundaryTest {
    private val width=144
    private val height=192
    private val corners=listOf(26 to 23,119 to 36,128 to 161,15 to 173)
    private fun synthetic():IntArray{
        val random=Random(14)
        return IntArray(width*height){index->
            val x=index%width;val y=index/width
            val inside=corners.indices.all{ i ->
                val (ax,ay)=corners[i];val (bx,by)=corners[(i+1)%4]
                (bx-ax)*(y-ay)-(by-ay)*(x-ax)>=0
            }
            if(inside){
                val shadow=(x*.18).toInt()
                val text=(y in 60..120 && y%8 in 0..1 && x in 48..98)
                (if(text)45 else 224-shadow)+random.nextInt(-7,8)
            }else 50+random.nextInt(-7,8)
        }
    }

    @Test fun detectsPerspectivePageUnderTextNoiseAndShadow(){
        val result=DocumentBoundary.detect(synthetic(),width,height)
        assertNotNull(result)
        result!!.zip(corners).forEach{(p,c)->
            assertTrue("corner x: "+p,abs(p.x-c.first.toFloat()/(width-1))<.04f)
            assertTrue("corner y: "+p,abs(p.y-c.second.toFloat()/(height-1))<.04f)
        }
    }

    /** Camera-like scenes: the paper and desk have overlapping luminance ranges,
     * and dark text / cast shadows cross the page. Global thresholding cannot isolate it. */
    private fun difficultPhoto(w:Int,h:Int,quad:List<Pair<Int,Int>>,seed:Int,contrast:Int=11):IntArray {
        val random=Random(seed)
        return IntArray(w*h){i->
            val x=i%w;val y=i/w
            val inside=quad.indices.all { n ->
                val (ax,ay)=quad[n];val (bx,by)=quad[(n+1)%4]
                (bx-ax)*(y-ay)-(by-ay)*(x-ax)>=0
            }
            val lighting=165+x*36/w-y*24/h
            val shadow=if(x+y/2>w*.68) 25 else 0
            // Simulated printed text with varying row lengths, and textured desk.
            val inset=quad.indices.all { n ->
                val (ax,ay)=quad[n];val (bx,by)=quad[(n+1)%4]
                val length=kotlin.math.hypot((bx-ax).toFloat(),(by-ay).toFloat())
                ((bx-ax)*(y-ay)-(by-ay)*(x-ax))/length>10f
            }
            val row=(y in h/4..h*3/4 && y%9 in 0..1 && x%13<10 && x<w*3/4)
            val texture=if(inside)0 else ((x*5+y*3)%13)-6
            (lighting-shadow+texture+if(inside)contrast-(if(inset&&row)90 else 0) else 0)
                .plus(random.nextInt(-4,5)).coerceIn(0,255)
        }
    }

    private fun assertDetected(w:Int,h:Int,quad:List<Pair<Int,Int>>,contrast:Int,seed:Int,tolerance:Float=.065f) {
        val result=DocumentBoundary.detect(difficultPhoto(w,h,quad,seed,contrast),w,h)
        assertNotNull("Failed to locate document with contrast $contrast",result)
        result!!.zip(quad).forEach { (p,c) ->
            assertTrue("x expected ${c.first.toFloat()/(w-1)}, got $p",abs(p.x-c.first.toFloat()/(w-1))<tolerance)
            assertTrue("y expected ${c.second.toFloat()/(h-1)}, got $p",abs(p.y-c.second.toFloat()/(h-1))<tolerance)
        }
    }

    @Test fun detectsLightPaperOnLightDeskWithCastShadow(){
        assertDetected(180,240,listOf(23 to 25,148 to 18,162 to 210,17 to 222),19,21)
    }

    @Test fun detectsPageFillingMostOfFrame(){
        assertDetected(180,240,listOf(4 to 8,172 to 4,175 to 232,5 to 235),35,29)
    }

    @Test fun detectsStrongPerspectiveWithoutRectangularBoundingBox(){
        assertDetected(180,240,listOf(59 to 20,136 to 45,169 to 211,14 to 220),24,18)
    }

    @Test fun rejectsRepeatingCheckerboardTexture(){
        val w=240;val h=180
        val image=IntArray(w*h){i-> if((i%w/15+i/w/15)%2==0)210 else 60}
        assertNull(DocumentBoundary.detect(image,w,h))
    }

    @Test fun rejectsUncorrelatedTexture(){
        val w=240;val h=180
        for(seed in listOf(232L,17L,193L,103L)){
            val noise=java.util.Random(seed)
            val image=IntArray(w*h){(130+noise.nextGaussian()*35).toInt().coerceIn(0,255)}
            assertNull("False document on random texture seed $seed",DocumentBoundary.detect(image,w,h))
        }
    }

    @Test fun rejectsUniformFrame(){
        assertNull(DocumentBoundary.detect(IntArray(width*height){110},width,height))
    }

    @Test fun rejectsRoundObject(){
        val image=IntArray(width*height){i ->
            val x=i%width-width/2;val y=i/width-height/2
            if(x*x+y*y<55*55)215 else 40
        }
        assertNull(DocumentBoundary.detect(image,width,height))
    }
}
