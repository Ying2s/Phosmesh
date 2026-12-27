package com.dian.app

import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

internal const val SUNBEAM_VIEWPORT = 100f
internal const val SUNBEAM_HALF_VIEWPORT = 50f
internal const val SUNBEAM_STEP = 3.2142857f
internal const val SUNBEAM_ORIGIN = 8.2142857f
internal const val SUNBEAM_DISC_R = 57.5f
internal const val SUNBEAM_BADGE_R = 51f
internal const val SUNBEAM_BASE_DOT_R = 0.60f
internal const val SUNBEAM_MIN_DOT_R = 0.24f
internal const val SUNBEAM_SLIT_X = 78.6f
internal const val SUNBEAM_SLIT_Y = 14.4f
internal const val SUNBEAM_DEG_TO_RAD = (PI / 180.0).toFloat()
internal const val SUNBEAM_BASE_ANGLE_RAD = 127f * SUNBEAM_DEG_TO_RAD

internal val SUNBEAM_BG_COLOR = Color(0xFF0E1714)
internal val SUNBEAM_SUBSTRATE_COLOR = Color(0xFF1A2A25)
internal val SUNBEAM_SHADOW_COLOR = Color(0xFF244338)
internal val SUNBEAM_EMERALD_COLOR = Color(0xFF2C7B5E)
internal val SUNBEAM_SAGE_COLOR = Color(0xFF8BB8A8)
internal val SUNBEAM_WHITE_COLOR = Color(0xFFF5F3EC)
internal val SUNBEAM_GOLD_COLOR = Color(0xFFD8B262)
internal val SUNBEAM_GOLD_BRIGHT_COLOR = Color(0xFFEAC068)
internal val SUNBEAM_LED_AMBER_COLOR = Color(0xFFF0B956)
internal val SUNBEAM_LED_CORE_COLOR = Color(0xFFFFECBA)
internal val SUNBEAM_RIM_BORDER_COLOR = Color(0xFF313D38)

