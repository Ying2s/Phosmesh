package com.dian.app

import android.graphics.Canvas
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random

internal const val PET_DEFAULT_INTERVAL_SEC = 15
internal const val PET_DEFAULT_DURATION_SEC = 2.5f
internal const val PET_MIN_INTERVAL_SEC = 5
internal const val PET_MAX_INTERVAL_SEC = 60
internal const val PET_MIN_DURATION_SEC = 1f
internal const val PET_MAX_DURATION_SEC = 4f
private const val BEDTIME_HOUR = 23
private const val DEFAULT_DT_MS = 16f
private const val MAX_DT_MS = 40f
private const val MS_PER_SEC = 1000f
private const val FOLLOW_TAU_MS = 115f
private const val MORPH_TAU_MS = 92f
private const val DRIFT_TAU_MS = 205f
private const val TAIL_TAU_MS = 370f
private const val STRETCH_TAU_MS = 115f
private const val MIN_VIEW_W_DP = 48f
private const val MIN_VIEW_H_DP = 64f
private const val EDGE_REST_INSET_DP = 26f
private const val DRAG_LAG_MAX_DP = 22f
private const val DRAG_CLAMP_PAD_DP = 24f
private const val GAZE_MIN_DIST_DP = 6f
private const val GAZE_RATIO = 0.42f
private const val WAVE_END_MARGIN_DP = 36f
private const val PAUSE_LOOK_START_MS = 230f
private const val PAUSE_LOOK_SPAN_MS = 720f
private const val PAUSE_TURN_THRESHOLD = 0.56f
private const val PAUSE_DONE_MS = 1120f
private const val TURN_PROBABILITY = 0.42f
private const val MIN_SPAN_MS = 2500f
private const val RAND_SPAN_MS = 4300f
private const val MIN_PACE_DP = 28f
private const val RAND_PACE_DP = 20f
private const val WAVE_OSC_DIVISOR = 390f
private const val WAVE_OSC_AMP = 0.1f
private const val WAVE_IDLE_DELAY_MS = 900L
private const val SLEEPY_IDLE_MS = 32000L
private const val PREV_TILE_TAIL_MS = 250L
private const val PREV_TILE_MIN_AGE_MS = 120L
private const val TRANSITION_TOTAL_MS = 640L
private const val GLANCE_HOLD_MS = 1680L
private const val INACTIVE_FACE_MS = -5000L
private const val HALF = 0.5f
private const val GAZE_CENTER_IDX = 4
private const val GAZE_STRIDE = 3

internal class PetRhythmPreferences(
    var autoCarousel: Boolean = true,
    var intervalSec: Int = PET_DEFAULT_INTERVAL_SEC,
    var durationSec: Float = PET_DEFAULT_DURATION_SEC,
    var lastGoodnightDate: String = "",
)

internal class PetSimulationState(private val catalog: FloatingPetCatalog) {
    private val renderer = PetFrameRenderer(catalog)
    var side: Int = 1
    var woken: Boolean = false
    var dragging: Boolean = false
    var progress: Float = 0f
    var viewWidthDp: Float = 76f
    var viewHeightDp: Float = 108f
    var xDp: Float = 38f
    var yDp: Float = 54f
    var txDp: Float = 38f
    var tyDp: Float = 54f
    var peakDp: Float = 54f
    var tail = 1f
    var peek = 0f
    var stretch = 0f
    var activeTile: PetDotTile? = null
    var previousTile: PetDotTile? = null
    var glanceTile: PetDotTile? = null
    var faceStartMs = INACTIVE_FACE_MS
    var untilMs = 0L

    private var heading = 1f
    private var lean = 1f
    private var drift = 0f
    private var travelMs = 0f
    private var pauseMs = 0f
    private var willTurn = false
    private var paceDp = 36f
    private var spanMs = 2850f
    private var lastMs = -1L
    private var idleSinceMs = 0L
    private var nextIdleMs = Long.MAX_VALUE
    private var sleeping = false
    private var alternate = false
    private var phraseIndex = -1
    private var moodIndex = -1

