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
        // The segmentation path is fast and reliable for a strongly contrasting page,
        // but documents on light desks or crossing a shadow often are not one connected
        // region. Find the four independently supported straight edges in that case.
        val region=best
        val lines=if(region==null || area(region.corners)<maskArea(width,height)*.52f || region.score<.78f)
            edgeQuad(gray,smooth,width,height) else null
        val result=when {
            region==null -> lines?.corners
            lines==null -> region.corners
            // Prefer a substantially larger, well-supported outside boundary over a box
            // printed on the document. Otherwise retain the segmentation candidate.
            area(lines.corners)>area(region.corners)*1.30f && lines.score>=.58f -> lines.corners
            else -> region.corners
        }?:return null
        val cx=result.sumOf{it.x}.toFloat()/4;val cy=result.sumOf{it.y}.toFloat()/4
        // Tiny outward allowance for filter erosion/rounding, avoid truncating page edges.
        val start=result.indices.minByOrNull{result[it].x.toFloat()/width+result[it].y.toFloat()/height}!!
        return (0..3).map { i ->
            val p=result[(i+start)%4]
            BoundaryPoint(((cx+(p.x-cx)*1.025f)/(width-1)).coerceIn(0f,1f),
                ((cy+(p.y-cy)*1.025f)/(height-1)).coerceIn(0f,1f))
        }
    }


    private fun maskArea(w:Int,h:Int)=w.toFloat()*h
    private data class Line(val nx:Float,val ny:Float,val rho:Float,val votes:Float,val angle:Int)
    private data class Opposite(val a:Line,val b:Line,val score:Float)

    /**
     * A bounded, gradient-directed Hough transform. The gradient direction restricts
     * which line normals get votes; each peak represents an independent edge even
     * when neither side has a uniform brightness. Candidate quadrilaterals must
     * have continuous local contrast along ALL four edges, not merely four corners.
     */
    private fun edgeQuad(gray:IntArray,smooth:IntArray,w:Int,h:Int):Candidate? {
        val bins=90
        val rad=PI/bins
        val cosines=FloatArray(bins){cos(it*rad).toFloat()}
        val sines=FloatArray(bins){sin(it*rad).toFloat()}
        val maxR=ceil(hypot(w.toDouble(),h.toDouble())).toInt()
        val rhoBins=maxR+3
        val acc=FloatArray(bins*rhoBins)
        val cx=(w-1)*.5f;val cy=(h-1)*.5f
        val gx=FloatArray(gray.size);val gy=FloatArray(gray.size)
        for(y in 2 until h-2) for(x in 2 until w-2){
            val i=y*w+x
            // Sobel on lightly smoothed data; also include a wider baseline for soft
            // low-contrast page edges. Retain signed gradient orientation.
            val dx=(smooth[i+1]-smooth[i-1])*2+smooth[i-w+1]-smooth[i-w-1]+smooth[i+w+1]-smooth[i+w-1]
            val dy=(smooth[i+w]-smooth[i-w])*2+smooth[i+w-1]-smooth[i-w-1]+smooth[i+w+1]-smooth[i-w+1]
            val dx2=(smooth[i+2]-smooth[i-2])*2f
            val dy2=(smooth[i+2*w]-smooth[i-2*w])*2f
            gx[i]=dx*.125f+dx2*.25f;gy[i]=dy*.125f+dy2*.25f
            val mag=hypot(gx[i],gy[i])
            if(mag<2.5f)continue
            val a=((atan2(gy[i],gx[i])+PI).rem(PI)/rad).roundToInt()%bins
            // Weight is deliberately capped, so pale paper edges are not overwhelmed by text.
            val weight=(mag/5f).coerceIn(.5f,2.5f)
            for(d in -6..6){
                val bin=(a+d+bins)%bins
                val rho=((x-cx)*cosines[bin]+(y-cy)*sines[bin]+maxR)/2f
                val r=rho.roundToInt().coerceIn(0,rhoBins-1)
                acc[bin*rhoBins+r]+=weight*(1f-abs(d)*.07f)
            }
        }
        fun angleDistance(a:Int,b:Int)=min(abs(a-b),bins-abs(a-b))
        val peaks=ArrayList<Line>()
        val minimumVotes=min(w,h)*.075f
        // Sort only actual local maxima; avoid a full sort of nearly empty accumulators.
        for(a in 0 until bins)for(r in 1 until rhoBins-1){
            val v=acc[a*rhoBins+r]
            if(v<minimumVotes||v<acc[a*rhoBins+r-1]||v<acc[a*rhoBins+r+1])continue
            val rho=r*2f-maxR
            peaks.add(Line(cosines[a],sines[a],rho,v,a))
        }
        val selected=ArrayList<Line>()
        for(line in peaks.sortedByDescending{it.votes}){
            if(selected.any{old->
                val dot=old.nx*line.nx+old.ny*line.ny
                angleDistance(old.angle,line.angle)<=4 &&
                    abs(old.rho-line.rho*(if(dot>=0)1f else -1f))<5f
            })continue
            selected.add(line)
            if(selected.size>=42)break
        }
        // Opposite edges may converge under perspective. Use line intersections
        // rather than an axis-aligned bounding rectangle.
        val pairs=ArrayList<Opposite>()
        for(i in selected.indices)for(j in i+1 until selected.size){
            val a=selected[i];val b=selected[j]
            if(angleDistance(a.angle,b.angle)>27)continue
            val dot=a.nx*b.nx+a.ny*b.ny
            val sep=abs(a.rho-b.rho*(if(dot>=0)1f else -1f))
            if(sep<min(w,h)*.12f)continue
            pairs.add(Opposite(a,b,min(a.votes,b.votes)+.32f*max(a.votes,b.votes)+sep*.24f))
        }
        val finalists=pairs.sortedByDescending{it.score}.take(100)
        fun intersect(a:Line,b:Line):Point?{
            val det=a.nx*b.ny-a.ny*b.nx
            if(abs(det)<.25f)return null
            val x=(a.rho*b.ny-a.ny*b.rho)/det+cx
            val y=(a.nx*b.rho-a.rho*b.nx)/det+cy
            if(x < -2.5f||y < -2.5f||x>w+1.5f||y>h+1.5f)return null
            return Point(x.roundToInt().coerceIn(0,w-1),y.roundToInt().coerceIn(0,h-1))
        }
        fun strength(q:List<Point>):Float{
            var totalScore=0f
            var weakest=1f
            for(i in 0..3){
                val a=q[i];val b=q[(i+1)%4]
                val len=distance(a,b)
                val nx=-(b.y-a.y)/len;val ny=(b.x-a.x)/len
                var support=0f;var n=0;var strong=0
                var positive=0; var negative=0
                val segmentSupport=IntArray(3)
                for(step in 1..19){
                    val f=step/20f
                    val x=a.x+(b.x-a.x)*f;val y=a.y+(b.y-a.y)*f
                    var bestGradient=0f;var signedGradient=0f
                    var found=false
                    // Search only a narrow band around the fitted line. Interior text
                    // away from the border cannot satisfy continuity on all sides.
                    for(offset in -3..3){
                        val ix=(x+nx*offset).roundToInt();val iy=(y+ny*offset).roundToInt()
                        if(ix !in 2 until w-2||iy !in 2 until h-2)continue
                        val index=iy*w+ix;val signed=gx[index]*nx+gy[index]*ny;val dot=abs(signed)
                        val transverse=abs(gx[index]*ny-gy[index]*nx)
                        if(dot>=transverse*.85f){if(dot>bestGradient){bestGradient=dot;signedGradient=signed};found=true}
                    }
                    if(found){
                        n++
                        support+=((bestGradient-1.75f)/6f).coerceIn(0f,1f)
                        if(bestGradient>=4.25f){strong++;segmentSupport[min(2,(step-1)/7)]++;if(signedGradient>0)positive++ else negative++}
                    }
                }
                if(n<13 || strong<12 || segmentSupport.any{it<3} || max(positive,negative)<strong*.76f)return 0f
                val side=support/19f
                if(side<.32f)return 0f
                weakest=min(weakest,side);totalScore+=side
            }
            return totalScore*.175f+weakest*.30f
        }
        var best:Candidate?=null
        for(i in finalists.indices)for(j in i+1 until finalists.size){
            val a=finalists[i];val b=finalists[j]
            if(angleDistance(a.a.angle,b.a.angle)<19||angleDistance(a.b.angle,b.b.angle)<17)continue
            val p0=intersect(a.a,b.a)?:continue
            val p1=intersect(a.a,b.b)?:continue
            val p2=intersect(a.b,b.a)?:continue
            val p3=intersect(a.b,b.b)?:continue
            val points=listOf(p0,p1,p2,p3)
            val q=convexHull(points)
            if(q.size!=4)continue
            val ratio=area(q)/maskArea(w,h)
            if(ratio !in .105f.. .98f || !reasonable(q,w,h,.09f,.91f))continue
            // Strong outer borders are more likely the document than an internal graphic.
            val support=strength(q)
            if(support<.53f)continue
            val score=support*.72f+ratio*.28f
            if(best==null||score>best.score)best=Candidate(q,score)
        }
        return best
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
    private fun reasonable(q:List<Point>,w:Int,h:Int,minSide:Float=.14f,maxAngleCos:Float=.82f):Boolean{
        val minimum=min(w,h)*minSide
        for(i in 0..3){
            val a=q[i];val b=q[(i+1)%4];val c=q[(i+2)%4]
            val ab=distance(a,b);val bc=distance(b,c)
            if(ab<minimum || bc<minimum) return false
            val angleCos=((a.x-b.x)*(c.x-b.x)+(a.y-b.y)*(c.y-b.y))/(ab*bc)
            if(abs(angleCos)>maxAngleCos)return false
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
