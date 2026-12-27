package com.dian.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.Narrative
import com.dian.model.RulerDragTracker
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.TimelineDirection
import com.dian.model.TimelineRulerModel
import com.dian.model.TimelineRulerSlot
import com.dian.model.TimelineScheduleTarget
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.currentDay

private const val RULER_SURFACE_ALPHA = 0.94f
private val VERTICAL_RULER_WIDTH = 94.dp
private val VERTICAL_TOP_RESERVE = 132.dp
private val VERTICAL_BOTTOM_RESERVE = 86.dp
private val VERTICAL_READOUT_HEIGHT = 58.dp
private val HORIZONTAL_BOTTOM_RESERVE = 70.dp
private val HORIZONTAL_HEADER_HEIGHT = 48.dp
private val HORIZONTAL_MAX_WIDTH = 480.dp
private val VERTICAL_TAPE_HEIGHT = 180.dp
private val HORIZONTAL_TAPE_HEIGHT = 44.dp
private val POINTER_THICKNESS = 3.dp
private val POINTER_CROSS_EXTENT = 46.dp
private val STEP_BUTTON_SIZE = 28.dp

private class RulerUiBindings(
    val slots: List<TimelineRulerSlot>,
    val priorities: List<RulerSlotPriority>,
    val incompleteTargets: List<TimelineScheduleTarget>,
    val nearestIndex: Int?,
    val tracker: RulerDragTracker,
    val horizontal: Boolean,
    val displayPos: Float,
    val busy: Boolean,
    val activeSlot: TimelineRulerSlot?,
    val activePriority: RulerSlotPriority,
    val activeOccurrenceId: String?,
    val onTouchDown: () -> Unit,
    val onStep: (Int) -> Unit,
    val onJumpIndex: (Int, String?) -> Unit,
    val onDragDelta: (Float) -> Unit,
    val onDragEnd: (Float) -> Unit,
)

internal class RulerCollapseHost(
    val collapsed: Boolean = false,
    val boardWidthPx: Int = 0,
    val onCollapse: () -> Unit = {},
    val onExpand: () -> Unit = {},
    val onMeasureBounds: (Boolean, LayoutCoordinates) -> Unit = { _, _ -> },
)

@Composable
internal fun BoxScope.TimelineRulerOverlay(
    screen: WorkspaceScreen,
    direction: TimelineDirection?,
    viewport: BoardViewport,
    controller: WorkspaceController,
    quickDetailsOpen: Boolean,
    collapseHost: RulerCollapseHost = RulerCollapseHost(),
) {
    val scene = screen.scene
    val canvas = scene?.canvases?.find { it.id == scene.canvas }
    val horizontal = direction == TimelineDirection.HORIZONTAL
    val visible =
        scene != null &&
            canvas?.narrative == Narrative.TIMELINE &&
            (!horizontal || !quickDetailsOpen)
    if (!visible) return
    val activeScene = checkNotNull(scene)
    val feedback = LocalRulerFeedback.current
    DisposableEffect(feedback, collapseHost.collapsed) {
        feedback.setRulerVisible(!collapseHost.collapsed)
        onDispose { feedback.setRulerVisible(false) }
    }
    val slots =
        remember(activeScene.token, activeScene.nodes, activeScene.hiddenNodes) {
            TimelineRulerModel.buildSlots(activeScene)
        }
    val priorities =
        remember(activeScene.token, slots, activeScene.nodes, activeScene.hiddenNodes) {
            aggregateSlotPriorities(activeScene, slots)
        }
    val targets =
        remember(activeScene.token, slots, activeScene.nodes, activeScene.hiddenNodes) {
            TimelineRulerModel.incompleteTargets(activeScene, slots)
        }
    val today = remember { controller.currentDay() }
    val nearestIdx = remember(slots, today) { TimelineRulerModel.nearestSlotIndex(slots, today) }
    val bindings =
        rememberRulerBindings(
            activeScene,
            slots,
            priorities,
            targets,
            nearestIdx,
            screen.timelineFocus?.activeOccurrenceId,
            horizontal,
            viewport,
            screen.busy,
            controller,
        )
    RulerDirectionalOverlay(horizontal, activeScene.canvas, bindings, collapseHost)
}

