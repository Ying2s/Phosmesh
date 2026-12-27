package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val GUIDE_PARTICLE_COUNT = 14
private const val GUIDE_BUBBLE_SHOW_START = 0.36f
private const val GUIDE_BUBBLE_SHOW_SPAN = 0.64f
private const val GUIDE_STREAM_VISIBLE_MIN = 0.02f
private const val GUIDE_STREAM_VISIBLE_MAX = 0.90f
private const val GUIDE_STREAM_SPEED_GAIN = 1.25f
private const val GUIDE_STREAM_STAGGER = 0.25f
private const val GUIDE_FULL_RAD = (PI * 2.0).toFloat()
private const val GUIDE_STREAM_ARC_Y = 26f
private const val GUIDE_STREAM_SPREAD_Y = 12f
private const val GUIDE_PARTICLE_MIN_R = 1.8f
private const val GUIDE_PARTICLE_MAX_R = 3.8f
private const val GUIDE_DOT_ROWS = 12
private const val GUIDE_DOT_PITCH_DP = 2.05f
private const val GUIDE_DOT_RADIUS_RATIO = 0.39f
private const val GUIDE_BG_DOT_ALPHA = 0.11f
private const val GUIDE_BG_DOT_RATIO = 0.26f
private const val GUIDE_GLOW_ALPHA = 0.14f
private const val GUIDE_GLOW_RATIO = 0.48f
private const val GUIDE_LIT_THRESHOLD = 0.02f
private const val GUIDE_HALF = 0.5f
private const val GUIDE_SURFACE_ALPHA = 0.96f
private const val GUIDE_BORDER_ALPHA = 0.64f
private const val GUIDE_MIN_SCALE = 0.72f
private val GUIDE_BUBBLE_CORNER = 16.dp
private val GUIDE_BUBBLE_MAX_W = 172.dp
private val GUIDE_BUBBLE_INSET_H = 10.dp
private val GUIDE_BUBBLE_INSET_V = 8.dp
private val GUIDE_BUBBLE_CANVAS_MARGIN = 20.dp
private val GUIDE_TAIL_W = 8.dp
private val GUIDE_TAIL_H = 12.dp
private val GUIDE_STREAM_W = 76.dp
private val GUIDE_STREAM_H = 54.dp

@Composable
internal fun RadarGuideOverlay(
    state: RadarGuideState,
    themeColor: Color,
    modifier: Modifier = Modifier,
) {
    val frame = state.displayedFrame ?: return
    val p = state.progress.coerceIn(0f, 1f)
    if (p <= 0f) return
    val bubbleP = ((p - GUIDE_BUBBLE_SHOW_START) / GUIDE_BUBBLE_SHOW_SPAN).coerceIn(0f, 1f)
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        if (p in GUIDE_STREAM_VISIBLE_MIN..GUIDE_STREAM_VISIBLE_MAX) {
            RadarParticleStream(progress = p, color = themeColor)
        }
        if (bubbleP > 0f) {
            RadarDotMatrixBubble(
                frame = frame,
                bubbleProgress = bubbleP,
                themeColor = themeColor,
                onTap = state.onBubbleTap,
            )
        }
    }
}

@Composable
private fun RadarParticleStream(progress: Float, color: Color) {
    Canvas(Modifier.width(GUIDE_STREAM_W).height(GUIDE_STREAM_H)) {
        val start = Offset(0f, size.height / 2f)
        val end = Offset(size.width, size.height / 2f)
        val burstEnvelope = sin(progress * PI).toFloat().coerceIn(0f, 1f)
        for (i in 0 until GUIDE_PARTICLE_COUNT) {
            val frac = i.toFloat() / GUIDE_PARTICLE_COUNT
            val angle = frac * GUIDE_FULL_RAD
            val localP =
                ((progress * GUIDE_STREAM_SPEED_GAIN) - frac * GUIDE_STREAM_STAGGER).coerceIn(
                    0f,
                    1f,
                )
            val arcY = sin(localP * PI).toFloat() * GUIDE_STREAM_ARC_Y * cos(angle)
            val scatterY = sin(angle * 2f) * GUIDE_STREAM_SPREAD_Y * burstEnvelope
            val cx = start.x + (end.x - start.x) * localP
            val cy = start.y + arcY + scatterY
            val radius =
                (GUIDE_PARTICLE_MIN_R +
                        (GUIDE_PARTICLE_MAX_R - GUIDE_PARTICLE_MIN_R) * burstEnvelope)
                    .dp
                    .toPx()
            drawCircle(
                color = color.copy(alpha = burstEnvelope),
                radius = radius,
                center = Offset(cx, cy),
            )
        }
    }
}

