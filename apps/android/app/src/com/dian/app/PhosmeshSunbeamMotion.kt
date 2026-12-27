package com.dian.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

internal const val SUNBEAM_DROP_START_S = 0.10f
internal const val SUNBEAM_DROP_END_S = 0.72f
internal const val SUNBEAM_WALK_END_S = 1.88f
internal const val SUNBEAM_OPEN_END_S = 2.06f
internal const val SUNBEAM_POUR_END_S = 2.74f
internal const val SUNBEAM_SWEEP_LOW_S = 3.44f
internal const val SUNBEAM_RETURN_END_S = 3.88f
internal const val SUNBEAM_DOCK_START_S = 3.92f
internal const val SUNBEAM_DOCK_END_S = 4.42f
internal const val SUNBEAM_SKIP_FADE_S = 0.22f
internal const val SUNBEAM_IDLE_REST_MS = 2600L
internal const val SUNBEAM_MICRO_SWEEP_MS = 1150

private const val DROP_GRID_X = 13
private const val DROP_START_Y = -42
private const val DROP_END_Y = 13
private const val DROP_BREAKPOINT = 0.78f
private const val DROP_CURVE_SPLIT = 0.84f
private const val DROP_CURVE_TAIL = 0.16f
private const val DROP_TRAIL_LEN = 4
private const val DROP_TRAIL_DECAY = 0.58f
private const val WALK_LINEAR_WEIGHT = 0.18f
private const val WALK_EASE_WEIGHT = 0.82f
private const val WALK_TRAIL_LEN = 4
private const val WALK_TRAIL_DECAY = 0.62f
private const val WALK_LINGER_S = 0.30f
private const val WALK_LINGER_DECAY = 0.50f
private const val POUR_LINEAR_WEIGHT = 0.24f
private const val POUR_SINE_WEIGHT = 0.76f
private const val POUR_START_OFFSET = -0.05f
private const val POUR_RANGE = 1.38f
private const val POUR_START_DEG = 44f
private const val POUR_DRIFT_DEG = 4f
private const val POUR_INTENSITY_BASE = 0.96f
private const val POUR_INTENSITY_GAIN = 0.14f
private const val POUR_WIDTH_BASE = 0.94f
private const val POUR_WIDTH_GAIN = 0.10f
private const val SPILL_RAMP_START = 0.10f
private const val SPILL_RAMP_END = 0.55f
private const val SWEEP_START_DEG = 40f
private const val SWEEP_END_DEG = -38f
private const val SWEEP_REACH = 1.35f
private const val SWEEP_INTENSITY_BASE = 1.10f
private const val SWEEP_INTENSITY_GAIN = 0.08f
private const val SWEEP_WIDTH_BASE = 1.04f
private const val SWEEP_WIDTH_GAIN = 0.10f
private const val RETURN_INTENSITY_DROP = 0.10f
private const val RETURN_WIDTH_DROP = 0.04f
private const val MICRO_SWEEP_AMP_DEG = 11.5f
private const val MICRO_SWEEP_INTENSITY_GAIN = 0.10f
private const val MICRO_SWEEP_WIDTH_GAIN = 0.06f
private const val MICRO_FLOW_BASE = 2f
private const val MICRO_FLOW_GAIN = 2.4f
private const val SCRIM_FADE_END = 0.75f
private const val BORDER_FADE_START = 0.25f
private const val BORDER_FADE_END = 0.95f
private const val CLIP_START_EPS = 0.02f
private const val DISSOLVE_BASE = 0.78f
private const val DISSOLVE_RANGE = 0.22f
private const val HERO_CENTER_Y_RATIO = 0.415f
private const val HERO_DIAMETER_RATIO = 0.625f
private const val DOCK_ARC_PX_RATIO = -0.04f
private const val DISC_WAKE_DELAY = 0.09f
private const val DISC_WAKE_SPAN = 0.11f
private const val BASE_PRESENCE_END = 0.14f
private const val SOFT_RIM_START = 0.88f
private const val SOFT_RIM_END = 1.02f
private const val SOFT_RIM_RAD_BASE = 0.65f
private const val SOFT_RIM_RAD_GAIN = 0.35f
private const val HEAD_PROX_RADIUS = 24f
private const val HEAD_PROX_SIGMA = 10.5f
private const val HEAD_RING_CENTER = 9f
private const val HEAD_RING_SIGMA = 8.5f
private const val HEAD_GREEN_WEIGHT = 0.85f
private const val HEAD_EMERALD_WEIGHT = 0.55f
private const val HEAD_PROX_RAD_GAIN = 0.62f
private const val HEAD_RING_RAD_GAIN = 0.28f
private const val LED_HEAD_THRESHOLD = 0.9f
private const val LED_BLEND_GAIN = 1.15f
private const val LED_RAD_BASE = 0.65f
private const val LED_RAD_GAIN = 1.65f
private const val FALL_RAD_BASE = 0.55f
private const val FALL_HALO_ALPHA = 0.24f
private const val FALL_HALO_MULT = 2.1f
private const val APERTURE_BLEND_S = 0.18f
private const val APERTURE_OPEN_WEIGHT = 0.88f
private const val VIEW_MARGIN_PX = 12f
private const val MIN_VISIBLE_ALPHA = 0.004f
private const val MIN_SPILL_EPS = 0.005f
private const val HALF = 0.5f
private const val CUBIC_EASE_FACTOR = 4f
private const val FULL_PI = PI.toFloat()

