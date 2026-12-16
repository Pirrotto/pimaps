package app.pimaps.next

import kotlin.math.max

// Only the marker and camera use this state. Never feed it back into routing.
internal class DisplayFix {
    private var anchor: Place? = null
    private var precision = 0.0
    private var last = -1L
    private var pending: Place? = null
    private var pendingTime = 0L
    private var count = 0
    var stationary = false
        private set

    fun reset() {
        anchor = null
        pending = null
        count = 0
        last = -1L
        stationary = false
    }

    fun update(p: Place, ms: Long, accuracy: Double, speed: Double?, gps: Boolean): Place {
        val a = anchor
        if (a != null && ms <= last) return a
        val gap = ms-last
        last = ms
        val error = accuracy.takeIf { it.isFinite() && it > 0 }?.coerceIn(3.0,250.0) ?: 100.0
        val moving = gps && error <= 20 && speed != null && speed in 1.2..65.0
        fun accept(still: Boolean): Place {
            anchor = p
            precision = error
            pending = null
            count = 0
            stationary = still
            return p
        }
        if (a == null || gap > 35000) return accept(!moving)
        val distance = a.distance(p)
        val dt = gap.coerceAtLeast(250L)/1000.0
        val plausible = if (moving) (speed ?: 0.0)*1.6 + 4.0 else 65.0
        val jump = distance > plausible*dt + max(15.0,error)
        if (!jump && (moving || gps && error <= 15 && precision > error*2))
            return accept(!moving)
        val tolerance = max(5.0,max(error,precision)*.85)
        stationary = true
        if (distance <= tolerance && !(gps && error < precision*.5)) {
            pending = null
            count = 0
            return a
        }
        val previous = pending
        val consistent = previous != null && ms-pendingTime in 200..15000 &&
            previous.distance(p) <= max(8.0,error*.6) + (ms-pendingTime)*(if (moving) plausible else 4.0)/1000.0
        count = if (consistent) count+1 else 1
        pending = p
        pendingTime = ms
        if (count >= (if (gps && error <= 20) 2 else 3)) return accept(!moving)
        return a
    }
}