    fun configureViewport(widthDp: Float, heightDp: Float, rightSide: Boolean) {
        viewWidthDp = widthDp.coerceAtLeast(MIN_VIEW_W_DP)
        viewHeightDp = heightDp.coerceAtLeast(MIN_VIEW_H_DP)
        side = if (rightSide) 1 else -1
        val restX =
            if (woken) viewWidthDp * HALF
            else if (side > 0) viewWidthDp - EDGE_REST_INSET_DP else EDGE_REST_INSET_DP
        txDp = restX
        tyDp = viewHeightDp * HALF
        if (lastMs < 0L) {
            xDp = txDp
            yDp = tyDp
            peakDp = viewHeightDp * HALF
        }
    }

    fun setWokenState(on: Boolean, nowMs: Long, rhythm: PetRhythmPreferences) {
        woken = on
        sleeping = false
        idleSinceMs = nowMs
        faceStartMs = INACTIVE_FACE_MS
        untilMs = 0L
        activeTile = null
        previousTile = null
        txDp =
            if (on) viewWidthDp * HALF
            else if (side > 0) viewWidthDp - EDGE_REST_INSET_DP else EDGE_REST_INSET_DP
        tyDp = viewHeightDp * HALF
        if (!on) {
            peakDp = viewHeightDp * HALF
            heading = if (Random.nextBoolean()) 1f else -1f
            lean = heading
            tail = heading
            drift = 0f
            travelMs = 0f
            pauseMs = 0f
            peek = 0f
            stretch = 0f
        }
        restartIdleTimer(nowMs, rhythm)
    }

    fun onDragDelta(dxDp: Float, dyDp: Float, nowMs: Long) {
        // Keep the drawn ball in screen coordinates while the touch window follows the finger.
        xDp =
            (xDp - dxDp)
                .coerceIn(txDp - DRAG_LAG_MAX_DP, txDp + DRAG_LAG_MAX_DP)
                .coerceIn(DRAG_CLAMP_PAD_DP, viewWidthDp - DRAG_CLAMP_PAD_DP)
        yDp =
            (yDp - dyDp)
                .coerceIn(tyDp - DRAG_LAG_MAX_DP, tyDp + DRAG_LAG_MAX_DP)
                .coerceIn(DRAG_CLAMP_PAD_DP, viewHeightDp - DRAG_CLAMP_PAD_DP)
        idleSinceMs = nowMs
        faceStartMs = INACTIVE_FACE_MS
    }

    fun onDragReleased(
        totalDxDp: Float,
        totalDyDp: Float,
        nowMs: Long,
        rhythm: PetRhythmPreferences,
    ) {
        val threshold = max(GAZE_MIN_DIST_DP, hypot(totalDxDp, totalDyDp) * GAZE_RATIO)
        val gx = if (abs(totalDxDp) > threshold) sign(totalDxDp).toInt() else 0
        val gy = if (abs(totalDyDp) > threshold) sign(totalDyDp).toInt() else 0
        val idx = (GAZE_CENTER_IDX + gy * GAZE_STRIDE + gx).coerceIn(0, catalog.looks.lastIndex)
        val look = catalog.looks[idx]
        glanceTile = look
        presentTile(look, nowMs, rhythm)
        untilMs = nowMs + GLANCE_HOLD_MS
        idleSinceMs = nowMs
    }

    fun restartIdleTimer(nowMs: Long, rhythm: PetRhythmPreferences) {
        val clampedSec = rhythm.intervalSec.coerceIn(PET_MIN_INTERVAL_SEC, PET_MAX_INTERVAL_SEC)
        nextIdleMs =
            if (rhythm.autoCarousel) nowMs + clampedSec * MS_PER_SEC.toLong() else Long.MAX_VALUE
    }

    fun stepAndDraw(
        canvas: Canvas,
        nowMs: Long,
        density: Float,
        rhythm: PetRhythmPreferences,
        onGoodnightShown: (String) -> Unit,
    ) {
        val dt =
            if (lastMs < 0L) DEFAULT_DT_MS else (nowMs - lastMs).toFloat().coerceIn(0f, MAX_DT_MS)
        lastMs = nowMs
        val targetProgress = if (woken) 1f else 0f
        progress += (targetProgress - progress) * (1f - exp(-dt / MORPH_TAU_MS))
        if (!woken && !dragging && nowMs - idleSinceMs > WAVE_IDLE_DELAY_MS) {
            stepEdgeWave(dt)
        }
        val readyForCarousel = woken && !dragging && rhythm.autoCarousel
        if (readyForCarousel && nowMs >= nextIdleMs && nowMs >= untilMs) {
            triggerIdleCarousel(nowMs, rhythm, onGoodnightShown)
        }
        val follow = 1f - exp(-dt / FOLLOW_TAU_MS)
        xDp += (txDp - xDp) * follow
        yDp += (tyDp - yDp) * follow
        renderer.render(canvas, this, nowMs, density)
    }

