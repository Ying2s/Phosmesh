package com.dian.app

import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal const val ORGANIC_GRID_SIDE = 4
internal const val ORGANIC_DOT_COUNT = ORGANIC_GRID_SIDE * ORGANIC_GRID_SIDE
internal const val LONG_REFRESH_THRESHOLD_MS = 450L
internal const val ORGANIC_CYCLE_MS = 5600
private const val SHAPE_COUNT = 4
private const val GRID_SPAN = 0.82f
private const val OUTER_RING_COUNT = 12
private const val INNER_RING_COUNT = 4
private const val OUTER_RING_BASE = 0.84f
private const val OUTER_RING_WAVE = 0.14f
private const val OUTER_WAVE_LOBES = 3f
private const val INNER_RING_RADIUS = 0.34f
private const val PINWHEEL_ARMS = 4
private const val PINWHEEL_INNER = 0.24f
private const val PINWHEEL_STEP = 0.23f
private const val PINWHEEL_TWIST = 0.36f
private const val STAR_OUTER_RADIUS = 0.94f
private const val STAR_INNER_RADIUS = 0.42f
private const val STAR_BREATHE_AMP = 0.12f
private const val SMOOTH_THREE = 3f
private const val SMOOTH_TWO = 2f
private const val FULL_RAD = (PI * 2.0).toFloat()

internal fun organicMatrixDotPosition(
    index: Int,
    cyclePhase: Float,
    morphStrength: Float,
): Offset {
    val grid = squareGridPoint(index)
    if (morphStrength <= 0f) return grid
    val scaled = cyclePhase * SHAPE_COUNT
    val stage = scaled.toInt() % SHAPE_COUNT
    val nextStage = (stage + 1) % SHAPE_COUNT
    val rawT = scaled - scaled.toInt()
    val smoothT = rawT * rawT * (SMOOTH_THREE - SMOOTH_TWO * rawT)
    val a = shapePoint(stage, index, cyclePhase)
    val b = shapePoint(nextStage, index, cyclePhase)
    val morphed = Offset(a.x + (b.x - a.x) * smoothT, a.y + (b.y - a.y) * smoothT)
    return Offset(
        grid.x + (morphed.x - grid.x) * morphStrength,
        grid.y + (morphed.y - grid.y) * morphStrength,
    )
}

private fun shapePoint(stage: Int, index: Int, phase: Float): Offset =
    when (stage) {
        0 -> squareGridPoint(index)
        1 -> waveCirclePoint(index, phase)
        2 -> pinwheelPoint(index, phase)
        else -> breathingStarPoint(index, phase)
    }

private fun squareGridPoint(index: Int): Offset {
    val row = index / ORGANIC_GRID_SIDE
    val col = index % ORGANIC_GRID_SIDE
    val half = (ORGANIC_GRID_SIDE - 1) / 2f
    return Offset((col - half) / half * GRID_SPAN, (row - half) / half * GRID_SPAN)
}

private fun waveCirclePoint(index: Int, phase: Float): Offset {
    val spin = phase * FULL_RAD
    return if (index < OUTER_RING_COUNT) {
        val theta = FULL_RAD * index / OUTER_RING_COUNT + spin
        val r = OUTER_RING_BASE + OUTER_RING_WAVE * sin(theta * OUTER_WAVE_LOBES - spin * 2f)
        Offset(cos(theta) * r, sin(theta) * r)
    } else {
        val innerIdx = index - OUTER_RING_COUNT
        val theta = FULL_RAD * innerIdx / INNER_RING_COUNT - spin
        Offset(cos(theta) * INNER_RING_RADIUS, sin(theta) * INNER_RING_RADIUS)
    }
}

private fun pinwheelPoint(index: Int, phase: Float): Offset {
    val arm = index % PINWHEEL_ARMS
    val step = index / PINWHEEL_ARMS
    val baseAngle = FULL_RAD * arm / PINWHEEL_ARMS + phase * FULL_RAD
    val angle = baseAngle + step * PINWHEEL_TWIST
    val radius = PINWHEEL_INNER + step * PINWHEEL_STEP
    return Offset(cos(angle) * radius, sin(angle) * radius)
}

private fun breathingStarPoint(index: Int, phase: Float): Offset {
    val theta = FULL_RAD * index / ORGANIC_DOT_COUNT
    val breathe = sin(phase * FULL_RAD * 2f) * STAR_BREATHE_AMP
    val base = if (index % 2 == 0) STAR_OUTER_RADIUS else STAR_INNER_RADIUS
    val radius = base + (if (index % 2 == 0) breathe else -breathe)
    return Offset(cos(theta) * radius, sin(theta) * radius)
}
