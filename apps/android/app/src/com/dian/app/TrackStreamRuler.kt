package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.dian.model.TimelineRulerModel
import com.dian.model.TimelineRulerSlot
import com.dian.model.TimelineScheduleTarget
import kotlin.math.roundToInt

internal val SLIM_RULER_WIDTH = 38.dp
private val SLIM_POINTER_WIDTH = 18.dp
private val SLIM_POINTER_HEIGHT = 3.dp
private val SLIM_STEP_BTN_SIZE = 28.dp
private val SLIM_FOOTER_ICON_SIZE = 30.dp
private val SLIM_FOOTER_GLYPH_SIZE = 22.dp
private val CALENDAR_BADGE_SIZE = 22.dp
private const val SLIM_RULER_SURFACE_ALPHA = 0.92f
private const val SLIM_SLOT_PITCH_DP = 40f
private const val CAL_DOT_ROWS = 12
private const val CAL_MAX_DISPLAY = 99
private const val CAL_STROKE_DP = 1.6f
private const val CAL_CORNER_DP = 3.5f
private const val CAL_TOP_RATIO = 0.16f
private const val CAL_LUG_TOP_RATIO = 0.04f
private const val CAL_LUG_LEFT_RATIO = 0.30f
private const val CAL_LUG_RIGHT_RATIO = 0.70f
private const val CAL_HEADER_RATIO = 0.36f
private const val CAL_BODY_INSET = 0.14f
private const val CAL_DOT_RADIUS_RATIO = 0.42f
private const val CAL_HALF = 0.5f

internal class TrackRulerCallbacks(
    val onSelectIndex: (Int) -> Unit,
    val onJumpNearest: () -> Unit,
    val onJumpNextIncomplete: () -> Unit,
    val onScrubStateChange: (Boolean) -> Unit = {},
)

private class SlimRulerState(
    val slots: List<TimelineRulerSlot>,
    val priorities: List<RulerSlotPriority>,
    val displayPos: Float,
    val activeIndex: Int,
    val pitchPx: Float,
    val palette: RulerPalette,
)

private class SlimRulerActions(
    val onDragStart: () -> Unit,
    val onDragDelta: (Float) -> Unit,
    val onDragStop: () -> Unit,
    val onStep: (Int) -> Unit,
)

@Composable
internal fun TrackStreamRulerRail(
    model: TrackStreamModel,
    activeIndex: Int,
    callbacks: TrackRulerCallbacks,
    modifier: Modifier = Modifier,
) {
    val slots = model.slots
    val palette = rememberRulerPalette()
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val pitchPx = with(LocalDensity.current) { SLIM_SLOT_PITCH_DP.dp.toPx() }
    var dragPos by remember(slots.size) { mutableFloatStateOf(activeIndex.toFloat()) }
    var dragging by remember { mutableIntStateOf(0) }
    LaunchedEffect(activeIndex, slots.size) {
        if (dragging == 0 && slots.isNotEmpty()) {
            dragPos = activeIndex.coerceIn(0, slots.lastIndex).toFloat()
        }
    }
    val bounded = if (slots.isEmpty()) 0 else dragPos.roundToInt().coerceIn(0, slots.lastIndex)
    val stepBy: (Int) -> Unit = { delta ->
        if (slots.isNotEmpty()) {
            val next = (bounded + delta).coerceIn(0, slots.lastIndex)
            dragPos = next.toFloat()
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
            callbacks.onSelectIndex(next)
        }
    }
    val rulerState = SlimRulerState(slots, model.priorities, dragPos, bounded, pitchPx, palette)
    val actions =
        SlimRulerActions(
            onDragStart = {
                dragging += 1
                callbacks.onScrubStateChange(true)
            },
            onDragDelta = { delta ->
                if (slots.size > 1) {
                    val nextPos =
                        (dragPos - delta / pitchPx).coerceIn(0f, slots.lastIndex.toFloat())
                    val prevIdx = dragPos.roundToInt().coerceIn(0, slots.lastIndex)
                    val nextIdx = nextPos.roundToInt().coerceIn(0, slots.lastIndex)
                    dragPos = nextPos
                    if (nextIdx != prevIdx) {
                        feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                        callbacks.onSelectIndex(nextIdx)
                    }
                }
            },
            onDragStop = {
                dragging = (dragging - 1).coerceAtLeast(0)
                callbacks.onScrubStateChange(dragging > 0)
                if (slots.isNotEmpty()) {
                    val snapped = dragPos.roundToInt().coerceIn(0, slots.lastIndex)
                    dragPos = snapped.toFloat()
                    callbacks.onSelectIndex(snapped)
                }
            },
            onStep = stepBy,
        )
    SlimRulerSurface(rulerState, actions, model.incompleteTargets, callbacks, modifier)
}

@Composable
private fun SlimRulerSurface(
    state: SlimRulerState,
    actions: SlimRulerActions,
    incompleteTargets: List<TimelineScheduleTarget>,
    callbacks: TrackRulerCallbacks,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier.width(SLIM_RULER_WIDTH).fillMaxHeight(),
        shape = MaterialTheme.shapes.large,
        color =
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = SLIM_RULER_SURFACE_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 2.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SlimRulerStepButton(
                AppIcons.ChevronUp,
                "上一篇日记",
                state.slots.size > 1 && state.activeIndex > 0,
            ) {
                actions.onStep(-1)
            }
            SlimRulerTape(state, actions, Modifier.weight(1f).fillMaxWidth())
            SlimRulerStepButton(
                AppIcons.ChevronDown,
                "下一篇日记",
                state.slots.size > 1 && state.activeIndex < state.slots.lastIndex,
            ) {
                actions.onStep(1)
            }
            SlimRulerFooterButtons(
                hasSlots = state.slots.isNotEmpty(),
                incompleteCount = incompleteTargets.size,
                palette = state.palette,
                callbacks = callbacks,
            )
        }
    }
}

