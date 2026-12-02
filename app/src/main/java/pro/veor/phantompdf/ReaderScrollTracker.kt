package pro.veor.phantompdf

import kotlin.math.abs

/** A finger dragged upward hides the toolbar; downward reveals it. Pinches and horizontal pans do not. */
internal class ReaderScrollTracker(private val threshold:Float) {
    private var active=false
    private var x=0f
    private var y=0f
    private var last:Boolean?=null
    fun start(x:Float,y:Float) { this.x=x;this.y=y;active=true;last=null }
    fun cancel() { active=false;last=null }
    fun move(x:Float,y:Float,pointers:Int):Boolean? {
        if(pointers!=1) {cancel();return null}
        if(!active)return null
        val dx=x-this.x
        val dy=y-this.y
        if(abs(dx)>=threshold&&abs(dx)>abs(dy)) {
            this.x=x;this.y=y
            return null
        }
        if(abs(dy)<threshold||abs(dy)<=abs(dx))return null
        this.x=x;this.y=y
        val show=dy>0
        if(last==show)return null
        last=show
        return show
    }
}