@Composable
private fun RadarDotMatrixBubble(
    frame: RadarBubbleFrame,
    bubbleProgress: Float,
    themeColor: Color,
    onTap: () -> Unit,
) {
    val scale = GUIDE_MIN_SCALE + (1f - GUIDE_MIN_SCALE) * bubbleProgress
    val surfaceColor =
        MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = GUIDE_SURFACE_ALPHA)
    val borderColor = themeColor.copy(alpha = GUIDE_BORDER_ALPHA)
    Row(
        modifier =
            Modifier.padding(start = AppSpace.tiny)
                .graphicsLayer {
                    alpha = bubbleProgress
                    scaleX = scale
                    scaleY = scale
                }
                .semantics {
                    if (frame.announcesOutcome) {
                        text = AnnotatedString(frame.description)
                        liveRegion = LiveRegionMode.Polite
                    } else {
                        contentDescription = frame.description
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTap,
                ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(width = GUIDE_TAIL_W, height = GUIDE_TAIL_H)) {
            val path =
                Path().apply {
                    moveTo(0f, size.height / 2f)
                    lineTo(size.width, 0f)
                    lineTo(size.width, size.height)
                    close()
                }
            drawPath(path, color = borderColor)
        }
        Surface(
            shape = RoundedCornerShape(GUIDE_BUBBLE_CORNER),
            color = surfaceColor,
            border = BorderStroke(1.2.dp, borderColor),
            shadowElevation = 3.dp,
            modifier = Modifier.widthIn(max = GUIDE_BUBBLE_MAX_W),
        ) {
            Box(
                Modifier.padding(
                    horizontal = GUIDE_BUBBLE_INSET_H,
                    vertical = GUIDE_BUBBLE_INSET_V,
                ),
                contentAlignment = Alignment.Center,
            ) {
                RadarGuideDotCanvas(frame = frame, dotColor = themeColor)
            }
        }
    }
}

@Composable
private fun RadarGuideDotCanvas(frame: RadarBubbleFrame, dotColor: Color) {
    val context = LocalContext.current
    val reducedMotion = remember(context, frame.key) { isReducedMotionEnabled(context) }
    var previousWord by remember { mutableStateOf<RasterizedLedWord?>(null) }
    var activePlan by remember { mutableStateOf(buildGridPathMorphPlan(null, frame.word)) }
    val pathProgress = remember { Animatable(if (reducedMotion) 1f else 0f) }

    LaunchedEffect(frame.key, reducedMotion) {
        val plan = buildGridPathMorphPlan(previousWord, frame.word)
        activePlan = plan
        previousWord = frame.word
        if (reducedMotion) {
            pathProgress.snapTo(1f)
        } else {
            pathProgress.snapTo(0f)
            pathProgress.animateTo(
                1f,
                tween(durationMillis = frame.morphDurationMs, easing = FastOutSlowInEasing),
            )
        }
    }

    val plan = activePlan
    val intensityBuffer = remember(plan.cols, plan.rows) { FloatArray(plan.cols * plan.rows) }
    val pitch = GUIDE_DOT_PITCH_DP.dp
    val canvasW = (pitch * plan.cols).coerceAtMost(GUIDE_BUBBLE_MAX_W - GUIDE_BUBBLE_CANVAS_MARGIN)
    val canvasH = pitch * GUIDE_DOT_ROWS
    Canvas(Modifier.width(canvasW).height(canvasH)) {
        evaluateGridMorphIntensities(plan, pathProgress.value, intensityBuffer)
        val step = minOf(size.height / GUIDE_DOT_ROWS, size.width / plan.cols.coerceAtLeast(1))
        val offsetX = (size.width - step * plan.cols) / 2f
        val offsetY = (size.height - step * GUIDE_DOT_ROWS) / 2f
        val bgColor = dotColor.copy(alpha = GUIDE_BG_DOT_ALPHA)
        val bgR = step * GUIDE_BG_DOT_RATIO
        val glowR = step * GUIDE_GLOW_RATIO
        val litR = step * GUIDE_DOT_RADIUS_RATIO
        for (row in 0 until GUIDE_DOT_ROWS) {
            for (col in 0 until plan.cols) {
                val center =
                    Offset(
                        offsetX + (col + GUIDE_HALF) * step,
                        offsetY + (row + GUIDE_HALF) * step,
                    )
                drawCircle(color = bgColor, radius = bgR, center = center)
                val level = intensityBuffer[row * plan.cols + col]
                if (level > GUIDE_LIT_THRESHOLD) {
                    val r = bgR + (litR - bgR) * level
                    drawCircle(
                        color = dotColor.copy(alpha = GUIDE_GLOW_ALPHA * level),
                        radius = glowR,
                        center = center,
                    )
                    drawCircle(
                        color = dotColor.copy(alpha = level),
                        radius = r,
                        center = center,
                    )
                }
            }
        }
    }
}
