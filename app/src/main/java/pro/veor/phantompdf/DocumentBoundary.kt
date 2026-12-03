package pro.veor.phantompdf

import kotlin.math.*

internal data class BoundaryPoint(val x: Float,val y: Float)

/**
 * Local document detector for downsampled grayscale photos. A conservative detector:
 * returns null when there is no independently supported, convex four-sided contour.
 * No network, model downloads or mutable global state.
 */
internal object DocumentBoundary {
    private data class Point(val x: Int,val y: Int)
    private data class Candidate(val corners:List<Point>,val score:Float)

    fun detect(gray:IntArray,width:Int,height:Int):List<BoundaryPoint>? {
        require(width>=24 && height>=24 && gray.size==width*height)
        val smooth=IntArray(gray.size)
        for(y in 0 until height) for(x in 0 until width){
            var sum=0;var n=0
            for(j in max(0,y-1)..min(height-1,y+1)) for(i in max(0,x-1)..min(width-1,x+1)){
                sum+=gray[j*width+i].coerceIn(0,255);n++
            }
            smooth[y*width+x]=sum/n
        }
        val histogram=IntArray(256)
        smooth.forEach { histogram[it]++ }
        val threshold=otsu(histogram,smooth.size)
        var best:Candidate?=null
        for(t in listOf(threshold,threshold-18,threshold+18,threshold-36,threshold+36).map{it.coerceIn(10,245)}.distinct()){
            for(bright in listOf(true,false)){
                val binary=BooleanArray(smooth.size){(smooth[it]>t)==bright}
                val mask=close(binary,width,height)
                val visited=BooleanArray(mask.size);val queue=IntArray(mask.size)
                for(seed in mask.indices){
                    if(visited[seed]||!mask[seed]) continue
                    var first=0;var last=0
                    queue[last++]=seed;visited[seed]=true
                    val contour=ArrayList<Point>()
                    var borderPixels=0
                    while(first<last){
                        val p=queue[first++];val x=p%width;val y=p/width
                        var boundary=false
                        if(x==0||x==width-1||y==0||y==height-1)borderPixels++
                        fun visit(nx:Int,ny:Int){
                            if(nx !in 0 until width||ny !in 0 until height){boundary=true;return}
                            val q=ny*width+nx
                            if(!mask[q]){boundary=true;return}
                            if(!visited[q]){visited[q]=true;queue[last++]=q}
                        }
                        visit(x-1,y);visit(x+1,y);visit(x,y-1);visit(x,y+1)
                        if(boundary)contour.add(Point(x,y))
                    }
                    if(last < mask.size*.10 || last>mask.size*.90 || borderPixels>(width+height)*.14)continue
                    val hull=convexHull(contour)
                    if(hull.size<4)continue
                    val hullArea=area(hull)
                    val quad=reduce(hull)
                    val quadArea=area(quad)
                    val ratio=quadArea/mask.size
                    if(ratio !in .13f.. .86f || quadArea/hullArea<.84f || last/quadArea<.64f || last/quadArea>1.15f)continue
                    if(!reasonable(quad,width,height))continue
                    val edge=edgeScore(quad,smooth,width,height,bright)
                    if(edge<.48f)continue
                    val score=edge*.65f + min(1f,quadArea/hullArea)*.17f + ratio*.18f
                    if(best==null || score>best.score) best=Candidate(quad,score)
                }
            }
        }
        val result=best?.corners?:return null
        val cx=result.sumOf{it.x}.toFloat()/4;val cy=result.sumOf{it.y}.toFloat()/4
        // Tiny outward allowance for filter erosion/rounding, avoid truncating page edges.
        val start=result.indices.minByOrNull{result[it].x.toFloat()/width+result[it].y.toFloat()/height}!!
        return (0..3).map { i ->
            val p=result[(i+start)%4]
            BoundaryPoint(((cx+(p.x-cx)*1.025f)/(width-1)).coerceIn(0f,1f),
                ((cy+(p.y-cy)*1.025f)/(height-1)).coerceIn(0f,1f))
        }
    }

    private fun otsu(h:IntArray,n:Int):Int {
        val all=h.indices.sumOf{it.toDouble()*h[it]}
        var left=0;var sum=0.0;var maxVariance=0.0;var best=127
        for(i in h.indices){
            left+=h[i];sum+=h[i]*i
            if(left==0||left==n)continue
            val right=n-left
            val diff=sum/left-(all-sum)/right
            val value=left.toDouble()*right*diff*diff
            if(value>maxVariance){maxVariance=value;best=i}
        }
        return best
    }

