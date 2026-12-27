package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.util.lerp
import com.dian.model.ScheduleStatus
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val E1_START_SCALE = 0.55f
private const val E1_DAMPING_RATIO = 0.56f
private const val E1_STIFFNESS = 420f
private const val E1_ALPHA_MS = 90
private const val E1_MAX_SQUASH = 0.04f
private const val E1_VISIBILITY_THRESHOLD = 0.002f
private const val E1_MAX_LIFETIME_MS = 500L

private const val E4_DURATION_MS = 280
private const val E4_MAX_LIFETIME_MS = 300L
private const val MIN_SCALED_TIMEOUT_MS = 16L

private const val CELEBRATION_BOUNCE_GAIN = 0.15f
private const val SPARKLE_COUNT = 6
private const val SPARKLE_MAX_REACH_DP = 14f
private const val SPARKLE_START_RADIUS_DP = 2.4f
private const val SPARKLE_END_RADIUS_DP = 0.5f
private const val SPARKLE_MAX_ALPHA = 0.9f
private const val SPARKLE_MIN_EDGE_FACTOR = 0.48f
private const val SPARKLE_ALT_REACH_SCALE = 0.78f
private const val FULL_CIRCLE_RAD = 2.0 * PI

internal fun launchPopInBatch(
    scope: CoroutineScope,
    nodeIds: List<String>,
    activePopIns: MutableMap<String, NodePopVisual>,
    popJobs: MutableMap<String, Job>,
    maxConcurrent: Int,
) {
    nodeIds.forEach { nodeId ->
        popJobs.remove(nodeId)?.cancel()
        while (popJobs.size >= maxConcurrent) {
            val oldest = popJobs.keys.firstOrNull() ?: break
            popJobs.remove(oldest)?.cancel()
            activePopIns.remove(oldest)
        }
        popJobs[nodeId] = scope.launch {
            try {
                runNodePopInAnimation { visual -> activePopIns[nodeId] = visual }
            } finally {
                activePopIns.remove(nodeId)
                popJobs.remove(nodeId)
            }
        }
    }
}

internal fun launchSingleCelebration(
    scope: CoroutineScope,
    nodeId: String,
    targetStatus: ScheduleStatus,
    activeCelebrations: MutableMap<String, ScheduleCelebrationVisual>,
    celebrationJobs: MutableMap<String, Job>,
    maxConcurrent: Int,
) {
    celebrationJobs.remove(nodeId)?.cancel()
    while (celebrationJobs.size >= maxConcurrent) {
        val oldest = celebrationJobs.keys.firstOrNull() ?: break
        celebrationJobs.remove(oldest)?.cancel()
        activeCelebrations.remove(oldest)
    }
    celebrationJobs[nodeId] = scope.launch {
        try {
            runCelebrationAnimation { progress ->
                activeCelebrations[nodeId] = ScheduleCelebrationVisual(progress, targetStatus)
            }
        } finally {
            activeCelebrations.remove(nodeId)
            celebrationJobs.remove(nodeId)
        }
    }
}

internal suspend fun runNodePopInAnimation(onFrame: (NodePopVisual) -> Unit) {
    val scaleFactor = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
    val timeoutMs = (E1_MAX_LIFETIME_MS * scaleFactor).toLong().coerceAtLeast(MIN_SCALED_TIMEOUT_MS)
    withTimeoutOrNull(timeoutMs) {
        coroutineScope {
            val scaleAnim = Animatable(0f)
            val alphaAnim = Animatable(0f)
            onFrame(NodePopVisual(E1_START_SCALE, E1_START_SCALE, 0f))
            val alphaJob = launch {
                alphaAnim.animateTo(
                    1f,
                    tween(durationMillis = E1_ALPHA_MS, easing = LinearOutSlowInEasing),
                ) {
                    onFrame(computePopVisual(scaleAnim.value, value))
                }
            }
            scaleAnim.animateTo(
                1f,
                spring(
                    dampingRatio = E1_DAMPING_RATIO,
                    stiffness = E1_STIFFNESS,
                    visibilityThreshold = E1_VISIBILITY_THRESHOLD,
                ),
            ) {
                onFrame(computePopVisual(value, alphaAnim.value))
            }
            alphaJob.join()
        }
    }
}