private const val GRID_MIN_X = -16
private const val GRID_MAX_X = 42
private const val GRID_MIN_Y = -18
private const val GRID_MAX_Y = 86
private const val DUST_HASH_X = 12.9898
private const val DUST_HASH_Y = 78.233
private const val DUST_HASH_SCALE = 43758.5453
private const val PHASE_SCALE_X = 0.15f
private const val PHASE_SCALE_Y = 0.19f
private const val BEHIND_EDGE_MIN = -7f
private const val BEHIND_EDGE_MAX = 0.5f
private const val MIN_VISIBLE_EPS = 0.002f
private const val RAY_BASE_DEPTH = 96f
private const val RAY_SPILL_EXTRA_DEPTH = 148f
private const val FRONT_PERP_LAG = 0.0022f
private const val FRONT_EDGE_MIN = -0.08f
private const val FRONT_EDGE_MAX = 0.22f
private const val FAN_BASE_WIDTH = 3f
private const val FAN_DEPTH_GROWTH = 20.5f
private const val FAN_DEPTH_EXP = 1.04f
private const val RAY_LINE_BASE = 0.86f
private const val RAY_LINE_AMP_A = 0.14f
private const val RAY_LINE_FREQ_A = 9.5f
private const val RAY_LINE_FLOW_A = 1.15f
private const val RAY_LINE_WOBBLE_A = 0.35f
private const val RAY_LINE_AMP_B = 0.08f
private const val RAY_LINE_FREQ_B = 17.5f
private const val RAY_LINE_FLOW_B = 0.45f
private const val SPINE_BASE_W = 2.1f
private const val SPINE_GROWTH_W = 2.2f
private const val SPINE_FADE_START = 0.36f
private const val SPINE_FADE_BASE_END = 0.78f
private const val SPINE_FADE_SPILL_BONUS = 0.35f
private const val SISTER_OFFSET_BASE = 2.8f
private const val SISTER_OFFSET_GROWTH = 5f
private const val SISTER_WIDTH_BASE = 1.6f
private const val SISTER_WIDTH_GROWTH = 1.4f
private const val SISTER_FADE_START = 0.28f
private const val SISTER_FADE_END = 1.15f
private const val SISTER_WEIGHT = 0.26f
private const val FAR_FADE_START = 0.95f
private const val FAR_FADE_END = 2.35f
private const val SAGE_WIDTH = 0.62f
private const val SAGE_RAMP_START = 0.05f
private const val SAGE_RAMP_END = 0.42f
private const val EMERALD_WIDTH = 0.96f
private const val EMERALD_RAMP_START = 0.04f
private const val EMERALD_RAMP_END = 0.34f
private const val EMERALD_FLOOR = 0.35f
private const val EMERALD_RANGE = 0.65f
private const val PINE_WIDTH = 1.46f
private const val PINE_RAMP_START = 0.06f
private const val PINE_RAMP_END = 0.36f
private const val AIR_WAVE_AMP = 0.055f
private const val AIR_WAVE_FREQ = 8.5f
private const val AIR_WAVE_SPEED = 3.8f
private const val DUST_THRESHOLD = 0.86f
private const val DUST_MIN_DEPTH = 0.18f
private const val DUST_AMP = 0.15f
private const val DUST_BASE_SPEED = 2.6f
private const val DUST_VAR_SPEED = 2.4f
private const val DUST_PHASE_MULT = 4f
private const val DUST_POWER = 3
private const val SLIT_CORE_PERP = 3.4f
private const val SLIT_CORE_OFFSET = 1f
private const val SLIT_CORE_ALONG = 5.8f
private const val SLIT_RIM_PERP_CENTER = 3.6f
private const val SLIT_RIM_PERP_W = 2.6f
private const val SLIT_RIM_ALONG_OFFSET = 1.5f
private const val SLIT_RIM_ALONG_W = 6.2f
private const val SLIT_RIM_TAIL_PERP = 4.2f
private const val SLIT_RIM_TAIL_OFFSET = 5.5f
private const val SLIT_RIM_TAIL_W = 3.4f
private const val SLIT_RIM_TAIL_WEIGHT = 0.55f
private const val WEIGHT_WHITE = 0.54f
private const val WEIGHT_SAGE = 0.39f
private const val WEIGHT_EMERALD = 0.23f
private const val WEIGHT_PINE = 0.16f
private const val WEIGHT_SLIT_CORE = 0.86f
private const val OUTSIDE_FADE_END = 225f
private const val OUTSIDE_LIGHT_FLOOR = 0.035f
private const val OUTSIDE_ALPHA_GAIN = 3.8f
private const val MAX_LIGHT = 1.16f
private const val MIN_LIGHT = 0.02f
private const val MIN_GOLD_RIM = 0.04f
private const val TIER_1_TOP = 0.14f
private const val TIER_2_TOP = 0.33f
private const val TIER_3_TOP = 0.64f
private const val TIER_4_TOP = 0.85f
private const val RAD_T1_GAIN = 0.56f
private const val RAD_T2_BASE = 1.16f
private const val RAD_T2_GAIN = 0.26f
private const val RAD_T3_BASE = 1.42f
private const val RAD_T3_GAIN = 0.42f
private const val RAD_T4_BASE = 1.84f
private const val RAD_T4_GAIN = 0.24f
private const val RAD_T5_BASE = 2.08f
private const val RAD_T5_MAX_BONUS = 0.16f
private const val RAD_T5_GAIN = 0.48f
private const val GOLD_BOOST = 1.15f
private const val GOLD_WHITE_SUPPRESS = 0.55f
private const val GOLD_THRESHOLD = 0.08f
private const val GOLD_BLEND_GAIN = 0.94f
private const val GOLD_RAD_BASE = 1.45f
private const val GOLD_RAD_GAIN = 0.78f
private const val HALF = 0.5f
private const val SMOOTH_THREE = 3f
private const val SMOOTH_TWO = 2f

internal data class SunbeamDot(
    val gx: Int,
    val gy: Int,
    val cx: Float,
    val cy: Float,
    val distCenter: Float,
    val distNormDisc: Float,
    val inDisc: Boolean,
    val dustFrac: Float,
    val phase: Float,
)

internal data class SunbeamFieldParams(
    val dirX: Float,
    val dirY: Float,
    val perpX: Float,
    val perpY: Float,
    val pourReach: Float,
    val openProgress: Float,
    val intensity: Float,
    val widthBreath: Float,
    val spillExtend: Float,
    val flowPhase: Float,
) {
    companion object {
        fun fromAngle(
            rayAngleRad: Float,
            pourReach: Float,
            openProgress: Float,
            intensity: Float,
            widthBreath: Float,
            spillExtend: Float,
            flowPhase: Float,
        ): SunbeamFieldParams {
            val dx = cos(rayAngleRad)
            val dy = sin(rayAngleRad)
            return SunbeamFieldParams(
                dirX = dx,
                dirY = dy,
                perpX = -dy,
                perpY = dx,
                pourReach = pourReach,
                openProgress = openProgress,
                intensity = intensity,
                widthBreath = widthBreath,
                spillExtend = spillExtend,
                flowPhase = flowPhase,
            )
        }
    }
}

