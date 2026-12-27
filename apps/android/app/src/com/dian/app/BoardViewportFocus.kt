package com.dian.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import com.dian.model.LayoutPoint
import com.dian.model.Scene
import com.dian.model.ShapeGeometry
import com.dian.model.TimelineCanvasProjection
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.consumeTimelineEntryFocus

internal fun BoardViewport.initializeBoard(
    size: IntSize,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    projection: TimelineCanvasProjection?,
) {
    val scene = screen.scene ?: return
    val anchorId = screen.timelineFocus?.takeUnless { it.entryConsumed }?.targetOccurrenceId
    val anchor = boardAnchorPoint(scene, points, anchorId, projection)
    if (initialize(size, anchor) && !browsingRelations) {
        screen.selectedNode
            ?.let { findSupportedNode(scene, it) }
            ?.let { node ->
                focus(ShapeGeometry(points.getValue(node.id), node.dimensions).center)
            }
    }
}

@Composable
internal fun SearchFocusViewportEffect(
    scene: Scene,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
) {
    val searchFocusScope = rememberCoroutineScope()
    var consumedSearchNonce by rememberSaveable(scene.canvas) { mutableLongStateOf(0L) }
    val searchFocus = screen.searchFocusTarget
    val motionExtras = LocalCanvasMotion.current.extras
    LaunchedEffect(scene.canvas, searchFocus?.first, viewport.size) {
        val focus = searchFocus ?: return@LaunchedEffect
        if (focus.first == consumedSearchNonce || viewport.size == IntSize.Zero) {
            return@LaunchedEffect
        }
        val targetId = focus.second
        val node = findSupportedNode(scene, targetId) ?: return@LaunchedEffect
        val point = points[node.id] ?: return@LaunchedEffect
        consumedSearchNonce = focus.first
        viewport.animateFocusTo(ShapeGeometry(point, node.dimensions).center, searchFocusScope)
        launchJumpPulseAnimation(searchFocusScope, targetId, motionExtras)
    }
    TemporaryFocusViewportEffect(
        scene,
        points,
        viewport,
        searchFocus?.second,
        searchFocus?.first == consumedSearchNonce,
    )
}

@Composable
private fun TemporaryFocusViewportEffect(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    searchFocusTargetId: String?,
    searchFocusAlreadyConsumed: Boolean,
) {
    LaunchedEffect(scene.token, scene.temporaryFocus) {
        val targetId = scene.temporaryFocus ?: return@LaunchedEffect
        val pendingSame = targetId == searchFocusTargetId && !searchFocusAlreadyConsumed
        if (pendingSame) return@LaunchedEffect
        val node = findSupportedNode(scene, targetId) ?: return@LaunchedEffect
        val point = points[node.id] ?: return@LaunchedEffect
        viewport.focus(ShapeGeometry(point, node.dimensions).center)
    }
}

private fun findSupportedNode(scene: Scene, targetId: String) =
    targetId
        .takeUnless { it in scene.unsupportedCoordinates }
        ?.let { id -> scene.nodes.find { it.id == id } }

@Composable
internal fun TimelineFocusEffect(
    scene: Scene,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    controller: WorkspaceController,
) {
    val focusScope = rememberCoroutineScope()
    var consumedFocusRequestId by rememberSaveable(scene.canvas) { mutableLongStateOf(0L) }
    val focus = screen.timelineFocus
    LaunchedEffect(scene.canvas, focus?.requestId, viewport.size) {
        if (focus == null || focus.canvasId != scene.canvas || scene.temporaryFocus != null) {
            return@LaunchedEffect
        }
        if (
            viewport.size == IntSize.Zero ||
                focus.requestId == 0L ||
                focus.requestId == consumedFocusRequestId
        ) {
            return@LaunchedEffect
        }
        viewport.applyTimelineFocus(
            scene,
            points,
            focus.targetOccurrenceId,
            focus.explicit,
            focus.entryConsumed,
            focusScope,
        )
        consumedFocusRequestId = focus.requestId
        if (!focus.entryConsumed) controller.consumeTimelineEntryFocus(focus.requestId)
    }
}

internal fun clearResolvedCommit(
    tracker: CommitTracker,
    token: String?,
    busy: Boolean,
    onDone: () -> Unit,
) {
    val update = tracker.observe(token, busy)
    if (
        update == CommitTracker.CommitUpdate.RESOLVED ||
            update == CommitTracker.CommitUpdate.SUPERSEDED
    ) {
        onDone()
        tracker.clear()
    }
}
