package com.dian.app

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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.dian.model.LayoutPoint
import com.dian.model.ShapeGeometry
import com.dian.model.TimelineCanvasProjection
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val RADAR_SIZE = 62.dp
internal val RADAR_DOCK_PAD = 18.dp
private const val RADAR_SURFACE_ALPHA = 0.94f
private const val RADAR_CIRCLE_ALPHA = 0.92f
private const val ORIGIN_INVERT_THRESHOLD = 0.5f
private const val ZOOM_CIRCLE_BASE_RATIO = 0.42f
private const val ZOOM_CIRCLE_MIN_RATIO = 0.18f
private const val ZOOM_CIRCLE_MAX_RATIO = 0.54f
private const val DIST_HALF_SCALE = 480f
private const val DIST_SHRINK_FACTOR = 0.56f
private const val CROSSHAIR_MAX_OFFSET_RATIO = 0.36f
private const val JOYSTICK_MAX_DEFLECT_PX = 64f
private const val JOYSTICK_MAX_SPEED_PX_PER_SEC = 1650f
private const val JOYSTICK_LINEAR_GAIN = 0.30f
private const val JOYSTICK_QUAD_GAIN = 0.70f
private const val JOYSTICK_MAX_DT_SEC = 0.05f
private const val RADAR_TOUCH_SLOP_PX = 14f
private const val POKE_MAX_DEFLECT = 0.08f
private const val RING_VISIBLE_EPS = 0.02f
private const val DOUBLE_TAP_WINDOW_MS = 230L
private const val LONG_PRESS_MS = 260L
private const val ZOOM_TOGGLE_HIGH = 1.55f
private const val ZOOM_TOGGLE_BASE = 1.0f
private const val ZOOM_HIGH_THRESHOLD = 1.25f
private const val NANOS_PER_SEC = 1_000_000_000f
private const val PERCENT_PER_UNIT = 100
private const val SOLID_COLLAPSE_RATE = 1.45f
private const val CROSSHAIR_FADE_RATE = 2.1f
private const val POINTER_RING_RATIO = 0.78f
private const val POINTER_RING_ALPHA = 0.24f
private const val POINTER_NEEDLE_RATIO = 0.72f
private const val POINTER_PIVOT_RATIO = 0.16f
private const val POINTER_STROKE_DP = 2.6f
private const val POINTER_TIP_RADIUS_DP = 3.2f
private val RADAR_BORDER_IDLE = 1.2.dp
private val RADAR_BORDER_ACTIVE = 2.dp
private val RADAR_BORDER_BOOSTED = 2.5.dp

@Stable
private class RadarJoystickState {
    var menuOpen by mutableStateOf(false)
    var active by mutableStateOf(false)
    var rawDelta by mutableStateOf(Offset.Zero)
    var vector by mutableStateOf(Offset.Zero)
    var liftPx by mutableFloatStateOf(0f)
    var boosted by mutableStateOf(false)
    val liftTracker = DownwardLiftTracker()

    fun updateDrag(isActive: Boolean, delta: Offset) {
        if (isActive) menuOpen = false
        if (!isActive) {
            active = false
            rawDelta = Offset.Zero
            vector = Offset.Zero
            boosted = false
            liftTracker.reset()
            liftPx = 0f
        } else {
            active = true
            rawDelta = delta
            liftTracker.recordFinger(delta.y)
        }
    }