internal data class SunbeamSample(val color: Color, val radius: Float, val alpha: Float)

internal object SunbeamLattice {
    val allDots: List<SunbeamDot> by lazy { buildAllDots() }
    val discDots: List<SunbeamDot> by lazy { allDots.filter { it.inDisc } }
    val badgeDots: List<SunbeamDot> by lazy { allDots.filter { it.distCenter <= SUNBEAM_BADGE_R } }

    private fun buildAllDots(): List<SunbeamDot> {
        val list = ArrayList<SunbeamDot>()
        for (gy in GRID_MIN_Y..GRID_MAX_Y) {
            for (gx in GRID_MIN_X..GRID_MAX_X) {
                if ((gx + gy) and 1 != 0) continue
                val cx = SUNBEAM_ORIGIN + gx * SUNBEAM_STEP
                val cy = SUNBEAM_ORIGIN + gy * SUNBEAM_STEP
                val distCenter = hypot(cx - SUNBEAM_HALF_VIEWPORT, cy - SUNBEAM_HALF_VIEWPORT)
                val seed = sin(cx * DUST_HASH_X + cy * DUST_HASH_Y) * DUST_HASH_SCALE
                val dustFrac = (seed - floor(seed)).toFloat()
                list.add(
                    SunbeamDot(
                        gx = gx,
                        gy = gy,
                        cx = cx,
                        cy = cy,
                        distCenter = distCenter,
                        distNormDisc = distCenter / SUNBEAM_DISC_R,
                        inDisc = distCenter <= SUNBEAM_DISC_R,
                        dustFrac = dustFrac,
                        phase = cx * PHASE_SCALE_X + cy * PHASE_SCALE_Y,
                    )
                )
            }
        }
        return list
    }
}

internal fun sunbeamClamp01(value: Float): Float = value.coerceIn(0f, 1f)

internal fun sunbeamSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = sunbeamClamp01((x - edge0) / (edge1 - edge0))
    return t * t * (SMOOTH_THREE - SMOOTH_TWO * t)
}

internal fun sunbeamLerpColor(start: Color, end: Color, fraction: Float): Color {
    val t = sunbeamClamp01(fraction)
    return Color(
        red = start.red + (end.red - start.red) * t,
        green = start.green + (end.green - start.green) * t,
        blue = start.blue + (end.blue - start.blue) * t,
        alpha = 1f,
    )
}

internal fun evaluateSlitSunbeamDot(dot: SunbeamDot, params: SunbeamFieldParams): SunbeamSample? {
    val rx = dot.cx - SUNBEAM_SLIT_X
    val ry = dot.cy - SUNBEAM_SLIT_Y
    val along = rx * params.dirX + ry * params.dirY
    val behindMask = sunbeamSmoothstep(BEHIND_EDGE_MIN, BEHIND_EDGE_MAX, along)
    val perp = rx * params.perpX + ry * params.perpY
    val absPerp = abs(perp)
    val maxDist = RAY_BASE_DEPTH + RAY_SPILL_EXTRA_DEPTH * params.spillExtend
    val front = params.pourReach - (max(0f, along) / maxDist + absPerp * FRONT_PERP_LAG)
    val reachMask = sunbeamSmoothstep(FRONT_EDGE_MIN, FRONT_EDGE_MAX, front) * behindMask
    val canContribute = behindMask > MIN_VISIBLE_EPS && (reachMask > MIN_VISIBLE_EPS || dot.inDisc)
    if (!canContribute) return null

    val depthNorm = max(0f, along) / RAY_BASE_DEPTH
    val fanHalfWidth =
        (FAN_BASE_WIDTH + FAN_DEPTH_GROWTH * depthNorm.pow(FAN_DEPTH_EXP)) * params.widthBreath
    val whiteRay = evaluateWhiteSpine(absPerp, depthNorm, params.spillExtend)
    val scattered = evaluateScatteredFan(dot, perp, absPerp, depthNorm, fanHalfWidth, params)
    val slitCore =
        sunbeamGaussian(absPerp, SLIT_CORE_PERP) *
            sunbeamGaussian(along - SLIT_CORE_OFFSET, SLIT_CORE_ALONG) *
            params.openProgress
    val slitGoldRim = evaluateSlitGoldRim(absPerp, along, params.openProgress)

    var light = (whiteRay + scattered) * params.intensity * reachMask + slitCore * WEIGHT_SLIT_CORE
    if (!dot.inDisc) {
        val outsideFade =
            params.spillExtend *
                (1f - sunbeamSmoothstep(SUNBEAM_DISC_R, OUTSIDE_FADE_END, dot.distCenter))
        light *= outsideFade
    }
    val visible =
        if (dot.inDisc) light > MIN_LIGHT || slitGoldRim > MIN_GOLD_RIM
        else light > OUTSIDE_LIGHT_FLOOR
    return if (!visible) {
        null
    } else {
        mapLightToSample(
            light = min(MAX_LIGHT, max(0f, light)),
            slitGoldRim = slitGoldRim,
            whiteRay = whiteRay,
            inDisc = dot.inDisc,
            spillExtend = params.spillExtend,
        )
    }
}

