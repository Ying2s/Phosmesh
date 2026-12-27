package com.dian.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasDoubleTapTracker
import com.dian.model.CanvasGesture
import com.dian.model.CanvasGestureBinding
import com.dian.model.CanvasHit
import com.dian.model.CanvasTool
import com.dian.model.GesturePhase
import com.dian.model.HitKind
import com.dian.model.LayoutPoint
import com.dian.model.LineHandle
import com.dian.model.Narrative
import com.dian.model.TapRecord
import com.dian.model.TimelineDirection
import com.dian.model.TimelineLayout
import com.dian.model.TrackDragOutcome
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.canvasDoubleTapNode
import com.dian.model.canvasGesture
import com.dian.model.canvasHits
import com.dian.model.canvasTap
import com.dian.model.commitLineDrag
import com.dian.model.drag
import com.dian.model.dragTrack
import com.dian.model.lineDragEdit
import com.dian.model.lineToolTap
import com.dian.model.lockedNodeNotice
import com.dian.model.rejectCanvasGesture
import com.dian.model.selectInBox
import com.dian.model.selectLineHandle

private data class DragSessionContext(
    val hits: List<CanvasHit>,
    val screen: WorkspaceScreen,
    val points: Map<String, LayoutPoint>,
    val viewport: BoardViewport,
    val motion: BoardDragMotion,
    val controller: WorkspaceController,
    val start: LayoutPoint,
    val pointerStart: Offset,
    val branchControl: String?,
    val lineHandle: Map.Entry<LineHandle, LayoutPoint>?,
    val hooks: () -> BoardGestureHooks,
    val today: () -> java.time.LocalDate,
)

/** Parent board owns body gestures. Child resize handles can consume and cancel this gesture. */
internal suspend fun PointerInputScope.boardGestures(
    latest: () -> WorkspaceScreen,
    points: () -> Map<String, LayoutPoint>,
    viewport: BoardViewport,
    motion: BoardDragMotion,
    controller: WorkspaceController,
    hooks: () -> BoardGestureHooks = { BoardGestureHooks() },
    today: () -> java.time.LocalDate = { java.time.LocalDate.now() },
    onPasteAt: (LayoutPoint) -> Unit = {},
) {
    val doubleTap = CanvasDoubleTapTracker()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        viewport.cancelSmoothFocus()
        hooks().onCancelFocus()
        val screen = latest()
        val scene = screen.scene ?: return@awaitEachGesture
        val binding = CanvasGestureBinding(scene, screen.interaction.epoch, screen.activeTool)
        val context =
            dragSessionContext(
                screen,
                points(),
                viewport,
                motion,
                controller,
                down.position,
                hooks,
                today,
            )
        val gesture = BoardDrag(context)
        val recognition = CanvasGesture(viewConfiguration.touchSlop)
        recognition.update(0f, 1, down.isConsumed)
        controller.canvasGesture(true)
        var handedOffToCommit = false
        try {
            val lastEventTimeMs = trackPointerEvents(down, gesture, recognition)
            if (binding.accepts(controller.state.value, recognition.phase)) {
                when (recognition.phase) {
                    GesturePhase.TAP ->
                        if (
                            lastEventTimeMs - down.uptimeMillis >=
                                viewConfiguration.longPressTimeoutMillis &&
                                context.canPasteOnBackground()
                        ) {
                            doubleTap.reset()
                            onPasteAt(context.start)
                        } else dispatchBoardTap(context, gesture, down, lastEventTimeMs, doubleTap)
                    GesturePhase.DRAG -> {
                        doubleTap.reset()
                        if (gesture.selectingBoxArea) gesture.finishSelection(binding, points())
                        else handedOffToCommit = gesture.finish(lastEventTimeMs)
                    }
                    else -> doubleTap.reset()
                }
            } else {
                doubleTap.reset()
            }
        } finally {
            cleanupUncommittedGesture(gesture, viewport, motion, controller, handedOffToCommit)
        }
    }
}