    fun stepFrame(
        dt: Float,
        boardSize: androidx.compose.ui.unit.IntSize,
        density: Float,
        onBoostToggle: (Boolean) -> Unit,
    ): Offset {
        liftTracker.step(rawDelta.y, dt, boardSize.height.toFloat(), density)
        liftPx = liftTracker.liftPx
        val effective = if (rawDelta.y > 0f) Offset(rawDelta.x, rawDelta.y + liftPx) else rawDelta
        val input =
            computeOmniJoystickInput(
                effective,
                boardSize,
                JOYSTICK_MAX_DEFLECT_PX,
            )
        vector = input.vector
        val nowBoosted = input.boost > 1f
        if (nowBoosted != boosted) {
            boosted = nowBoosted
            onBoostToggle(nowBoosted)
        }
        val mag = hypot(input.vector.x, input.vector.y).coerceIn(0f, 1f)
        if (mag <= 0f) return Offset.Zero
        val curved = JOYSTICK_LINEAR_GAIN * mag + JOYSTICK_QUAD_GAIN * mag * mag
        val speed = JOYSTICK_MAX_SPEED_PX_PER_SEC * curved * input.boost * dt
        return Offset(-(input.vector.x / mag) * speed, -(input.vector.y / mag) * speed)
    }

    fun toVisual(dial: RadialDialState, originAlpha: Float, accent: Color): RadarVisualState =
        RadarVisualState(
            active,
            vector,
            boosted,
            liftPx,
            dial.pointerMode,
            dial.pointerAngleRad,
            originAlpha,
            accent,
        )

    fun buildCallbacks(
        dialState: RadialDialState,
        items: List<RadialMenuItem>,
        density: Float,
        onHaptic: (HapticStyle) -> Unit,
        onDoubleTapZoom: () -> Unit,
        onPoke: () -> Unit,
    ): RadarGestureCallbacks {
        val tick = { onHaptic(HapticStyle.MICRO_TICK) }
        return RadarGestureCallbacks(
            isMenuOpen = { menuOpen },
            onToggleMenu = { menuOpen = !menuOpen },
            menuActions =
                if (menuOpen) dialState.accessibilityActions(items.size, tick) else emptyList(),
            onDoubleTapZoom = onDoubleTapZoom,
            onJoystickDrag = ::updateDrag,
            onBeginPointer = { dialState.beginPointer(items, tick) },
            onUpdatePointer = { dialState.updatePointer(it, items.size, density, tick) },
            onFinishPointer = { released ->
                if (!released || !menuOpen) dialState.pointerTargetIndex = null
                dialState.commitPointer(items, tick) { chosen ->
                    onHaptic(HapticStyle.LIGHT_TICK)
                    menuOpen = false
                    chosen.onClick()
                }
            },
            onPoke = onPoke,
        )
    }
}

private data class RadarVisualState(
    val joystickActive: Boolean,
    val joystickVector: Offset,
    val boosted: Boolean,
    val liftPx: Float,
    val pointerMode: Boolean,
    val pointerAngleRad: Float,
    val originCircleAlpha: Float,
    val accentColor: Color,
)

private data class RadarCanvasState(
    val viewport: BoardViewport,
    val origin: LayoutPoint,
    val smoothVector: Offset,
    val matrixProgress: Float,
    val pointerMode: Boolean,
    val pointerAngleRad: Float,
    val originCircleAlpha: Float,
    val themeColor: Color,
    val crosshairColor: Color,
)

private class RadarGestureCallbacks(
    val isMenuOpen: () -> Boolean,
    val onToggleMenu: () -> Unit,
    val menuActions: List<CustomAccessibilityAction>,
    val onDoubleTapZoom: () -> Unit,
    val onJoystickDrag: (Boolean, Offset) -> Unit,
    val onBeginPointer: () -> Unit,
    val onUpdatePointer: (Offset) -> Unit,
    val onFinishPointer: (Boolean) -> Unit,
    val onPoke: () -> Unit,
)

