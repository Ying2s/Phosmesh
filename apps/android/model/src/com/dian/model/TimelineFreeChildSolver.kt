package com.dian.model

import java.time.LocalDate
import kotlin.math.hypot

private const val COORD_CHANGE_EPSILON = 1e-4
private const val MAX_POST_PROJECT_PASSES = 4

internal data class OverlapPair(val first: NodeInfo, val second: NodeInfo)

internal data class PostProjectionCheck(
    val allValid: Boolean,
    val projection: TimelineCanvasProjection,
    val overlap: OverlapPair?,
) {
    val afterPoints: Map<String, LayoutPoint>
        get() = projection.points
}

private data class DragCandidateSolution(
    val relative: List<LayoutNode>,
    val afterPoints: Map<String, LayoutPoint>,
    val targetWorld: LayoutPoint,
)

internal fun resolvePostProjectedFreeChildDrag(
    nodes: List<NodeInfo>,
    target: NodeInfo,
    targetOrigin: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate,
): Pair<TimelineDragOutcome, Map<String, LayoutPoint>?> {
    val before =
        TimelineTrackAxis.project(
            nodes = nodes,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    val boxes0 = buildFreeChildCollisionBoxes(nodes, before.points)
    return when (val initial = LocalCollisionSolver.solveDrag(boxes0, target.id, targetOrigin)) {
        is CollisionOutcome.Rejected -> TimelineDragOutcome.Rejected(initial.reason) to null
        is CollisionOutcome.Settled -> {
            val rel0 =
                TimelineLayout.worldToRelativeLayout(
                    nodes,
                    hiddenNodes,
                    before,
                    initial.moved,
                )
            if (rel0 == null) {
                TimelineDragOutcome.Rejected("子事件相对位置超出允许范围") to null
            } else {
                solvePostProjectionPasses(
                    nodes = nodes,
                    target = target,
                    targetOrigin = targetOrigin,
                    tracks = tracks,
                    direction = direction,
                    hiddenNodes = hiddenNodes,
                    today = today,
                    before = before,
                    initialRelative = rel0,
                )
            }
        }
    }
}

private fun solvePostProjectionPasses(
    nodes: List<NodeInfo>,
    target: NodeInfo,
    targetOrigin: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate,
    before: TimelineCanvasProjection,
    initialRelative: List<LayoutNode>,
): Pair<TimelineDragOutcome, Map<String, LayoutPoint>?> {
    var currentRel = initialRelative
    var settled: Pair<TimelineDragOutcome, Map<String, LayoutPoint>?>? = null
    for (pass in 0 until MAX_POST_PROJECT_PASSES) {
        if (settled != null) break
        val candidateNodes = applyRelativeEdits(nodes, currentRel)
        val check =
            verifyPostProjectionState(
                before.points,
                candidateNodes,
                tracks,
                direction,
                hiddenNodes,
                currentRel.mapTo(HashSet()) { it.id },
                null,
                today,
            )
        val overlap = check.overlap
        when {
            !check.allValid -> settled = TimelineDragOutcome.Rejected("子事件重排后位置超出允许范围") to null
            overlap == null ->
                settled = TimelineDragOutcome.MoveFreeChildren(currentRel) to check.afterPoints
            else -> {
                val step =
                    resolveOverlapStep(
                        nodes = nodes,
                        candidateNodes = candidateNodes,
                        before = before,
                        after = check.projection,
                        currentRel = currentRel,
                        target = target,
                        overlap = overlap,
                        targetOrigin = targetOrigin,
                        tracks = tracks,
                        direction = direction,
                        hiddenNodes = hiddenNodes,
                        today = today,
                        lastPass = pass == MAX_POST_PROJECT_PASSES - 1,
                    )
                if (step.first != null) settled = step.first
                else currentRel = checkNotNull(step.second)
            }
        }
    }
    return settled ?: (TimelineDragOutcome.Rejected("子事件重排后与其他卡片重叠，无法放置") to null)
}

private fun resolveOverlapStep(
    nodes: List<NodeInfo>,
    candidateNodes: List<NodeInfo>,
    before: TimelineCanvasProjection,
    after: TimelineCanvasProjection,
    currentRel: List<LayoutNode>,
    target: NodeInfo,
    overlap: OverlapPair,
    targetOrigin: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate,
    lastPass: Boolean,
): Pair<Pair<TimelineDragOutcome, Map<String, LayoutPoint>?>?, List<LayoutNode>?> {
    val targetSol =
        tryResolveTargetOverlap(
            nodes,
            candidateNodes,
            before,
            after,
            currentRel,
            target,
            overlap,
            targetOrigin,
            tracks,
            direction,
            hiddenNodes,
            today,
        )
    val pushedRel =
        if (targetSol == null) {
            tryResolvePinnedPush(candidateNodes, hiddenNodes, after, currentRel, overlap)
        } else {
            null
        }
    return when {
        targetSol != null ->
            (TimelineDragOutcome.MoveFreeChildren(targetSol.relative) to targetSol.afterPoints) to
                null
        pushedRel != null && !lastPass -> null to pushedRel
        else -> (TimelineDragOutcome.Rejected("子事件重排后与其他卡片重叠，无法放置") to null) to null
    }
}

private fun tryResolveTargetOverlap(
    baseNodes: List<NodeInfo>,
    candidateNodes: List<NodeInfo>,
    before: TimelineCanvasProjection,
    after: TimelineCanvasProjection,
    currentRel: List<LayoutNode>,
    target: NodeInfo,
    overlap: OverlapPair,
    targetOrigin: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate,
): DragCandidateSolution? {
    val blocker =
        when (target.id) {
            overlap.first.id -> overlap.second
            overlap.second.id -> overlap.first
            else -> return null
        }
    val afterTarget = after.points.getValue(target.id)
    val blockerPos = after.points.getValue(blocker.id)
    val blockerSize = blocker.displayGeometry
    val targetSize = target.displayGeometry
    val afterCandidates =
        listOf(afterTarget) + sidePositions(afterTarget, targetSize, blockerPos, blockerSize)
    val beforeBlocker = before.points[blocker.id] ?: blockerPos
    val beforeCandidates = sidePositions(targetOrigin, targetSize, beforeBlocker, blockerSize)
    val solutions = ArrayList<DragCandidateSolution>()
    listOf(
            Triple(candidateNodes, after, currentRel to afterCandidates),
            Triple(baseNodes, before, emptyList<LayoutNode>() to beforeCandidates),
        )
        .forEach { (frameNodes, frame, relAndCandidates) ->
            evaluateDragCandidates(
                baseNodes,
                frameNodes,
                buildFreeChildCollisionBoxes(frameNodes, frame.points),
                frame,
                before.points,
                relAndCandidates.first,
                relAndCandidates.second,
                target.id,
                tracks,
                direction,
                hiddenNodes,
                today,
                solutions,
            )
        }
    return solutions.minByOrNull { sol ->
        hypot(sol.targetWorld.x - targetOrigin.x, sol.targetWorld.y - targetOrigin.y)
    }
}

internal fun sidePositions(
    target: LayoutPoint,
    targetSize: NodeGeometry,
    blocker: LayoutPoint,
    blockerSize: NodeGeometry,
): List<LayoutPoint> {
    val gap = LocalCollisionSolver.DEFAULT_GAP
    return listOf(
        LayoutPoint(blocker.x + blockerSize.width + gap, target.y),
        LayoutPoint(blocker.x - targetSize.width - gap, target.y),
        LayoutPoint(target.x, blocker.y + blockerSize.height + gap),
        LayoutPoint(target.x, blocker.y - targetSize.height - gap),
    )
}

private fun evaluateDragCandidates(
    baseNodes: List<NodeInfo>,
    frameNodes: List<NodeInfo>,
    frameBoxes: List<CollisionBox>,
    frame: TimelineCanvasProjection,
    basePoints: Map<String, LayoutPoint>,
    seedRelative: List<LayoutNode>,
    candidates: List<LayoutPoint>,
    targetId: String,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate,
    out: MutableList<DragCandidateSolution>,
) {
    for (candidatePoint in candidates) {
        val outcome = LocalCollisionSolver.solveDrag(frameBoxes, targetId, candidatePoint)
        val moved = (outcome as? CollisionOutcome.Settled)?.moved
        val stepRel = moved?.let {
            TimelineLayout.worldToRelativeLayout(frameNodes, hiddenNodes, frame, it)
        }
        if (stepRel != null) {
            val mergedRel = mergeRelativeNodes(seedRelative, stepRel)
            val projectedNodes = applyRelativeEdits(baseNodes, mergedRel)
            val check =
                verifyPostProjectionState(
                    basePoints = basePoints,
                    candidateNodes = projectedNodes,
                    tracks = tracks,
                    direction = direction,
                    hiddenNodes = hiddenNodes,
                    touchedIds = mergedRel.mapTo(HashSet()) { it.id },
                    resizing = null,
                    today = today,
                )
            if (check.allValid && check.overlap == null) {
                out.add(
                    DragCandidateSolution(
                        relative = mergedRel,
                        afterPoints = check.afterPoints,
                        targetWorld = check.afterPoints.getValue(targetId),
                    )
                )
            }
        }
    }
}

private fun tryResolvePinnedPush(
    candidateNodes: List<NodeInfo>,
    hiddenNodes: List<NodeInfo>,
    after: TimelineCanvasProjection,
    currentRel: List<LayoutNode>,
    overlap: OverlapPair,
): List<LayoutNode>? {
    val firstFixed = overlap.first.pinned || overlap.first.parent == null
    val secondFixed = overlap.second.pinned || overlap.second.parent == null
    val anchorId =
        when {
            firstFixed && !secondFixed -> overlap.first.id
            secondFixed && !firstFixed -> overlap.second.id
            else -> null
        }
    val boxes = buildFreeChildCollisionBoxes(candidateNodes, after.points)
    val outcome =
        anchorId?.let { id -> LocalCollisionSolver.solveFixedObstacle(boxes, id) }
            as? CollisionOutcome.Settled
    val moved = outcome?.moved?.takeIf { it.isNotEmpty() }
    val extraRel = moved?.let {
        TimelineLayout.worldToRelativeLayout(candidateNodes, hiddenNodes, after, it)
    }
    return extraRel?.let { mergeRelativeNodes(currentRel, it) }
}

internal fun verifyPostProjectionState(
    basePoints: Map<String, LayoutPoint>,
    candidateNodes: List<NodeInfo>,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    touchedIds: Set<String>,
    resizing: Pair<String, NodeGeometry>?,
    today: LocalDate,
): PostProjectionCheck {
    val after =
        TimelineTrackAxis.project(
            nodes = candidateNodes,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            resizing = resizing,
            today = today,
        )
    val sizes = candidateNodes.map { node ->
        if (resizing?.first == node.id) resizing.second else node.displayGeometry
    }
    val allValid =
        candidateNodes.indices.all { idx ->
            val origin = after.points[candidateNodes[idx].id]
            origin != null && LocalCollisionSolver.validPoint(origin, sizes[idx])
        }
    if (!allValid) return PostProjectionCheck(false, after, null)

    val changedIds = HashSet<String>(touchedIds)
    candidateNodes.forEach { node ->
        val oldPt = basePoints[node.id]
        val newPt = after.points.getValue(node.id)
        val moved =
            oldPt == null || hypot(newPt.x - oldPt.x, newPt.y - oldPt.y) > COORD_CHANGE_EPSILON
        if (moved) changedIds.add(node.id)
    }
    val gap = LocalCollisionSolver.DEFAULT_GAP
    val shapes =
        candidateNodes.indices.map { idx ->
            ShapeGeometry(after.points.getValue(candidateNodes[idx].id), sizes[idx])
        }
    val foundOverlap =
        candidateNodes.indices.firstNotNullOfOrNull { i ->
            val a = candidateNodes[i]
            val aChanged = a.id in changedIds
            ((i + 1) until candidateNodes.size)
                .firstOrNull { j ->
                    (aChanged || candidateNodes[j].id in changedIds) &&
                        shapes[i].overlaps(shapes[j], gap)
                }
                ?.let { j -> OverlapPair(a, candidateNodes[j]) }
        }
    return PostProjectionCheck(true, after, foundOverlap)
}

internal fun applyRelativeEdits(nodes: List<NodeInfo>, relative: List<LayoutNode>): List<NodeInfo> {
    if (relative.isEmpty()) return nodes
    val byId = relative.associateBy { it.id }
    return nodes.map { node -> byId[node.id]?.let { node.copy(point = it.point) } ?: node }
}

internal fun mergeRelativeNodes(
    existing: List<LayoutNode>,
    updates: List<LayoutNode>,
): List<LayoutNode> {
    val map = LinkedHashMap<String, LayoutNode>(existing.size + updates.size)
    existing.forEach { map[it.id] = it }
    updates.forEach { map[it.id] = it }
    return map.values.toList()
}

internal fun buildFreeChildCollisionBoxes(
    nodes: List<NodeInfo>,
    points: Map<String, LayoutPoint>,
    resizing: Pair<String, NodeGeometry>? = null,
): List<CollisionBox> = nodes.map { node ->
    val resizedGeometry = resizing?.takeIf { it.first == node.id }?.second
    CollisionBox(
        id = node.id,
        origin = points.getValue(node.id),
        geometry = resizedGeometry ?: node.displayGeometry,
        pinned = node.pinned || node.parent == null || resizedGeometry != null,
    )
}
