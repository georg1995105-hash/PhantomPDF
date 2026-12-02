package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class ReaderHoldTrackerTest {
    @Test fun stationaryHoldOpensMenuOnceAndConsumesRelease() {
        val hold=ReaderHoldTracker(12f)
        hold.start(100f,100f,true)
        hold.move(103f,104f,1)
        assertTrue(hold.fire())
        assertFalse(hold.fire())
        assertTrue(hold.finish())
        assertFalse(hold.consumed)
    }
    @Test fun scrollNeverOpensMenu() {
        val hold=ReaderHoldTracker(12f)
        hold.start(0f,0f,true)
        hold.move(0f,13f,1)
        assertFalse(hold.fire())
        assertFalse(hold.finish())
    }
    @Test fun pinchNeverOpensMenu() {
        val hold=ReaderHoldTracker(12f)
        hold.start(0f,0f,true)
        hold.move(0f,0f,2)
        assertFalse(hold.fire())
    }
    @Test fun selectionModeKeepsNativeGesture() {
        val hold=ReaderHoldTracker(12f)
        hold.start(0f,0f,false)
        assertFalse(hold.fire())
        assertFalse(hold.finish())
    }
    @Test fun tapAndCancelledHoldCannotOpenMenu() {
        val hold=ReaderHoldTracker(12f)
        hold.start(0f,0f,true)
        assertFalse(hold.finish())
        assertFalse(hold.fire())
        hold.start(0f,0f,true)
        hold.cancelHold()
        assertFalse(hold.fire())
    }
}