private data class GridCell(val gx: Int, val gy: Int)

private data class TrailCell(val gx: Int, val gy: Int, val strength: Float)

private data class TravelerSnapshot(
    val headX: Float,
    val headY: Float,
    val influence: Float,
    val trails: List<TrailCell>,
)

private data class SplashFrameState(
    val timeSec: Float,
    val fadeAlpha: Float,
    val dockProgress: Float,
    val apertureActive: Boolean,
    val openProgress: Float,
    val flowPhase: Float,
    val fieldParams: SunbeamFieldParams,
    val traveler: TravelerSnapshot?,
)

private data class SplashTransform(
    val unitScale: Float,
    val centerX: Float,
    val centerY: Float,
    val mapOriginX: Float,
    val mapOriginY: Float,
    val borderAlpha: Float,
    val clipToCircle: Boolean,
)

private data class BeamKinematics(
    val pourReach: Float,
    val angleDeg: Float,
    val intensity: Float,
    val widthBreath: Float,
    val spillExtend: Float,
)

private object SunbeamPaths {
    val dropPath: List<GridCell> =
        (DROP_START_Y..DROP_END_Y step 2).map { gy -> GridCell(DROP_GRID_X, gy) }

    val walkPath: List<GridCell> =
        listOf(
            GridCell(13, 13),
            GridCell(15, 13),
            GridCell(16, 12),
            GridCell(17, 11),
            GridCell(17, 9),
            GridCell(18, 8),
            GridCell(19, 7),
            GridCell(21, 7),
            GridCell(21, 5),
            GridCell(22, 4),
            GridCell(21, 3),
        )

    fun snapshotAt(
        path: List<GridCell>,
        progress: Float,
        trailLen: Int,
        decay: Float,
    ): TravelerSnapshot {
        val idx = min(path.lastIndex, floor(progress * path.size).toInt())
        val head = path[idx]
        val trails = ArrayList<TrailCell>(trailLen + 1)
        for (k in 0..trailLen) {
            if (idx - k >= 0) {
                val cell = path[idx - k]
                trails.add(TrailCell(cell.gx, cell.gy, if (k == 0) 1f else decay.pow(k)))
            }
        }
        return TravelerSnapshot(
            headX = SUNBEAM_ORIGIN + head.gx * SUNBEAM_STEP,
            headY = SUNBEAM_ORIGIN + head.gy * SUNBEAM_STEP,
            influence = 1f,
            trails = trails,
        )
    }
}

