package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.dian.model.TrackInfo
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val DATE_DOT_ROWS = 12
private const val DATE_DOT_PITCH_DP = 2.0f
private const val DATE_DOT_RADIUS_RATIO = 0.39f
private const val DATE_BG_DOT_ALPHA = 0.11f
private const val DATE_BG_DOT_RATIO = 0.25f
private const val DATE_GLOW_ALPHA = 0.15f
private const val DATE_GLOW_RATIO = 0.48f
private const val DATE_LIT_EPS = 0.02f
private const val DATE_HALF = 0.5f
private const val DATE_MORPH_MS = 190
private const val DATE_HOLD_MS = 380L
private const val DATE_FADE_MS = 160
private const val DATE_MIN_SCALE = 0.84f
private const val DATE_SURFACE_ALPHA = 0.96f
private const val DATE_BORDER_ALPHA = 0.66f
private val DATE_BUBBLE_CORNER = 14.dp
private val DATE_BUBBLE_TAIL_W = 7.dp
private val DATE_BUBBLE_TAIL_H = 11.dp
private val DATE_BUBBLE_PAD_H = 10.dp
private val DATE_BUBBLE_PAD_V = 7.dp
private val DATE_BUBBLE_BORDER = 1.2.dp

private val STREAM_DOCK_SIZE = 62.dp
private val STREAM_DOCK_BOTTOM_PAD = 18.dp
private const val STREAM_DOCK_SURFACE_ALPHA = 0.94f
private val STREAM_DOCK_BORDER_IDLE = 1.2.dp
private val STREAM_DOCK_BORDER_ACTIVE = 2.dp
private val STREAM_DOCK_BORDER_BOOSTED = 2.5.dp
private const val STREAM_JOYSTICK_SLOP_PX = 14f
private const val STREAM_JOYSTICK_HOLD_MS = 220L
private const val STREAM_JOYSTICK_MAX_DEFLECT_PX = 68f
private const val STREAM_JOYSTICK_MAX_SPEED_PX = 2150f
private const val STREAM_JOYSTICK_LINEAR = 0.28f
private const val STREAM_JOYSTICK_QUAD = 0.72f
private const val STREAM_JOYSTICK_MAX_DT = 0.05f
private const val STREAM_NANOS_PER_SEC = 1_000_000_000f
private const val STREAM_GLYPH_FADE_RATE = 1.85f
private const val STREAM_GLYPH_VIS_EPS = 0.02f
private const val STREAM_PLUS_RATIO = 0.22f
private const val STREAM_PLUS_STROKE_DP = 2.4f
private const val STREAM_CHEVRON_OFFSET_RATIO = 0.56f
private const val STREAM_CHEVRON_HALF_W_DP = 4.2f
private const val STREAM_CHEVRON_HEIGHT_DP = 2.8f
private const val STREAM_CHEVRON_STROKE_DP = 1.5f
private const val STREAM_CHEVRON_ALPHA = 0.48f
private const val STREAM_RING_BG_ALPHA = 0.14f
private const val STREAM_RING_RATIO = 0.72f
private const val TRACK_CHIP_BG_ALPHA = 0.16f
private const val DEFAULT_PILL_BG_ALPHA = 0.14f
private val SELECTED_TRACK_BORDER = 1.2.dp
private val STREAM_TOP_BAR_HEIGHT = 44.dp

internal class TrackStreamTopBarState(
    val tracks: List<TrackInfo>,
    val activeTrack: TrackInfo?,
    val canvasTitle: String,
    val defaultToStream: Boolean,
)

internal class TrackStreamTopBarCallbacks(
    val onBackToCanvas: () -> Unit,
    val onSelectTrack: (String) -> Unit,
    val onToggleDefault: () -> Unit,
)

