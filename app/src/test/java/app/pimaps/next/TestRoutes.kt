package app.pimaps.next

import kotlin.math.cos

// Test geometry: a road due north from a point near Uster. One metre of road is
// 1/111195 degree of latitude, the same factor used by Place.distance.
internal const val LAT0 = 47.34
internal const val LON0 = 8.72
internal const val METRE = 111195.0

/** Point [meters] along the test road, moved [east] metres to the side. */
internal fun along(meters: Double, east: Double = 0.0): Place {
    val lat = LAT0 + meters / METRE
    return Place("", lat, LON0 + east / (METRE * cos(Math.toRadians(lat))))
}

/** Straight route of [length] metres with one point every 50 m and an arrival cue at the end. */
internal fun straightRoute(
    length: Double, cues: List<Cue> = emptyList(), speed: Double = 20.0, east: Double = 0.0,
    summary: String = "Test", via: Place? = null
): Route {
    val n = (length / 50).toInt()
    val offsets = (0..n).map { it * length / n }
    val points = offsets.map { along(it, east) }
    val sections = listOf(Section(0.0, 0.0), Section(length, length / speed))
    return Route(summary, points, offsets, cues + Cue(length, "Destinazione nelle vicinanze", "⚑", true),
        sections, via, 0.0)
}

internal fun resource(name: String): String =
    requireNotNull(ResourceAnchor::class.java.getResource("/$name")) { "Risorsa di test mancante: $name" }.readText()

private object ResourceAnchor
