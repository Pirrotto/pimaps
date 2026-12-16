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

    private fun cueIndex(at: Double) = route.cues.indexOfFirst { it.arrival || it.meters >= at-5 }

    // Stage 1 and 2 are advance warnings, stage 3 is the phrase at the maneuver.
    // Each stage is said once per cue, whichever position source reached it first.
    private fun announce(index: Int, dist: Double, v: Double, now: Long, maxStage: Int): String? {
        val cue = route.cues[index]
        val after = route.cues.getOrNull(index+1)
        val reached = when {
            dist <= max(22.0, v*4) -> 3
            dist <= when { v >= 26 -> 500; v >= 16 -> 350; else -> 200 } -> 2
            v >= 26 && dist <= 2000 -> 1
            v >= 16 && dist <= 1000 -> 1
            else -> 0
        }
        val next = min(reached,maxStage)
        if (next <= stage || (next != 3 && now-lastVoice < 4500)) return null
        stage = next
        lastVoice = now
        val meters = if (dist > 300) (dist/100).roundToInt()*100 else (dist/10).roundToInt()*10
        val range = when (meters) {
            1000 -> phrase(R.string.spoken_km_1)
            1500 -> phrase(R.string.spoken_km_1_5)
            2000 -> phrase(R.string.spoken_km_2)
            else -> phrase(R.string.spoken_metres, meters)
        }
        val lane = if (stage == 2 && dist >= 150) cue.lanePrompt() else ""
        return when {
            stage < 3 -> phrase(R.string.guide_in, range, cue.text.replaceFirstChar { it.lowercase() }) + lane
            after != null && after.meters-cue.meters in 5.0..55.0 &&
                after.symbol in listOf("→","←") && cue.symbol in listOf("→","←") ->
                phrase(if (after.symbol == "→") R.string.guide_then_right else R.string.guide_then_left, cue.text)
            else -> cue.text
        }
    }

    /** Advance warnings from the visual estimate while the GPS is lost (tunnel). Only stage 1 and 2:
     *  the phrase at the maneuver and the arrival wait for a real fix. Progress, deviation and
     *  arrival state are not touched, so the estimate never reaches routing decisions. */
    fun estimate(at: Double, now: Long, speed: Double): String? {
        if (arrived || !speed.isFinite() || speed < 0) return null
        val index = cueIndex(max(progress,at))
        val cue = route.cues[index]
        if (cue.arrival) return null
        if (index != lastCue) { lastCue = index; stage = 0 }
        return announce(index,max(0.0,cue.meters-max(progress,at)),speed,now,2)
    }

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
        val index = cueIndex(progress)
        val cue = route.cues[index]
        val dist = max(0.0, cue.meters-progress)
        val after = route.cues.getOrNull(index+1)
        var speech: String? = null
        if (index != lastCue) { lastCue = index; stage = 0 }
        val required = if (velocity == null) 15000L else 4000L
        if (!arrived && near && now-nearSince!! >= required) {
            arrived = true
            speech = phrase(R.string.guide_arrived)
        } else if (!arrived && !far && !cue.arrival) {
            speech = announce(index,dist,velocity ?: 0.0,now,3)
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
        lanes.first().valid -> phrase(R.string.lane_left)
        lanes.last().valid -> phrase(R.string.lane_right)
        lanes.size == 3 -> phrase(R.string.lane_centre)
        else -> ""
    }
}
