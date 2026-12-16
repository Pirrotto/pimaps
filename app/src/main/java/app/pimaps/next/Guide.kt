package app.pimaps.next

import kotlin.math.*

// Entering the driving screen and issuing an instruction are separate decisions.
internal fun reliableGps(satellite: Boolean, accuracy: Float, ageMs: Long): Boolean =
    satellite && accuracy in 0f..35f && ageMs in 0L until 12_000L

internal class Guide(val route: Route, private val gate: ReplanGate = ReplanGate()) {
    var progress = 0.0
        private set
    var offRoad = false
        private set
    var arrived = false
        private set
    private var lastGood = 0L
    private var lastSample = -1L
    private var misses = 0
    private var nearSince: Long? = null
    private var stationary: Place? = null
    private var grace = 0
    fun recovered() { interrupted(); grace = 5 }
    private var lastCue = -1
    private var lastVoice = -10000L
    private var stage = 0
    val pendingVia get() = route.via?.takeIf { progress < route.viaAt - 25 }

    data class Update(val cue: Cue, val distance: Double, val remaining: Double,
        val seconds: Double, val reroute: Boolean, val voice: String?, val offRoad: Boolean,
        val arrived: Boolean, val matched: Boolean, val following: Cue? = null)

    fun interrupted() {
        nearSince = null
        stationary = null
        misses = 0
        offRoad = false
    }

    fun fix(point: Place, now: Long, accuracy: Float, speed: Double?): Update {
        if (lastSample >= 0 && now-lastSample > 6000) interrupted()
        lastSample = now
        val ahead = if (lastGood == 0L) 550.0 else ((now-lastGood)*0.05 + 100).coerceIn(180.0,6200.0)
        val match = route.match(point,progress,ahead)
        val far = match.error > max(35.0,accuracy*1.6)
        if (far) {
            misses++
        } else {
            progress = max(progress,match.meters)
            lastGood = now
            misses = 0
        }
        offRoad = misses >= 3
        val reroute = offRoad && grace == 0 && gate.allow(now,point)
        if (grace > 0) grace--
        val remaining = (route.meters-progress).coerceAtLeast(0.0)
        val velocity = speed?.takeIf { it.isFinite() && it >= 0 }
        val near = !far && remaining < 35 && point.distance(route.points.last()) < 35 &&
            (velocity?.let { it < 4 } ?: (accuracy <= 20))
        if (!near) {
            stationary = null
            nearSince = null
        } else if (stationary == null || stationary!!.distance(point) > 12) {
            stationary = point
            nearSince = now
        }
        val index = route.cues.indexOfFirst { it.arrival || it.meters >= progress-5 }
        val cue = route.cues[index]
        val dist = max(0.0, cue.meters-progress)
        val after = route.cues.getOrNull(index+1)
        var speech: String? = null
        if (index != lastCue) { lastCue = index; stage = 0 }
        val required = if (velocity == null) 15000L else 4000L
        if (!arrived && near && now-nearSince!! >= required) {
            arrived = true
            speech = "Sei arrivato a destinazione"
        } else if (!arrived && !far && !cue.arrival) {
            val v = velocity ?: 0.0
            val next = when {
                dist <= max(22.0, v*4) -> 3
                dist <= when { v >= 26 -> 500; v >= 16 -> 350; else -> 200 } -> 2
                v >= 26 && dist <= 2000 -> 1
                v >= 16 && dist <= 1000 -> 1
                else -> 0
            }
            if (next > stage && (next == 3 || now-lastVoice >= 4500)) {
                stage = next
                val meters = if (dist > 300) (dist/100).roundToInt()*100 else (dist/10).roundToInt()*10
                val range = when (meters) {
                    1000 -> "un chilometro"
                    1500 -> "un chilometro e mezzo"
                    2000 -> "due chilometri"
                    else -> "$meters metri"
                }
                val lane = if (stage == 2 && dist >= 150) cue.lanePrompt() else ""
                speech = when {
                    stage < 3 -> "Tra $range, " + cue.text.replaceFirstChar { it.lowercase() } + lane
                    after != null && after.meters-cue.meters in 5.0..55.0 &&
                        after.symbol in listOf("→","←") && cue.symbol in listOf("→","←") ->
                        cue.text + if (after.symbol == "→") ", poi subito a destra" else ", poi subito a sinistra"
                    else -> cue.text
                }
                lastVoice = now
            }
        }
        return Update(cue,dist,remaining,route.timeLeft(progress),reroute,speech,offRoad,arrived,!far,after)
    }
}

// Compare a bounded sample of the remaining route. Avoid using the order
// of the network response as an identifier for the user's selected road.
internal fun closestAlternative(old: Route, progress: Double, choices: List<Route>): Int {
    if (choices.size < 2) return 0
    val sample = (1..16).map { n ->
        val d = progress + (old.meters-progress)*n/17.0
        val i = old.offsets.binarySearch(d).let { if (it < 0) -it-1 else it }.coerceIn(1,old.points.lastIndex)
        val t = (d-old.offsets[i-1]) / (old.offsets[i]-old.offsets[i-1]).coerceAtLeast(0.001)
        val a = old.points[i-1]
        val b = old.points[i]
        Place("",a.lat+(b.lat-a.lat)*t,a.lon+(b.lon-a.lon)*t)
    }
    return choices.indices.maxByOrNull { i ->
        val candidate = choices[i]
        sample.count { candidate.match(it,0.0,candidate.meters).error < 60 } * 2 +
            if (candidate.summary == old.summary) 1 else 0
    } ?: 0
}

// Smooth change from motorway overview to junction detail, with velocity in m/s.
internal fun driveZoom(speed: Double, distance: Double): Double {
    val cruise = 17.0 - (speed / 36.0).coerceIn(0.0,1.0) * 2.6
    val approach = (1.0 - distance / max(220.0,speed*14)).coerceIn(0.0,1.0)
    return cruise + (17.35-cruise)*approach
}

internal fun Cue.lanePrompt(): String {
    if (lanes.size < 2 || lanes.count { it.valid } != 1) return ""
    return when {
        lanes.first().valid -> ". Usa la corsia di sinistra"
        lanes.last().valid -> ". Usa la corsia di destra"
        lanes.size == 3 -> ". Usa la corsia centrale"
        else -> ""
    }
}
