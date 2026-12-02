package pro.veor.phantompdf

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import com.infomaniak.lib.pdfview.PDFView

/** Keeps the reader attached and handles the menu gesture independently of text selection. */
internal class ReaderGestureHost(context: Context) : FrameLayout(context) {
    val pdf = PDFView(context, null)
    var onMenu: () -> Unit = {}
    private val tracker = ReaderHoldTracker(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    private val handler = Handler(Looper.getMainLooper())
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    var selectionMode = false
        set(value) {
            if (value != field) {
                cancelPendingHold()
                field = value
            }
        }
    private var currentLabel: String? = null
    fun updateSelectionLabel(label:String) {
        if(currentLabel!=label) {
            currentLabel=label
            pdf.setSelectionPopupText(label)
        }
    }
    private val openMenu = Runnable {
        if (isAttachedToWindow && !selectionMode && tracker.fire()) {
            cancelChildTouch()
            pdf.clearTextSelection()
            performLongClick()
        }
    }

    init {
        addView(pdf, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setOnLongClickListener {
            if (selectionMode) false else { onMenu(); true }
        }
    }

    private fun cancelChildTouch() {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, downX, downY, 0)
        try { super.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun cancelPendingHold() {
        handler.removeCallbacks(openMenu)
        tracker.cancelHold()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPendingHold()
                downTime = event.downTime
                downX = event.x
                downY = event.y
                tracker.start(downX, downY, !selectionMode)
                if (tracker.armed) handler.postAtTime(openMenu, downTime + ViewConfiguration.getLongPressTimeout())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(openMenu)
                if (tracker.finish()) return true
            }
            else -> {
                if (tracker.consumed) return true
                tracker.move(event.x, event.y, event.pointerCount)
                if (!tracker.armed) handler.removeCallbacks(openMenu)
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        cancelPendingHold()
        tracker.finish()
        super.onDetachedFromWindow()
    }
}
