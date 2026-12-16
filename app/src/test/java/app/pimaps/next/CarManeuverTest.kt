package app.pimaps.next

import androidx.car.app.navigation.model.LaneDirection
import androidx.car.app.navigation.model.Maneuver
import org.junit.Assert.assertEquals
import org.junit.Test

class CarManeuverTest : ItalianTexts() {
    private fun cue(type: String, modifier: String = "", exit: Int = 0, left: Boolean = false, angle: Int = 0,
        arrival: Boolean = false, symbol: String = "↑") =
        Cue(0.0, "", symbol, arrival = arrival, type = type, modifier = modifier, exit = exit,
            leftDriving = left, exitAngle = angle)

    private fun check(expected: Int, c: Cue) = assertEquals("${c.type} ${c.modifier}", expected, c.maneuverType())

    @Test fun turns() {
        check(Maneuver.TYPE_STRAIGHT, cue("turn", "straight"))
        check(Maneuver.TYPE_TURN_SLIGHT_LEFT, cue("turn", "slight left"))
        check(Maneuver.TYPE_TURN_SLIGHT_RIGHT, cue("turn", "slight right"))
        check(Maneuver.TYPE_TURN_NORMAL_LEFT, cue("turn", "left"))
        check(Maneuver.TYPE_TURN_NORMAL_RIGHT, cue("turn", "right"))
        check(Maneuver.TYPE_TURN_SHARP_LEFT, cue("turn", "sharp left"))
        check(Maneuver.TYPE_TURN_SHARP_RIGHT, cue("turn", "sharp right"))
        check(Maneuver.TYPE_TURN_NORMAL_RIGHT, cue("continue", "right"))
        check(Maneuver.TYPE_TURN_NORMAL_LEFT, cue("end of road", "left"))
        check(Maneuver.TYPE_TURN_NORMAL_RIGHT, cue("end of road", "right"))
    }

    @Test fun uTurnsFollowTheDrivingSide() {
        check(Maneuver.TYPE_U_TURN_LEFT, cue("turn", "uturn"))
        check(Maneuver.TYPE_U_TURN_RIGHT, cue("turn", "uturn", left = true))
        check(Maneuver.TYPE_U_TURN_LEFT, cue("continue", "uturn"))
    }

    @Test fun ramps() {
        check(Maneuver.TYPE_ON_RAMP_SLIGHT_RIGHT, cue("on ramp", "slight right"))
        check(Maneuver.TYPE_ON_RAMP_SLIGHT_LEFT, cue("on ramp", "slight left"))
        check(Maneuver.TYPE_ON_RAMP_NORMAL_RIGHT, cue("on ramp", "right"))
        check(Maneuver.TYPE_ON_RAMP_NORMAL_LEFT, cue("on ramp", "left"))
        check(Maneuver.TYPE_ON_RAMP_SHARP_RIGHT, cue("on ramp", "sharp right"))
        check(Maneuver.TYPE_ON_RAMP_SLIGHT_RIGHT, cue("on ramp", "straight"))
        check(Maneuver.TYPE_ON_RAMP_SLIGHT_LEFT, cue("on ramp", "straight", left = true))
        check(Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT, cue("off ramp", "slight right"))
        check(Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT, cue("off ramp", "slight left"))
        check(Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT, cue("off ramp", "right"))
        check(Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT, cue("off ramp", "left"))
        check(Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT, cue("off ramp", ""))
    }

    @Test fun forksAndMerges() {
        check(Maneuver.TYPE_FORK_LEFT, cue("fork", "slight left"))
        check(Maneuver.TYPE_FORK_RIGHT, cue("fork", "slight right"))
        check(Maneuver.TYPE_MERGE_LEFT, cue("merge", "slight left"))
        check(Maneuver.TYPE_MERGE_RIGHT, cue("merge", "slight right"))
        check(Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED, cue("merge", "straight"))
    }

