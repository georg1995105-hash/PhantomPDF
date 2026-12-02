package pro.veor.phantompdf

import kotlin.math.min
import kotlin.math.max

internal data class ContentBounds(val left:Float,val top:Float,val right:Float,val bottom:Float) {
    val width get()=right-left
    val height get()=bottom-top
    val centerX get()=(left+right)/2f
}

/** Conservative detection: retain even isolated non-white pixels, with an extra safety border. */
internal fun whiteMarginBounds(pixels:IntArray,w:Int,h:Int):ContentBounds? {
    if(w<32||h<32||pixels.size!=w*h)return null
    var l=w;var t=h;var r=-1;var b=-1
    var ink=0
    for(y in 0 until h)for(x in 0 until w) {
        val c=pixels[y*w+x]
        if(((c ushr 16) and 255)<246||((c ushr 8) and 255)<246||(c and 255)<246) {
            l=min(l,x);r=max(r,x);t=min(t,y);b=max(b,y);ink++
        }
    }
    if(ink<max(12,pixels.size/10000)||r<l||b<t)return null
    val px=max(3,(w*.025f).toInt());val py=max(3,(h*.025f).toInt())
    val box=ContentBounds((l-px).coerceAtLeast(0).toFloat()/w,(t-py).coerceAtLeast(0).toFloat()/h,
        (r+1+px).coerceAtMost(w).toFloat()/w,(b+1+py).coerceAtMost(h).toFloat()/h)
    if(box.width<.22f||box.height<.12f)return null
    if(box.width>.96f&&box.height>.96f)return null
    return box
}

internal fun contentFitZoom(viewW:Float,viewH:Float,pageW:Float,pageH:Float,bounds:ContentBounds):Float {
    if(viewW<=0||viewH<=0||pageW<=0||pageH<=0||bounds.width<=0||bounds.height<=0)return 1f
    return min(viewW/(pageW*bounds.width),viewH/(pageH*bounds.height)).coerceIn(1f,2.5f)
}
