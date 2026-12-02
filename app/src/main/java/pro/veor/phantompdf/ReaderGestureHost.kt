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
    private val tracker=ReaderScrollTracker(ViewConfiguration.get(context).scaledTouchSlop*2f)

    init {
        addView(pdf,LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> tracker.start(event.x,event.y)
            MotionEvent.ACTION_MOVE -> tracker.move(event.x,event.y,event.pointerCount)?.let(onScrollDirection)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> tracker.cancel()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracker.cancel()
        }
        return super.dispatchTouchEvent(event)
    }
}