@Composable
private fun BoxScope.RulerDirectionalOverlay(
    horizontal: Boolean,
    canvasId: String?,
    bindings: RulerUiBindings,
    collapseHost: RulerCollapseHost,
) {
    var dragOffsetPx by
        remember(canvasId, horizontal, collapseHost.collapsed) { mutableFloatStateOf(0f) }
    if (horizontal) {
        AnimatedVisibility(
            visible = !collapseHost.collapsed,
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .padding(AppSpace.small, 0.dp, AppSpace.small, HORIZONTAL_BOTTOM_RESERVE),
            enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut(),
        ) {
            HorizontalRulerCard(
                bindings,
                Modifier.graphicsLayer { translationX = dragOffsetPx }
                    .onGloballyPositioned { collapseHost.onMeasureBounds(true, it) },
            ) {
                CollapseDragHandle("收起时间标尺", { dragOffsetPx = it }, collapseHost.onCollapse)
            }
        }
        if (collapseHost.collapsed) {
            CollapsedEdgePullTab(
                "展开时间标尺",
                collapseHost.onExpand,
                Modifier.align(Alignment.BottomEnd).padding(bottom = HORIZONTAL_BOTTOM_RESERVE),
            )
        }
    } else {
        val slideDistance: (Int) -> Int = { full ->
            collapseHost.boardWidthPx.takeIf { it > 0 } ?: full
        }
        AnimatedVisibility(
            visible = !collapseHost.collapsed,
            modifier =
                Modifier.align(Alignment.CenterStart)
                    .padding(4.dp, VERTICAL_TOP_RESERVE, 0.dp, VERTICAL_BOTTOM_RESERVE),
            enter = slideInHorizontally(initialOffsetX = slideDistance) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = slideDistance) + fadeOut(),
        ) {
            VerticalRulerRail(
                bindings,
                Modifier.graphicsLayer { translationX = dragOffsetPx }
                    .onGloballyPositioned { collapseHost.onMeasureBounds(false, it) },
            ) {
                CollapseDragHandle("收起时间标尺", { dragOffsetPx = it }, collapseHost.onCollapse)
            }
        }
        if (collapseHost.collapsed) {
            CollapsedEdgePullTab(
                "展开时间标尺",
                collapseHost.onExpand,
                Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@Composable
private fun rememberRulerBindings(
    scene: Scene,
    slots: List<TimelineRulerSlot>,
    priorities: List<RulerSlotPriority>,
    targets: List<TimelineScheduleTarget>,
    nearestIdx: Int?,
    activeOccurrenceId: String?,
    horizontal: Boolean,
    viewport: BoardViewport,
    busy: Boolean,
    controller: WorkspaceController,
): RulerUiBindings {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val feedback = LocalRulerFeedback.current
    val canvasId = scene.canvas
    val pitchPx = with(LocalDensity.current) { TimelineRulerModel.SLOT_PITCH_DP.dp.toPx() }
    val focusIndex =
        TimelineRulerModel.slotIndexFor(scene, slots, activeOccurrenceId) ?: (nearestIdx ?: 0)
    val tracker = remember(canvasId) { RulerDragTracker(slots.size, focusIndex) }
    val syncState =
        remember(canvasId) {
            RulerSyncState(canvasId).apply { displayPos = tracker.displayPosition.toFloat() }
        }
    val snapAnim = remember(canvasId) { Animatable(syncState.displayPos) }
    DisposableEffect(canvasId) { onDispose { syncState.snapJob?.cancel() } }
    LaunchedEffect(slots) { syncState.onSlotsChanged(tracker, slots.size, focusIndex) }
    LaunchedEffect(focusIndex) { syncState.onFocusIndexChanged(tracker, slots.size, focusIndex) }
    val host =
        RulerInteractionHost(
            slots,
            priorities,
            RulerMotionRunner(tracker, snapAnim, scope),
            viewport,
            controller,
            feedback,
            view,
            pitchPx,
            syncState,
        )
    return RulerUiBindings(
        slots = slots,
        priorities = priorities,
        incompleteTargets = targets,
        nearestIndex = nearestIdx,
        tracker = tracker,
        horizontal = horizontal,
        displayPos = syncState.displayPos,
        busy = busy,
        activeSlot = slots.getOrNull(tracker.activeIndex),
        activePriority = priorities.getOrElse(tracker.activeIndex) { RulerSlotPriority.NORMAL },
        activeOccurrenceId = activeOccurrenceId,
        onTouchDown = host::cancelMotion,
        onStep = { delta -> host.jumpToIndex(tracker.activeIndex + delta, null) },
        onJumpIndex = host::jumpToIndex,
        onDragDelta = host::dragDelta,
        onDragEnd = host::dragEnd,
    )
}

@Composable
private fun VerticalRulerRail(
    bindings: RulerUiBindings,
    modifier: Modifier = Modifier,
    content: (@Composable () -> Unit)? = null,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Surface(
            modifier = Modifier.width(VERTICAL_RULER_WIDTH).blockBoardTouch(),
            shape = MaterialTheme.shapes.large,
            color =
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = RULER_SURFACE_ALPHA),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 4.dp,
        ) {
            Column(
                Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier.fillMaxWidth().height(VERTICAL_READOUT_HEIGHT),
                    contentAlignment = Alignment.Center,
                ) {
                    RulerReadoutSection(bindings, compact = true)
                }
                VerticalStepButtons(bindings)
                RulerTapeStrip(bindings, Modifier.fillMaxWidth().height(VERTICAL_TAPE_HEIGHT))
                RulerActionControls(bindings, verticalLayout = true)
            }
        }
        TrailingHandlePill(RULER_SURFACE_ALPHA, content)
    }
}

