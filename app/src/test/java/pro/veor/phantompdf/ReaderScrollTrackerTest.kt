package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class ReaderScrollTrackerTest {
    @Test fun smallMotionDoesNotShowToolbar() {
        val t=ReaderScrollTracker(16f);t.start(0f,0f)
        assertNull(t.move(2f,10f,1))
    }
    @Test fun forwardScrollHidesAndReverseReveals() {
        val t=ReaderScrollTracker(16f);t.start(0f,100f)
        assertEquals(false,t.move(0f,70f,1))
        assertNull(t.move(0f,40f,1))
        assertEquals(true,t.move(0f,65f,1))
    }
    @Test fun horizontalPanDoesNotToggleToolbar() {
        val t=ReaderScrollTracker(16f);t.start(0f,0f)
        assertNull(t.move(50f,5f,1))
    }
    @Test fun pinchDisablesTrackingUntilNewGesture() {
        val t=ReaderScrollTracker(16f);t.start(0f,0f)
        assertNull(t.move(0f,50f,2))
        assertNull(t.move(0f,90f,1))
        t.start(0f,90f)
        assertEquals(false,t.move(0f,50f,1))
    }
    @Test fun cancelledGestureDoesNotToggleToolbar() {
        val t=ReaderScrollTracker(16f);t.start(0f,0f);t.cancel()
        assertNull(t.move(0f,50f,1))
    }
}
