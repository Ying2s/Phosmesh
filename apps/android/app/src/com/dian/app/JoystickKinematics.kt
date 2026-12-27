package com.dian.app

import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

private const val HALF_CANVAS_FRACTION = 0.5f
private const val QUARTER_CANVAS_FRACTION = 0.25f
private const val MAX_LIFT_FRACTION = 0.44f
private const val MIN_MAX_LIFT_PX = 220f
private const val MIN_BOOST_HALF_PX = 128f
private const val BOOST_RAMP_SPAN = 0.65f
private const val BOOST_BASE_MULTIPLIER = 4.0f
private const val BOOST_MAX_MULTIPLIER = 8.0f
private const val DOWN_BOOST_LIFT_RATIO = 0.72f
private const val EDGE_HOLD_RAMP_SEC = 0.45f
private const val EDGE_HOLD_DELAY_SEC = 0.16f
private const val LIFT_START_DOWN_DP = 16f
private const val BOTTOM_EDGE_TRIGGER_DP = 24f
private const val LIFT_SPEED_PX_PER_SEC = 460f
private const val LIFT_RETURN_SPEED_PX_PER_SEC = 760f
private const val LIFT_FOLLOW_GAIN = 1.6f
private const val FINGER_STOP_WINDOW_MS = 180L
private const val FINGER_MOVE_EPS_PX = 2.5f

internal data class JoystickMotionInput(
    val vector: Offset = Offset.Zero,
    val boost: Float = 1f,
)

internal class DownwardLiftTracker {
    var liftPx: Float = 0f
        private set

    var edgeHoldSec: Float = 0f
        private set

    private var lastScreenY: Float = 0f
    private var lastMoveTimeMs: Long = 0L
    private var initialized: Boolean = false

    fun reset() {
        liftPx = 0f
        edgeHoldSec = 0f
        lastScreenY = 0f
        lastMoveTimeMs = 0L
        initialized = false
    }

    fun recordFinger(screenDeltaY: Float) {
        val nowMs = SystemClock.uptimeMillis()
        if (!initialized) {
            initialized = true
            lastScreenY = screenDeltaY
            lastMoveTimeMs = nowMs
            return
        }
        if (abs(screenDeltaY - lastScreenY) > FINGER_MOVE_EPS_PX) {
            lastScreenY = screenDeltaY
            lastMoveTimeMs = nowMs
        }
    }

    fun step(
        screenDeltaY: Float,
        dtSec: Float,
        boardHeightPx: Float,
        density: Float,
    ): Boolean {
        val nowMs = SystemClock.uptimeMillis()
        val maxLift = (boardHeightPx * MAX_LIFT_FRACTION).coerceAtLeast(MIN_MAX_LIFT_PX)
        val startPx = LIFT_START_DOWN_DP * density
        val edgePx = BOTTOM_EDGE_TRIGGER_DP * density
        val atEdge = screenDeltaY >= edgePx
        val fingerMoving = nowMs - lastMoveTimeMs <= FINGER_STOP_WINDOW_MS
        liftPx =
            when {
                atEdge -> (liftPx + LIFT_SPEED_PX_PER_SEC * dtSec).coerceAtMost(maxLift)
                screenDeltaY > startPx && fingerMoving -> {
                    val target = ((screenDeltaY - startPx) * LIFT_FOLLOW_GAIN).coerceAtMost(maxLift)
                    val stepped = (liftPx + LIFT_SPEED_PX_PER_SEC * dtSec).coerceAtMost(maxLift)
                    maxOf(liftPx, minOf(maxLift, maxOf(target, stepped)))
                }
                screenDeltaY < 0f ->
                    (liftPx - LIFT_RETURN_SPEED_PX_PER_SEC * dtSec).coerceAtLeast(0f)
                else -> liftPx
            }
        edgeHoldSec =
            if (atEdge) (edgeHoldSec + dtSec).coerceAtMost(EDGE_HOLD_DELAY_SEC + EDGE_HOLD_RAMP_SEC)
            else 0f
        return atEdge
    }
}

internal fun computeOmniJoystickInput(
    effectiveDelta: Offset,
    boardSize: IntSize,
    maxDeflectPx: Float,
): JoystickMotionInput {
    val len = hypot(effectiveDelta.x, effectiveDelta.y)
    if (len <= 0f) return JoystickMotionInput()
    val mag = (len / maxDeflectPx).coerceIn(0f, 1f)
    val vector = Offset((effectiveDelta.x / len) * mag, (effectiveDelta.y / len) * mag)
    val threshold =
        (minOf(boardSize.width, boardSize.height) * QUARTER_CANVAS_FRACTION).coerceAtLeast(
            MIN_BOOST_HALF_PX
        )
    val boost = boostForRatio(len / threshold)
    return JoystickMotionInput(vector, boost)
}

internal fun computeVerticalJoystickInput(
    effectiveDeltaY: Float,
    boardHeightPx: Int,
    maxDeflectPx: Float,
    atBottomEdge: Boolean,
    edgeHoldSec: Float,
): JoystickMotionInput {
    if (effectiveDeltaY == 0f) return JoystickMotionInput()
    val mag = (abs(effectiveDeltaY) / maxDeflectPx).coerceIn(0f, 1f)
    val vector = Offset(0f, sign(effectiveDeltaY) * mag)
    val boost =
        computeVerticalBoost(
            effectiveDeltaY,
            boardHeightPx,
            atBottomEdge,
            edgeHoldSec,
        )
    return JoystickMotionInput(vector, boost)
}

private fun boostForRatio(ratio: Float): Float {
    if (ratio <= 1f) return 1f
    val extra = ((ratio - 1f) / BOOST_RAMP_SPAN).coerceIn(0f, 1f)
    return BOOST_BASE_MULTIPLIER + (BOOST_MAX_MULTIPLIER - BOOST_BASE_MULTIPLIER) * extra
}

private fun computeVerticalBoost(
    deltaY: Float,
    height: Int,
    atBottomEdge: Boolean,
    edgeHoldSec: Float,
): Float {
    val lift = (height * MAX_LIFT_FRACTION).coerceAtLeast(MIN_MAX_LIFT_PX)
    val threshold = if (deltaY < 0f) height * HALF_CANVAS_FRACTION else lift * DOWN_BOOST_LIFT_RATIO
    val spatialBoost =
        if (height > 0) boostForRatio(abs(deltaY) / threshold.coerceAtLeast(MIN_BOOST_HALF_PX))
        else 1f
    val edgeBoost =
        if (atBottomEdge && deltaY > 0f && edgeHoldSec >= EDGE_HOLD_DELAY_SEC) {
            val extra = ((edgeHoldSec - EDGE_HOLD_DELAY_SEC) / EDGE_HOLD_RAMP_SEC).coerceIn(0f, 1f)
            BOOST_BASE_MULTIPLIER + (BOOST_MAX_MULTIPLIER - BOOST_BASE_MULTIPLIER) * extra
        } else {
            1f
        }
    return maxOf(spatialBoost, edgeBoost)
}