@Composable
private fun RadarJoystickEffect(state: RadarJoystickState, viewport: BoardViewport) {
    val latestViewport by rememberUpdatedState(viewport)
    val density = LocalDensity.current.density
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    LaunchedEffect(state.active) {
        if (!state.active) return@LaunchedEffect
        var lastNs = 0L
        while (state.active) {
            withFrameNanos { nowNs ->
                if (lastNs != 0L) {
                    val dt = ((nowNs - lastNs) / NANOS_PER_SEC).coerceIn(0f, JOYSTICK_MAX_DT_SEC)
                    val vp = latestViewport
                    val pan =
                        state.stepFrame(dt, vp.size, density) { nowBoosted ->
                            feedback.pulseFeedback(
                                view,
                                if (nowBoosted) HapticStyle.DOUBLE_CONFIRM
                                else HapticStyle.MICRO_TICK,
                            )
                        }
                    if (pan != Offset.Zero) {
                        vp.transform(Offset(vp.size.width / 2f, vp.size.height / 2f), pan, 1f)
                    }
                }
                lastNs = nowNs
            }
        }
    }
}

@Composable
internal fun ViewportRadarDock(
    viewport: BoardViewport,
    screen: WorkspaceScreen,
    axisProjection: TimelineCanvasProjection?,
    chromeBounds: CanvasChromeBounds,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
    modifier: Modifier = Modifier,
    onOpenTimelineDetail: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val motion = LocalCanvasMotion.current
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val density = LocalDensity.current.density
    val joystick = remember { RadarJoystickState() }
    val dialState = rememberRadialDialState()
    val origin =
        remember(screen.scene?.canvas, screen.scene?.nodes, axisProjection) {
            radarOriginPoint(screen, axisProjection)
        }
    val radarAccent = rememberAnimatedRadarAccent(screen)
    RadarJoystickEffect(joystick, viewport)
    val guide =
        rememberRadarGuideState(screen, viewport, suppressed = joystick.menuOpen || joystick.active)
    val multitrackItems =
        rememberMultitrackRadarItems(screen, axisProjection, viewport, chromeBounds, controller)
    val radialItems =
        buildRadarMenuItems(
            screen,
            multitrackItems,
            onOpenTimelineDetail,
            {
                viewport.animateFocusTo(origin, scope)
                guide.onOriginFocused()
            },
        ) {
            triggerCanvasToday(screen, controller, motion, dialog)
        }
    val visual = joystick.toVisual(dialState, guide.originCircleAlpha, radarAccent)
    val callbacks =
        joystick.buildCallbacks(
            dialState,
            radialItems,
            density,
            { feedback.pulseFeedback(view, it) },
            { toggleRadarZoom(viewport, scope) },
            guide.onPoke,
        )
    RadialArcMenuOverlay(
        expanded = joystick.menuOpen,
        items = radialItems,
        onDismiss = { joystick.menuOpen = false },
        modifier = Modifier.fillMaxSize(),
        hubBottomCenter = AppSpace.medium + RADAR_DOCK_PAD + RADAR_SIZE / 2,
        dialState = dialState,
    ) {
        RadarDockBottomStrip(viewport, origin, visual, guide, callbacks, modifier)
    }
}

private fun buildRadarMenuItems(
    screen: WorkspaceScreen,
    multitrackItems: List<RadialMenuItem>,
    onOpenTimelineDetail: (() -> Unit)?,
    onOrigin: () -> Unit,
    onToday: () -> Unit,
): List<RadialMenuItem> = buildList {
    if (!screen.dirty && screen.scene?.canvas != null) {
        add(RadialMenuItem("记今天", AppIcons.Edit, !screen.busy, onClick = onToday))
    }
    onOpenTimelineDetail?.let { open ->
        add(
            RadialMenuItem(
                label = "详情页",
                icon = AppIcons.Timeline,
                enabled = !screen.busy,
                contentDescription = "进入时间线详情页",
                customGlyph = CustomGlyph.TIMELINE_DETAIL,
                onClick = open,
            )
        )
    }
    add(RadialMenuItem("回到原点", CanvasIcons.CenterFocus, !screen.busy, onClick = onOrigin))
    addAll(multitrackItems)
}

