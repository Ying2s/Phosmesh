package com.dian.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val ORBIT_DOT_COUNT = 28
private const val ARC_TWO_START_DEG = 195.0
private const val ARC_TWO_END_DEG = 258.0
private const val ARC_THREE_STEP_DEG = 72.0
private const val TOP_CENTER_DEG = 270.0
private const val FULL_CIRCLE_DEG = 360.0
private const val HALF_CIRCLE_DEG = 180.0
private const val COLLAPSED_ANGLE_DEG = 165.0
private const val SETTLED_OPEN_PROGRESS = 0.98f
private const val ROTARY_ITEM_THRESHOLD = 3
private const val TWO_ITEMS_COUNT = 2
private const val ORBIT_ALPHA = 0.36f
private const val SUB_ITEM_MIN_SCALE = 0.35f
private const val POINTER_HIGHLIGHT_SCALE = 1.08f
private const val VISIBLE_THRESHOLD = 0.04f
private const val LOWER_FADE_START_SIN = 0.14
private const val LOWER_FADE_END_SIN = 0.50
private const val CLICKABLE_ALPHA_MIN = 0.25f
private const val HIDDEN_SCALE_FLOOR = 0.78f
private const val ROTARY_DAMPING = 0.88f
private const val ROTARY_COAST_SEC = 0.14f
private const val ROTARY_MAX_COAST_DEG = 140f
private const val ROTARY_VEL_SMOOTH = 0.35f
private const val POINTER_DEFAULT_RAD = -(PI / 2.0).toFloat()
private const val POINTER_CANCEL_RADIUS_DP = 28f
private const val POINTER_DIAL_CRANK_SIN = 0.05
private const val POINTER_DIAL_CRANK_GAIN = 0.92f
private const val POINTER_MAX_MATCH_DEG = 56.0
private const val HALF_DIVISOR = 2f
private const val MIN_DT_MS = 4L
private const val MS_PER_SEC = 1000f
private val ORBIT_RADIUS_DP = 104.dp
private val ROTARY_ORBIT_RADIUS_DP = 122.dp
private val SUB_PILL_HEIGHT = 44.dp
private val ORBIT_DOT_RADIUS = 1.6.dp
private val DEFAULT_HUB_BOTTOM_DP = 44.dp
private val SUB_PILL_HORIZ_PAD = 14.dp
private val SUB_ICON_SIZE = 18.dp
private val SUB_LABEL_GAP = 6.dp
private val SUB_BORDER_WIDTH = 1.2.dp
private val SUB_BORDER_TARGETED = 2.dp

@Stable
internal class RadialDialState(private val scope: CoroutineScope) {
    val dialAngle = Animatable(0f)
    var pointerMode by mutableStateOf(false)
    var pointerAngleRad by mutableFloatStateOf(POINTER_DEFAULT_RAD)
    var pointerTargetIndex by mutableStateOf<Int?>(null)
    private var lastDetent by mutableIntStateOf(0)
    private var lastPointerAngleDeg: Float? = null
    private var pointerItems = emptyList<String>()

    fun reset() {
        pointerMode = false
        pointerAngleRad = POINTER_DEFAULT_RAD
        pointerTargetIndex = null
        lastDetent = 0
        lastPointerAngleDeg = null
        scope.launch { dialAngle.snapTo(0f) }
    }

    fun rotateBy(deltaDeg: Float, itemCount: Int, onTick: () -> Unit) {
        if (itemCount <= ROTARY_ITEM_THRESHOLD) return
        val next = dialAngle.value + deltaDeg
        scope.launch { dialAngle.snapTo(next) }
        val step = FULL_CIRCLE_DEG / itemCount
        val detent = (next / step).roundToInt()
        updateDetent(detent, onTick)
    }

    fun settle(velocityDegPerSec: Float, itemCount: Int, onTick: () -> Unit) {
        if (itemCount <= ROTARY_ITEM_THRESHOLD) return
        val step = (FULL_CIRCLE_DEG / itemCount).toFloat()
        val coast =
            (velocityDegPerSec * ROTARY_COAST_SEC).coerceIn(
                -ROTARY_MAX_COAST_DEG,
                ROTARY_MAX_COAST_DEG,
            )
        val targetDetent = ((dialAngle.value + coast) / step).roundToInt()
        animateToDetent(targetDetent, step, onTick)
    }

