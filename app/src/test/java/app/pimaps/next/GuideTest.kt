package app.pimaps.next

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideTest : ItalianTexts() {
    private val right = Cue(3000.0, "Gira a destra", "→")

    /** Drive at constant [speed] m/s with one fix per second. Returns (distance to cue, phrase).
     *  Tests start 3 m after the origin so that no fix falls exactly on a threshold. */
    private fun drive(guide: Guide, from: Double, to: Double, speed: Double, start: Long = 10_000L): List<Pair<Double, String>> {
        val said = mutableListOf<Pair<Double, String>>()
        var meters = from
        var time = start
        while (meters <= to) {
            val update = guide.fix(along(meters), time, 5f, speed)
            update.voice?.let { said += update.distance to it }
            meters += speed
            time += 1000
        }
        return said
    }

    @Test fun motorwaySpeedWarnsAtTwoKilometresFiveHundredMetresAndAtTheTurn() {
        val lanes = listOf(Lane("←", false), Lane("↑", false), Lane("→", true))
        val guide = Guide(straightRoute(4000.0, listOf(right.copy(lanes = lanes))))
        val said = drive(guide, 3.0, 2990.0, 30.0)
        assertEquals(listOf(
            "Tra due chilometri, gira a destra",
            "Tra 500 metri, gira a destra. Usa la corsia di destra",
            "Gira a destra",
        ), said.map { it.second })
        assertTrue(said[0].first <= 2000)
        assertTrue(said[1].first <= 500)
        assertTrue(said[2].first <= 120)
    }

    @Test fun mainRoadSpeedWarnsAtOneKilometreAndThreeHundredFiftyMetres() {
        val guide = Guide(straightRoute(4000.0, listOf(right)))
        val said = drive(guide, 3.0, 2990.0, 20.0)
        assertEquals(listOf("Tra un chilometro, gira a destra", "Tra 300 metri, gira a destra", "Gira a destra"),
            said.map { it.second })
        assertTrue(said[1].first <= 350)
    }

    @Test fun citySpeedWarnsOnlyAtTwoHundredMetresAndAtTheTurn() {
        val guide = Guide(straightRoute(4000.0, listOf(right)))
        val said = drive(guide, 3.0, 2995.0, 10.0)
        assertEquals(listOf("Tra 200 metri, gira a destra", "Gira a destra"), said.map { it.second })
        assertTrue(said[1].first <= 40)
    }

    @Test fun closeSecondTurnIsAnnouncedWithTheFirst() {
        val cues = listOf(right, Cue(3030.0, "Gira a destra su Seestrasse", "→"))
        val guide = Guide(straightRoute(4000.0, cues))
        val said = drive(guide, 3.0, 2995.0, 10.0)
        assertEquals("Gira a destra, poi subito a destra", said.last().second)
    }

    @Test fun arrivalNeedsAStopNearTheEnd() {
        val guide = Guide(straightRoute(1000.0))
        drive(guide, 0.0, 980.0, 10.0)
        var time = 200_000L
        val updates = (0..5).map { guide.fix(along(990.0), time, 5f, 0.0).also { time += 1000 } }
        assertFalse(updates[3].arrived)
        assertNull(updates[3].voice)
        assertTrue(updates[4].arrived)
        assertEquals("Sei arrivato a destinazione", updates[4].voice)
        assertNull(updates[5].voice)
    }

    @Test fun arrivalWithoutSpeedWaitsFifteenSeconds() {
        val guide = Guide(straightRoute(1000.0))
        drive(guide, 0.0, 980.0, 10.0)
        var time = 200_000L
        val updates = (0..15).map { guide.fix(along(990.0), time, 5f, null).also { time += 1000 } }
        assertFalse(updates[14].arrived)
        assertTrue(updates[15].arrived)
    }

    @Test fun offRouteAfterThreeFixesAway() {
        val guide = Guide(straightRoute(3000.0))
        drive(guide, 0.0, 500.0, 10.0)
        var time = 200_000L
        val updates = (0..2).map { guide.fix(along(510.0, east = 200.0), time, 5f, 10.0).also { time += 1000 } }
        assertEquals(listOf(false, false, true), updates.map { it.offRoad })
        assertEquals(listOf(false, false, true), updates.map { it.reroute })
        assertTrue(updates.none { it.matched })
    }

    @Test fun progressNeverGoesBackwards() {
        val guide = Guide(straightRoute(3000.0))
        drive(guide, 0.0, 800.0, 10.0)
        val before = guide.progress
        guide.fix(along(700.0), 500_000L, 5f, 10.0)
        assertEquals(before, guide.progress, 0.001)
    }

    /** 2 km tunnel from 1000 m to 3000 m, turn 300 m after the exit. Car speed 25 m/s. */
    private fun tunnelTrip(): Triple<Guide, List<String>, Long> {
        val route = straightRoute(5000.0, listOf(Cue(3300.0, "Gira a destra", "→")))
        val guide = Guide(route)
        val tunnel = Tunnel(route)
        var time = 10_000L
        var meters = 3.0
        while (meters <= 1000.0) {
            guide.fix(along(meters), time, 5f, 25.0)
            meters += 25.0
            time += 1000
        }
        tunnel.observe(guide.progress, time - 1000, 5f, 25.0, 3300.0)
        val said = mutableListOf<String>()
        val start = time - 1000
        while (time - start <= 100_000) {
            tunnel.tick(time, 25.0)?.let { e -> guide.estimate(e.meters, time, e.velocity)?.let { said += it } }
            time += 1000
        }
        return Triple(guide, said, time)
    }

    @Test fun tunnelEstimateAnnouncesTheTurnAfterTheExit() {
        val (_, said, _) = tunnelTrip()
        assertEquals(2, said.size)
        assertEquals("Tra un chilometro, gira a destra", said[0])
        assertTrue(said[1], said[1].startsWith("Tra ") && said[1].endsWith("metri, gira a destra"))
    }

    @Test fun afterTheTunnelOnlyThePhraseAtTheTurnIsSaid() {
        val (guide, _, end) = tunnelTrip()
        var time = end
        var meters = 3010.0
        val said = mutableListOf<String>()
        while (meters <= 3295.0) {
            guide.fix(along(meters), time, 5f, 25.0).voice?.let { said += it }
            meters += 25.0
            time += 1000
        }
        assertEquals(listOf("Gira a destra"), said)
    }

    @Test fun estimateNeverSaysTheManoeuvreNorTheArrival() {
        val route = straightRoute(1000.0, listOf(Cue(500.0, "Gira a sinistra", "←")))
        val guide = Guide(route)
        guide.fix(along(3.0), 10_000L, 5f, 10.0)
        val near = guide.estimate(495.0, 20_000L, 10.0)
        assertEquals("Tra 10 metri, gira a sinistra", near)
        assertNull(guide.estimate(497.0, 30_000L, 10.0))
        assertNull(guide.estimate(990.0, 40_000L, 0.0))
        assertFalse(guide.arrived)
        assertEquals(3.0, guide.progress, 0.5)
    }

    @Test fun reliableGpsNeedsSatellitesAccuracyAndAFreshFix() {
        assertTrue(reliableGps(true, 10f, 500))
        assertFalse(reliableGps(false, 10f, 500))
        assertFalse(reliableGps(true, 40f, 500))
        assertFalse(reliableGps(true, 10f, 15_000))
    }
}