@Composable
private fun RadarDockBottomStrip(
    viewport: BoardViewport,
    origin: LayoutPoint,
    visual: RadarVisualState,
    guide: RadarGuideState,
    callbacks: RadarGestureCallbacks,
    modifier: Modifier = Modifier,
) {
    Box(
        Modifier.fillMaxWidth().padding(bottom = RADAR_DOCK_PAD),
        contentAlignment = Alignment.Center,
    ) {
        Box(modifier, contentAlignment = Alignment.Center) {
            ViewportRadarCircle(viewport, origin, visual, callbacks)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(RADAR_SIZE / 2))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                RadarGuideOverlay(state = guide, themeColor = visual.accentColor)
            }
        }
    }
}

@Composable
private fun ViewportRadarCircle(
    viewport: BoardViewport,
    origin: LayoutPoint,
    visual: RadarVisualState,
    callbacks: RadarGestureCallbacks,
) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val tapState = remember { RadarTapState() }
    val latestCallbacks = rememberUpdatedState(callbacks)
    val matrixMotion = rememberRadarMatrixMotion(visual.joystickActive, visual.joystickVector)
    val visualLift by
        animateFloatAsState(
            if (visual.joystickActive) visual.liftPx else 0f,
            spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
            label = "radarDockLift",
        )
    val colors = MaterialTheme.colorScheme
    val engaged = visual.joystickActive || visual.pointerMode
    val border =
        BorderStroke(
            if (visual.boosted) RADAR_BORDER_BOOSTED
            else if (engaged) RADAR_BORDER_ACTIVE else RADAR_BORDER_IDLE,
            if (visual.boosted) colors.tertiary
            else if (engaged) visual.accentColor else colors.outlineVariant,
        )
    val canvasState =
        RadarCanvasState(
            viewport,
            origin,
            matrixMotion.smoothVector,
            matrixMotion.progress,
            visual.pointerMode,
            visual.pointerAngleRad,
            visual.originCircleAlpha,
            visual.accentColor,
            colors.onSurface,
        )
    Box(
        Modifier.size(RADAR_SIZE)
            .blockBoardTouch()
            .semantics {
                contentDescription = "视角雷达与快捷入口"
                stateDescription = viewport.zoom.formattedZoom()
                progressBarRangeInfo = ProgressBarRangeInfo(viewport.zoom, BOARD_ZOOM_RANGE)
                setProgress { requested -> viewport.adjustZoom(requested / viewport.zoom) }
                customActions = callbacks.menuActions
                onClick {
                    latestCallbacks.value.onToggleMenu()
                    true
                }
            }
            .radarGestures(scope, { feedback.pulseFeedback(view, it) }, tapState, latestCallbacks)
    ) {
        Surface(
            shape = CircleShape,
            color = colors.surfaceContainerLowest.copy(alpha = RADAR_SURFACE_ALPHA),
            border = border,
            modifier = Modifier.fillMaxSize().graphicsLayer { translationY = -visualLift },
        ) {
            RadarCanvas(canvasState)
        }
    }
}

private class RadarTapState {
    var lastTapMs by mutableLongStateOf(0L)
    var pendingSingleTap: Job? = null

    fun onTap(
        scope: CoroutineScope,
        callbacks: State<RadarGestureCallbacks>,
        onDoubleTapHaptic: () -> Unit = {},
    ) {
        if (callbacks.value.isMenuOpen()) {
            pendingSingleTap?.cancel()
            lastTapMs = 0L
            callbacks.value.onToggleMenu()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastTapMs <= DOUBLE_TAP_WINDOW_MS) {
            pendingSingleTap?.cancel()
            lastTapMs = 0L
            onDoubleTapHaptic()
            callbacks.value.onDoubleTapZoom()
        } else {
            lastTapMs = now
            pendingSingleTap?.cancel()
            pendingSingleTap = scope.launch {
                delay(DOUBLE_TAP_WINDOW_MS)
                callbacks.value.onToggleMenu()
            }
        }
    }
}

private fun Float.formattedZoom(): String = "${(this * PERCENT_PER_UNIT).roundToInt()}%"

