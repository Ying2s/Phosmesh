package com.dian.model

import java.time.LocalDate
import kotlin.math.hypot
import kotlinx.coroutines.flow.update

internal fun WorkspaceController.resolveMindmapResizeEdits(
    scene: Scene,
    id: String,
    geometry: NodeGeometry,
): List<GraphAction>? =
    when (
        val outcome =
            LocalCollisionSolver.solveResize(
                LocalCollisionSolver.toBoxes(scene.nodes),
                id,
                geometry,
            )
    ) {
        is CollisionOutcome.Settled ->
            if (outcome.moved.isEmpty()) listOf(GraphAction.Resize(id, geometry))
            else listOf(GraphAction.Resize(id, geometry), GraphAction.Layout(outcome.moved))
        is CollisionOutcome.Rejected -> {
            mutable.update { it.copy(notice = outcome.reason) }
            null
        }
    }

internal fun WorkspaceController.resolveTimelineResizeEdits(
    scene: Scene,
    id: String,
    geometry: NodeGeometry,
    direction: TimelineDirection,
    today: LocalDate = todayProvider(),
): List<GraphAction>? {
    val target = scene.nodes.find { it.id == id } ?: return null
    val (projectionFrame, outcome) =
        timelineResizeProposal(scene, target, geometry, direction, today)
    var edits: List<GraphAction>? = null
    when (outcome) {
        is CollisionOutcome.Rejected -> mutable.update { it.copy(notice = outcome.reason) }
        is CollisionOutcome.Settled -> {
            val relative =
                TimelineLayout.worldToRelativeLayout(
                    scene.nodes,
                    scene.hiddenNodes,
                    projectionFrame,
                    outcome.moved,
                )
            if (relative == null) {
                mutable.update { it.copy(notice = "调整尺寸后子节点位置超出允许范围") }
            } else {
                val settled =
                    settlePostProjectedResize(scene, id, geometry, relative, direction, today)
                if (settled == null) {
                    mutable.update { it.copy(notice = "调整尺寸后重排会与其他节点重叠") }
                } else {
                    edits =
                        if (settled.isEmpty()) listOf(GraphAction.Resize(id, geometry))
                        else listOf(GraphAction.Resize(id, geometry), GraphAction.Layout(settled))
                }
            }
        }
    }
    return edits
}

private fun timelineResizeProposal(
    scene: Scene,
    target: NodeInfo,
    geometry: NodeGeometry,
    direction: TimelineDirection,
    today: LocalDate,
): Pair<TimelineCanvasProjection, CollisionOutcome> {
    val resizing = (target.id to geometry).takeIf { target.parent == null }
    val frame =
        TimelineTrackAxis.project(
            nodes = scene.nodes,
            resizing = resizing,
            tracks = scene.tracks,
            direction = direction,
            hiddenNodes = scene.hiddenNodes,
            today = today,
        )
    val boxes = buildFreeChildCollisionBoxes(scene.nodes, frame.points, resizing)
    val outcome =
        if (target.parent == null) LocalCollisionSolver.solveFixedObstacle(boxes, target.id)
        else LocalCollisionSolver.solveResize(boxes, target.id, geometry)
    return frame to outcome
}

private fun settlePostProjectedResize(
    scene: Scene,
    resizedId: String,
    newGeometry: NodeGeometry,
    initialRelative: List<LayoutNode>,
    direction: TimelineDirection,
    today: LocalDate,
): List<LayoutNode>? {
    val beforePoints =
        TimelineTrackAxis.project(
            nodes = scene.nodes,
            tracks = scene.tracks,
            direction = direction,
            hiddenNodes = scene.hiddenNodes,
            today = today,
        )
    val resizing = resizedId to newGeometry
    fun project(relative: List<LayoutNode>): PostProjectionCheck =
        verifyPostProjectionState(
            basePoints = beforePoints.points,
            candidateNodes = applyRelativeEdits(scene.nodes, relative),
            tracks = scene.tracks,
            direction = direction,
            hiddenNodes = scene.hiddenNodes,
            touchedIds = relative.mapTo(hashSetOf(resizedId)) { it.id },
            resizing = resizing,
            today = today,
        )

    val initial = project(initialRelative)
    val overlap = initial.overlap
    if (!initial.allValid || overlap == null) return initialRelative.takeIf { initial.allValid }

    // Try preserving the resized date anchors before accepting a shifted cluster.
    val resizedFrame =
        TimelineTrackAxis.project(
            nodes = scene.nodes,
            resizing = resizing,
            tracks = scene.tracks,
            direction = direction,
            hiddenNodes = scene.hiddenNodes,
            today = today,
        )
    val frameNodes = applyRelativeEdits(scene.nodes, initialRelative)
    val boxes = buildFreeChildCollisionBoxes(frameNodes, initial.afterPoints, resizing)
    val byId = boxes.associateBy { it.id }
    val first = byId.getValue(overlap.first.id)
    val second = byId.getValue(overlap.second.id)
    val alternatives =
        (resizeAlternatives(first, second) + resizeAlternatives(second, first))
            .sortedWith { (left, leftPoint), (right, rightPoint) ->
                val leftDistance = hypot(leftPoint.x - left.origin.x, leftPoint.y - left.origin.y)
                val rightDistance =
                    hypot(rightPoint.x - right.origin.x, rightPoint.y - right.origin.y)
                leftDistance.compareTo(rightDistance)
            }
            .mapNotNull { (box, point) ->
                val outcome = LocalCollisionSolver.solveDrag(boxes, box.id, point)
                (outcome as? CollisionOutcome.Settled)?.moved
            }
    return listOf(resizedFrame, initial.projection).firstNotNullOfOrNull { frame ->
        alternatives.firstNotNullOfOrNull { moved ->
            val step =
                TimelineLayout.worldToRelativeLayout(
                    frameNodes,
                    scene.hiddenNodes,
                    frame,
                    moved,
                )
            step
                ?.let { mergeRelativeNodes(initialRelative, it) }
                ?.takeIf { relative ->
                    val result = project(relative)
                    result.allValid && result.overlap == null
                }
        }
    }
}

private fun resizeAlternatives(
    target: CollisionBox,
    blocker: CollisionBox,
): List<Pair<CollisionBox, LayoutPoint>> =
    if (target.pinned) emptyList()
    else
        sidePositions(target.origin, target.geometry, blocker.origin, blocker.geometry).map {
            target to it
        }
