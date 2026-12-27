package com.dian.app

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.delay

private const val DOT_RADIUS_RATIO = 0.39f
private const val DEFAULT_DOT_PITCH_DP = 1.65f
private const val HALF_CELL = 0.5f
private const val MORPH_ACTIVE_EPS = 0.02f
private const val MORPH_SCATTER_MS = 180
private const val MORPH_HOLD_MS = 950L
private const val REDUCED_MOTION_HOLD_MS = 800L
private const val LED_TICKER_MS = 1250
private const val LED_VISIBLE_COLS = 20
private const val LED_BG_DOT_ALPHA = 0.11f
private const val LED_BG_RADIUS_RATIO = 0.26f
private const val LED_GLOW_ALPHA = 0.14f
private const val LED_GLOW_RADIUS_RATIO = 0.48f
private const val LED_END_EPS = 0.99f
private const val LED_SLIDE_FRACTION = 0.18f
private const val MORPH_BURST_SPREAD = 2.6f
private const val MORPH_PHASE_X = 1.7f
private const val MORPH_PHASE_Y = 2.3f
private const val SCATTER_MIN_ALPHA = 0.35f
private const val SCATTER_MIN_SCALE = 0.65f
private const val SCATTER_SCALE_RANGE = 0.35f
private const val LOADER_MIN_DOT = 0.24f
private const val LOADER_MAX_DOT = 0.44f
private const val LOADER_CORNER_RATIO = 0.36f
private const val LOADER_SHORT_PULSE_MS = 1400
private const val LOADER_SHORT_BONUS = 0.1f
private const val LOADER_ORBIT_SPAN = 0.86f
private const val PULL_BASE_SIDE = 0.35f
private const val PULL_RANGE_SIDE = 0.5f
private const val LOADER_MIN_ALPHA = 0.45f
private const val LOADER_ALPHA_RANGE = 0.55f
private const val LOADER_ALPHA_FLOOR = 0.2f
private const val LOADER_ORGANIC_DOT_BASE = 0.14f
private const val LOADER_ORGANIC_DOT_WAVE = 0.045f
private const val PULL_RING_STEP = 0.14f
private const val PULL_DOT_MIN = 0.05f
private const val FULL_TURN = (PI * 2.0).toFloat()
private const val HALF_TURN = PI.toFloat()
private val MORPH_ICON_SIZE = 18.dp
private val MORPH_HEIGHT = 20.dp
private val MORPH_HORIZ_PAD = 4.dp

@Composable
internal fun CircularDotMatrixText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    pitch: Dp = DEFAULT_DOT_PITCH_DP.dp,
) {
    val (points, cols) = remember(text) { rasterizeDotMatrixText(text) }
    val widthDp = pitch * cols
    val heightDp = pitch * DOT_GLYPH_SIZE
    Canvas(modifier.width(widthDp).height(heightDp)) {
        val step = minOf(size.height / DOT_GLYPH_SIZE, size.width / cols)
        val radius = step * DOT_RADIUS_RATIO
        val origin = matrixOrigin(step, cols)
        points.forEach { dot ->
            drawCircle(
                color = color,
                radius = radius,
                center =
                    origin + Offset((dot.col + HALF_CELL) * step, (dot.row + HALF_CELL) * step),
            )
        }
    }
}

@Composable
internal fun DotMatrixMorphContent(
    icon: ImageVector,
    shortLabel: String,
    peekTick: Int,
    tint: Color,
    modifier: Modifier = Modifier,
    iconSize: Dp = MORPH_ICON_SIZE,
) {
    val context = LocalContext.current
    val style = LocalThemePaletteController.current?.dotMotion ?: DotMatrixMotionStyle.SCATTER_MORPH
    val reducedMotion = remember(context, peekTick) { isReducedMotionEnabled(context) }
    val progress = remember { Animatable(0f) }
    val (points, cols) = remember(shortLabel) { rasterizeDotMatrixText(shortLabel) }
    LaunchedEffect(peekTick, style, reducedMotion) {
        if (peekTick <= 0) return@LaunchedEffect
        runDotMatrixAnimation(progress, style, reducedMotion)
    }
    val p = progress.value
    val tickerPlaying = style == DotMatrixMotionStyle.LED_TICKER && !reducedMotion
    val rowModifier =
        if (style == DotMatrixMotionStyle.LED_TICKER || reducedMotion) modifier
        else
            modifier.animateContentSize(
                spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMedium)
            )
    Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
        if (p <= MORPH_ACTIVE_EPS || (tickerPlaying && p >= LED_END_EPS)) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
        } else {
            DotMatrixActiveView(points, cols, p, tint, style, reducedMotion)
        }
    }
}