    private fun stepEdgeWave(dt: Float) {
        val minPeak = WAVE_END_MARGIN_DP
        val maxPeak = (viewHeightDp - WAVE_END_MARGIN_DP).coerceAtLeast(minPeak)
        val atEnd = (peakDp <= minPeak && heading < 0f) || (peakDp >= maxPeak && heading > 0f)
        if (pauseMs <= 0f && (travelMs > spanMs || atEnd)) {
            pauseMs = 1f
            willTurn = atEnd || Random.nextFloat() < TURN_PROBABILITY
        }
        val targetSpeed =
            if (pauseMs > 0f) {
                advanceWavePause(dt)
                0f
            } else {
                travelMs += dt
                lean = heading
                heading * paceDp * (1f + WAVE_OSC_AMP * sin(travelMs / WAVE_OSC_DIVISOR))
            }
        drift += (targetSpeed - drift) * (1f - exp(-dt / DRIFT_TAU_MS))
        tail += (lean - tail) * (1f - exp(-dt / TAIL_TAU_MS))
        stretch += (lean - stretch) * (1f - exp(-dt / STRETCH_TAU_MS))
        peakDp = (peakDp + drift * dt / MS_PER_SEC).coerceIn(minPeak, maxPeak)
    }

    private fun advanceWavePause(dt: Float) {
        pauseMs += dt
        val lookPhase = ((pauseMs - PAUSE_LOOK_START_MS) / PAUSE_LOOK_SPAN_MS).coerceIn(0f, 1f)
        peek = sin(lookPhase * PI.toFloat())
        if (lookPhase > PAUSE_TURN_THRESHOLD && willTurn) lean = -heading
        if (pauseMs > PAUSE_DONE_MS) {
            if (willTurn) heading = -heading
            travelMs = 0f
            pauseMs = 0f
            spanMs = MIN_SPAN_MS + Random.nextFloat() * RAND_SPAN_MS
            paceDp = MIN_PACE_DP + Random.nextFloat() * RAND_PACE_DP
        }
    }

    private fun triggerIdleCarousel(
        nowMs: Long,
        rhythm: PetRhythmPreferences,
        onGoodnightShown: (String) -> Unit,
    ) {
        val todayStr = LocalDate.now().toString()
        val isBedtime = LocalTime.now().hour == BEDTIME_HOUR && todayStr != rhythm.lastGoodnightDate
        when {
            isBedtime -> {
                rhythm.lastGoodnightDate = todayStr
                onGoodnightShown(todayStr)
                presentTile(catalog.bedtimeWord, nowMs, rhythm)
            }
            nowMs - idleSinceMs > SLEEPY_IDLE_MS && !sleeping -> {
                sleeping = true
                presentTile(catalog.blinkClosed, nowMs, rhythm)
            }
            else -> {
                alternate = !alternate
                if (alternate) {
                    moodIndex = (moodIndex + 1) % catalog.moodCycle.size
                    presentTile(catalog.moodCycle[moodIndex], nowMs, rhythm)
                } else {
                    phraseIndex = (phraseIndex + 1) % catalog.words.size
                    presentTile(catalog.words[phraseIndex], nowMs, rhythm)
                }
            }
        }
    }

    private fun presentTile(tile: PetDotTile, nowMs: Long, rhythm: PetRhythmPreferences) {
        val hasPrevious =
            faceStartMs >= 0L &&
                nowMs < untilMs - PREV_TILE_TAIL_MS &&
                nowMs > faceStartMs + PREV_TILE_MIN_AGE_MS
        previousTile = if (hasPrevious) activeTile else null
        activeTile = tile
        faceStartMs = nowMs
        val holdSec = rhythm.durationSec.coerceIn(PET_MIN_DURATION_SEC, PET_MAX_DURATION_SEC)
        untilMs = nowMs + TRANSITION_TOTAL_MS + (holdSec * MS_PER_SEC).toLong()
        restartIdleTimer(nowMs, rhythm)
    }
}
