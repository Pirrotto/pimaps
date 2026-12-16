package app.pimaps.next

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.car.app.navigation.model.LaneDirection
import androidx.core.graphics.createBitmap
import androidx.car.app.navigation.model.Maneuver
import kotlin.math.cos
import kotlin.math.sin
import androidx.car.app.navigation.model.Lane as CarLane

// Android Auto maneuver from OSRM's type, modifier and exit. Cues built without OSRM data
// (tests, older saved state) fall back to the arrow symbol.
internal fun Cue.maneuverType(): Int {
    val m = modifier
    val left = "left" in m
    val right = "right" in m
    fun side(l: Int, r: Int, none: Int) = when { left -> l; right -> r; else -> none }
    fun turn() = when {
        m == "uturn" -> if (leftDriving) Maneuver.TYPE_U_TURN_RIGHT else Maneuver.TYPE_U_TURN_LEFT
        "slight" in m -> side(Maneuver.TYPE_TURN_SLIGHT_LEFT, Maneuver.TYPE_TURN_SLIGHT_RIGHT, Maneuver.TYPE_STRAIGHT)
        "sharp" in m -> side(Maneuver.TYPE_TURN_SHARP_LEFT, Maneuver.TYPE_TURN_SHARP_RIGHT, Maneuver.TYPE_STRAIGHT)
        else -> side(Maneuver.TYPE_TURN_NORMAL_LEFT, Maneuver.TYPE_TURN_NORMAL_RIGHT, Maneuver.TYPE_STRAIGHT)
    }
    if (arrival) return side(Maneuver.TYPE_DESTINATION_LEFT, Maneuver.TYPE_DESTINATION_RIGHT,
        if (m == "straight") Maneuver.TYPE_DESTINATION_STRAIGHT else Maneuver.TYPE_DESTINATION)
    if (type.isEmpty()) return when (symbol) {
        "←" -> Maneuver.TYPE_TURN_NORMAL_LEFT
        "→" -> Maneuver.TYPE_TURN_NORMAL_RIGHT
        "↖" -> Maneuver.TYPE_TURN_SLIGHT_LEFT
        "↗" -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
        "↶" -> if (leftDriving) Maneuver.TYPE_U_TURN_RIGHT else Maneuver.TYPE_U_TURN_LEFT
        else -> Maneuver.TYPE_STRAIGHT
    }
    return when (type) {
        "roundabout", "rotary", "roundabout turn" -> when {
            exit <= 0 -> if (leftDriving) Maneuver.TYPE_ROUNDABOUT_ENTER_CW else Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
            exitAngle in 1..360 -> if (leftDriving) Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW_WITH_ANGLE
                else Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE
            else -> if (leftDriving) Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW else Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        }
        "on ramp" -> when {
            m == "uturn" -> if (leftDriving) Maneuver.TYPE_ON_RAMP_U_TURN_RIGHT else Maneuver.TYPE_ON_RAMP_U_TURN_LEFT
            "sharp" in m -> side(Maneuver.TYPE_ON_RAMP_SHARP_LEFT, Maneuver.TYPE_ON_RAMP_SHARP_RIGHT, Maneuver.TYPE_STRAIGHT)
            left && "slight" !in m -> Maneuver.TYPE_ON_RAMP_NORMAL_LEFT
            right && "slight" !in m -> Maneuver.TYPE_ON_RAMP_NORMAL_RIGHT
            else -> side(Maneuver.TYPE_ON_RAMP_SLIGHT_LEFT, Maneuver.TYPE_ON_RAMP_SLIGHT_RIGHT,
                if (leftDriving) Maneuver.TYPE_ON_RAMP_SLIGHT_LEFT else Maneuver.TYPE_ON_RAMP_SLIGHT_RIGHT)
        }
        "off ramp" -> when {
            (left || right) && "slight" !in m -> side(Maneuver.TYPE_OFF_RAMP_NORMAL_LEFT, Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT, 0)
            else -> side(Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT, Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT,
                if (leftDriving) Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT else Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT)
        }
        "fork" -> side(Maneuver.TYPE_FORK_LEFT, Maneuver.TYPE_FORK_RIGHT, Maneuver.TYPE_STRAIGHT)
        "merge" -> side(Maneuver.TYPE_MERGE_LEFT, Maneuver.TYPE_MERGE_RIGHT, Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED)
        "end of road" -> if (m == "uturn") turn() else
            side(Maneuver.TYPE_TURN_NORMAL_LEFT, Maneuver.TYPE_TURN_NORMAL_RIGHT, Maneuver.TYPE_STRAIGHT)
        else -> turn()
    }
}

internal fun Cue.carManeuver(): Maneuver {
    val kind = maneuverType()
    val builder = Maneuver.Builder(kind)
    // maneuverType() picks these types only with exit >= 1 and exitAngle in 1..360.
    if (kind in roundaboutWithExit) builder.setRoundaboutExitNumber(exit.coerceAtLeast(1))
    if (kind == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW_WITH_ANGLE ||
        kind == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE) builder.setRoundaboutExitAngle(exitAngle.coerceIn(1,360))
    return builder.build()
}

private val roundaboutWithExit = setOf(
    Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW, Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW,
    Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW_WITH_ANGLE, Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE
)

