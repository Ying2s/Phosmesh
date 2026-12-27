package com.dian.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

internal const val FADE_IN_MS = 330f
internal const val FADE_OUT_MS = 310f
private const val MS_PER_SEC = 1000f
private const val SPHERE_BASE_RADIUS_DP = 24f
private const val SPHERE_BREATH_DP = 1.3f
private const val SPHERE_BREATH_FREQ = 2f
private const val SPHERE_ROT_SPEED = 0.52f
private const val PULL_DIVISOR_DP = 58f
private const val PULL_SHIFT_FACTOR = 0.36f
private const val DOT_BASE_R_DP = 0.72f
private const val DOT_DEPTH_R_DP = 1.52f
private const val MIN_PULL_SCALE = 0.16f
private const val MAX_PULL_SCALE = 1.88f
private const val BASE_DOT_ALPHA = 0.16f
private const val DEPTH_DOT_ALPHA = 0.80f
private const val WAVE_ROWS = 25
private const val WAVE_HALF_ROWS = 12
private const val WAVE_PITCH_DP = 3.6f
private const val WAVE_COL_STEP_DP = 3.5f
private const val WAVE_EDGE_INSET_DP = 3f
private const val WAVE_DOT_R_DP = 1.54f
private const val WAVE_STRETCH_COL = 0.96f
private const val WAVE_STRETCH_PEEK = 3.5f
private const val WAVE_SPREAD_BASE = 20f
private const val WAVE_SPREAD_TAIL = 4f
private const val WAVE_TANH_DIV = 6f
private const val WAVE_AMP_BASE = 5.2f
private const val WAVE_AMP_OSC = 0.32f
private const val WAVE_AMP_PEEK = 1.45f
private const val WAVE_ALPHA_GAIN = 0.93f
private const val WAVE_LIGHT_COLS = 7f
private const val STAMP_EDGE_PAD_DP = 4f
private const val WORD_EDGE_PAD_DP = 6f
private const val SETTLED_Q = 0.998f
private const val SETTLED_PROGRESS = 0.995f
private const val SETTLED_PULL_DP = 0.35f
private const val MIN_VISIBLE_PROGRESS = 0.002f
private const val MIN_DOT_ALPHA = 0.01f
private const val MIN_DOT_R_DP = 0.06f
private const val SMOOTH_LINEAR = 3f
private const val SMOOTH_CUBIC = 2f
private const val HALF = 0.5f
private const val PALETTE_MAX_IDX = 31
private const val FULL_ALPHA = 255
private const val HEART_PULSE_1_AT = 720f
private const val HEART_PULSE_2_AT = 975f
private const val HEART_PULSE_W = 95f
private const val HEART_PULSE_1_AMP = 0.18f
private const val HEART_PULSE_2_AMP = 0.12f
private const val ZED_BASE_DELAY = 480f
private const val ZED_STEP_DELAY = 460f
private const val ZED_SPAN_MS = 1020f
private const val ZED_BASE_X = 24f
private const val ZED_MOVE_X = 12f
private const val ZED_BASE_Y = 14f
private const val ZED_MOVE_Y = 16f
private const val ZED_BASE_SCALE = 0.72f
private const val ZED_GROW_SCALE = 0.45f
private const val STAR_BASE_AT = 620f
private const val STAR_STEP_AT = 320f
private const val STAR_WIDTH_MS = 165f
private const val STAR_MIN_GLOW = 0.02f
private const val STAR_BASE_SCALE = 0.4f
private const val STAR_GROW_SCALE = 0.8f
private const val SHADES_START_MS = 600f
private const val SHADES_SPAN_MS = 780f
private const val SHADES_START_X = 30f
private const val SHADES_SWEEP_X = 60f
private const val SHADES_OFFSET_Y = 4f
private const val SHADES_SCALE = 0.9f
private const val GLANCE_BLINK_START = 780f
private const val GLANCE_BLINK_END = 900f
private const val BLINK_1_START = 820f
private const val BLINK_1_END = 960f
private const val BLINK_2_START = 1580f
private const val BLINK_2_END = 1700f
private const val GRIN_START = 720f
private const val GRIN_END = 1580f
private const val SQUINT_SMILE_START = 1200f
private const val SQUINT_SMILE_END = 2000f
private const val CAT_NAP_START = 750f
private const val CAT_NAP_END = 950f
private const val CAT_EAR_1_START = 1120f
private const val CAT_EAR_1_END = 1280f
private const val CAT_EAR_2_START = 1460f
private const val CAT_EAR_2_END = 1580f
private val STAR_OX = floatArrayOf(26f, -25f, 26f, -26f)
private val STAR_OY = floatArrayOf(-15f, 14f, 12f, -16f)

