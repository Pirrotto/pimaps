package app.pimaps.next

import kotlin.math.*

// Visual estimate only. A lost signal is not proof of a tunnel.
internal data class Estimate(val point: Place, val meters: Double, val bearing: Float, val velocity: Double)

internal class Tunnel(val route: Route) {
    private var anchor = -1L
    private var lastTick = 0L
    private var lastSpeed = 0.0
    private var start = 0.0
    private var position = 0.0
    private var limit = 0.0
    private var usedWheel = false
    private var pending: Place? = null
    private var pendingTime = 0L
    var recovering = false
        private set
    private var firstReturn = -1L

    fun clear() {
        anchor = -1
        recovering = false
        firstReturn = -1L
        pending = null
    }
    fun observe(progress: Double, time: Long, accuracy: Float, speed: Double?, next: Double) {
        clear()
        if (accuracy > 20 || speed == null || speed !in 0.0..65.0) return
        anchor = time
        lastTick = time
        lastSpeed = speed
        start = progress
        position = progress
        usedWheel = false
        limit = minOf(route.meters-35,next-15,progress+6000)
    }

    fun tick(now: Long, wheel: Double?): Estimate? {
        if (anchor < 0 || now-anchor < 2000 || now <= lastTick || limit <= start) return null
        val age = now-anchor
        val elapsed = (now-lastTick).coerceIn(0,2000)/1000.0
        lastTick = now
        if (age > 180000 || (wheel == null && (age > 15000 || usedWheel))) {
            anchor = -1
            return null
        }
        if (wheel != null) usedWheel = true
        val v = wheel ?: lastSpeed.takeIf { it >= 4 } ?: return null
        if (!v.isFinite() || v !in 0.0..65.0) return null
        if (v < 0.8 && !recovering) return null
        // Advance one bounded interval, even after a long queue or a suspended process.
        val end = if (wheel != null) limit else min(limit,start+250)
        if (position >= end) { anchor = -1; return null }
        if (v >= 0.8) position = min(end,position+elapsed*v)
        recovering = true
        val a = route.pointAt(position)
        val b = route.pointAt(position+5)
        val heading = Math.toDegrees(atan2((b.lon-a.lon)*cos(Math.toRadians(a.lat)),b.lat-a.lat))
        return Estimate(a,position,((heading+360)%360).toFloat(),v)
    }

    // Require two consecutive plausible observations. Bound the recovery window so a real
    // diversion or a faulty speed sensor cannot permanently prevent GPS reacquisition.
    fun accept(p: Place, time: Long, accuracy: Float, speed: Double?, wheel: Double?): Boolean {
        if (!recovering) return true
        if (firstReturn < 0) firstReturn = time
        if (time-firstReturn > 12000) { clear(); return true }
        if (accuracy > 25 || (wheel != null && speed != null && abs(speed-wheel)>max(5.0,wheel*.3))) {
            pending = null
            return false
        }
        val prev = pending
        val dt = time-pendingTime
        pending = p
        pendingTime = time
        if (prev == null || dt !in 250..4000 || p.distance(prev)>max(30.0,dt*0.068+accuracy)) return false
        clear()
        return true
    }
}

// The clock and point belong to the journey, not to the replaceable route geometry.
internal class ReplanGate {
    private var at = -1L
    private var origin: Place? = null
    fun allow(now: Long, p: Place): Boolean {
        val dt = now-at
        if (at >= 0 && dt < 30000 && (dt < 8000 || (origin?.distance(p) ?: 0.0) < 100)) return false
        at = now
        origin = p
        return true
    }
}