private fun DragSessionContext.canPasteOnBackground(): Boolean {
    val emptyBackground = hits.isEmpty() && branchControl == null && lineHandle == null
    val browse =
        !screen.viewing && (screen.activeTool == null || screen.activeTool == CanvasTool.BROWSE)
    val idle = !screen.busy && !screen.dirty && screen.interaction.boxSelection == null
    return emptyBackground && browse && idle
}

private fun dragSessionContext(
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    motion: BoardDragMotion,
    controller: WorkspaceController,
    position: Offset,
    hooks: () -> BoardGestureHooks,
    today: () -> java.time.LocalDate,
): DragSessionContext {
    val start = viewport.unproject(position)
    val scene = requireNotNull(screen.scene)
    val tolerance = HIT_TOLERANCE / viewport.zoom
    val handle = screen.lineHandleAt(start, points, tolerance)
    val hits = if (handle == null) scene.canvasHits(start, points, tolerance) else emptyList()
    val branch =
        viewport.branchControlAt(
            screen,
            points,
            position,
            overCanvasTarget = handle != null || hits.isNotEmpty(),
        )
    return DragSessionContext(
        hits,
        screen,
        points,
        viewport,
        motion,
        controller,
        start,
        position,
        branch,
        handle,
        hooks,
        today,
    )
}

private fun PointerInputScope.dispatchBoardTap(
    context: DragSessionContext,
    gesture: BoardDrag,
    down: androidx.compose.ui.input.pointer.PointerInputChange,
    lastEventTimeMs: Long,
    doubleTap: CanvasDoubleTapTracker,
) {
    if (context.handlePriorityTap(gesture.acceptsTap)) {
        doubleTap.reset()
        return
    }
    val singleNode = context.hits.singleOrNull()?.takeIf { it.kind == HitKind.NODE }
    if (gesture.track != null) {
        doubleTap.reset()
        context.hooks().onOpenTrackDetail(gesture.track.id)
    } else if (context.openPaperExcerpt(singleNode)) {
        doubleTap.reset()
    } else if (singleNode != null && context.screen.allowCollapseTap) {
        val slopPx =
            maxOf(
                viewConfiguration.touchSlop * DOUBLE_TAP_TOUCH_SLOP_MULTIPLIER,
                DOUBLE_TAP_SLOP.toPx(),
            )
        val timeoutMs =
            viewConfiguration.doubleTapTimeoutMillis.coerceAtLeast(MIN_DOUBLE_TAP_TIMEOUT_MS)
        val tap =
            TapRecord(
                singleNode.from,
                down.position.x,
                down.position.y,
                down.uptimeMillis,
                lastEventTimeMs,
            )
        if (doubleTap.registerTap(tap, timeoutMs, slopPx)) {
            context.hooks().onArmDoubleTapCollapse(singleNode.from)
            context.controller.canvasDoubleTapNode(
                singleNode.from,
                context.viewport::revealedInView,
            )
        } else {
            context.hooks().onArmNodeTool(singleNode.from)
            context.controller.canvasTap(context.hits, context.start)
            if (canTriggerSelectionFocus(context.screen)) {
                context.hooks().onNodeSelected(singleNode.from)
            }
        }
    } else {
        doubleTap.reset()
        val scene = context.screen.scene
        val isTimeline =
            scene?.canvases?.find { it.id == scene.canvas }?.narrative == Narrative.TIMELINE
        val immediateNew = !isTimeline || context.screen.interaction.style.event != null
        if (context.hits.isEmpty() && context.screen.activeTool == CanvasTool.NEW && immediateNew) {
            context.hooks().onArmStandaloneCreation()
        } else if (context.hits.size == 1 && singleNode != null) {
            context.hooks().onArmNodeTool(singleNode.from)
        }
        context.controller.canvasTap(context.hits, context.start)
    }
}