internal data class Offset2D(val x: Float, val y: Float)

internal class DotSpec(
    val xDp: Float,
    val yDp: Float,
    val rDp: Float,
    val alpha: Float,
    val light: Float,
)

internal class MorphDrawContext(
    val canvas: Canvas,
    val sim: PetSimulationState,
    val nowMs: Long,
    val density: Float,
    val mask: PetDotTile?,
    val ageMs: Float,
    val q: Float,
    val dx: Float,
    val dy: Float,
    val pullDist: Float,
    val pull: Float,
)

internal class PetFrameRenderer(private val catalog: FloatingPetCatalog) {
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bitmapRect = RectF()

    fun render(canvas: Canvas, sim: PetSimulationState, nowMs: Long, density: Float) {
        val age = (nowMs - sim.faceStartMs).toFloat()
        val mask =
            sim.activeTile?.takeIf { sim.woken && sim.faceStartMs >= 0L && nowMs < sim.untilMs }
        val rawQ =
            if (mask != null) {
                min(age / FADE_IN_MS, (sim.untilMs - nowMs).toFloat() / FADE_OUT_MS)
                    .coerceIn(0f, 1f)
            } else 0f
        val q = rawQ * rawQ * (SMOOTH_LINEAR - SMOOTH_CUBIC * rawQ)
        val dx = sim.txDp - sim.xDp
        val dy = sim.tyDp - sim.yDp
        val pullDist = hypot(dx, dy)
        val pull = min(1f, pullDist / PULL_DIVISOR_DP)
        val settled =
            q >= SETTLED_Q && sim.progress > SETTLED_PROGRESS && pullDist < SETTLED_PULL_DP
        if (mask != null && settled) {
            drawAnimatedMoodStamp(canvas, sim, mask, age, density)
        } else {
            drawParticleMorph(
                MorphDrawContext(canvas, sim, nowMs, density, mask, age, q, dx, dy, pullDist, pull)
            )
        }
    }

    private fun drawAnimatedMoodStamp(
        canvas: Canvas,
        sim: PetSimulationState,
        mask: PetDotTile,
        ageMs: Float,
        density: Float,
    ) {
        val frame = resolveMoodSubFrame(mask, sim.glanceTile, ageMs)
        val pulseScale =
            if (mask === catalog.heart) {
                1f +
                    HEART_PULSE_1_AMP * gaussianPulse(ageMs, HEART_PULSE_1_AT, HEART_PULSE_W) +
                    HEART_PULSE_2_AMP * gaussianPulse(ageMs, HEART_PULSE_2_AT, HEART_PULSE_W)
            } else 1f
        stampTile(
            canvas,
            sim.viewWidthDp,
            frame,
            Offset2D(sim.xDp, sim.yDp),
            pulseScale,
            1f * density,
        )
        drawMoodAccents(canvas, sim, mask, ageMs, density)
    }

