package pro.veor.phantompdf

import kotlin.math.hypot

internal data class NormalizedPoint(val x:Float,val y:Float) {
    fun distance(other:NormalizedPoint) = hypot(x-other.x,y-other.y)
}
internal data class DocumentContour(val corners:List<NormalizedPoint>,val contrast:Int)

/** Conservative bright-paper heuristic. Never interprets low-contrast frames as a document. */
internal fun detectDocument(luminance:IntArray,width:Int,height:Int,live:Boolean):DocumentContour? {
    if(width<8 || height<8 || luminance.size!=width*height)return null
    val sorted=luminance.sorted()
    val low=sorted[sorted.size/8];val high=sorted[sorted.size*7/8]
    if(high-low<(if(live)55 else 45)||high<125)return null
    val threshold=(low+high)/2
    val points=ArrayList<NormalizedPoint>()
    for(y in 2 until height-2)for(x in 2 until width-2){
        if(luminance[y*width+x]>=threshold&&luminance[y*width+x-1]>=threshold&&luminance[y*width+x+1]>=threshold&&
            luminance[(y-1)*width+x]>=threshold&&luminance[(y+1)*width+x]>=threshold)
            points.add(NormalizedPoint(x.toFloat()/width,y.toFloat()/height))
    }
    if(points.size<luminance.size/(if(live)5 else 6)||points.size>luminance.size*(if(live).85 else .9))return null
    val corners=listOf(points.minByOrNull{it.x+it.y}?:return null,points.maxByOrNull{it.x-it.y}?:return null,
        points.maxByOrNull{it.x+it.y}?:return null,points.minByOrNull{it.x-it.y}?:return null)
    if(live&&corners.any{it.x<.05f||it.x>.95f||it.y<.05f||it.y>.95f})return null
    if(corners.indices.any{corners[it].distance(corners[(it+1)%4])<.35f})return null
    return DocumentContour(corners,high-low)
}