    fun accessibilityActions(itemCount: Int, onTick: () -> Unit): List<CustomAccessibilityAction> {
        if (itemCount <= ROTARY_ITEM_THRESHOLD) return emptyList()
        val step = (FULL_CIRCLE_DEG / itemCount).toFloat()
        return listOf(
            CustomAccessibilityAction("顺时针旋转快捷菜单") {
                animateToDetent(lastDetent + 1, step, onTick)
                true
            },
            CustomAccessibilityAction("逆时针旋转快捷菜单") {
                animateToDetent(lastDetent - 1, step, onTick)
                true
            },
        )
    }

    private fun animateToDetent(detent: Int, step: Float, onTick: () -> Unit) {
        updateDetent(detent, onTick)
        scope.launch {
            dialAngle.animateTo(
                detent * step,
                spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow),
            )
        }
    }

    private fun updateDetent(detent: Int, onTick: () -> Unit) {
        if (detent == lastDetent) return
        lastDetent = detent
        onTick()
    }

    fun beginPointer(items: List<RadialMenuItem>, onTick: () -> Unit) {
        pointerItems = items.map { it.contentDescription }
        pointerMode = true
        pointerAngleRad = POINTER_DEFAULT_RAD
        pointerTargetIndex = null
        lastPointerAngleDeg = null
        onTick()
    }

    fun updatePointer(
        delta: Offset,
        itemCount: Int,
        density: Float,
        onTick: () -> Unit,
    ) {
        val dist = hypot(delta.x, delta.y)
        if (!pointerMode || itemCount == 0 || dist < POINTER_CANCEL_RADIUS_DP * density) {
            pointerTargetIndex = null
            lastPointerAngleDeg = null
            return
        }
        val rad = atan2(delta.y, delta.x)
        pointerAngleRad = rad
        val deg = Math.toDegrees(rad.toDouble()).toFloat()
        val prev = lastPointerAngleDeg
        lastPointerAngleDeg = deg
        if (
            prev != null &&
                itemCount > ROTARY_ITEM_THRESHOLD &&
                sin(rad.toDouble()) > POINTER_DIAL_CRANK_SIN
        ) {
            val dDeg = shortestAngleDeltaDeg(prev, deg) * POINTER_DIAL_CRANK_GAIN
            rotateBy(dDeg, itemCount, onTick)
        }
        val matched =
            resolvePointerTargetIndex(deg.toDouble(), itemCount, dialAngle.value.toDouble())
        if (matched != pointerTargetIndex) {
            pointerTargetIndex = matched
            if (matched != null) onTick()
        }
    }

    fun finishPointer(itemCount: Int, onTick: () -> Unit): Int? {
        val chosen = pointerTargetIndex
        pointerMode = false
        pointerTargetIndex = null
        lastPointerAngleDeg = null
        settle(0f, itemCount, onTick)
        return chosen
    }

    fun commitPointer(
        items: List<RadialMenuItem>,
        onTick: () -> Unit,
        onCommit: (RadialMenuItem) -> Unit,
    ) {
        val valid = pointerMode && pointerItems == items.map { it.contentDescription }
        val chosen = finishPointer(items.size, onTick)
        val targetItem = chosen?.let(items::getOrNull)?.takeIf { it.enabled }
        if (valid && targetItem != null) {
            onCommit(targetItem)
        }
    }
}

@Composable
internal fun rememberRadialDialState(): RadialDialState {
    val scope = rememberCoroutineScope()
    return remember(scope) { RadialDialState(scope) }
}