    private fun drawMoodAccents(
        canvas: Canvas,
        sim: PetSimulationState,
        mask: PetDotTile,
        ageMs: Float,
        density: Float,
    ) {
        if (mask === catalog.blinkClosed) {
            for (i in 0..1) {
                val t =
                    ((ageMs - ZED_BASE_DELAY - i * ZED_STEP_DELAY) / ZED_SPAN_MS).coerceIn(0f, 1f)
                if (t > 0f && t < 1f) {
                    val pos =
                        Offset2D(
                            sim.xDp + ZED_BASE_X + ZED_MOVE_X * t,
                            sim.yDp - ZED_BASE_Y - ZED_MOVE_Y * t,
                        )
                    val alphaDensity = sin(t * PI.toFloat()) * density
                    stampTile(
                        canvas,
                        sim.viewWidthDp,
                        catalog.zed,
                        pos,
                        ZED_BASE_SCALE + ZED_GROW_SCALE * t,
                        alphaDensity,
                    )
                }
            }
        } else if (mask === catalog.star) {
            for (i in STAR_OX.indices) {
                val glow = gaussianPulse(ageMs, STAR_BASE_AT + i * STAR_STEP_AT, STAR_WIDTH_MS)
                if (glow > STAR_MIN_GLOW) {
                    val pos = Offset2D(sim.xDp + STAR_OX[i], sim.yDp + STAR_OY[i])
                    stampTile(
                        canvas,
                        sim.viewWidthDp,
                        catalog.shine,
                        pos,
                        STAR_BASE_SCALE + STAR_GROW_SCALE * glow,
                        glow * density,
                    )
                }
            }
        } else if (mask === catalog.shades) {
            val t = ((ageMs - SHADES_START_MS) / SHADES_SPAN_MS).coerceIn(0f, 1f)
            if (t > 0f && t < 1f) {
                val pos =
                    Offset2D(
                        sim.xDp - SHADES_START_X + SHADES_SWEEP_X * t,
                        sim.yDp - SHADES_OFFSET_Y,
                    )
                stampTile(
                    canvas,
                    sim.viewWidthDp,
                    catalog.shine,
                    pos,
                    SHADES_SCALE,
                    sin(t * PI.toFloat()) * density,
                )
            }
        }
    }

    private fun resolveMoodSubFrame(
        mask: PetDotTile,
        glance: PetDotTile?,
        ageMs: Float,
    ): PetDotTile {
        val blink =
            inRange(ageMs, BLINK_1_START, BLINK_1_END) || inRange(ageMs, BLINK_2_START, BLINK_2_END)
        return when {
            mask === glance && ageMs > GLANCE_BLINK_START ->
                if (ageMs < GLANCE_BLINK_END) catalog.blinkClosed else catalog.blinkOpen
            mask === catalog.blinkOpen && blink -> catalog.blinkClosed
            mask === catalog.smile && inRange(ageMs, GRIN_START, GRIN_END) -> catalog.grin
            mask === catalog.squint && inRange(ageMs, SQUINT_SMILE_START, SQUINT_SMILE_END) ->
                catalog.smile
            mask === catalog.cat -> resolveCatSubFrame(ageMs)
            else -> mask
        }
    }

    private fun resolveCatSubFrame(ageMs: Float): PetDotTile {
        val earTwitch =
            inRange(ageMs, CAT_EAR_1_START, CAT_EAR_1_END) ||
                inRange(ageMs, CAT_EAR_2_START, CAT_EAR_2_END)
        return when {
            inRange(ageMs, CAT_NAP_START, CAT_NAP_END) -> catalog.catNap
            earTwitch -> catalog.catEars
            else -> catalog.cat
        }
    }