private fun evaluateWhiteSpine(absPerp: Float, depthNorm: Float, spillExtend: Float): Float {
    val spineW = SPINE_BASE_W + SPINE_GROWTH_W * depthNorm
    val fadeEnd = SPINE_FADE_BASE_END + SPINE_FADE_SPILL_BONUS * spillExtend
    val mainLine =
        sunbeamGaussian(absPerp, spineW) *
            (1f - sunbeamSmoothstep(SPINE_FADE_START, fadeEnd, depthNorm))
    val sisterCenter = SISTER_OFFSET_BASE + SISTER_OFFSET_GROWTH * depthNorm
    val sisterWidth = SISTER_WIDTH_BASE + SISTER_WIDTH_GROWTH * depthNorm
    val sister =
        sunbeamGaussian(absPerp - sisterCenter, sisterWidth) *
            (1f - sunbeamSmoothstep(SISTER_FADE_START, SISTER_FADE_END, depthNorm)) *
            SISTER_WEIGHT
    return mainLine * WEIGHT_WHITE + sister
}

private fun evaluateScatteredFan(
    dot: SunbeamDot,
    perp: Float,
    absPerp: Float,
    depthNorm: Float,
    fanHalfWidth: Float,
    params: SunbeamFieldParams,
): Float {
    val u = absPerp / fanHalfWidth
    val signedU = perp / fanHalfWidth
    val wobble = sin(params.flowPhase * RAY_LINE_FLOW_A) * RAY_LINE_WOBBLE_A
    val rayLines =
        RAY_LINE_BASE +
            RAY_LINE_AMP_A * cos(signedU * RAY_LINE_FREQ_A + wobble) +
            RAY_LINE_AMP_B * cos(signedU * RAY_LINE_FREQ_B - params.flowPhase * RAY_LINE_FLOW_B)
    val farFade = 1f - sunbeamSmoothstep(FAR_FADE_START, FAR_FADE_END, depthNorm)
    val sageFan =
        sunbeamGaussian(u, SAGE_WIDTH) *
            (HALF + HALF * sunbeamSmoothstep(SAGE_RAMP_START, SAGE_RAMP_END, depthNorm)) *
            farFade *
            rayLines
    val emeraldFan =
        sunbeamGaussian(u, EMERALD_WIDTH) *
            (EMERALD_FLOOR +
                EMERALD_RANGE *
                    sunbeamSmoothstep(EMERALD_RAMP_START, EMERALD_RAMP_END, depthNorm)) *
            (EMERALD_FLOOR + EMERALD_RANGE * farFade)
    val pineFan =
        sunbeamGaussian(u, PINE_WIDTH) *
            (1f -
                EMERALD_RANGE *
                    (1f - sunbeamSmoothstep(PINE_RAMP_START, PINE_RAMP_END, depthNorm))) *
            farFade
    val airWave = AIR_WAVE_AMP * sin(depthNorm * AIR_WAVE_FREQ - params.flowPhase * AIR_WAVE_SPEED)
    val dust = evaluateDustTwinkle(dot, depthNorm, params.flowPhase)
    return sageFan * WEIGHT_SAGE +
        emeraldFan * WEIGHT_EMERALD +
        pineFan * WEIGHT_PINE +
        (airWave + dust) * sageFan
}