    @Test fun roundaboutsTurnCounterClockwiseWhenDrivingOnTheRight() {
        check(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE, cue("roundabout", "right", exit = 2, angle = 90))
        check(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, cue("roundabout", "right", exit = 2))
        check(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW, cue("rotary", "left", exit = 3))
        check(Maneuver.TYPE_ROUNDABOUT_ENTER_CCW, cue("roundabout", "straight"))
        check(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW_WITH_ANGLE, cue("roundabout", "left", exit = 1, left = true, angle = 90))
        check(Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW, cue("roundabout", "left", exit = 1, left = true))
        check(Maneuver.TYPE_ROUNDABOUT_ENTER_CW, cue("rotary", "", left = true))
    }

    @Test fun destinations() {
        check(Maneuver.TYPE_DESTINATION, cue("arrive", arrival = true))
        check(Maneuver.TYPE_DESTINATION_LEFT, cue("arrive", "left", arrival = true))
        check(Maneuver.TYPE_DESTINATION_RIGHT, cue("arrive", "slight right", arrival = true))
        check(Maneuver.TYPE_DESTINATION_STRAIGHT, cue("arrive", "straight", arrival = true))
    }

    @Test fun cuesWithoutOsrmDataUseTheSymbol() {
        check(Maneuver.TYPE_TURN_NORMAL_LEFT, cue("", symbol = "←"))
        check(Maneuver.TYPE_TURN_SLIGHT_RIGHT, cue("", symbol = "↗"))
        check(Maneuver.TYPE_STRAIGHT, cue("", symbol = "↑"))
        check(Maneuver.TYPE_DESTINATION, cue("", arrival = true, symbol = "⚑"))
    }

    @Test fun parsedRouteGivesTheExpectedCarManeuvers() {
        val via = Place("Tappa", LAT0 + 1000 / METRE, LON0)
        val cues = parseRoutes(resource("osrm-via.json"), via).single().cues
        assertEquals(listOf(
            Maneuver.TYPE_TURN_NORMAL_RIGHT,
            Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE,
            Maneuver.TYPE_ON_RAMP_SLIGHT_RIGHT,
            Maneuver.TYPE_MERGE_LEFT,
            Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT,
            Maneuver.TYPE_TURN_NORMAL_LEFT,
            Maneuver.TYPE_DESTINATION_RIGHT,
        ), cues.map { it.maneuverType() })
    }

    @Test fun laneShapes() {
        assertEquals(LaneDirection.SHAPE_STRAIGHT, laneShape("straight", false))
        assertEquals(LaneDirection.SHAPE_SLIGHT_LEFT, laneShape("slight left", false))
        assertEquals(LaneDirection.SHAPE_NORMAL_RIGHT, laneShape("right", false))
        assertEquals(LaneDirection.SHAPE_SHARP_LEFT, laneShape("sharp left", false))
        assertEquals(LaneDirection.SHAPE_U_TURN_LEFT, laneShape("uturn", false))
        assertEquals(LaneDirection.SHAPE_U_TURN_RIGHT, laneShape("uturn", true))
        assertEquals(LaneDirection.SHAPE_UNKNOWN, laneShape("none", false))
    }

    @Test fun onlyTheDirectionOfTheManeuverIsRecommended() {
        val lanes = listOf(
            Lane("←", false, listOf("left")),
            Lane("↑→", true, listOf("straight", "right")),
            Lane("→", true, listOf("right")),
        )
        val c = Cue(0.0, "Gira a destra", "→", lanes = lanes, type = "turn", modifier = "right")
        assertEquals(listOf(
            listOf(LaneDirection.SHAPE_NORMAL_LEFT to false),
            listOf(LaneDirection.SHAPE_STRAIGHT to false, LaneDirection.SHAPE_NORMAL_RIGHT to true),
            listOf(LaneDirection.SHAPE_NORMAL_RIGHT to true),
        ), c.laneDirections())
    }

    @Test fun validLaneWithoutAMatchingIndicationIsRecommendedWhole() {
        val lanes = listOf(Lane("↑", false, listOf("straight")), Lane("↑↗", true, listOf("straight", "slight right")))
        val c = Cue(0.0, "Prendi l’uscita", "↗", lanes = lanes, type = "off ramp", modifier = "right")
        assertEquals(listOf(LaneDirection.SHAPE_STRAIGHT to true, LaneDirection.SHAPE_SLIGHT_RIGHT to true),
            c.laneDirections()[1])
    }
}