    private fun stampTile(
        canvas: Canvas,
        viewWidthDp: Float,
        tile: PetDotTile,
        centerDp: Offset2D,
        scale: Float,
        alphaTimesDensity: Float,
    ) {
        val density = resourcesDensityFromWidth(canvas, viewWidthDp)
        val alpha = if (density > 0f) (alphaTimesDensity / density).coerceIn(0f, 1f) else 1f
        val wPx = tile.widthDp * scale * density
        val hPx = tile.heightDp * scale * density
        val padPx = STAMP_EDGE_PAD_DP * density
        val minCx = wPx * HALF + padPx
        val maxCx = (viewWidthDp * density - wPx * HALF - padPx).coerceAtLeast(minCx)
        val clampedX = (centerDp.x * density).coerceIn(minCx, maxCx)
        val cyPx = centerDp.y * density
        bitmapRect.set(
            clampedX - wPx * HALF,
            cyPx - hPx * HALF,
            clampedX + wPx * HALF,
            cyPx + hPx * HALF,
        )
        dotPaint.alpha = (alpha * FULL_ALPHA).roundToInt()
        canvas.drawBitmap(tile.bitmap, null, bitmapRect, dotPaint)
        dotPaint.alpha = FULL_ALPHA
    }

    private fun drawParticleMorph(ctx: MorphDrawContext) {
        val sim = ctx.sim
        val u = ctx.nowMs / MS_PER_SEC
        val from = sim.previousTile?.takeIf { ctx.mask != null && ctx.ageMs < FADE_IN_MS }
        val maskCount = ctx.mask?.dotCount ?: 0
        val oldCount = from?.dotCount ?: 0
        val total = max(max(maskCount, oldCount), catalog.sphere.size)
        val wordCenterX =
            ctx.mask?.let { m ->
                val halfW = m.widthDp * HALF + WORD_EDGE_PAD_DP
                sim.txDp.coerceIn(halfW, (sim.viewWidthDp - halfW).coerceAtLeast(halfW))
            } ?: sim.txDp
        for (i in 0 until total) {
            val ballDot = computeWokenDot(i, total, u, from, wordCenterX, ctx)
            val finalDot =
                if (sim.progress > SETTLED_Q) ballDot else blendWithWaveDot(sim, i, u, ballDot)
            drawPaletteDot(ctx.canvas, finalDot, ctx.density)
        }
    }

    private fun computeWokenDot(
        i: Int,
        total: Int,
        u: Float,
        from: PetDotTile?,
        wordCenterX: Float,
        ctx: MorphDrawContext,
    ): DotSpec {
        val sim = ctx.sim
        if (sim.progress <= MIN_VISIBLE_PROGRESS) return DotSpec(0f, 0f, 0f, 0f, 0f)
        var px: Float
        var py: Float
        var rad: Float
        var alpha: Float
        var depth = 0f
        val oldCount = from?.dotCount ?: 0
        if (from != null && oldCount > 0) {
            val idx = if (i < oldCount) i else (i * oldCount / total)
            px = wordCenterX + from.offsetsDp[idx * 2]
            py = sim.yDp + from.offsetsDp[idx * 2 + 1]
            rad = from.radiusDp
            alpha = if (i < oldCount) 1f else 0f
        } else {
            val spherePts = catalog.sphere
            val p = spherePts[i % spherePts.size]
            val sinRot = sin(u * SPHERE_ROT_SPEED)
            val cosRot = cos(u * SPHERE_ROT_SPEED)
            val vx = p.xx * cosRot - p.zz * sinRot
            val vy = p.h
            depth = (1f + p.xx * sinRot + p.zz * cosRot) * HALF
            val along =
                if (ctx.pullDist > MIN_DOT_ALPHA) (vx * ctx.dx + vy * ctx.dy) / ctx.pullDist else 0f
            val sphereR = SPHERE_BASE_RADIUS_DP + SPHERE_BREATH_DP * sin(u * SPHERE_BREATH_FREQ)
            px = sim.xDp + sphereR * vx + ctx.dx * ctx.pull * (along + 1f) * PULL_SHIFT_FACTOR
            py = sim.yDp + sphereR * vy + ctx.dy * ctx.pull * (along + 1f) * PULL_SHIFT_FACTOR
            rad =
                (DOT_BASE_R_DP + DOT_DEPTH_R_DP * depth) *
                    (1f + along * ctx.pull).coerceIn(MIN_PULL_SCALE, MAX_PULL_SCALE)
            alpha = if (i < spherePts.size) BASE_DOT_ALPHA + DEPTH_DOT_ALPHA * depth else 0f
        }
        val mask = ctx.mask
        if (mask != null && mask.dotCount > 0) {
            val mIdx = i % mask.dotCount
            px = lerpF(px, wordCenterX + mask.offsetsDp[mIdx * 2], ctx.q)
            py = lerpF(py, sim.yDp + mask.offsetsDp[mIdx * 2 + 1], ctx.q)
            alpha = lerpF(alpha, if (i < mask.dotCount) 1f else 0f, ctx.q)
            rad = lerpF(rad, mask.radiusDp, ctx.q)
        }
        return DotSpec(px, py, rad, alpha, depth * (1f - ctx.q))
    }