private fun DragSessionContext.openPaperExcerpt(node: CanvasHit?): Boolean =
    node != null && hooks().onOpenPaperExcerpt(controller.state.value, node.from)

private fun DragSessionContext.handlePriorityTap(acceptsTap: Boolean): Boolean {
    if (!acceptsTap || dispatchLineTap()) return true
    return branchControl?.let { branch ->
        toggleMindmapBranch(screen, controller, branch, viewport) {
            hooks().onArmDoubleTapCollapse(branch)
        }
        true
    } ?: false
}

private fun DragSessionContext.dispatchLineTap(): Boolean {
    val selectedHandle = lineHandle?.key
    if (selectedHandle != null) {
        controller.selectLineHandle(selectedHandle)
        return true
    }
    return controller.lineToolTap(hits, start, points, HIT_TOLERANCE / viewport.zoom)
}

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.trackPointerEvents(
    down: androidx.compose.ui.input.pointer.PointerInputChange,
    gesture: BoardDrag,
    recognition: CanvasGesture,
): Long {
    var lastEventTimeMs = down.uptimeMillis
    do {
        val event = awaitPointerEvent()
        lastEventTimeMs = event.changes.maxOfOrNull { it.uptimeMillis } ?: lastEventTimeMs
        val change = event.changes.firstOrNull { it.id == down.id }
        val phase =
            recognition.update(
                (change?.position?.minus(down.position) ?: Offset.Zero).getDistance(),
                event.changes.count { it.pressed || it.previousPressed },
                event.changes.any { it.isConsumed },
            )
        gesture.update(event, phase, down.id)
    } while (event.changes.any { it.pressed })
    return lastEventTimeMs
}

private fun cleanupUncommittedGesture(
    gesture: BoardDrag,
    viewport: BoardViewport,
    motion: BoardDragMotion,
    controller: WorkspaceController,
    handedOffToCommit: Boolean,
) {
    viewport.reconnect = null
    viewport.guides = emptyList()
    viewport.selectionBox = null
    if (!viewport.lineCommitTracker.active) viewport.linePreview = null
    if (!handedOffToCommit) {
        if (gesture.startedNodeDrag) motion.cancelDragPickup()
        viewport.dragged = null
        viewport.draggedTrack = null
        if (!viewport.trackCommitTracker.active) {
            viewport.trackPositionsPreview = emptyMap()
        }
        if (!viewport.resizeCommitTracker.active) {
            viewport.resizing = null
            viewport.collisionPreview = emptyMap()
        }
    }
    controller.canvasGesture(false)
}

private class BoardDrag(private val context: DragSessionContext) {
    private val screen = context.screen
    private val points = context.points
    private val viewport = context.viewport
    private val motion = context.motion
    private val controller = context.controller
    private val reconnect = viewport.beginReconnect(screen, points, context.start)
    private val resize =
        if (context.lineHandle == null) BoardResize.hit(screen, points, context.start) else null
    var startedNodeDrag: Boolean = false
        private set

    private var dragPrepared = false
    private val alignment = BoardAlignment(viewport)
    private val velocityTracker = TrailingDragVelocity()
    private val node =
        context.hits
            .filter { it.kind == HitKind.NODE }
            .singleOrNull()
            ?.let { hit ->
                screen.scene?.nodes?.find { it.id == hit.from }
            }
    private val freeBackground = screen.interaction.boxSelection == null && context.hits.isEmpty()
    val track =
        if (freeBackground && resize == null && context.lineHandle == null) {
            screen.scene?.let { hitTrackHeader(it, context.start, viewport) }
        } else {
            null
        }
    private val admitted = !screen.busy && !screen.reconciliationBlocked
    private val groupDrag = BoardGroupDrag.begin(screen, node?.id, context.start)
    private val boxSelecting =
        screen.interaction.boxSelection != null && screen.interaction.placement == null
    val selectingBoxArea = boxSelecting && groupDrag == null
    val acceptsTap: Boolean
        get() = resize == null && (!boxSelecting || admitted)