internal fun DrawScope.drawPhosmeshBadgeFrame(microSweepProgress: Float?) {
    drawRect(color = SUNBEAM_BG_COLOR)
    val scale = size.minDimension / SUNBEAM_VIEWPORT
    val angleDeg: Float
    val intensity: Float
    val widthBreath: Float
    val flowPhase: Float
    if (microSweepProgress != null) {
        val env = sin(sunbeamClamp01(microSweepProgress) * FULL_PI)
        angleDeg = MICRO_SWEEP_AMP_DEG * sin(microSweepProgress * FULL_PI * 2f) * env
        intensity = 1f + MICRO_SWEEP_INTENSITY_GAIN * env
        widthBreath = 1f + MICRO_SWEEP_WIDTH_GAIN * env
        flowPhase = MICRO_FLOW_BASE + microSweepProgress * MICRO_FLOW_GAIN
    } else {
        angleDeg = 0f
        intensity = 1f
        widthBreath = 1f
        flowPhase = MICRO_FLOW_BASE
    }
    val params =
        SunbeamFieldParams.fromAngle(
            rayAngleRad = SUNBEAM_BASE_ANGLE_RAD + angleDeg * SUNBEAM_DEG_TO_RAD,
            pourReach = SWEEP_REACH,
            openProgress = 1f,
            intensity = intensity,
            widthBreath = widthBreath,
            spillExtend = 0f,
            flowPhase = flowPhase,
        )
    val badgeDots = SunbeamLattice.badgeDots
    for (i in badgeDots.indices) {
        val dot = badgeDots[i]
        val sample = evaluateSlitSunbeamDot(dot, params)
        val color = sample?.color ?: SUNBEAM_SUBSTRATE_COLOR
        val radius = sample?.radius ?: SUNBEAM_BASE_DOT_R
        drawCircle(
            color = color,
            radius = radius * scale,
            center = Offset(dot.cx * scale, dot.cy * scale),
        )
    }
}

internal fun DrawScope.drawPhosmeshSplashFrame(
    timeSec: Float,
    fadeAlpha: Float,
    targetCenter: Offset,
    targetDiameterPx: Float,
    borderStrokePx: Float,
) {
    val state = buildSplashFrameState(timeSec, fadeAlpha)
    val scrimAlpha = fadeAlpha * (1f - sunbeamSmoothstep(0f, SCRIM_FADE_END, state.dockProgress))
    if (scrimAlpha > MIN_VISIBLE_ALPHA) {
        drawRect(color = SUNBEAM_BG_COLOR.copy(alpha = scrimAlpha))
    }
    if (fadeAlpha <= MIN_VISIBLE_ALPHA) return

    val transform = buildSplashTransform(size, state, targetCenter, targetDiameterPx)
    if (transform.clipToCircle) {
        val clipRadius = SUNBEAM_HALF_VIEWPORT * transform.unitScale
        val circlePath =
            Path().apply {
                addOval(
                    androidx.compose.ui.geometry.Rect(
                        center = Offset(transform.centerX, transform.centerY),
                        radius = clipRadius,
                    )
                )
            }
        clipPath(circlePath) {
            drawCircle(
                color = SUNBEAM_BG_COLOR.copy(alpha = fadeAlpha),
                radius = clipRadius + 2f,
                center = Offset(transform.centerX, transform.centerY),
            )
            drawSplashDots(state, transform)
        }
    } else {
        drawSplashDots(state, transform)
    }

    if (transform.borderAlpha > MIN_VISIBLE_ALPHA) {
        drawCircle(
            color = SUNBEAM_RIM_BORDER_COLOR.copy(alpha = transform.borderAlpha),
            radius = SUNBEAM_HALF_VIEWPORT * transform.unitScale,
            center = Offset(transform.centerX, transform.centerY),
            style = Stroke(width = borderStrokePx),
        )
    }
    drawFallingDropAboveDisc(state, transform)
}