    private fun blendWithWaveDot(
        sim: PetSimulationState,
        i: Int,
        u: Float,
        ball: DotSpec,
    ): DotSpec {
        val edgeDp = if (sim.side > 0) sim.viewWidthDp else 0f
        val row = i % WAVE_ROWS - WAVE_HALF_ROWS
        val col = i / WAVE_ROWS
        val delta = row * WAVE_PITCH_DP - (sim.peakDp % WAVE_PITCH_DP)
        val local = delta - sim.stretch * (col * WAVE_STRETCH_COL + sim.peek * WAVE_STRETCH_PEEK)
        val spread = WAVE_SPREAD_BASE - WAVE_SPREAD_TAIL * sim.tail * tanh(local / WAVE_TANH_DIV)
        val ratio = local / spread
        val amp =
            (WAVE_AMP_BASE +
                WAVE_AMP_OSC * sin(u * SPHERE_BREATH_FREQ) +
                WAVE_AMP_PEEK * sim.peek) * exp(-HALF * ratio * ratio)
        val waveScale = (amp - col).coerceIn(0f, 1f)
        val wx = edgeDp - sim.side * (WAVE_EDGE_INSET_DP + col * WAVE_COL_STEP_DP)
        val wy = sim.peakDp + delta
        return DotSpec(
            xDp = lerpF(wx, ball.xDp, sim.progress),
            yDp = lerpF(wy, ball.yDp, sim.progress),
            rDp = lerpF(WAVE_DOT_R_DP * waveScale, ball.rDp, sim.progress),
            alpha = lerpF(waveScale * WAVE_ALPHA_GAIN, ball.alpha, sim.progress),
            light = lerpF(min(col / WAVE_LIGHT_COLS, 1f), ball.light, sim.progress),
        )
    }

    private fun drawPaletteDot(canvas: Canvas, dot: DotSpec, density: Float) {
        if (dot.alpha < MIN_DOT_ALPHA || dot.rDp < MIN_DOT_R_DP) return
        val colorIdx = (dot.light.coerceIn(0f, 1f) * PALETTE_MAX_IDX).roundToInt()
        dotPaint.color = catalog.paletteColors[colorIdx]
        dotPaint.alpha = (dot.alpha.coerceIn(0f, 1f) * FULL_ALPHA).roundToInt()
        canvas.drawCircle(dot.xDp * density, dot.yDp * density, dot.rDp * density, dotPaint)
    }
}

internal fun resourcesDensityFromWidth(canvas: Canvas, viewWidthDp: Float): Float =
    if (viewWidthDp > 0f) canvas.width / viewWidthDp else 1f

internal fun inRange(value: Float, low: Float, high: Float): Boolean = value > low && value < high

internal fun lerpF(a: Float, b: Float, t: Float): Float = a + (b - a) * t

internal fun gaussianPulse(x: Float, center: Float, width: Float): Float {
    val d = (x - center) / width
    return exp(-d * d)
}
