package pro.veor.phantompdf

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import com.infomaniak.lib.pdfview.PDFView

/** Observes vertical swipes without intercepting PDFView's own pan, fling or pinch. */
internal class ReaderGestureHost(context: Context) : FrameLayout(context) {
    val pdf=PDFView(context,null)
    var onScrollDirection: (Boolean)->Unit = {}
    var onInteraction: ()->Unit = {}
    private val ui=android.os.Handler(android.os.Looper.getMainLooper())
    private var renderedZoom=1f
    private var sampleZoom=1f
    private var attempts=0
    private val checkZoom=object:Runnable {
        override fun run() {
            if(!isAttachedToWindow||pdf.isRecycled||pdf.pageCount==0)return
            val z=pdf.zoom
            if(kotlin.math.abs(z-sampleZoom)>.001f && attempts++<12) {
                sampleZoom=z;ui.postDelayed(this,150L)
            } else if(kotlin.math.abs(z-renderedZoom)>.001f) {
                renderedZoom=z
                pdf.loadPages()
            }
        }
    }
    fun refreshZoomWhenIdle() {
        ui.removeCallbacks(checkZoom)
        sampleZoom=pdf.zoom
        attempts=0
        ui.postDelayed(checkZoom,450L)
    }
    private val tracker=ReaderScrollTracker(ViewConfiguration.get(context).scaledTouchSlop*2f)

    init {
        addView(pdf,LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {ui.removeCallbacks(checkZoom);onInteraction();tracker.start(event.x,event.y)}
            MotionEvent.ACTION_MOVE -> {
                // A continuous long-press-and-drag belongs to PDFView selection, not the toolbar.
                if(pdf.hasTextSelection()) tracker.cancel()
                else tracker.move(event.x,event.y,event.pointerCount)?.let(onScrollDirection)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> tracker.cancel()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {tracker.cancel();refreshZoomWhenIdle()}
        }
        return super.dispatchTouchEvent(event)
    }
    override fun onDetachedFromWindow() {
        ui.removeCallbacks(checkZoom)
        tracker.cancel()
        super.onDetachedFromWindow()
    }
}