    fun update(event: PointerEvent, phase: GesturePhase, pointer: PointerId) {
        when (phase) {
            GesturePhase.TRANSFORM -> handleTransform(event)
            GesturePhase.DRAG -> handleDrag(event, pointer)
            else -> Unit
        }
    }

    private fun handleDrag(event: PointerEvent, pointer: PointerId) {
        context.hooks().onCancelFocus()
        val change = event.changes.firstOrNull { it.id == pointer } ?: return
        if (reconnect != null) {
            reconnect.move(viewport, change.position)
        } else if (context.lineHandle != null) {
            if (admitted) moveLineHandle(change.position)
        } else if (groupDrag != null) {
            if (admitted && change.pressed) {
                if (!startedNodeDrag) {
                    groupDrag.pickUp(motion, viewport)
                    startedNodeDrag = true
                }
                groupDrag.preview(viewport, change, alignment)
            }
        } else if (boxSelecting) {
            if (admitted) {
                viewport.selectionBox =
                    selectionRect(
                        viewport.clipToBoard(context.pointerStart),
                        viewport.clipToBoard(change.position),
                    )
            }
        } else if (change.pressed)
            move(change.position - change.previousPosition, change.uptimeMillis)
        event.changes.forEach { it.consume() }
    }

    private fun moveLineHandle(position: Offset) {
        val scene = screen.scene ?: return
        val (handle, original) = context.lineHandle ?: return
        if (!dragPrepared) {
            controller.selectLineHandle(handle)
            dragPrepared = true
        }
        val current = viewport.unproject(position)
        val target =
            LayoutPoint(
                original.x + (current.x - context.start.x),
                original.y + (current.y - context.start.y),
            )
        viewport.linePreview = scene.lineDragEdit(handle, target, points)
    }

    fun finishSelection(binding: CanvasGestureBinding, positions: Map<String, LayoutPoint>) {
        val box = viewport.selectionBox ?: return
        viewport.selectionEndAnchor = Offset(box.center.x, box.bottom)
        controller.selectInBox(
            binding,
            positions,
            viewport.unproject(box.topLeft),
            viewport.unproject(box.bottomRight),
        )
    }

    private fun handleTransform(event: PointerEvent) {
        context.hooks().onCancelFocus()
        viewport.reconnect = null
        viewport.guides = emptyList()
        viewport.selectionBox = null
        if (!viewport.lineCommitTracker.active) viewport.linePreview = null
        if (startedNodeDrag) {
            motion.cancelDragPickup()
            startedNodeDrag = false
        }
        dragPrepared = false
        velocityTracker.reset()
        viewport.dragged = null
        viewport.draggedTrack = null
        if (!viewport.trackCommitTracker.active) {
            viewport.trackPositionsPreview = emptyMap()
        }
        if (!viewport.resizeCommitTracker.active) {
            viewport.resizing = null
            viewport.collisionPreview = emptyMap()
        }
        // Release events have no shared pressed pointer and an unspecified centroid.
        // They end the gesture; they must never enter camera arithmetic.
        if (event.changes.any { it.pressed && it.previousPressed }) {
            val accepted =
                viewport.transform(
                    event.calculateCentroid(useCurrent = false),
                    event.calculatePan(),
                    event.calculateZoom(),
                )
            if (!accepted) controller.rejectCanvasGesture()
        }
        event.changes.forEach { it.consume() }
    }

    private val panOnly =
        screen.viewing || screen.interaction.placement != null || screen.interaction.branch != null