@Composable
internal fun RadialArcMenuOverlay(
    expanded: Boolean,
    items: List<RadialMenuItem>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    orbitRadius: Dp = ORBIT_RADIUS_DP,
    hubBottomCenter: Dp = DEFAULT_HUB_BOTTOM_DP,
    dialState: RadialDialState = rememberRadialDialState(),
    content: @Composable () -> Unit,
) {
    BackHandler(enabled = expanded, onBack = onDismiss)
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    LaunchedEffect(expanded) {
        if (expanded) {
            dialState.reset()
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
        } else {
            dialState.pointerMode = false
            dialState.pointerTargetIndex = null
        }
    }
    val progress by
        animateFloatAsState(
            targetValue = if (expanded) 1f else 0f,
            animationSpec = spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow),
            label = "radialArcProgress",
        )
    val hubOffsetPx = with(LocalDensity.current) { hubBottomCenter.toPx() }
    val backdropMod =
        if (expanded) {
            Modifier.fillMaxSize()
                .rotaryDialBackdrop(
                    dialState = dialState,
                    itemCount = items.size,
                    hubBottomOffsetPx = hubOffsetPx,
                    onTick = { feedback.pulseFeedback(view, HapticStyle.MICRO_TICK) },
                    onDismiss = onDismiss,
                )
        } else {
            Modifier.fillMaxSize()
        }
    Box(modifier = modifier, contentAlignment = Alignment.BottomCenter) {
        if (expanded || progress > VISIBLE_THRESHOLD) {
            Box(modifier = backdropMod, contentAlignment = Alignment.BottomCenter) {
                if (progress > VISIBLE_THRESHOLD) {
                    DialRingContent(
                        items = items,
                        progress = progress,
                        orbitRadius = orbitRadius,
                        hubBottomCenter = hubBottomCenter,
                        dialState = dialState,
                        onSelectHaptic = { feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK) },
                        onDismiss = onDismiss,
                    )
                }
            }
        }
        Box(Modifier.padding(bottom = AppSpace.medium)) { content() }
    }
}

@Composable
private fun DialRingContent(
    items: List<RadialMenuItem>,
    progress: Float,
    orbitRadius: Dp,
    hubBottomCenter: Dp,
    dialState: RadialDialState,
    onSelectHaptic: () -> Unit,
    onDismiss: () -> Unit,
) {
    val effectiveRadius = if (items.size > TWO_ITEMS_COUNT) ROTARY_ORBIT_RADIUS_DP else orbitRadius
    val dialDeg = dialState.dialAngle.value.toDouble()
    val rotary = items.size > ROTARY_ITEM_THRESHOLD
    OrbitTrackDots(progress, effectiveRadius, hubBottomCenter, dialDeg, rotary)
    items.forEachIndexed { index, item ->
        val targetDeg = itemSlotAngleDeg(index, items.size, dialDeg)
        val wrappedDelta = shortestAngleDeltaDeg(COLLAPSED_ANGLE_DEG.toFloat(), targetDeg.toFloat())
        val currentDeg =
            if (progress >= SETTLED_OPEN_PROGRESS) targetDeg
            else COLLAPSED_ANGLE_DEG + wrappedDelta * progress
        val rad = Math.toRadians(currentDeg)
        RadialSatelliteButton(
            item = item,
            progress = progress,
            arcVisibility = arcSlotVisibility(rad, rotary),
            targeted = dialState.pointerMode && dialState.pointerTargetIndex == index,
            angleRad = rad,
            orbitRadius = effectiveRadius,
            hubBottomCenter = hubBottomCenter,
            onClick = {
                onSelectHaptic()
                onDismiss()
                item.onClick()
            },
        )
    }
}