private fun computePopVisual(progress: Float, alpha: Float): NodePopVisual {
    val clampedProgress = progress.coerceAtLeast(0f)
    val base = lerp(E1_START_SCALE, 1f, clampedProgress)
    val squash = ((1f - progress) * E1_MAX_SQUASH).coerceIn(-E1_MAX_SQUASH, E1_MAX_SQUASH)
    return NodePopVisual(
        scaleX = (base * (1f + squash)).coerceAtLeast(0f),
        scaleY = (base * (1f - squash)).coerceAtLeast(0f),
        alpha = alpha.coerceIn(0f, 1f),
    )
}

internal suspend fun runCelebrationAnimation(onFrame: (Float) -> Unit) {
    val scaleFactor = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
    val timeoutMs = (E4_MAX_LIFETIME_MS * scaleFactor).toLong().coerceAtLeast(MIN_SCALED_TIMEOUT_MS)
    withTimeoutOrNull(timeoutMs) {
        Animatable(0f).animateTo(
            1f,
            tween(durationMillis = E4_DURATION_MS, easing = FastOutSlowInEasing),
        ) {
            onFrame(value)
        }
    }
}

internal fun celebrationBackgroundColor(
    targetBg: Color,
    celebration: ScheduleCelebrationVisual?,
): Color {
    if (celebration == null) return targetBg
    val preStatus =
        if (celebration.completedStatus == ScheduleStatus.APPOINTMENT_COMPLETE) {
            ScheduleStatus.APPOINTMENT_INCOMPLETE
        } else {
            ScheduleStatus.TODO_INCOMPLETE
        }
    val preBg = scheduleVisual(preStatus).containerColor
    return lerp(preBg, targetBg, celebration.progress.coerceIn(0f, 1f))
}

internal fun Modifier.scheduleCelebrationEffect(
    celebration: ScheduleCelebrationVisual?,
    accentColor: Color,
): Modifier {
    if (celebration == null) return this
    val p = celebration.progress.coerceIn(0f, 1f)
    val bounce = 1f + CELEBRATION_BOUNCE_GAIN * sin(p * PI).toFloat()
    return this.graphicsLayer {
            scaleX = bounce
            scaleY = bounce
        }
        .drawWithContent {
            drawContent()
            drawCelebrationSparkles(p, accentColor)
        }
}

private fun DrawScope.drawCelebrationSparkles(progress: Float, accentColor: Color) {
    val alpha = ((1f - progress) * SPARKLE_MAX_ALPHA).coerceIn(0f, 1f)
    if (alpha <= 0f) return
    val reachPx = SPARKLE_MAX_REACH_DP * density * progress
    val dotRadius = lerp(SPARKLE_START_RADIUS_DP, SPARKLE_END_RADIUS_DP, progress) * density
    val cx = size.width / 2f
    val cy = size.height / 2f
    val rx = cx * SPARKLE_MIN_EDGE_FACTOR
    val ry = cy * SPARKLE_MIN_EDGE_FACTOR
    for (index in 0 until SPARKLE_COUNT) {
        val angle = FULL_CIRCLE_RAD * index / SPARKLE_COUNT
        val altScale = if (index % 2 == 0) 1f else SPARKLE_ALT_REACH_SCALE
        val distX = rx + reachPx * altScale
        val distY = ry + reachPx * altScale
        val point =
            Offset(
                x = cx + (cos(angle) * distX).toFloat(),
                y = cy + (sin(angle) * distY).toFloat(),
            )
        drawCircle(color = accentColor.copy(alpha = alpha), radius = dotRadius, center = point)
    }
}