private fun DrawScope.drawSplashDots(state: SplashFrameState, transform: SplashTransform) {
    val dissolveScale = DISSOLVE_BASE + DISSOLVE_RANGE * state.fadeAlpha
    val baseDiscPresence = sunbeamSmoothstep(0f, BASE_PRESENCE_END, state.timeSec)
    val dots =
        if (state.fieldParams.spillExtend > MIN_SPILL_EPS && !transform.clipToCircle) {
            SunbeamLattice.allDots
        } else {
            SunbeamLattice.discDots
        }
    for (i in dots.indices) {
        val dot = dots[i]
        val px = transform.mapOriginX + dot.cx * transform.unitScale
        val py = transform.mapOriginY + dot.cy * transform.unitScale
        val inBounds =
            px >= -VIEW_MARGIN_PX &&
                px <= size.width + VIEW_MARGIN_PX &&
                py >= -VIEW_MARGIN_PX &&
                py <= size.height + VIEW_MARGIN_PX
        if (!inBounds) continue
        if (dot.inDisc) {
            drawDiscDot(dot, px, py, state, transform, baseDiscPresence, dissolveScale)
        } else if (state.apertureActive) {
            val sample = evaluateSlitSunbeamDot(dot, state.fieldParams)
            if (sample != null && sample.alpha > MIN_VISIBLE_ALPHA) {
                drawCircle(
                    color = sample.color.copy(alpha = sample.alpha * state.fadeAlpha),
                    radius =
                        max(SUNBEAM_MIN_DOT_R, sample.radius * dissolveScale) * transform.unitScale,
                    center = Offset(px, py),
                )
            }
        }
    }
}

private fun DrawScope.drawDiscDot(
    dot: SunbeamDot,
    px: Float,
    py: Float,
    state: SplashFrameState,
    transform: SplashTransform,
    baseDiscPresence: Float,
    dissolveScale: Float,
) {
    val wakeStart = dot.distNormDisc * DISC_WAKE_DELAY
    val radialWake = sunbeamSmoothstep(wakeStart, wakeStart + DISC_WAKE_SPAN, state.timeSec)
    if (radialWake <= MIN_VISIBLE_ALPHA) return

    val softRim =
        if (transform.clipToCircle) 1f
        else 1f - sunbeamSmoothstep(SOFT_RIM_START, SOFT_RIM_END, dot.distNormDisc)
    var color =
        sunbeamLerpColor(
            SUNBEAM_BG_COLOR,
            SUNBEAM_SUBSTRATE_COLOR,
            radialWake * baseDiscPresence * softRim,
        )
    var radius = SUNBEAM_BASE_DOT_R * radialWake * (SOFT_RIM_RAD_BASE + SOFT_RIM_RAD_GAIN * softRim)

    val traveler = state.traveler
    if (traveler != null && traveler.influence > MIN_VISIBLE_ALPHA) {
        val distHead = hypot(dot.cx - traveler.headX, dot.cy - traveler.headY)
        if (distHead < HEAD_PROX_RADIUS) {
            val prox = sunbeamGaussian(distHead, HEAD_PROX_SIGMA) * traveler.influence
            val ring =
                sunbeamGaussian(distHead - HEAD_RING_CENTER, HEAD_RING_SIGMA) * traveler.influence
            color = sunbeamLerpColor(color, SUNBEAM_SHADOW_COLOR, ring * HEAD_GREEN_WEIGHT)
            color = sunbeamLerpColor(color, SUNBEAM_EMERALD_COLOR, prox * HEAD_EMERALD_WEIGHT)
            radius += prox * HEAD_PROX_RAD_GAIN + ring * HEAD_RING_RAD_GAIN
        }
        val trailStrength =
            traveler.trails.firstOrNull { it.gx == dot.gx && it.gy == dot.gy }?.strength ?: 0f
        if (trailStrength > 0f) {
            val ledColor =
                if (trailStrength > LED_HEAD_THRESHOLD) SUNBEAM_LED_CORE_COLOR
                else sunbeamLerpColor(SUNBEAM_EMERALD_COLOR, SUNBEAM_LED_AMBER_COLOR, trailStrength)
            color = sunbeamLerpColor(color, ledColor, min(1f, trailStrength * LED_BLEND_GAIN))
            radius = max(radius, LED_RAD_BASE + trailStrength * LED_RAD_GAIN)
        }
    }

    if (state.apertureActive) {
        val sample = evaluateSlitSunbeamDot(dot, state.fieldParams)
        if (sample != null) {
            val blendIn = sunbeamSmoothstep(0f, APERTURE_BLEND_S, state.flowPhase)
            color =
                sunbeamLerpColor(
                    color,
                    sample.color,
                    max(blendIn, state.openProgress * APERTURE_OPEN_WEIGHT),
                )
            radius = max(radius * (1f - blendIn), sample.radius)
        }
    }

    drawCircle(
        color = color.copy(alpha = state.fadeAlpha),
        radius = max(SUNBEAM_MIN_DOT_R, radius * dissolveScale) * transform.unitScale,
        center = Offset(px, py),
    )
}