    fun move(delta: Offset, eventTimeMs: Long) {
        val target = node
        val trackTarget = track
        if (panOnly) {
            if (!viewport.transform(Offset.Zero, delta, 1f)) controller.rejectCanvasGesture()
            return
        }
        when {
            resize != null && admitted -> moveResize(delta)
            trackTarget != null && admitted -> {
                if (!dragPrepared) {
                    dragPrepared = true
                    viewport.trackCommitTracker.clear()
                }
                moveTrackHeader(
                    screen,
                    viewport,
                    trackTarget.id,
                    trackTarget.position,
                    delta,
                    context.today(),
                )
            }
            target == null -> {
                if (!viewport.transform(Offset.Zero, delta, 1f)) controller.rejectCanvasGesture()
            }
            !admitted -> Unit
            target.pinned -> controller.lockedNodeNotice()
            else -> moveNode(target.id, delta, eventTimeMs)
        }
    }

    private fun moveResize(delta: Offset) {
        if (!dragPrepared) {
            dragPrepared = true
            motion.finishImmediately()
            viewport.resizeCommitTracker.clear()
        }
        resize?.move(delta, viewport, screen)
    }

    private fun moveNode(targetId: String, delta: Offset, eventTimeMs: Long) {
        val scene = screen.scene ?: return
        val canvas = scene.canvases.find { it.id == scene.canvas } ?: return
        if (!dragPrepared) {
            dragPrepared = true
            startedNodeDrag = true
            viewport.resizing = null
            viewport.resizeCommitTracker.clear()
            val resumePoint = motion.takeOverForSameNodeDrag(targetId)
            if (resumePoint == null) motion.finishImmediately()
            viewport.dragged = targetId to (resumePoint ?: points.getValue(targetId))
            velocityTracker.reset()
            motion.onDragHeld(targetId)
        }
        velocityTracker.record(eventTimeMs, delta)
        alignment.move(
            scene,
            targetId,
            delta,
            velocityTracker.velocityPxPerSec(eventTimeMs).getDistance(),
        )
        viewport.updateDragCollision(
            scene.nodes,
            canvas.narrative,
            targetId,
            scene.tracks,
            canvas.direction,
            scene.hiddenNodes,
            context.today(),
        )
    }

    fun finish(releaseTimeMs: Long): Boolean {
        val scene = screen.scene
        val canvas = scene?.canvases?.find { it.id == scene.canvas }
        val dragged = viewport.dragged
        val draggedTrack = viewport.draggedTrack
        return when {
            scene == null || canvas == null -> false
            groupDrag != null -> groupDrag.finish(controller, motion, viewport, releaseTimeMs)
            reconnect != null -> {
                reconnect.finish(viewport, controller)
                false
            }
            context.lineHandle != null -> {
                viewport.linePreview?.let {
                    viewport.lineCommitTracker.begin(scene.token)
                    controller.commitLineDrag(context.lineHandle.key, it, scene.token)
                    val current = controller.state.value
                    viewport.lineCommitTracker.onDispatchReturned(
                        current.busy,
                        current.scene?.token,
                    )
                }
                false
            }
            resize != null && admitted -> finishResize(scene.token)
            draggedTrack != null ->
                commitTrackDrag(
                    controller,
                    viewport,
                    draggedTrack.first,
                    draggedTrack.second,
                    scene.token,
                )
            dragged != null ->
                finishNodeDrag(
                    dragged.first,
                    dragged.second,
                    scene,
                    canvas.narrative,
                    canvas.direction,
                    releaseTimeMs,
                )
            else -> false
        }
    }

    private fun finishResize(baselineToken: String): Boolean {
        val changed = resize?.finish(controller) ?: false
        if (changed) {
            viewport.resizeCommitTracker.begin(baselineToken)
            viewport.resizeCommitTracker.onDispatchReturned(
                controller.state.value.busy,
                controller.state.value.scene?.token,
            )
        }
        return changed
    }