private fun Modifier.rotaryDialBackdrop(
    dialState: RadialDialState,
    itemCount: Int,
    hubBottomOffsetPx: Float,
    onTick: () -> Unit,
    onDismiss: () -> Unit,
): Modifier =
    pointerInput(itemCount, hubBottomOffsetPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val startPos = down.position
            val center = Offset(size.width / HALF_DIVISOR, size.height - hubBottomOffsetPx)
            var dragging = false
            var prevAngle =
                Math.toDegrees(
                        atan2(
                            (startPos.y - center.y).toDouble(),
                            (startPos.x - center.x).toDouble(),
                        )
                    )
                    .toFloat()
            var prevMs = down.uptimeMillis
            var velocity = 0f
            var tracking = true
            while (tracking) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed) {
                    tracking = false
                } else {
                    val movedDist =
                        hypot(change.position.x - startPos.x, change.position.y - startPos.y)
                    if (
                        !dragging &&
                            itemCount > ROTARY_ITEM_THRESHOLD &&
                            movedDist > viewConfiguration.touchSlop
                    ) {
                        dragging = true
                    }
                    if (dragging) {
                        change.consume()
                        val curAngle =
                            Math.toDegrees(
                                    atan2(
                                        (change.position.y - center.y).toDouble(),
                                        (change.position.x - center.x).toDouble(),
                                    )
                                )
                                .toFloat()
                        val dDeg = shortestAngleDeltaDeg(prevAngle, curAngle) * ROTARY_DAMPING
                        val dtMs = (change.uptimeMillis - prevMs).coerceAtLeast(MIN_DT_MS)
                        val instantVel = dDeg / (dtMs / MS_PER_SEC)
                        velocity =
                            velocity * (1f - ROTARY_VEL_SMOOTH) + instantVel * ROTARY_VEL_SMOOTH
                        prevAngle = curAngle
                        prevMs = change.uptimeMillis
                        dialState.rotateBy(dDeg, itemCount, onTick)
                    }
                }
            }
            if (dragging) {
                dialState.settle(velocity, itemCount, onTick)
            } else if (!down.isConsumed) {
                onDismiss()
            }
        }
    }

@Composable
private fun OrbitTrackDots(
    progress: Float,
    radius: Dp,
    hubBottomCenter: Dp,
    dialAngleDeg: Double,
    rotary: Boolean,
) {
    val dotColor = MaterialTheme.colorScheme.outline.copy(alpha = ORBIT_ALPHA * progress)
    val clampedProgress = progress.coerceIn(0f, 1f)
    Canvas(Modifier.fillMaxSize()) {
        val center = Offset(size.width / HALF_DIVISOR, size.height - hubBottomCenter.toPx())
        val rPx = radius.toPx() * clampedProgress
        val dotR = ORBIT_DOT_RADIUS.toPx()
        repeat(ORBIT_DOT_COUNT) { idx ->
            val deg =
                if (rotary) dialAngleDeg + (FULL_CIRCLE_DEG * idx) / ORBIT_DOT_COUNT
                else
                    ARC_TWO_START_DEG +
                        ((ARC_TWO_END_DEG - ARC_TWO_START_DEG) * idx) / ORBIT_DOT_COUNT
            val rad = Math.toRadians(deg)
            val vis = arcSlotVisibility(rad, rotary)
            if (vis > VISIBLE_THRESHOLD) {
                val pt =
                    Offset(
                        center.x + (cos(rad) * rPx).toFloat(),
                        center.y + (sin(rad) * rPx).toFloat(),
                    )
                drawCircle(
                    color = dotColor.copy(alpha = dotColor.alpha * vis),
                    radius = dotR,
                    center = pt,
                )
            }
        }
    }
}