@Composable
private fun VerticalStepButtons(bindings: RulerUiBindings) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { bindings.onStep(-1) },
            enabled = !bindings.busy && bindings.slots.size > 1,
            modifier = Modifier.size(STEP_BUTTON_SIZE).semantics { contentDescription = "上一格" },
        ) {
            Icon(AppIcons.ChevronUp, null, Modifier.size(16.dp))
        }
        IconButton(
            onClick = { bindings.onStep(1) },
            enabled = !bindings.busy && bindings.slots.size > 1,
            modifier = Modifier.size(STEP_BUTTON_SIZE).semantics { contentDescription = "下一格" },
        ) {
            Icon(AppIcons.ChevronDown, null, Modifier.size(16.dp))
        }
    }
}

@Composable
private fun HorizontalRulerCard(
    bindings: RulerUiBindings,
    modifier: Modifier = Modifier,
    content: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = modifier.widthIn(max = HORIZONTAL_MAX_WIDTH).fillMaxWidth().blockBoardTouch(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = RULER_SURFACE_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.fillMaxWidth()
                .padding(start = AppSpace.small, top = 6.dp, end = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth().height(HORIZONTAL_HEADER_HEIGHT),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.weight(1f)) { RulerReadoutSection(bindings, compact = false) }
                    RulerActionControls(bindings, verticalLayout = false)
                }
                HorizontalTapeRow(bindings)
            }
            content?.invoke()
        }
    }
}

@Composable
private fun HorizontalTapeRow(bindings: RulerUiBindings) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(
            onClick = { bindings.onStep(-1) },
            enabled = !bindings.busy && bindings.slots.size > 1,
            modifier = Modifier.size(STEP_BUTTON_SIZE).semantics { contentDescription = "上一格" },
        ) {
            Icon(AppIcons.Back, null, Modifier.size(16.dp))
        }
        RulerTapeStrip(bindings, Modifier.weight(1f).height(HORIZONTAL_TAPE_HEIGHT))
        IconButton(
            onClick = { bindings.onStep(1) },
            enabled = !bindings.busy && bindings.slots.size > 1,
            modifier = Modifier.size(STEP_BUTTON_SIZE).semantics { contentDescription = "下一格" },
        ) {
            Icon(AppIcons.ChevronRight, null, Modifier.size(16.dp))
        }
    }
}

@Composable
private fun RulerReadoutSection(bindings: RulerUiBindings, compact: Boolean) {
    val slot = bindings.activeSlot
    if (slot == null) {
        Text(
            "0 项事件",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        return
    }
    val readout = TimelineRulerModel.formatReadout(slot)
    val slotBadge = slot.schedule?.takeIf { it != ScheduleStatus.NORMAL }
    val palette = rememberRulerPalette()
    if (compact) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                readout,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (slotBadge != null) ScheduleRulerBadge(slotBadge, compact = true)
            else SchedulePriorityBadge(bindings.activePriority, palette)
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            Text(
                readout,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (slotBadge != null) ScheduleRulerBadge(slotBadge, compact = true)
            else SchedulePriorityBadge(bindings.activePriority, palette)
        }
    }
}

