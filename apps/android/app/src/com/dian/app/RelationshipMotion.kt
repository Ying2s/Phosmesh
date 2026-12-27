package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import com.dian.model.RelationEnd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val FLIGHT_MS = 480
private const val ENTRY_MS = 360
private const val CAMERA_MS = 220
private const val START_SCALE = 0.42f
private const val OLD_SCALE = 0.28f
private const val OLD_ALPHA = 0.42f
private const val MAX_TRAVEL = 1.15f
private const val MIN_ZOOM = 0.55f
private const val MAX_ZOOM = 4f
internal const val RADIAL_ZOOM_STEP = 1.25f

internal class StarCamera(private val reduced: Boolean) {
    var zoom by mutableFloatStateOf(1f)
        private set

    var pan by mutableStateOf(Offset.Zero)
        private set

    private var goal = 1f
    private var motion: Job? = null

    fun transform(focus: Offset, delta: Offset, factor: Float) {
        motion?.cancel()
        goal = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        pan = focus + (pan - focus) * (goal / zoom) + delta
        zoom = goal
    }

    fun step(scope: CoroutineScope, factor: Float? = null) {
        motion?.cancel()
        val start = zoom
        val origin = pan
        val end = if (factor == null) 1f else (goal * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val target = if (factor == null) Offset.Zero else origin * (end / start)
        goal = end
        if (reduced) {
            zoom = end
            pan = target
        } else {
            motion = scope.launch {
                animate(0f, 1f, animationSpec = tween(CAMERA_MS)) { fraction, _ ->
                    zoom = start + (end - start) * fraction
                    pan = lerp(origin, target, fraction)
                }
            }
        }
    }
}

/** Geometry only. The outgoing constellation never contributes semantics or tap targets. */
internal class StarFrame(
    val center: RelationEnd,
    val hub: Offset,
    val radius: Float,
    val layout: RadialMapLayout,
    val selected: String?,
) {
    var focusKey: String? = selected
}

private class StarHistory {
    var frame: StarFrame? = null
}

internal class StarFlight(val frame: StarFrame, val previous: StarFrame?, val progress: Float) {
    fun revealAfter(start: Float) = ((progress - start) / (1f - start)).coerceIn(0f, 1f)
}

@Composable
internal fun rememberStarFlight(
    center: RelationEnd,
    layout: RadialMapLayout,
    selected: String?,
    target: Offset,
    radius: Float,
    reduced: Boolean,
): StarFlight {
    val history = remember { StarHistory() }
    val previous = remember(center) { history.frame?.takeIf { it.center != center } }
    val progress = remember(center, reduced) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(progress) {
        if (!reduced) {
            val duration = if (previous == null) ENTRY_MS else FLIGHT_MS
            progress.animateTo(1f, tween(duration, easing = FastOutSlowInEasing))
        }
    }
    val t = progress.value
    val origin = remember(center) { previous?.originFor(center, target, radius) ?: target }
    val hub = lerp(origin, target, t)
    val frame =
        StarFrame(center, hub, radius * (START_SCALE + (1f - START_SCALE) * t), layout, selected)
    SideEffect { history.frame = frame }
    return StarFlight(frame, previous.takeIf { t < 1f }, t)
}

private fun StarFrame.originFor(next: RelationEnd, target: Offset, radius: Float): Offset {
    val match =
        layout.spokes.firstOrNull { it.item.key == focusKey && it.item.neighbor?.other == next }
            ?: layout.spokes.firstOrNull { it.item.neighbor?.other == next }
            ?: return target
    val delta = hub + match.unitOffset * this.radius - target
    val distance = delta.getDistance()
    return if (distance > radius * MAX_TRAVEL) target + delta * (radius * MAX_TRAVEL / distance)
    else target + delta
}

internal fun DrawScope.drawPreviousStars(flight: StarFlight, tint: Color) {
    val old = flight.previous ?: return
    val t = flight.progress
    val color = tint.copy(alpha = OLD_ALPHA * (1f - t))
    val center = old.hub + (flight.frame.hub - old.hub) * t * OLD_SCALE
    val reach = old.radius * (1f - t * OLD_SCALE)
    for (slot in old.layout.spokes) {
        val point = center + slot.unitOffset * reach
        drawLine(color, center, point, 1.dp.toPx())
        drawCircle(color, 5.dp.toPx(), point)
    }
    drawCircle(color, 10.dp.toPx(), center)
}
