package pro.veor.phantompdf

/** Pure gesture state: a hold must never steal a scroll, pinch or text-selection gesture. */
internal class ReaderHoldTracker(private val slop: Float) {
    var armed = false
        private set
    var consumed = false
        private set
    private var startX = 0f
    private var startY = 0f

    fun start(x: Float, y: Float, enabled: Boolean) {
        startX=x; startY=y; armed=enabled; consumed=false
    }

    fun move(x: Float, y: Float, pointers: Int) {
        val dx=x-startX; val dy=y-startY
        if (pointers != 1 || dx*dx+dy*dy > slop*slop) cancelHold()
    }

    fun cancelHold() { armed=false }
    fun fire(): Boolean {
        if (!armed) return false
        armed=false; consumed=true
        return true
    }

    fun finish(): Boolean {
        val wasConsumed=consumed
        armed=false; consumed=false
        return wasConsumed
    }
}