@Composable
private fun SlimRulerStepButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(SLIM_STEP_BTN_SIZE).semantics { contentDescription = description },
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
    }
}

@Composable
private fun SlimRulerTape(
    state: SlimRulerState,
    actions: SlimRulerActions,
    modifier: Modifier = Modifier,
) {
    val desc =
        state.slots.getOrNull(state.activeIndex)?.let {
            TimelineRulerModel.formatAccessibilityReadout(it, state.slots.size)
        } ?: "空轨道"
    Box(
        modifier
            .semantics {
                contentDescription = "轨道时间标尺"
                stateDescription = desc
                customActions =
                    listOf(
                        CustomAccessibilityAction("上一篇") {
                            actions.onStep(-1)
                            true
                        },
                        CustomAccessibilityAction("下一篇") {
                            actions.onStep(1)
                            true
                        },
                    )
            }
            .draggable(
                orientation = Orientation.Vertical,
                enabled = state.slots.size > 1,
                state = rememberDraggableState(actions.onDragDelta),
                onDragStarted = { actions.onDragStart() },
                onDragStopped = { actions.onDragStop() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawVisibleRulerTicks(
                RulerTickDrawSpec(
                    slots = state.slots,
                    priorities = state.priorities,
                    displayPos = state.displayPos,
                    activeIndex = state.activeIndex,
                    horizontal = false,
                    pitchPx = state.pitchPx,
                    palette = state.palette,
                )
            )
        }
        Surface(
            modifier = Modifier.width(SLIM_POINTER_WIDTH).height(SLIM_POINTER_HEIGHT),
            shape = CircleShape,
            color = state.palette.activePointer,
        ) {}
    }
}

@Composable
private fun SlimRulerFooterButtons(
    hasSlots: Boolean,
    incompleteCount: Int,
    palette: RulerPalette,
    callbacks: TrackRulerCallbacks,
) {
    if (hasSlots) {
        IconButton(
            onClick = callbacks.onJumpNearest,
            modifier =
                Modifier.size(SLIM_FOOTER_ICON_SIZE).semantics {
                    contentDescription = "跳到最近日记"
                },
        ) {
            Icon(
                imageVector = CanvasIcons.CenterFocus,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(SLIM_FOOTER_GLYPH_SIZE),
            )
        }
    }
    if (incompleteCount > 0) {
        DotMatrixCalendarBadgeButton(
            count = incompleteCount,
            tint = palette.todoIncomplete,
            onClick = callbacks.onJumpNextIncomplete,
        )
    }
}

@Composable
private fun DotMatrixCalendarBadgeButton(count: Int, tint: Color, onClick: () -> Unit) {
    val label = if (count > CAL_MAX_DISPLAY) "99" else count.toString()
    val word = remember(label) { rasterizeDotMatrixText(label, rows = CAL_DOT_ROWS) }
    Box(
        modifier =
            Modifier.size(SLIM_FOOTER_ICON_SIZE)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { contentDescription = "跳到下一个未完成项，共 $count 项" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(CALENDAR_BADGE_SIZE)) { drawCalendarIconWithDotCount(word, tint) }
    }
}

private fun DrawScope.drawCalendarIconWithDotCount(word: RasterizedLedWord, tint: Color) {
    val stroke = CAL_STROKE_DP.dp.toPx()
    val corner = CAL_CORNER_DP.dp.toPx()
    val left = stroke / 2f
    val top = size.height * CAL_TOP_RATIO
    val width = size.width - stroke
    val height = size.height - top - stroke / 2f
    val headerY = size.height * CAL_HEADER_RATIO
    drawRoundRect(
        color = tint,
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = CornerRadius(corner, corner),
        style = Stroke(width = stroke),
    )
    drawLine(
        color = tint,
        start = Offset(left, headerY),
        end = Offset(left + width, headerY),
        strokeWidth = stroke,
    )
    val lugTop = size.height * CAL_LUG_TOP_RATIO
    val lugLeftX = size.width * CAL_LUG_LEFT_RATIO
    val lugRightX = size.width * CAL_LUG_RIGHT_RATIO
    drawLine(
        tint,
        Offset(lugLeftX, lugTop),
        Offset(lugLeftX, top + stroke),
        stroke,
        StrokeCap.Round,
    )
    drawLine(
        tint,
        Offset(lugRightX, lugTop),
        Offset(lugRightX, top + stroke),
        stroke,
        StrokeCap.Round,
    )
    val bodyLeft = left + width * CAL_BODY_INSET
    val bodyTop = headerY + stroke * CAL_HALF
    val bodyW = (width * (1f - CAL_BODY_INSET * 2f)).coerceAtLeast(1f)
    val bodyH = (size.height - stroke - bodyTop - stroke * CAL_HALF).coerceAtLeast(1f)
    val step = minOf(bodyW / word.cols.coerceAtLeast(1), bodyH / CAL_DOT_ROWS)
    val originX = bodyLeft + (bodyW - step * word.cols) / 2f
    val originY = bodyTop + (bodyH - step * CAL_DOT_ROWS) / 2f
    val radius = (step * CAL_DOT_RADIUS_RATIO).coerceAtLeast(0.75f)
    word.dots.forEach { dot ->
        drawCircle(
            color = tint,
            radius = radius,
            center =
                Offset(
                    originX + (dot.col + CAL_HALF) * step,
                    originY + (dot.row + CAL_HALF) * step,
                ),
        )
    }
}
