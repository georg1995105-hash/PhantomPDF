package pro.veor.phantompdf

import kotlin.math.hypot
import kotlin.math.abs

internal data class NormalizedPoint(val x:Float,val y:Float) {
    fun distance(other:NormalizedPoint) = hypot(x-other.x,y-other.y)
}
internal data class DocumentContour(val corners:List<NormalizedPoint>,val contrast:Int)

/** Largest connected document candidate, with conservative shape and boundary checks. */
internal fun detectDocument(luminance:IntArray,width:Int,height:Int,live:Boolean):DocumentContour? {
    if(width<8||height<8||luminance.size!=width*height)return null
    val hist=IntArray(256)
    for(v in luminance)hist[v.coerceIn(0,255)]++
    fun percentile(target:Int):Int {
        var count=0
        for(i in hist.indices){count+=hist[i];if(count>target)return i}
        return 255
    }
    val low=percentile(luminance.size/8)
    val high=percentile(luminance.size*7/8)
    if(high-low<(if(live)55 else 40)||high<125)return null
    val threshold=(low+high)/2
    val mask=BooleanArray(luminance.size)
    for(y in 1 until height-1)for(x in 1 until width-1) {
        val i=y*width+x
        mask[i]=luminance[i]>=threshold&&(
            (if(luminance[i-1]>=threshold)1 else 0)+
            (if(luminance[i+1]>=threshold)1 else 0)+
            (if(luminance[i-width]>=threshold)1 else 0)+
            (if(luminance[i+width]>=threshold)1 else 0)>=2)
    }
    val seen=BooleanArray(mask.size)
    val queue=IntArray(mask.size)
    var bestSize=0
    var best:IntArray?=null
    for(seed in mask.indices) {
        if(!mask[seed]||seen[seed])continue
        var head=0;var tail=1
        queue[0]=seed;seen[seed]=true
        while(head<tail) {
            val i=queue[head++];val x=i%width;val y=i/width
            fun visit(n:Int) {if(mask[n]&&!seen[n]){seen[n]=true;queue[tail++]=n}}
            if(x>0)visit(i-1);if(x+1<width)visit(i+1)
            if(y>0)visit(i-width);if(y+1<height)visit(i+width)
        }
        if(tail>bestSize) {bestSize=tail;best=queue.copyOf(tail)}
    }
    val pixels=best?:return null
    val fraction=bestSize.toFloat()/mask.size
    if(fraction<(if(live).13f else .10f)||fraction>(if(live).88f else .96f))return null
    fun point(i:Int)=NormalizedPoint((i%width+.5f)/width,(i/width+.5f)/height)
    val corners=listOf(
        point(pixels.minByOrNull{(it%width).toFloat()/width+(it/width).toFloat()/height}?:return null),
        point(pixels.maxByOrNull{(it%width).toFloat()/width-(it/width).toFloat()/height}?:return null),
        point(pixels.maxByOrNull{(it%width).toFloat()/width+(it/width).toFloat()/height}?:return null),
        point(pixels.minByOrNull{(it%width).toFloat()/width-(it/width).toFloat()/height}?:return null)
    )
    if(live&&corners.any{it.x<.035f||it.x>.965f||it.y<.035f||it.y>.965f})return null
    if(corners.indices.any{corners[it].distance(corners[(it+1)%4])<.20f})return null
    val crosses=corners.indices.map{i->
        val a=corners[i];val b=corners[(i+1)%4];val c=corners[(i+2)%4]
        (b.x-a.x)*(c.y-b.y)-(b.y-a.y)*(c.x-b.x)
    }
    if(!crosses.all{it>.005f}&&!crosses.all{it<-.005f})return null
    val area=abs(corners.indices.sumOf{i->
        val a=corners[i];val b=corners[(i+1)%4];(a.x*b.y-a.y*b.x).toDouble()
    }).toFloat()/2f
    if(area<.12f||area>.96f||fraction/area<.60f)return null
    return DocumentContour(corners,high-low)
}