private class RadarPressTracker(
    private val scope: CoroutineScope,
    private val onHaptic: (HapticStyle) -> Unit,
    private val tapState: RadarTapState,
    private val callbacks: State<RadarGestureCallbacks>,
) {
    var longPressed = false
    var pointerDrag = false
    var moved = false
    var maxDeflect = 0f

    fun triggerLongPress() {
        longPressed = true
        tapState.pendingSingleTap?.cancel()
        onHaptic(HapticStyle.CRISP_CLICK)
        if (callbacks.value.isMenuOpen()) {
            pointerDrag = true
            callbacks.value.onBeginPointer()
        } else {
            callbacks.value.onJoystickDrag(true, Offset.Zero)
        }
    }

    fun handleMove(delta: Offset, cancelLongPress: () -> Unit): Boolean {
        return when {
            pointerDrag -> {
                callbacks.value.onUpdatePointer(delta)
                true
            }
            longPressed -> {
                val norm = (hypot(delta.x, delta.y) / JOYSTICK_MAX_DEFLECT_PX).coerceIn(0f, 1f)
                maxDeflect = maxOf(maxDeflect, norm)
                callbacks.value.onJoystickDrag(true, delta)
                true
            }
            hypot(delta.x, delta.y) > RADAR_TOUCH_SLOP_PX -> {
                moved = true
                cancelLongPress()
                false
            }
            else -> false
        }
    }

    fun finish(released: Boolean) {
        when {
            pointerDrag -> callbacks.value.onFinishPointer(released)
            longPressed -> {
                callbacks.value.onJoystickDrag(false, Offset.Zero)
                if (maxDeflect < POKE_MAX_DEFLECT) {
                    onHaptic(HapticStyle.DOUBLE_CONFIRM)
                    callbacks.value.onPoke()
                }
            }
            !moved -> tapState.onTap(scope, callbacks) { onHaptic(HapticStyle.LIGHT_TICK) }
        }
    }
}

private fun Modifier.radarGestures(
    scope: CoroutineScope,
    onHaptic: (HapticStyle) -> Unit,
    tapState: RadarTapState,
    callbacks: State<RadarGestureCallbacks>,
): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            val startPos = down.position
            val tracker = RadarPressTracker(scope, onHaptic, tapState, callbacks)
            val longPressJob = scope.launch {
                delay(LONG_PRESS_MS)
                tracker.triggerLongPress()
            }
            var released = false
            try {
                var tracking = true
                while (tracking) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed) {
                        released = change != null && !change.isConsumed
                        change?.consume()
                        tracking = false
                    } else if (
                        tracker.handleMove(change.position - startPos, longPressJob::cancel)
                    ) {
                        change.consume()
                    }
                }
            } finally {
                longPressJob.cancel()
                tracker.finish(released)
            }
        }
    }