private fun DrawScope.drawFallingDropAboveDisc(
    state: SplashFrameState,
    transform: SplashTransform,
) {
    val trails = state.traveler?.trails ?: return
    val dissolveScale = DISSOLVE_BASE + DISSOLVE_RANGE * state.fadeAlpha
    for (i in trails.indices) {
        val item = trails[i]
        val cx = SUNBEAM_ORIGIN + item.gx * SUNBEAM_STEP
        val cy = SUNBEAM_ORIGIN + item.gy * SUNBEAM_STEP
        val outsideDisc =
            hypot(cx - SUNBEAM_HALF_VIEWPORT, cy - SUNBEAM_HALF_VIEWPORT) > SUNBEAM_DISC_R
        val px = transform.mapOriginX + cx * transform.unitScale
        val py = transform.mapOriginY + cy * transform.unitScale
        val inVerticalBounds = py >= -VIEW_MARGIN_PX && py <= size.height + VIEW_MARGIN_PX
        if (outsideDisc && inVerticalBounds) {
            val dotColor =
                if (item.strength > LED_HEAD_THRESHOLD) SUNBEAM_LED_CORE_COLOR
                else sunbeamLerpColor(SUNBEAM_EMERALD_COLOR, SUNBEAM_LED_AMBER_COLOR, item.strength)
            val dotRadius =
                (FALL_RAD_BASE + item.strength * LED_RAD_GAIN) * dissolveScale * transform.unitScale
            if (item.strength > LED_HEAD_THRESHOLD) {
                drawCircle(
                    color = SUNBEAM_LED_AMBER_COLOR.copy(alpha = FALL_HALO_ALPHA * state.fadeAlpha),
                    radius = dotRadius * FALL_HALO_MULT,
                    center = Offset(px, py),
                )
            }
            drawCircle(
                color = dotColor.copy(alpha = item.strength * state.fadeAlpha),
                radius = dotRadius,
                center = Offset(px, py),
            )
        }
    }
}

private fun buildSplashFrameState(timeSec: Float, fadeAlpha: Float): SplashFrameState {
    val dockProgress =
        if (timeSec >= SUNBEAM_DOCK_START_S) {
            sunbeamClamp01(
                (timeSec - SUNBEAM_DOCK_START_S) / (SUNBEAM_DOCK_END_S - SUNBEAM_DOCK_START_S)
            )
        } else {
            0f
        }
    val apertureActive = timeSec >= SUNBEAM_WALK_END_S
    val openProgress =
        if (apertureActive) {
            easeOutCubic((timeSec - SUNBEAM_WALK_END_S) / (SUNBEAM_OPEN_END_S - SUNBEAM_WALK_END_S))
        } else {
            0f
        }
    val flowPhase = max(0f, timeSec - SUNBEAM_WALK_END_S)
    val fieldParams = buildBeamParams(timeSec, openProgress, flowPhase)
    val traveler = buildTravelerSnapshot(timeSec)
    return SplashFrameState(
        timeSec = timeSec,
        fadeAlpha = fadeAlpha,
        dockProgress = dockProgress,
        apertureActive = apertureActive,
        openProgress = openProgress,
        flowPhase = flowPhase,
        fieldParams = fieldParams,
        traveler = traveler,
    )
}