private suspend fun runDotMatrixAnimation(
    progress: Animatable<Float, *>,
    style: DotMatrixMotionStyle,
    reducedMotion: Boolean,
) {
    progress.snapTo(0f)
    when {
        reducedMotion -> {
            progress.snapTo(1f)
            delay(REDUCED_MOTION_HOLD_MS)
            progress.snapTo(0f)
        }
        style == DotMatrixMotionStyle.LED_TICKER -> {
            progress.animateTo(1f, tween(durationMillis = LED_TICKER_MS, easing = LinearEasing))
            progress.snapTo(0f)
        }
        else -> {
            progress.animateTo(1f, tween(durationMillis = MORPH_SCATTER_MS))
            delay(MORPH_HOLD_MS)
            progress.animateTo(
                0f,
                spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
            )
        }
    }
}

@Composable
private fun DotMatrixActiveView(
    points: List<DotCoord>,
    cols: Int,
    progress: Float,
    color: Color,
    style: DotMatrixMotionStyle,
    reducedMotion: Boolean,
) {
    if (style == DotMatrixMotionStyle.LED_TICKER && !reducedMotion) {
        DotMatrixLedTickerCanvas(points, cols, progress, color)
    } else {
        val widthDp = DEFAULT_DOT_PITCH_DP.dp * cols
        Box(
            Modifier.padding(horizontal = MORPH_HORIZ_PAD).width(widthDp).height(MORPH_HEIGHT),
            contentAlignment = Alignment.Center,
        ) {
            if (reducedMotion) {
                DotMatrixScatterCanvas(points, cols, 1f, color)
            } else {
                DotMatrixScatterCanvas(points, cols, progress, color)
            }
        }
    }
}

@Composable
private fun DotMatrixLedTickerCanvas(
    points: List<DotCoord>,
    cols: Int,
    progress: Float,
    color: Color,
) {
    val pitch = DEFAULT_DOT_PITCH_DP.dp
    val visibleCols = maxOf(cols, LED_VISIBLE_COLS)
    Canvas(Modifier.width(pitch * visibleCols).height(pitch * DOT_GLYPH_SIZE)) {
        val step = minOf(size.height / DOT_GLYPH_SIZE, size.width / visibleCols)
        val origin = matrixOrigin(step, visibleCols)
        val bgRadius = step * LED_BG_RADIUS_RATIO
        val litRadius = step * DOT_RADIUS_RATIO
        val glowRadius = step * LED_GLOW_RADIUS_RATIO
        val bgColor = color.copy(alpha = LED_BG_DOT_ALPHA)
        for (row in 0 until DOT_GLYPH_SIZE) {
            for (col in 0 until visibleCols) {
                drawCircle(
                    color = bgColor,
                    radius = bgRadius,
                    center = origin + Offset((col + HALF_CELL) * step, (row + HALF_CELL) * step),
                )
            }
        }
        val centerCol = (visibleCols - cols) / 2
        val entry = (1f - progress / LED_SLIDE_FRACTION).coerceIn(0f, 1f)
        val exit = ((progress - (1f - LED_SLIDE_FRACTION)) / LED_SLIDE_FRACTION).coerceIn(0f, 1f)
        val shiftCol = centerCol + floor((entry - exit) * (cols + centerCol)).toInt()
        val glowColor = color.copy(alpha = LED_GLOW_ALPHA)
        points.forEach { dot ->
            val screenCol = dot.col + shiftCol
            if (screenCol in 0 until visibleCols) {
                val center =
                    origin + Offset((screenCol + HALF_CELL) * step, (dot.row + HALF_CELL) * step)
                drawCircle(color = glowColor, radius = glowRadius, center = center)
                drawCircle(color = color, radius = litRadius, center = center)
            }
        }
    }
}