@Composable
private fun RadarCanvas(state: RadarCanvasState) {
    Canvas(Modifier.fillMaxSize()) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val frameR = minOf(size.width, size.height) / 2f
        if (state.pointerMode) {
            drawDialPointer(center, frameR, state.pointerAngleRad, state.themeColor)
            return@Canvas
        }
        val viewport = state.viewport
        val screenCenter = Offset(viewport.size.width / 2f, viewport.size.height / 2f)
        val viewWorld =
            if (viewport.isInitialized) viewport.unproject(screenCenter) else state.origin
        val wx = (viewWorld.x - state.origin.x).toFloat()
        val wy = (viewWorld.y - state.origin.y).toFloat()
        val dist = hypot(wx, wy)
        val normDist = dist / (dist + DIST_HALF_SCALE)
        val rawCircleRatio =
            ZOOM_CIRCLE_BASE_RATIO * viewport.zoom * (1f - normDist * DIST_SHRINK_FACTOR)
        val circleR = frameR * rawCircleRatio.coerceIn(ZOOM_CIRCLE_MIN_RATIO, ZOOM_CIRCLE_MAX_RATIO)
        val solidBlend = (1f - state.matrixProgress * SOLID_COLLAPSE_RATE).coerceIn(0f, 1f)
        val effectiveOriginAlpha = state.originCircleAlpha * solidBlend
        if (effectiveOriginAlpha > RING_VISIBLE_EPS) {
            drawCircle(
                color = state.themeColor.copy(alpha = RADAR_CIRCLE_ALPHA * effectiveOriginAlpha),
                radius = circleR * effectiveOriginAlpha,
                center = center,
            )
        }
        val crosshairAlpha = (1f - state.matrixProgress * CROSSHAIR_FADE_RATE).coerceIn(0f, 1f)
        if (crosshairAlpha > RING_VISIBLE_EPS) {
            val maxOffset = frameR * CROSSHAIR_MAX_OFFSET_RATIO * 2f
            val crossPos =
                if (dist > 1f) {
                    Offset(
                        center.x + (wx / dist) * normDist * maxOffset,
                        center.y + (wy / dist) * normDist * maxOffset,
                    )
                } else {
                    center
                }
            val insideOrigin =
                effectiveOriginAlpha > ORIGIN_INVERT_THRESHOLD &&
                    hypot(crossPos.x - center.x, crossPos.y - center.y) < circleR
            drawRadarCrosshair(
                crossPos = crossPos,
                insideOrigin = insideOrigin,
                alpha = crosshairAlpha,
                themeColor = state.themeColor,
                crosshairColor = state.crosshairColor,
            )
        }
        drawRadarMatrix3d(
            center = center,
            frameR = frameR,
            scatterProgress = state.matrixProgress,
            joystickVector = state.smoothVector,
            accentColor = state.themeColor,
        )
    }
}

private fun DrawScope.drawDialPointer(
    center: Offset,
    frameR: Float,
    angleRad: Float,
    accent: Color,
) {
    drawCircle(
        color = accent.copy(alpha = POINTER_RING_ALPHA),
        radius = frameR * POINTER_RING_RATIO,
        center = center,
    )
    val tip =
        Offset(
            center.x + cos(angleRad) * frameR * POINTER_NEEDLE_RATIO,
            center.y + sin(angleRad) * frameR * POINTER_NEEDLE_RATIO,
        )
    drawLine(
        color = accent,
        start = center,
        end = tip,
        strokeWidth = POINTER_STROKE_DP.dp.toPx(),
        cap = StrokeCap.Round,
    )
    drawCircle(color = accent, radius = POINTER_TIP_RADIUS_DP.dp.toPx(), center = tip)
    drawCircle(color = accent, radius = frameR * POINTER_PIVOT_RATIO, center = center)
}

private fun radarOriginPoint(
    screen: WorkspaceScreen,
    axisProjection: TimelineCanvasProjection?,
): LayoutPoint {
    val timelineToday = axisProjection?.tracks?.values?.firstOrNull()?.todayCenter
    val scene = screen.scene
    val validNodes = scene?.nodes?.filter { it.id !in scene.unsupportedCoordinates }.orEmpty()
    val centroid =
        if (validNodes.isNotEmpty()) {
            val centers = validNodes.map { ShapeGeometry(it.point, it.dimensions).center }
            LayoutPoint(centers.map { it.x }.average(), centers.map { it.y }.average())
        } else {
            LayoutPoint(0.0, 0.0)
        }
    return timelineToday ?: centroid
}

private fun toggleRadarZoom(viewport: BoardViewport, scope: CoroutineScope) {
    val target = if (viewport.zoom > ZOOM_HIGH_THRESHOLD) ZOOM_TOGGLE_BASE else ZOOM_TOGGLE_HIGH
    val center = Offset(viewport.size.width / 2f, viewport.size.height / 2f)
    val startZoom = viewport.zoom
    scope.launch {
        val anim = Animatable(startZoom)
        anim.animateTo(
            target,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
        ) {
            val factor = value / viewport.zoom
            if (factor.isFinite() && factor > 0f) {
                viewport.transform(center, Offset.Zero, factor)
            }
        }
    }
}
