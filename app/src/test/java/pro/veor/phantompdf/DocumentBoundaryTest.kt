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