    private fun close(input:BooleanArray,w:Int,h:Int):BooleanArray {
        // Morphological close joins darker text/shadow gaps smaller than a few pixels.
        val dilated=BooleanArray(input.size)
        val radius=2
        for(y in 0 until h) for(x in 0 until w){
            var on=false
            loop@for(j in max(0,y-radius)..min(h-1,y+radius))for(i in max(0,x-radius)..min(w-1,x+radius))
                if(input[j*w+i]){on=true;break@loop}
            dilated[y*w+x]=on
        }
        return BooleanArray(input.size){p ->
            val x=p%w;val y=p/w
            var on=true
            loop@for(j in max(0,y-radius)..min(h-1,y+radius))for(i in max(0,x-radius)..min(w-1,x+radius))
                if(!dilated[j*w+i]){on=false;break@loop}
            on
        }
    }

    private fun cross(a:Point,b:Point,c:Point)=
        (b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x)
    private fun convexHull(points:List<Point>):List<Point>{
        val sorted=points.distinct().sortedWith(compareBy<Point>{it.x}.thenBy{it.y})
        if(sorted.size<=2)return sorted
        val lower=ArrayList<Point>();val upper=ArrayList<Point>()
        fun append(hull:ArrayList<Point>,p:Point){
            while(hull.size>=2 && cross(hull[hull.lastIndex-1],hull.last(),p)<=0) hull.removeAt(hull.lastIndex)
            hull.add(p)
        }
        sorted.forEach{append(lower,it)}
        sorted.asReversed().forEach{append(upper,it)}
        return lower.dropLast(1)+upper.dropLast(1)
    }
    private fun area(q:List<Point>):Float=(q.indices.sumOf { i ->
        val a=q[i];val b=q[(i+1)%q.size];a.x*b.y-a.y*b.x
    }).absoluteValue/2f

    private fun reduce(hull:List<Point>):List<Point>{
        val q=hull.toMutableList()
        while(q.size>4){
            // Choose the least influential hull vertex; pixel stair-step noise disappears first.
            val index=q.indices.minByOrNull { i -> abs(cross(q[(i+q.size-1)%q.size],q[i],q[(i+1)%q.size])) }!!
            q.removeAt(index)
        }
        return q
    }
    private fun distance(a:Point,b:Point)=hypot((a.x-b.x).toFloat(),(a.y-b.y).toFloat())
    private fun reasonable(q:List<Point>,w:Int,h:Int):Boolean{
        val minimum=min(w,h)*.14f
        for(i in 0..3){
            val a=q[i];val b=q[(i+1)%4];val c=q[(i+2)%4]
            val ab=distance(a,b);val bc=distance(b,c)
            if(ab<minimum || bc<minimum) return false
            val angleCos=((a.x-b.x)*(c.x-b.x)+(a.y-b.y)*(c.y-b.y))/(ab*bc)
            if(abs(angleCos)>.82f)return false
        }
        return true
    }
    private fun edgeScore(q:List<Point>,image:IntArray,w:Int,h:Int,bright:Boolean):Float{
        fun sample(x:Float,y:Float):Int?{
            val ix=x.roundToInt();val iy=y.roundToInt()
            return if(ix in 0 until w && iy in 0 until h)image[iy*w+ix] else null
        }
        val radius=max(2f,min(w,h)*.027f)
        val scores=ArrayList<Float>()
        for(i in 0..3){
            val a=q[i];val b=q[(i+1)%4];val len=distance(a,b)
            val nx=-(b.y-a.y)/len;val ny=(b.x-a.x)/len
            var support=0f;var total=0
            for(step in 2..18){
                val f=step/20f
                val x=a.x+(b.x-a.x)*f;val y=a.y+(b.y-a.y)*f
                val inner=sample(x+nx*radius,y+ny*radius)?:continue
                val outer=sample(x-nx*radius,y-ny*radius)?:continue
                val diff=(inner-outer)*(if(bright)1 else -1)
                support+=((diff-7)/35f).coerceIn(0f,1f);total++
            }
            if(total<10)return 0f
            scores.add(support/total)
        }
        // All four sides should have local edge support; reject arbitrary bright regions.
        return if(scores.minOrNull()!!<.22f)0f else scores.average().toFloat()
    }
}