@Composable
internal fun TrackStreamTopBar(
    state: TrackStreamTopBarState,
    callbacks: TrackStreamTopBarCallbacks,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = STREAM_TOP_BAR_HEIGHT)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                onClick = callbacks.onBackToCanvas,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.semantics { contentDescription = "返回画布视图" },
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(AppIcons.Back, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("画布", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
            TrackSwitcherRow(
                state.tracks,
                state.activeTrack,
                state.canvasTitle,
                callbacks.onSelectTrack,
                Modifier.weight(1f),
            )
            StreamDefaultTogglePill(state.defaultToStream, callbacks.onToggleDefault)
        }
    }
}

@Composable
private fun TrackSwitcherRow(
    tracks: List<TrackInfo>,
    activeTrack: TrackInfo?,
    canvasTitle: String,
    onSelectTrack: (String) -> Unit,
    modifier: Modifier,
) {
    if (tracks.isEmpty()) {
        Text(
            text = canvasTitle,
            modifier = modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tracks.forEach { track ->
            val selected = track.id == activeTrack?.id
            val tint = runCatching {
                Color(track.color.toColorInt())
            }
                .getOrDefault(MaterialTheme.colorScheme.primary)
            Surface(
                onClick = { if (!selected) onSelectTrack(track.id) },
                shape = CircleShape,
                color = if (selected) tint.copy(alpha = TRACK_CHIP_BG_ALPHA) else Color.Transparent,
                border =
                    if (selected) BorderStroke(SELECTED_TRACK_BORDER, tint)
                    else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    ColorSwatchDot(track.color, size = 8.dp)
                    Text(
                        text = track.name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamDefaultTogglePill(defaultToStream: Boolean, onToggle: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        onClick = onToggle,
        shape = CircleShape,
        color =
            if (defaultToStream) accent.copy(alpha = DEFAULT_PILL_BG_ALPHA)
            else MaterialTheme.colorScheme.surfaceContainerHigh,
        border =
            if (defaultToStream) BorderStroke(1.dp, accent)
            else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier.semantics {
                contentDescription = if (defaultToStream) "已设为默认打开详情页" else "设为默认打开详情页"
            },
    ) {
        Text(
            text = if (defaultToStream) "默认页 ✓" else "设默认",
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (defaultToStream) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
internal fun TrackRulerDotDateBubble(
    dateLabel: String?,
    scrubbing: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf(false) }
    var lastLabel by remember { mutableStateOf(dateLabel.orEmpty()) }
    if (!dateLabel.isNullOrBlank()) lastLabel = dateLabel
    LaunchedEffect(scrubbing, dateLabel) {
        if (scrubbing && !dateLabel.isNullOrBlank()) {
            shown = true
        } else if (shown) {
            delay(DATE_HOLD_MS)
            shown = false
        }
    }
    val progress by
        animateFloatAsState(
            targetValue = if (shown && lastLabel.isNotBlank()) 1f else 0f,
            animationSpec = tween(durationMillis = DATE_FADE_MS),
            label = "rulerDotDateBubble",
        )
    if (progress <= DATE_LIT_EPS || lastLabel.isBlank()) return
    val scale = DATE_MIN_SCALE + (1f - DATE_MIN_SCALE) * progress
    val borderColor = accentColor.copy(alpha = DATE_BORDER_ALPHA)
    Row(
        modifier =
            modifier.graphicsLayer {
                alpha = progress
                scaleX = scale
                scaleY = scale
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(width = DATE_BUBBLE_TAIL_W, height = DATE_BUBBLE_TAIL_H)) {
            val tail =
                Path().apply {
                    moveTo(0f, size.height / 2f)
                    lineTo(size.width, 0f)
                    lineTo(size.width, size.height)
                    close()
                }
            drawPath(tail, color = borderColor)
        }
        Surface(
            shape = RoundedCornerShape(DATE_BUBBLE_CORNER),
            color =
                MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = DATE_SURFACE_ALPHA),
            border = BorderStroke(DATE_BUBBLE_BORDER, borderColor),
            shadowElevation = 4.dp,
        ) {
            Box(
                Modifier.padding(horizontal = DATE_BUBBLE_PAD_H, vertical = DATE_BUBBLE_PAD_V),
                contentAlignment = Alignment.Center,
            ) {
                DotDateMorphCanvas(label = lastLabel, dotColor = accentColor)
            }
        }
    }
}

@Composable
private fun DotDateMorphCanvas(label: String, dotColor: Color) {
    val context = LocalContext.current
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val word = remember(label) { rasterizeDotMatrixText(label, rows = DATE_DOT_ROWS) }
    var previousWord by remember { mutableStateOf<RasterizedLedWord?>(null) }
    var activePlan by remember { mutableStateOf(buildGridPathMorphPlan(null, word)) }
    val pathProgress = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(label, reducedMotion) {
        val plan = buildGridPathMorphPlan(previousWord, word)
        activePlan = plan
        previousWord = word
        if (reducedMotion) {
            pathProgress.snapTo(1f)
        } else {
            pathProgress.snapTo(0f)
            pathProgress.animateTo(
                1f,
                tween(durationMillis = DATE_MORPH_MS, easing = FastOutSlowInEasing),
            )
        }
    }
    val plan = activePlan
    val buffer = remember(plan.cols, plan.rows) { FloatArray(plan.cols * plan.rows) }
    val pitch = DATE_DOT_PITCH_DP.dp
    Canvas(Modifier.width(pitch * plan.cols).height(pitch * DATE_DOT_ROWS)) {
        evaluateGridMorphIntensities(plan, pathProgress.value, buffer)
        val step = minOf(size.height / DATE_DOT_ROWS, size.width / plan.cols.coerceAtLeast(1))
        val originX = (size.width - step * plan.cols) / 2f
        val originY = (size.height - step * DATE_DOT_ROWS) / 2f
        val bgColor = dotColor.copy(alpha = DATE_BG_DOT_ALPHA)
        val bgR = step * DATE_BG_DOT_RATIO
        val glowR = step * DATE_GLOW_RATIO
        val litR = step * DATE_DOT_RADIUS_RATIO
        for (row in 0 until DATE_DOT_ROWS) {
            for (col in 0 until plan.cols) {
                val center =
                    Offset(originX + (col + DATE_HALF) * step, originY + (row + DATE_HALF) * step)
                drawCircle(color = bgColor, radius = bgR, center = center)
                val level = buffer[row * plan.cols + col]
                if (level > DATE_LIT_EPS) {
                    val radius = bgR + (litR - bgR) * level
                    drawCircle(dotColor.copy(alpha = DATE_GLOW_ALPHA * level), glowR, center)
                    drawCircle(dotColor.copy(alpha = level), radius, center)
                }
            }
        }
    }
}

private class StreamJoystickState {
    var active by mutableStateOf(false)
    var rawDeltaY by mutableFloatStateOf(0f)
    var vectorY by mutableFloatStateOf(0f)
    var liftPx by mutableFloatStateOf(0f)
    var boosted by mutableStateOf(false)
    val liftTracker = DownwardLiftTracker()

    fun updateDrag(isActive: Boolean, deltaY: Float) {
        if (!isActive) {
            active = false
            rawDeltaY = 0f
            vectorY = 0f
            boosted = false
            liftTracker.reset()
            liftPx = 0f
        } else {
            active = true
            rawDeltaY = deltaY
            liftTracker.recordFinger(deltaY)
        }
    }

    fun stepFrame(
        dt: Float,
        viewportH: Int,
        density: Float,
        onBoostToggle: (Boolean) -> Unit,
    ): Float {
        val atEdge = liftTracker.step(rawDeltaY, dt, viewportH.toFloat(), density)
        liftPx = liftTracker.liftPx
        val input =
            computeVerticalJoystickInput(
                rawDeltaY + liftPx,
                viewportH,
                STREAM_JOYSTICK_MAX_DEFLECT_PX,
                atEdge,
                liftTracker.edgeHoldSec,
            )
        vectorY = input.vector.y
        val nowBoosted = input.boost > 1f
        if (nowBoosted != boosted) {
            boosted = nowBoosted
            onBoostToggle(nowBoosted)
        }
        val mag = abs(input.vector.y).coerceIn(0f, 1f)
        if (mag <= 0f) return 0f
        val curved = STREAM_JOYSTICK_LINEAR * mag + STREAM_JOYSTICK_QUAD * mag * mag
        return sign(input.vector.y) * STREAM_JOYSTICK_MAX_SPEED_PX * curved * input.boost * dt
    }
}

@Composable
internal fun TrackStreamCreateJoystickDock(
    listState: LazyListState,
    accentColor: Color,
    enabled: Boolean,
    onCreateEntry: () -> Unit,
    onVerticalScrollDelta: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val state = remember { StreamJoystickState() }
    val latestCreate = rememberUpdatedState(onCreateEntry)
    val latestEnabled = rememberUpdatedState(enabled)
    TrackJoystickScrollEffect(state, listState, onVerticalScrollDelta)
    val motion = rememberRadarMatrixMotion(state.active, Offset(0f, state.vectorY))
    val visualLift by
        animateFloatAsState(
            targetValue = if (state.active) state.liftPx else 0f,
            animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
            label = "streamDockLift",
        )
    val borderColor =
        if (state.boosted) MaterialTheme.colorScheme.tertiary
        else if (state.active) accentColor else MaterialTheme.colorScheme.outlineVariant
    val borderWidth =
        if (state.boosted) STREAM_DOCK_BORDER_BOOSTED
        else if (state.active) STREAM_DOCK_BORDER_ACTIVE else STREAM_DOCK_BORDER_IDLE
    Box(
        modifier = modifier.padding(bottom = STREAM_DOCK_BOTTOM_PAD),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier.size(STREAM_DOCK_SIZE)
                    .semantics {
                        contentDescription = "在本轨道新建日记或上下拖动浏览"
                        onClick {
                            if (latestEnabled.value) latestCreate.value()
                            true
                        }
                    }
                    .verticalCreateJoystickGestures(
                        scope = scope,
                        onHaptic = { style -> feedback.pulseFeedback(view, style) },
                        onTapCreate = { if (latestEnabled.value) latestCreate.value() },
                        onDragChange = state::updateDrag,
                    )
        ) {
            Surface(
                shape = CircleShape,
                color =
                    MaterialTheme.colorScheme.surfaceContainerLowest.copy(
                        alpha = STREAM_DOCK_SURFACE_ALPHA
                    ),
                border = BorderStroke(borderWidth, borderColor),
                shadowElevation = 4.dp,
                modifier = Modifier.fillMaxSize().graphicsLayer { translationY = -visualLift },
            ) {
                CreateJoystickCanvas(motion, accentColor, MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun TrackJoystickScrollEffect(
    state: StreamJoystickState,
    listState: LazyListState,
    onScrollDelta: (Float) -> Unit,
) {
    val latestOnDelta by rememberUpdatedState(onScrollDelta)
    val density = LocalDensity.current.density
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    LaunchedEffect(state.active) {
        if (!state.active) return@LaunchedEffect
        listState.scroll(MutatePriority.UserInput) {
            var lastNs = 0L
            while (state.active) {
                withFrameNanos { nowNs ->
                    if (lastNs != 0L) {
                        val dt =
                            ((nowNs - lastNs) / STREAM_NANOS_PER_SEC).coerceIn(
                                0f,
                                STREAM_JOYSTICK_MAX_DT,
                            )
                        val delta =
                            state.stepFrame(
                                dt,
                                listState.layoutInfo.viewportSize.height,
                                density,
                            ) { nowBoosted ->
                                feedback.pulseFeedback(
                                    view,
                                    if (nowBoosted) HapticStyle.DOUBLE_CONFIRM
                                    else HapticStyle.MICRO_TICK,
                                )
                            }
                        if (delta != 0f) {
                            val consumed = scrollBy(delta)
                            if (abs(consumed) > 0f) latestOnDelta(consumed)
                        }
                    }
                    lastNs = nowNs
                }
            }
        }
    }
}

private fun Modifier.verticalCreateJoystickGestures(
    scope: CoroutineScope,
    onHaptic: (HapticStyle) -> Unit,
    onTapCreate: () -> Unit,
    onDragChange: (Boolean, Float) -> Unit,
): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            var joystick = false
            var moved = false
            val startPos = down.position
            val holdJob = scope.launch {
                delay(STREAM_JOYSTICK_HOLD_MS)
                joystick = true
                onHaptic(HapticStyle.CRISP_CLICK)
                onDragChange(true, 0f)
            }
            try {
                var tracking = true
                while (tracking) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed) {
                        change?.consume()
                        tracking = false
                    } else {
                        val dy = change.position.y - startPos.y
                        if (!joystick && abs(dy) > STREAM_JOYSTICK_SLOP_PX) {
                            holdJob.cancel()
                            joystick = true
                            moved = true
                            onHaptic(HapticStyle.CRISP_CLICK)
                        }
                        if (joystick) {
                            change.consume()
                            onDragChange(true, dy)
                        }
                    }
                }
            } finally {
                holdJob.cancel()
                if (joystick) {
                    onDragChange(false, 0f)
                } else if (!moved) {
                    onTapCreate()
                }
            }
        }
    }

@Composable
private fun CreateJoystickCanvas(
    motion: RadarMatrixMotion,
    accentColor: Color,
    inkColor: Color,
) {
    Canvas(Modifier.fillMaxSize()) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val frameR = minOf(size.width, size.height) / 2f
        val idleAlpha = (1f - motion.progress * STREAM_GLYPH_FADE_RATE).coerceIn(0f, 1f)
        if (idleAlpha > STREAM_GLYPH_VIS_EPS) {
            drawCreateIdleGlyph(center, frameR, idleAlpha, accentColor, inkColor)
        }
        drawRadarMatrix3d(
            center = center,
            frameR = frameR,
            scatterProgress = motion.progress,
            joystickVector = Offset(0f, motion.smoothVector.y),
            accentColor = accentColor,
        )
    }
}

private fun DrawScope.drawCreateIdleGlyph(
    center: Offset,
    frameR: Float,
    alpha: Float,
    accentColor: Color,
    inkColor: Color,
) {
    drawCircle(
        color = accentColor.copy(alpha = STREAM_RING_BG_ALPHA * alpha),
        radius = frameR * STREAM_RING_RATIO,
        center = center,
    )
    val arm = frameR * STREAM_PLUS_RATIO
    val plusStroke = STREAM_PLUS_STROKE_DP.dp.toPx()
    val plusColor = inkColor.copy(alpha = alpha)
    drawLine(
        color = plusColor,
        start = Offset(center.x - arm, center.y),
        end = Offset(center.x + arm, center.y),
        strokeWidth = plusStroke,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = plusColor,
        start = Offset(center.x, center.y - arm),
        end = Offset(center.x, center.y + arm),
        strokeWidth = plusStroke,
        cap = StrokeCap.Round,
    )
    val chevronOffset = frameR * STREAM_CHEVRON_OFFSET_RATIO
    val halfW = STREAM_CHEVRON_HALF_W_DP.dp.toPx()
    val h = STREAM_CHEVRON_HEIGHT_DP.dp.toPx()
    val chevStroke = STREAM_CHEVRON_STROKE_DP.dp.toPx()
    val chevColor = accentColor.copy(alpha = STREAM_CHEVRON_ALPHA * alpha)
    val upY = center.y - chevronOffset
    drawLine(
        chevColor,
        Offset(center.x - halfW, upY + h),
        Offset(center.x, upY),
        chevStroke,
        StrokeCap.Round,
    )
    drawLine(
        chevColor,
        Offset(center.x, upY),
        Offset(center.x + halfW, upY + h),
        chevStroke,
        StrokeCap.Round,
    )
    val downY = center.y + chevronOffset
    drawLine(
        chevColor,
        Offset(center.x - halfW, downY - h),
        Offset(center.x, downY),
        chevStroke,
        StrokeCap.Round,
    )
    drawLine(
        chevColor,
        Offset(center.x, downY),
        Offset(center.x + halfW, downY - h),
        chevStroke,
        StrokeCap.Round,
    )
}