internal fun laneShape(indication: String, leftDriving: Boolean): Int = when (indication) {
    "straight" -> LaneDirection.SHAPE_STRAIGHT
    "slight left" -> LaneDirection.SHAPE_SLIGHT_LEFT
    "slight right" -> LaneDirection.SHAPE_SLIGHT_RIGHT
    "left" -> LaneDirection.SHAPE_NORMAL_LEFT
    "right" -> LaneDirection.SHAPE_NORMAL_RIGHT
    "sharp left" -> LaneDirection.SHAPE_SHARP_LEFT
    "sharp right" -> LaneDirection.SHAPE_SHARP_RIGHT
    "uturn" -> if (leftDriving) LaneDirection.SHAPE_U_TURN_RIGHT else LaneDirection.SHAPE_U_TURN_LEFT
    else -> LaneDirection.SHAPE_UNKNOWN
}

/** Shape and recommendation for every indication of every lane, left to right. In a valid lane with
 *  several indications only the one that matches the maneuver is recommended, when one matches. */
internal fun Cue.laneDirections(): List<List<Pair<Int, Boolean>>> = lanes.map { lane ->
    val matching = lane.indications.filter { it == modifier || (modifier.isEmpty() && it == "straight") }
    lane.indications.map { indication ->
        val recommended = lane.valid && (lane.indications.size == 1 || matching.isEmpty() || indication in matching)
        laneShape(indication, leftDriving) to recommended
    }
}

internal fun Cue.carLanes(): List<CarLane> = laneDirections().map { directions ->
    CarLane.Builder().apply {
        for ((shape, recommended) in directions) addDirection(LaneDirection.create(shape, recommended))
    }.build()
}

// Turn angle of an arrow for each lane shape, in degrees clockwise from straight ahead.
private fun angleOf(shape: Int): Float? = when (shape) {
    LaneDirection.SHAPE_STRAIGHT -> 0f
    LaneDirection.SHAPE_SLIGHT_LEFT -> -45f
    LaneDirection.SHAPE_SLIGHT_RIGHT -> 45f
    LaneDirection.SHAPE_NORMAL_LEFT -> -90f
    LaneDirection.SHAPE_NORMAL_RIGHT -> 90f
    LaneDirection.SHAPE_SHARP_LEFT -> -135f
    LaneDirection.SHAPE_SHARP_RIGHT -> 135f
    else -> null
}

/** White arrows for every lane; the recommended directions are bright, the others dimmed. */
internal fun Cue.lanesBitmap(laneWidth: Int = 64, height: Int = 96): Bitmap {
    val directions = laneDirections()
    val bitmap = createBitmap(laneWidth * directions.size.coerceAtLeast(1), height)
    val canvas = Canvas(bitmap)
    val stroke = laneWidth * 0.11f
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 255, 255, 255); strokeWidth = laneWidth * 0.03f
    }
    directions.forEachIndexed { i, lane ->
        val cx = laneWidth * (i + 0.5f)
        if (i > 0) canvas.drawLine(laneWidth * i.toFloat(), height * 0.15f, laneWidth * i.toFloat(), height * 0.85f, divider)
        // Dimmed directions first, so a recommended arrow is drawn on top where they share the stem.
        for ((shape, recommended) in lane.sortedBy { it.second }) {
            val color = if (recommended) Color.WHITE else Color.argb(105, 255, 255, 255)
            line.color = color
            head.color = color
            arrow(canvas, shape, cx, height.toFloat(), laneWidth.toFloat(), line, head)
        }
    }
    return bitmap
}

private fun arrow(canvas: Canvas, shape: Int, cx: Float, height: Float, width: Float, line: Paint, head: Paint) {
    val bottom = height * 0.88f
    val bend = height * 0.52f
    val length = height * 0.30f
    val size = width * 0.20f
    val path = Path().apply { moveTo(cx, bottom); lineTo(cx, bend) }
    val tipX: Float
    val tipY: Float
    val direction: Float
    val angle = angleOf(shape)
    if (angle != null) {
        val r = Math.toRadians(angle.toDouble())
        tipX = cx + (sin(r) * length).toFloat() * 0.6f
        tipY = bend - (cos(r) * length).toFloat() - if (angle == 0f) length * 0.25f else 0f
        path.lineTo(tipX, tipY)
        direction = angle
    } else {
        // U-turn (or unknown, drawn as straight): stem up, half circle, down.
        val left = shape == LaneDirection.SHAPE_U_TURN_LEFT
        val right = shape == LaneDirection.SHAPE_U_TURN_RIGHT
        if (left || right) {
            val r = width * 0.18f
            val centre = if (left) cx - r else cx + r
            path.arcTo(RectF(centre - r, bend - r, centre + r, bend + r), if (left) 0f else 180f, if (left) -180f else 180f, false)
            tipX = if (left) cx - 2 * r else cx + 2 * r
            tipY = bend + length * 0.55f
            path.lineTo(tipX, tipY)
            direction = 180f
        } else {
            tipX = cx
            tipY = bend - length * 1.25f
            path.lineTo(tipX, tipY)
            direction = 0f
        }
    }
    canvas.drawPath(path, line)
    val r = Math.toRadians(direction.toDouble())
    val fx = sin(r).toFloat()
    val fy = -cos(r).toFloat()
    canvas.drawPath(Path().apply {
        moveTo(tipX + fx * size, tipY + fy * size)
        lineTo(tipX - fy * size * 0.9f - fx * size * 0.3f, tipY + fx * size * 0.9f - fy * size * 0.3f)
        lineTo(tipX + fy * size * 0.9f - fx * size * 0.3f, tipY - fx * size * 0.9f - fy * size * 0.3f)
        close()
    }, head)
}