@Composable
private fun RadialSatelliteButton(
    item: RadialMenuItem,
    progress: Float,
    arcVisibility: Float,
    targeted: Boolean,
    angleRad: Double,
    orbitRadius: Dp,
    hubBottomCenter: Dp,
    onClick: () -> Unit,
) {
    val combinedAlpha = (progress * arcVisibility).coerceIn(0f, 1f)
    if (combinedAlpha <= VISIBLE_THRESHOLD) return
    val clampedProgress = progress.coerceIn(0f, 1f)
    val scale =
        (SUB_ITEM_MIN_SCALE + (1f - SUB_ITEM_MIN_SCALE) * clampedProgress) *
            (HIDDEN_SCALE_FLOOR + (1f - HIDDEN_SCALE_FLOOR) * arcVisibility) *
            if (targeted) POINTER_HIGHLIGHT_SCALE else 1f
    val colors = MaterialTheme.colorScheme
    var pillHeightPx by remember { mutableIntStateOf(0) }
    Surface(
        onClick = onClick,
        enabled = item.enabled && arcVisibility >= CLICKABLE_ALPHA_MIN,
        shape = CircleShape,
        color = if (targeted) colors.primaryContainer else colors.surfaceContainerLowest,
        contentColor = colors.onSurface,
        border =
            BorderStroke(
                if (targeted) SUB_BORDER_TARGETED else SUB_BORDER_WIDTH,
                if (targeted) colors.primary else colors.outlineVariant,
            ),
        modifier =
            Modifier.onSizeChanged { pillHeightPx = it.height }
                .offset {
                    val rPx = orbitRadius.toPx() * clampedProgress
                    val halfPillH =
                        if (pillHeightPx > 0) pillHeightPx / HALF_DIVISOR
                        else SUB_PILL_HEIGHT.toPx() / HALF_DIVISOR
                    val centerShiftY = -(hubBottomCenter.toPx() - halfPillH)
                    IntOffset(
                        (cos(angleRad) * rPx).roundToInt(),
                        (centerShiftY + sin(angleRad) * rPx).roundToInt(),
                    )
                }
                .height(SUB_PILL_HEIGHT)
                .graphicsLayer {
                    alpha = combinedAlpha
                    scaleX = scale
                    scaleY = scale
                }
                .semantics { contentDescription = item.contentDescription },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = SUB_PILL_HORIZ_PAD),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (item.customGlyph == CustomGlyph.TIMELINE_DETAIL) {
                TimelineDetailIcon(Modifier.size(SUB_ICON_SIZE), 1f)
            } else {
                Icon(item.icon, null, Modifier.size(SUB_ICON_SIZE), tint = colors.primary)
            }
            Text(
                item.label,
                modifier = Modifier.padding(start = SUB_LABEL_GAP),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

private fun itemSlotAngleDeg(index: Int, count: Int, dialAngleDeg: Double): Double =
    when {
        count <= 1 -> TOP_CENTER_DEG
        count == TWO_ITEMS_COUNT ->
            ARC_TWO_START_DEG + (ARC_TWO_END_DEG - ARC_TWO_START_DEG) * index.toDouble()
        count == ROTARY_ITEM_THRESHOLD -> TOP_CENTER_DEG + (index - 1) * ARC_THREE_STEP_DEG
        else -> TOP_CENTER_DEG + (index - 1) * (FULL_CIRCLE_DEG / count) + dialAngleDeg
    }

private fun arcSlotVisibility(angleRad: Double, rotary: Boolean): Float {
    if (!rotary) return 1f
    val s = sin(angleRad)
    return when {
        s <= LOWER_FADE_START_SIN -> 1f
        s >= LOWER_FADE_END_SIN -> 0f
        else ->
            (1.0 - (s - LOWER_FADE_START_SIN) / (LOWER_FADE_END_SIN - LOWER_FADE_START_SIN))
                .toFloat()
    }
}

internal fun shortestAngleDeltaDeg(fromDeg: Float, toDeg: Float): Float {
    var diff = (toDeg - fromDeg) % FULL_CIRCLE_DEG.toFloat()
    if (diff > HALF_CIRCLE_DEG) diff -= FULL_CIRCLE_DEG.toFloat()
    if (diff < -HALF_CIRCLE_DEG) diff += FULL_CIRCLE_DEG.toFloat()
    return diff
}

internal fun resolvePointerTargetIndex(
    pointerDeg: Double,
    count: Int,
    dialAngleDeg: Double,
): Int? {
    if (count <= 0) return null
    val rotary = count > ROTARY_ITEM_THRESHOLD
    var bestIdx: Int? = null
    var bestDiff = POINTER_MAX_MATCH_DEG
    for (i in 0 until count) {
        val slotDeg = itemSlotAngleDeg(i, count, dialAngleDeg)
        if (arcSlotVisibility(Math.toRadians(slotDeg), rotary) < CLICKABLE_ALPHA_MIN) continue
        val diff = abs(shortestAngleDeltaDeg(pointerDeg.toFloat(), slotDeg.toFloat())).toDouble()
        if (diff < bestDiff) {
            bestDiff = diff
            bestIdx = i
        }
    }
    return bestIdx
}
