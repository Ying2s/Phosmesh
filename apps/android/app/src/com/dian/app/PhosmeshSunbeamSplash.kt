package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val NANOS_PER_SECOND = 1_000_000_000f
private const val MAX_FRAME_DELTA_S = 0.05f
private const val SKIP_TIME_DRIFT_RATIO = 0.4f
private val FALLBACK_BADGE_DIAMETER = 44.dp
private val FALLBACK_BADGE_CENTER_X = 38.dp
private val FALLBACK_BADGE_CENTER_Y = 70.dp
private val BADGE_BORDER_STROKE = 1.dp

internal object ProcessLaunchSplashGate {
    private val consumed = AtomicBoolean(false)

    fun tryConsume(): Boolean = consumed.compareAndSet(false, true)
}

@Stable
internal class PhosmeshBadgeAnchor {
    var centerInRoot by mutableStateOf<Offset?>(null)
        private set

    var diameterPx by mutableFloatStateOf(0f)
        private set

    var splashActive by mutableStateOf(false)
        internal set

    fun update(coordinates: LayoutCoordinates) {
        val pos = coordinates.positionInRoot()
        val width = coordinates.size.width.toFloat()
        val height = coordinates.size.height.toFloat()
        if (width > 0f && height > 0f) {
            centerInRoot = Offset(pos.x + width / 2f, pos.y + height / 2f)
            diameterPx = minOf(width, height)
        }
    }
}

internal val LocalPhosmeshBadgeAnchor = compositionLocalOf<PhosmeshBadgeAnchor?> { null }

@Composable
internal fun rememberPhosmeshBadgeAnchor(): PhosmeshBadgeAnchor = remember { PhosmeshBadgeAnchor() }

@Composable
internal fun PhosmeshLiveBadge(
    contentDesc: String,
    modifier: Modifier = Modifier,
    enableIdleSweep: Boolean = true,
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val sweepAnim = remember { Animatable(0f) }
    var sweeping by remember { mutableStateOf(false) }

    LaunchedEffect(enableIdleSweep, reducedMotion) {
        if (!enableIdleSweep || reducedMotion) {
            sweeping = false
            return@LaunchedEffect
        }
        while (isActive) {
            sweeping = false
            delay(SUNBEAM_IDLE_REST_MS)
            sweeping = true
            sweepAnim.snapTo(0f)
            sweepAnim.animateTo(
                targetValue = 1f,
                animationSpec =
                    tween(durationMillis = SUNBEAM_MICRO_SWEEP_MS, easing = LinearEasing),
            )
        }
    }

    Canvas(modifier.semantics { contentDescription = contentDesc }) {
        drawPhosmeshBadgeFrame(microSweepProgress = if (sweeping) sweepAnim.value else null)
    }
}

@Stable
private class SplashPlaybackState(initialVisible: Boolean) {
    var visible by mutableStateOf(initialVisible)
    var elapsedSec by mutableFloatStateOf(0f)
    var fadeAlpha by mutableFloatStateOf(1f)
    var skipping by mutableStateOf(false)
    private var skipElapsedSec = 0f

    fun requestSkip(anchor: PhosmeshBadgeAnchor) {
        if (!skipping) {
            skipping = true
            anchor.splashActive = false
        }
    }

    fun stepFrame(dtSec: Float, anchor: PhosmeshBadgeAnchor) {
        if (skipping) {
            skipElapsedSec += dtSec
            val inv = 1f - sunbeamClamp01(skipElapsedSec / SUNBEAM_SKIP_FADE_S)
            fadeAlpha = inv * inv * inv
            elapsedSec += dtSec * SKIP_TIME_DRIFT_RATIO
            if (skipElapsedSec >= SUNBEAM_SKIP_FADE_S) finish(anchor)
        } else {
            elapsedSec += dtSec
            if (elapsedSec >= SUNBEAM_DOCK_END_S) finish(anchor)
        }
    }

    private fun finish(anchor: PhosmeshBadgeAnchor) {
        visible = false
        anchor.splashActive = false
    }
}

@Composable
internal fun PhosmeshLaunchOverlay(anchor: PhosmeshBadgeAnchor) {
    val context = LocalContext.current
    val playback = remember {
        val shouldPlay = !isReducedMotionEnabled(context) && ProcessLaunchSplashGate.tryConsume()
        anchor.splashActive = shouldPlay
        SplashPlaybackState(shouldPlay)
    }
    if (!playback.visible) return

    LaunchedEffect(playback) {
        var lastNanos = 0L
        while (isActive && playback.visible) {
            withFrameNanos { frameNanos ->
                val dt =
                    if (lastNanos == 0L) 0f
                    else
                        ((frameNanos - lastNanos) / NANOS_PER_SECOND).coerceAtMost(
                            MAX_FRAME_DELTA_S
                        )
                lastNanos = frameNanos
                playback.stepFrame(dt, anchor)
            }
        }
    }

    val density = LocalDensity.current
    val fallbackCenter =
        with(density) { Offset(FALLBACK_BADGE_CENTER_X.toPx(), FALLBACK_BADGE_CENTER_Y.toPx()) }
    val fallbackDiameter = with(density) { FALLBACK_BADGE_DIAMETER.toPx() }
    val borderStrokePx = with(density) { BADGE_BORDER_STROKE.toPx() }

    Box(
        Modifier.fillMaxSize().pointerInput(playback) {
            detectTapGestures { playback.requestSkip(anchor) }
        }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val targetCenter = anchor.centerInRoot ?: fallbackCenter
            val targetDiameter = if (anchor.diameterPx > 0f) anchor.diameterPx else fallbackDiameter
            drawPhosmeshSplashFrame(
                timeSec = playback.elapsedSec,
                fadeAlpha = playback.fadeAlpha,
                targetCenter = targetCenter,
                targetDiameterPx = targetDiameter,
                borderStrokePx = borderStrokePx,
            )
        }
    }
}