    private fun finishNodeDrag(
        dragId: String,
        releasePoint: LayoutPoint,
        scene: com.dian.model.Scene,
        narrative: Narrative,
        direction: TimelineDirection?,
        releaseTimeMs: Long,
    ): Boolean {
        viewport.dragged = null
        viewport.collisionPreview = emptyMap()
        viewport.heldNodeId = null
        startedNodeDrag = false
        val freeTimelineChild =
            narrative == Narrative.TIMELINE &&
                direction != null &&
                scene.nodes.find { it.id == dragId }?.parent != null
        val request =
            MindmapSettleRequest(
                baselineNodes = scene.nodes,
                baselineToken = scene.token,
                nodeId = dragId,
                releasePoint = releasePoint,
                velocityPxPerSec = velocityTracker.velocityPxPerSec(releaseTimeMs),
            )
        val plan =
            when {
                freeTimelineChild ->
                    planTimelineFreeChildDragSettle(
                        request,
                        scene.tracks,
                        checkNotNull(direction),
                        scene.hiddenNodes,
                        viewport.density,
                        viewport.zoom,
                        context.today(),
                    )
                narrative == Narrative.TIMELINE ->
                    planTimelineDragSettle(
                        scene.nodes,
                        scene.token,
                        dragId,
                        releasePoint,
                        scene.tracks,
                        direction,
                        scene.hiddenNodes,
                        context.today(),
                    )
                else -> planMindmapDragSettle(request, viewport.density, viewport.zoom)
            }
        motion.startSettle(plan)
        controller.drag(dragId, releasePoint)
        motion.commitTracker.onDispatchReturned(
            controller.state.value.busy,
            controller.state.value.scene?.token,
        )
        return true
    }
}

internal fun moveTrackHeader(
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    trackId: String,
    initialPosition: Double,
    delta: Offset,
    today: java.time.LocalDate = java.time.LocalDate.now(),
) {
    val scene = screen.scene ?: return
    val direction =
        scene.canvases.find { it.id == scene.canvas }?.direction ?: TimelineDirection.VERTICAL
    val current = viewport.draggedTrack?.takeIf { it.first == trackId }?.second ?: initialPosition
    val deltaWorld =
        if (direction == TimelineDirection.HORIZONTAL) delta.y / viewport.density / viewport.zoom
        else delta.x / viewport.density / viewport.zoom
    val candidate = current + deltaWorld
    viewport.draggedTrack = trackId to candidate
    when (
        val outcome =
            TimelineLayout.resolveTrackDrag(
                nodes = scene.nodes,
                tracks = scene.tracks,
                trackId = trackId,
                targetPosition = candidate,
                direction = direction,
                hiddenNodes = scene.hiddenNodes,
                today = today,
            )
    ) {
        is TrackDragOutcome.Moved -> viewport.trackPositionsPreview = outcome.tracks.toMap()
        TrackDragOutcome.Unchanged -> viewport.trackPositionsPreview = emptyMap()
        is TrackDragOutcome.Rejected -> Unit
    }
}

internal fun commitTrackDrag(
    controller: WorkspaceController,
    viewport: BoardViewport,
    trackId: String,
    targetPosition: Double,
    baselineToken: String,
): Boolean {
    viewport.draggedTrack = null
    viewport.trackCommitTracker.begin(baselineToken)
    controller.dragTrack(trackId, targetPosition)
    viewport.trackCommitTracker.onDispatchReturned(
        controller.state.value.busy,
        controller.state.value.scene?.token,
    )
    return true
}

private const val HIT_TOLERANCE = 12.0
private val DOUBLE_TAP_SLOP = 48.dp
private const val MIN_DOUBLE_TAP_TIMEOUT_MS = 300L
private const val DOUBLE_TAP_TOUCH_SLOP_MULTIPLIER = 2f
private val DOUBLE_TAP_COLLAPSE_TOOLS = setOf(null, CanvasTool.BROWSE, CanvasTool.RESIZE)

private val WorkspaceScreen.allowCollapseTap: Boolean
    get() = !viewing && interaction.boxSelection == null && activeTool in DOUBLE_TAP_COLLAPSE_TOOLS