private fun evaluateDustTwinkle(dot: SunbeamDot, depthNorm: Float, flowPhase: Float): Float {
    if (dot.dustFrac <= DUST_THRESHOLD || depthNorm <= DUST_MIN_DEPTH) return 0f
    val speed = DUST_BASE_SPEED + dot.dustFrac * DUST_VAR_SPEED
    val wave = HALF + HALF * sin(flowPhase * speed + dot.phase * DUST_PHASE_MULT)
    return DUST_AMP * wave.pow(DUST_POWER)
}

private fun evaluateSlitGoldRim(absPerp: Float, along: Float, openProgress: Float): Float {
    val flank =
        sunbeamGaussian(absPerp - SLIT_RIM_PERP_CENTER, SLIT_RIM_PERP_W) *
            sunbeamGaussian(along - SLIT_RIM_ALONG_OFFSET, SLIT_RIM_ALONG_W)
    val tail =
        sunbeamGaussian(absPerp, SLIT_RIM_TAIL_PERP) *
            sunbeamGaussian(along - SLIT_RIM_TAIL_OFFSET, SLIT_RIM_TAIL_W) *
            SLIT_RIM_TAIL_WEIGHT
    return (flank + tail) * openProgress
}

private fun mapLightToSample(
    light: Float,
    slitGoldRim: Float,
    whiteRay: Float,
    inDisc: Boolean,
    spillExtend: Float,
): SunbeamSample {
    var color: Color
    var radius: Float
    when {
        light < TIER_1_TOP -> {
            val k = sunbeamSmoothstep(MIN_LIGHT, TIER_1_TOP, light)
            color = sunbeamLerpColor(SUNBEAM_SUBSTRATE_COLOR, SUNBEAM_SHADOW_COLOR, k)
            radius = SUNBEAM_BASE_DOT_R + RAD_T1_GAIN * k
        }
        light < TIER_2_TOP -> {
            val k = sunbeamSmoothstep(TIER_1_TOP, TIER_2_TOP, light)
            color = sunbeamLerpColor(SUNBEAM_SHADOW_COLOR, SUNBEAM_EMERALD_COLOR, k)
            radius = RAD_T2_BASE + RAD_T2_GAIN * k
        }
        light < TIER_3_TOP -> {
            val k = sunbeamSmoothstep(TIER_2_TOP, TIER_3_TOP, light)
            color = sunbeamLerpColor(SUNBEAM_EMERALD_COLOR, SUNBEAM_SAGE_COLOR, k)
            radius = RAD_T3_BASE + RAD_T3_GAIN * k
        }
        light < TIER_4_TOP -> {
            val k = sunbeamSmoothstep(TIER_3_TOP, TIER_4_TOP, light)
            color = sunbeamLerpColor(SUNBEAM_SAGE_COLOR, SUNBEAM_WHITE_COLOR, k)
            radius = RAD_T4_BASE + RAD_T4_GAIN * k
        }
        else -> {
            color = SUNBEAM_WHITE_COLOR
            radius = RAD_T5_BASE + min(RAD_T5_MAX_BONUS, (light - TIER_4_TOP) * RAD_T5_GAIN)
        }
    }
    val goldAmount =
        sunbeamClamp01(slitGoldRim * GOLD_BOOST) * (1f - whiteRay * GOLD_WHITE_SUPPRESS)
    if (inDisc && goldAmount > GOLD_THRESHOLD) {
        val goldTint = sunbeamLerpColor(SUNBEAM_GOLD_COLOR, SUNBEAM_GOLD_BRIGHT_COLOR, goldAmount)
        color = sunbeamLerpColor(color, goldTint, goldAmount * GOLD_BLEND_GAIN)
        radius = max(radius, GOLD_RAD_BASE + goldAmount * GOLD_RAD_GAIN)
    }
    val alpha =
        if (inDisc) 1f
        else sunbeamClamp01((light - OUTSIDE_LIGHT_FLOOR) * OUTSIDE_ALPHA_GAIN) * spillExtend
    return SunbeamSample(color = color, radius = radius, alpha = alpha)
}

internal fun sunbeamGaussian(value: Float, sigma: Float): Float {
    val ratio = value / sigma
    return exp(-(ratio * ratio))
}
