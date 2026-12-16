package app.pimaps.next

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideTest {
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

    @Test fun reliableGpsNeedsSatellitesAccuracyAndAFreshFix() {
        assertTrue(reliableGps(true, 10f, 500))
        assertFalse(reliableGps(false, 10f, 500))
        assertFalse(reliableGps(true, 40f, 500))
        assertFalse(reliableGps(true, 10f, 15_000))
    }
}