private fun buildBeamParams(
    timeSec: Float,
    openProgress: Float,
    flowPhase: Float,
): SunbeamFieldParams {
    val kin =
        when {
            timeSec < SUNBEAM_OPEN_END_S -> BeamKinematics(0f, POUR_START_DEG, 1f, 1f, 0f)
            timeSec < SUNBEAM_POUR_END_S -> {
                val cp =
                    sunbeamClamp01(
                        (timeSec - SUNBEAM_OPEN_END_S) / (SUNBEAM_POUR_END_S - SUNBEAM_OPEN_END_S)
                    )
                val sm =
                    POUR_LINEAR_WEIGHT * cp + POUR_SINE_WEIGHT * (HALF - HALF * cos(cp * FULL_PI))
                BeamKinematics(
                    pourReach = POUR_START_OFFSET + POUR_RANGE * sm,
                    angleDeg = POUR_START_DEG - POUR_DRIFT_DEG * sm,
                    intensity = POUR_INTENSITY_BASE + POUR_INTENSITY_GAIN * sm,
                    widthBreath = POUR_WIDTH_BASE + POUR_WIDTH_GAIN * sm,
                    spillExtend = sunbeamSmoothstep(SPILL_RAMP_START, SPILL_RAMP_END, cp),
                )
            }
            timeSec < SUNBEAM_SWEEP_LOW_S -> {
                val sp =
                    easeInOutCubic(
                        (timeSec - SUNBEAM_POUR_END_S) / (SUNBEAM_SWEEP_LOW_S - SUNBEAM_POUR_END_S)
                    )
                val arc = sin(sp * FULL_PI)
                BeamKinematics(
                    pourReach = SWEEP_REACH,
                    angleDeg = SWEEP_START_DEG + (SWEEP_END_DEG - SWEEP_START_DEG) * sp,
                    intensity = SWEEP_INTENSITY_BASE + SWEEP_INTENSITY_GAIN * arc,
                    widthBreath = SWEEP_WIDTH_BASE + SWEEP_WIDTH_GAIN * arc,
                    spillExtend = 1f,
                )
            }
            timeSec < SUNBEAM_RETURN_END_S -> {
                val rp =
                    sunbeamClamp01(
                        (timeSec - SUNBEAM_SWEEP_LOW_S) /
                            (SUNBEAM_RETURN_END_S - SUNBEAM_SWEEP_LOW_S)
                    )
                val er = easeOutCubic(rp)
                BeamKinematics(
                    pourReach = SWEEP_REACH,
                    angleDeg = SWEEP_END_DEG * (1f - er),
                    intensity = SWEEP_INTENSITY_BASE - RETURN_INTENSITY_DROP * er,
                    widthBreath = SWEEP_WIDTH_BASE - RETURN_WIDTH_DROP * er,
                    spillExtend = 1f - easeInOutCubic(rp),
                )
            }
            else -> BeamKinematics(SWEEP_REACH, 0f, 1f, 1f, 0f)
        }
    return SunbeamFieldParams.fromAngle(
        rayAngleRad = SUNBEAM_BASE_ANGLE_RAD + kin.angleDeg * SUNBEAM_DEG_TO_RAD,
        pourReach = kin.pourReach,
        openProgress = openProgress,
        intensity = kin.intensity,
        widthBreath = kin.widthBreath,
        spillExtend = kin.spillExtend,
        flowPhase = flowPhase,
    )
}