@Composable
private fun RulerActionControls(bindings: RulerUiBindings, verticalLayout: Boolean) {
    val pad = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
    val buttons: @Composable () -> Unit = {
        val targets = bindings.incompleteTargets
        val motion = LocalCanvasMotion.current
        val scope = rememberCoroutineScope()
        val activeOcc = bindings.activeOccurrenceId ?: bindings.activeSlot?.occurrenceId
        bindings.nearestIndex?.let { nearest ->
            val occ = bindings.slots.getOrNull(nearest)?.occurrenceId
            TextButton(
                onClick = {
                    triggerRulerJump(scope, motion, occ) { bindings.onJumpIndex(nearest, null) }
                },
                enabled = !bindings.busy,
                contentPadding = pad,
                modifier = Modifier.semantics { contentDescription = "跳到最近一天" },
            ) {
                Text("最近", style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
        if (targets.isNotEmpty()) {
            val nextTarget = TimelineRulerModel.nextIncompleteTarget(targets, activeOcc)
            OutlinedButton(
                onClick = {
                    nextTarget?.let { t ->
                        triggerRulerJump(scope, motion, t.occurrenceId) {
                            bindings.onJumpIndex(t.slotIndex, t.occurrenceId)
                        }
                    }
                },
                enabled = !bindings.busy && nextTarget != null,
                shape = CircleShape,
                contentPadding = pad,
                modifier = Modifier.semantics { contentDescription = "跳到下一个未完成项" },
            ) {
                val icon =
                    scheduleVisual(nextTarget?.schedule ?: ScheduleStatus.TODO_INCOMPLETE).icon
                Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(2.dp))
                Text(
                    "未完成 ${targets.size}",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
        }
    }
    if (verticalLayout) {
        Column(Modifier, Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) { buttons() }
    } else {
        Row(Modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) { buttons() }
    }
}

@Composable
private fun RulerTapeStrip(bindings: RulerUiBindings, modifier: Modifier) {
    val orientation = if (bindings.horizontal) Orientation.Horizontal else Orientation.Vertical
    val stateDesc = formatRulerStateDesc(bindings)
    val palette = rememberRulerPalette()
    val pitchPx = with(LocalDensity.current) { TimelineRulerModel.SLOT_PITCH_DP.dp.toPx() }
    val pointerModifier =
        if (bindings.horizontal) Modifier.width(POINTER_THICKNESS).height(POINTER_CROSS_EXTENT)
        else Modifier.width(POINTER_CROSS_EXTENT).height(POINTER_THICKNESS)
    Box(
        modifier
            .semantics {
                contentDescription = "时间标尺滚动带"
                stateDescription = stateDesc
                customActions =
                    listOf(
                        CustomAccessibilityAction("上一格") {
                            bindings.onStep(-1)
                            true
                        },
                        CustomAccessibilityAction("下一格") {
                            bindings.onStep(1)
                            true
                        },
                    )
            }
            .cancelMotionOnTouch(bindings.slots.size, bindings.onTouchDown)
            .draggable(
                orientation = orientation,
                enabled = !bindings.busy && bindings.slots.size > 1,
                state = rememberDraggableState { delta -> bindings.onDragDelta(delta) },
                onDragStopped = { velocity -> bindings.onDragEnd(velocity) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawVisibleRulerTicks(
                RulerTickDrawSpec(
                    slots = bindings.slots,
                    priorities = bindings.priorities,
                    displayPos = bindings.displayPos,
                    activeIndex = bindings.tracker.activeIndex,
                    horizontal = bindings.horizontal,
                    pitchPx = pitchPx,
                    palette = palette,
                )
            )
        }
        Surface(
            modifier = pointerModifier.semantics { contentDescription = "时间标尺指针" },
            shape = CircleShape,
            color = palette.activePointer,
        ) {}
    }
}

private fun formatRulerStateDesc(bindings: RulerUiBindings): String {
    val base =
        bindings.activeSlot?.let {
            TimelineRulerModel.formatAccessibilityReadout(it, bindings.slots.size)
        } ?: "空时间线"
    val extraPriority =
        bindings.activePriority.takeIf {
            bindings.activeSlot?.schedule in listOf(null, ScheduleStatus.NORMAL) &&
                it != RulerSlotPriority.NORMAL
        }
    return if (extraPriority != null) "$base，${extraPriority.label}" else base
}
