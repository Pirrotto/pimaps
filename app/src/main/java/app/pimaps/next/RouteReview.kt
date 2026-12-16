package app.pimaps.next

import kotlin.math.abs
import kotlin.math.ceil

// Adapters receive the candidate in memory. Never infer traffic from design speeds.
// An adapter must establish the road, direction and applicability before returning an event.
internal fun interface RoadSource {
    fun observations(route: Route): List<RoadReport>
}

internal data class RoadReport(
    val source: String, val eventKey: String, val seenAtMs: Long, val expiresMs: Long,
    val closed: Boolean = false, val delaySeconds: Int = 0
)

internal data class RoadReview(val reports: List<RoadReport>) {
    val closed get() = reports.any { it.closed }
    val delay get() = reports.sumOf { it.delaySeconds.toLong() }
    val label get() = when {
        closed -> res(R.string.road_closed)
        reports.isEmpty() -> res(R.string.road_no_live)
        delay > 0 -> res(R.string.road_delay, durationLabel(delay.toDouble()))
        else -> res(R.string.road_no_delay)
    }
}

internal class RoadReviewEngine(private val sources: List<RoadSource> = emptyList()) {
    fun review(route: Route,now: Long): RoadReview {
        val unique = mutableMapOf<String,RoadReport>()
        for (source in sources) {
            val reports = try { source.observations(route) }
                catch (e: java.util.concurrent.CancellationException) { throw e }
                catch (_: Exception) { continue }
            for (r in reports) {
                if (r.source.isBlank() || r.eventKey.isBlank() || r.expiresMs <= now ||
                    r.seenAtMs !in (now-600_000L)..now || r.delaySeconds !in 0..86400) continue
                val old = unique[r.eventKey]
                if (old == null || r.seenAtMs > old.seenAtMs ||
                    (r.seenAtMs == old.seenAtMs && r.closed && !old.closed)) unique[r.eventKey] = r
            }
        }
        return RoadReview(unique.values.toList())
    }

    fun compare(routes: List<Route>,now: Long): List<Route> {
        val accepted = mutableListOf<Route>()
        for (route in routes) route.road = review(route,now)
        for (candidate in routes.filterNot { it.road.closed }.sortedWith(compareBy<Route> { it.seconds }.thenBy { it.meters })) {
            if (accepted.none { it.samePath(candidate) }) accepted += candidate
            if (accepted.size == 3) break
        }
        return accepted
    }
}

// Bounded sampling, independent of the number of geometry vertices. Keep distinct stops.
internal fun Route.samePath(other: Route): Boolean {
    if (via != other.via || abs(meters-other.meters) > meters*0.008) return false
    val n = ceil(meters/60).toInt().coerceIn(24,384)
    for (i in 0..n) {
        val fraction = i.toDouble()/n
        if (pointAt(fraction*meters).distance(other.pointAt(fraction*other.meters)) > 18) return false
    }
    return true
}

/** Short note beside duration and arrival when no live traffic was applied to this route. */
internal fun Route.trafficNote(): String? = if (road.reports.isEmpty()) res(R.string.no_traffic) else null

internal fun Route.comparison(fastest: Route): String {
    val delta = ceil(seconds/60).toInt() - ceil(fastest.seconds/60).toInt()
    val time = if (this === fastest) null else if (delta == 0) res(R.string.compare_same) else res(R.string.compare_more, delta)
    val shorter = fastest.meters - meters
    val saving = if (shorter > 100) res(R.string.compare_saving, distanceLabel(shorter)) else null
    return listOfNotNull(distanceLabel(meters), time, saving).joinToString(" · ")
}