@Composable
private fun DotMatrixScatterCanvas(
    points: List<DotCoord>,
    cols: Int,
    progress: Float,
    color: Color,
) {
    Canvas(
        Modifier.width(DEFAULT_DOT_PITCH_DP.dp * cols)
            .height(DEFAULT_DOT_PITCH_DP.dp * DOT_GLYPH_SIZE)
    ) {
        val step = minOf(size.height / DOT_GLYPH_SIZE, size.width / cols)
        val radius = step * DOT_RADIUS_RATIO
        val origin = Offset(size.width / 2f, size.height / 2f)
        val textOrigin = matrixOrigin(step, cols)
        val scatter = sin(progress * HALF_TURN)
        points.forEachIndexed { idx, dot ->
            val targetX = textOrigin.x + (dot.col + HALF_CELL) * step
            val targetY = textOrigin.y + (dot.row + HALF_CELL) * step
            val burstX = cos(idx * MORPH_PHASE_X) * step * MORPH_BURST_SPREAD * scatter
            val burstY = sin(idx * MORPH_PHASE_Y) * step * MORPH_BURST_SPREAD * scatter
            val cx = origin.x + (targetX - origin.x) * progress + burstX
            val cy = origin.y + (targetY - origin.y) * progress + burstY
            drawCircle(
                color = color.copy(alpha = progress.coerceIn(SCATTER_MIN_ALPHA, 1f)),
                radius = radius * (SCATTER_MIN_SCALE + SCATTER_SCALE_RANGE * progress),
                center = Offset(cx, cy),
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.matrixOrigin(
    step: Float,
    cols: Int,
): Offset = Offset((size.width - step * cols) / 2f, (size.height - step * DOT_GLYPH_SIZE) / 2f)

@Composable
private fun rememberLoaderPhase(active: Boolean, durationMs: Int): Float {
    if (!active) return 0f
    val infinite = rememberInfiniteTransition(label = "matrixLoader")
    val animated by
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec =
                infiniteRepeatable(
                    animation = tween(durationMs, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
            label = "matrixPhase",
        )
    return animated
}

@Composable
internal fun MatrixMorphLoader(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    pullProgress: Float? = null,
    active: Boolean = true,
) {
    val morphBlend = remember { Animatable(0f) }
    LaunchedEffect(active) {
        morphBlend.snapTo(0f)
        if (active) {
            delay(LONG_REFRESH_THRESHOLD_MS)
            morphBlend.animateTo(1f, spring(stiffness = Spring.StiffnessLow))
        }
    }
    val longPhase = rememberLoaderPhase(active, ORGANIC_CYCLE_MS)
    val shortPhase = rememberLoaderPhase(active, LOADER_SHORT_PULSE_MS)
    val organicStrength = morphBlend.value
    Canvas(modifier.size(size)) {
        val halfIdx = (ORGANIC_GRID_SIDE - 1) / 2f
        val maxDist = hypot(halfIdx, halfIdx).coerceAtLeast(1f)
        for (idx in 0 until ORGANIC_DOT_COUNT) {
            val row = idx / ORGANIC_GRID_SIDE
            val col = idx % ORGANIC_GRID_SIDE
            val distNorm = hypot(col - halfIdx, row - halfIdx) / maxDist
            if (pullProgress != null && !active) {
                drawPullDot(row, col, distNorm, pullProgress, color)
            } else {
                drawOrganicDot(idx, distNorm, longPhase, shortPhase, organicStrength, color)
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPullDot(
    row: Int,
    col: Int,
    distNorm: Float,
    pullProgress: Float,
    color: Color,
) {
    val scale =
        ((pullProgress - distNorm * PULL_RING_STEP) / (1f - PULL_RING_STEP)).coerceIn(0f, 1f)
    if (scale <= PULL_DOT_MIN) return
    val cell = size.minDimension / ORGANIC_GRID_SIDE
    val side = cell * (PULL_BASE_SIDE + scale * PULL_RANGE_SIDE)
    val cx = (col + HALF_CELL) * cell
    val cy = (row + HALF_CELL) * cell
    val alpha = (LOADER_MIN_ALPHA + LOADER_ALPHA_RANGE * scale).coerceIn(LOADER_ALPHA_FLOOR, 1f)
    val corner = side * LOADER_CORNER_RATIO
    drawRoundRect(
        color = color.copy(alpha = alpha),
        topLeft = Offset(cx - side / 2f, cy - side / 2f),
        size = Size(side, side),
        cornerRadius = CornerRadius(corner, corner),
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawOrganicDot(
    idx: Int,
    distNorm: Float,
    longPhase: Float,
    shortPhase: Float,
    organicStrength: Float,
    color: Color,
) {
    val halfDim = size.minDimension / 2f
    val pos = organicMatrixDotPosition(idx, longPhase, organicStrength)
    val wave = sin((shortPhase * FULL_TURN) - distNorm * PI).toFloat()
    val normWave = (wave + 1f) / 2f
    val shortBonus = (LOADER_MAX_DOT - LOADER_MIN_DOT) * LOADER_SHORT_BONUS * (1f - organicStrength)
    val radius =
        halfDim * (LOADER_ORGANIC_DOT_BASE + LOADER_ORGANIC_DOT_WAVE * normWave + shortBonus)
    val alpha = (LOADER_MIN_ALPHA + LOADER_ALPHA_RANGE * normWave).coerceIn(LOADER_ALPHA_FLOOR, 1f)
    drawCircle(
        color = color.copy(alpha = alpha),
        radius = radius,
        center =
            Offset(
                halfDim + pos.x * halfDim * LOADER_ORBIT_SPAN,
                halfDim + pos.y * halfDim * LOADER_ORBIT_SPAN,
            ),
    )
}
