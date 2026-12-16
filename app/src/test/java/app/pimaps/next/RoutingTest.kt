package app.pimaps.next

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingTest : ItalianTexts() {
    private val via = Place("Tappa", LAT0 + 1000 / METRE, LON0)

    @Test fun parsesStopRampsRoundaboutAndLanes() {
        val routes = parseRoutes(resource("osrm-via.json"), via)
        assertEquals(1, routes.size)
        val r = routes.single()
        assertSame(via, r.via)
        assertEquals("Via punto scelto", r.summary)
        assertEquals(1000.0, r.viaAt, 0.1)
        assertEquals(4200.0, r.meters, 0.1)

        val expected = listOf(
            Triple(300.0, "Gira a destra su Bahnhofstrasse", "→"),
            Triple(700.0, "Alla rotonda prendi la seconda uscita", "↻"),
            Triple(1200.0, "Prendi la rampa a destra verso A53: Zürich, Rapperswil", "↗"),
            Triple(1500.0, "Immettiti a sinistra su A53", "↖"),
            Triple(3500.0, "Prendi l’uscita a destra verso Zürich-Oerlikon", "↗"),
            Triple(3800.0, "Gira a sinistra su Thurgauerstrasse", "←"),
            Triple(4200.0, "Destinazione nelle vicinanze", "⚑"),
        )
        assertEquals(expected.size, r.cues.size)
        for ((cue, e) in r.cues.zip(expected)) {
            assertEquals(e.first, cue.meters, 0.1)
            assertEquals(e.second, cue.text)
            assertEquals(e.third, cue.symbol)
        }
        assertTrue(r.cues.last().arrival)
        assertFalse(r.cues.dropLast(1).any { it.arrival })
    }

    @Test fun lanesKeepOnlyTheValidOnesAndBecomeAPrompt() {
        val cues = parseRoutes(resource("osrm-via.json"), via).single().cues
        val turn = cues[0]
        assertEquals(listOf(Lane("←", false, listOf("left")), Lane("↑", false, listOf("straight")),
            Lane("→", true, listOf("right"))), turn.lanes)
        assertEquals(". Usa la corsia di destra", turn.lanePrompt())
        val exit = cues[4]
        assertEquals(listOf(Lane("↑", false, listOf("straight")), Lane("↑", false, listOf("straight")),
            Lane("↗", true, listOf("slight right"))), exit.lanes)
        assertEquals(". Usa la corsia di destra", exit.lanePrompt())
        assertTrue(cues[1].lanes.isEmpty())
    }

    @Test fun keepsTheOsrmManeuverFields() {
        val cues = parseRoutes(resource("osrm-via.json"), via).single().cues
        assertEquals(listOf("turn", "roundabout", "on ramp", "merge", "off ramp", "turn", "arrive"), cues.map { it.type })
        assertEquals(listOf("right", "right", "slight right", "slight left", "slight right", "left", "right"),
            cues.map { it.modifier })
        val roundabout = cues[1]
        assertEquals(2, roundabout.exit)
        assertEquals(90, roundabout.exitAngle)
        assertFalse(roundabout.leftDriving)
        assertEquals(0, cues[0].exit)
    }

    @Test fun roundaboutAngleFollowsTheDrivingSide() {
        // Entering northbound: right exit, straight on, left exit, back.
        assertEquals(90, roundaboutAngle(0, 90, leftDriving = false))
        assertEquals(180, roundaboutAngle(0, 0, leftDriving = false))
        assertEquals(270, roundaboutAngle(0, 270, leftDriving = false))
        assertEquals(0, roundaboutAngle(0, 180, leftDriving = false))
        // Clockwise roundabouts: the left exit comes first.
        assertEquals(90, roundaboutAngle(0, 270, leftDriving = true))
        assertEquals(270, roundaboutAngle(0, 90, leftDriving = true))
        assertEquals(90, roundaboutAngle(350, 80, leftDriving = false))
    }

    @Test fun durationIsTheSumOfTheSteps() {
        val json = JSONObject(resource("osrm-via.json"))
        val legs = json.getJSONArray("routes").getJSONObject(0).getJSONArray("legs")
        var total = 0.0
        for (i in 0 until legs.length()) {
            val steps = legs.getJSONObject(i).getJSONArray("steps")
            for (k in 0 until steps.length()) total += steps.getJSONObject(k).getDouble("duration")
        }
        val r = parseRoutes(json.toString(), via).single()
        assertEquals(total, r.seconds, 0.01)
        assertEquals(total, r.timeLeft(0.0), 0.01)
        assertEquals(0.0, r.timeLeft(r.meters), 0.01)
    }

    @Test fun keepsAtMostThreeAlternativesSortedByTime() {
        val routes = parseRoutes(resource("osrm-alternatives.json"))
        assertEquals(listOf("Seestrasse", "Ackerstrasse", "Bergstrasse"), routes.map { it.summary })
        assertTrue(routes.zipWithNext().all { (a, b) -> a.seconds <= b.seconds })
        assertEquals("Più veloce", routeTitle(routes, 0))
        assertEquals(140.0, routes[0].seconds, 0.2)
    }

    @Test fun pointAtInterpolatesAndClamps() {
        val r = straightRoute(1000.0)
        assertEquals(LAT0 + 125 / METRE, r.pointAt(125.0).lat, 1e-9)
        assertEquals(LAT0, r.pointAt(-10.0).lat, 1e-12)
        assertEquals(LAT0 + 1000 / METRE, r.pointAt(5000.0).lat, 1e-9)
    }

    @Test fun matchProjectsOntoTheRoad() {
        val r = straightRoute(3000.0)
        val m = r.match(along(250.0, east = 10.0), 0.0, 550.0)
        assertEquals(250.0, m.meters, 0.5)
        assertEquals(10.0, m.error, 0.2)
    }

    @Test fun matchSearchesOnlyAheadOfThePreviousFix() {
        val r = straightRoute(3000.0)
        // The point is on the road but beyond the window: the match must not jump there.
        val m = r.match(along(2000.0), 0.0, 550.0)
        assertTrue(m.meters < 700)
        assertTrue(m.error > 1000)
    }

    @Test fun distanceAndDurationLabels() {
        assertEquals("1,5 km", distanceLabel(1500.0))
        assertEquals("125 m", distanceLabel(123.0))
        assertEquals("1 min", durationLabel(10.0))
        assertEquals("1 h 5 min", durationLabel(3900.0))
    }
}