private fun buildTravelerSnapshot(timeSec: Float): TravelerSnapshot? =
    when {
        timeSec in SUNBEAM_DROP_START_S..<SUNBEAM_DROP_END_S -> {
            val dp =
                sunbeamClamp01(
                    (timeSec - SUNBEAM_DROP_START_S) / (SUNBEAM_DROP_END_S - SUNBEAM_DROP_START_S)
                )
            val curved =
                if (dp < DROP_BREAKPOINT) {
                    val q = dp / DROP_BREAKPOINT
                    q * q * DROP_CURVE_SPLIT
                } else {
                    val tail = easeOutCubic((dp - DROP_BREAKPOINT) / (1f - DROP_BREAKPOINT))
                    DROP_CURVE_SPLIT + tail * DROP_CURVE_TAIL
                }
            SunbeamPaths.snapshotAt(SunbeamPaths.dropPath, curved, DROP_TRAIL_LEN, DROP_TRAIL_DECAY)
        }
        timeSec in SUNBEAM_DROP_END_S..<SUNBEAM_WALK_END_S -> {
            val wp =
                sunbeamClamp01(
                    (timeSec - SUNBEAM_DROP_END_S) / (SUNBEAM_WALK_END_S - SUNBEAM_DROP_END_S)
                )
            val inv = 1f - wp
            val quad = if (wp < HALF) 2f * wp * wp else 1f - 2f * inv * inv
            val paced = WALK_LINEAR_WEIGHT * wp + WALK_EASE_WEIGHT * quad
            SunbeamPaths.snapshotAt(SunbeamPaths.walkPath, paced, WALK_TRAIL_LEN, WALK_TRAIL_DECAY)
        }
        timeSec in SUNBEAM_WALK_END_S..<(SUNBEAM_WALK_END_S + WALK_LINGER_S) -> {
            val decay = 1f - sunbeamClamp01((timeSec - SUNBEAM_WALK_END_S) / WALK_LINGER_S)
            val path = SunbeamPaths.walkPath
            val head = path.last()
            val trails =
                (1..2).map { k ->
                    val cell = path[path.lastIndex - k]
                    TrailCell(cell.gx, cell.gy, WALK_LINGER_DECAY.pow(k) * decay)
                }
            TravelerSnapshot(
                headX = SUNBEAM_ORIGIN + head.gx * SUNBEAM_STEP,
                headY = SUNBEAM_ORIGIN + head.gy * SUNBEAM_STEP,
                influence = decay,
                trails = trails,
            )
        }
        else -> null
    }

private fun buildSplashTransform(
    canvasSize: Size,
    state: SplashFrameState,
    targetCenter: Offset,
    targetDiameterPx: Float,
): SplashTransform {
    val startScale = (canvasSize.minDimension * HERO_DIAMETER_RATIO) / SUNBEAM_VIEWPORT
    val startCx = canvasSize.width * HALF
    val startCy = canvasSize.height * HERO_CENTER_Y_RATIO
    val endScale = targetDiameterPx / SUNBEAM_VIEWPORT
    val easeDock = easeInOutCubic(state.dockProgress)
    val unitScale = startScale + (endScale - startScale) * easeDock
    val arcX = sin(state.dockProgress * FULL_PI) * (canvasSize.width * DOCK_ARC_PX_RATIO)
    val centerX = startCx + (targetCenter.x - startCx) * easeDock + arcX
    val centerY = startCy + (targetCenter.y - startCy) * easeDock
    return SplashTransform(
        unitScale = unitScale,
        centerX = centerX,
        centerY = centerY,
        mapOriginX = centerX - SUNBEAM_HALF_VIEWPORT * unitScale,
        mapOriginY = centerY - SUNBEAM_HALF_VIEWPORT * unitScale,
        borderAlpha =
            sunbeamSmoothstep(BORDER_FADE_START, BORDER_FADE_END, state.dockProgress) *
                state.fadeAlpha,
        clipToCircle = state.dockProgress > CLIP_START_EPS,
    )
}

private fun easeOutCubic(t: Float): Float {
    val inv = 1f - sunbeamClamp01(t)
    return 1f - inv * inv * inv
}

private fun easeInOutCubic(t: Float): Float {
    val c = sunbeamClamp01(t)
    val inv = 1f - c
    return if (c < HALF) {
        CUBIC_EASE_FACTOR * c * c * c
    } else {
        1f - CUBIC_EASE_FACTOR * inv * inv * inv
    }
}
