package com.dian.model

import java.time.LocalDate

private const val FALLBACK_CHILD_WIDTH = 140.0
private const val FALLBACK_CHILD_HEIGHT = 76.0

internal fun planTimelineFreeChildEdits(
    scene: Scene,
    spec: NodeDraftSpec,
    geometry: NodeGeometry?,
    schedule: ScheduleStatus?,
    today: LocalDate = LocalDate.now(),
): PlannedPlacement {
    val parentId = requireNotNull(spec.parent)
    val parentNode = scene.nodes.find { it.id == parentId }
    return if (parentNode == null) {
        val add =
            GraphAction.AddFreeChild(
                buildAddNode(spec, LayoutPoint(0.0, 0.0), geometry, null, schedule)
            )
        PlannedPlacement(listOf(add), null)
    } else {
        planAttachedFreeChildEdits(scene, parentId, parentNode, spec, geometry, schedule, today)
    }
}

private fun planAttachedFreeChildEdits(
    scene: Scene,
    parentId: String,
    parentNode: NodeInfo,
    spec: NodeDraftSpec,
    geometry: NodeGeometry?,
    schedule: ScheduleStatus?,
    today: LocalDate,
): PlannedPlacement {
    val direction =
        scene.canvases.find { it.id == scene.canvas }?.direction ?: TimelineDirection.VERTICAL
    val projection =
        TimelineTrackAxis.project(
            scene.nodes,
            scene.tracks,
            direction,
            scene.hiddenNodes,
            today = today,
        )
    val parentOrigin = projection.points.getValue(parentId)
    val rootId =
        TimelineLayout.clusterRootId(parentId, scene.nodes, scene.hiddenNodes)
            ?: return PlannedPlacement(emptyList(), "无法定位自由子事件的日期节点")
    val collisionSize =
        geometry
            ?: NodeGeometry(
                NodeShape.ROUNDED_RECTANGLE,
                FALLBACK_CHILD_WIDTH,
                FALLBACK_CHILD_HEIGHT,
            )
    val boxes = buildFreeChildCollisionBoxes(scene.nodes, projection.points)
    val candidates =
        freeChildCandidates(parentOrigin, parentNode.displayGeometry, collisionSize, PARENT_ADD_GAP)
    return pickSettledFreeChildCandidate(
        scene = scene,
        spec = spec,
        geometry = geometry,
        schedule = schedule,
        collisionSize = collisionSize,
        rootId = rootId,
        projection = projection,
        boxes = boxes,
        candidates = candidates,
        direction = direction,
        today = today,
    )
}

private fun pickSettledFreeChildCandidate(
    scene: Scene,
    spec: NodeDraftSpec,
    geometry: NodeGeometry?,
    schedule: ScheduleStatus?,
    collisionSize: NodeGeometry,
    rootId: String,
    projection: TimelineCanvasProjection,
    boxes: List<CollisionBox>,
    candidates: List<LayoutPoint>,
    direction: TimelineDirection,
    today: LocalDate,
): PlannedPlacement {
    var settledPlan: PlannedPlacement? = null
    var rejection = "局部避让无法在不重叠的情况下放置节点"
    for (candidateWorld in candidates) {
        if (settledPlan != null) break
        when (
            val outcome = LocalCollisionSolver.solveInsert(boxes, candidateWorld, collisionSize)
        ) {
            is InsertOutcome.Rejected -> rejection = outcome.reason
            is InsertOutcome.Settled -> {
                val attempt =
                    settledTimelineFreeChildPlacement(
                        scene = scene,
                        spec = spec,
                        geometry = geometry,
                        schedule = schedule,
                        collisionSize = collisionSize,
                        rootId = rootId,
                        projection = projection,
                        outcome = outcome,
                        direction = direction,
                        today = today,
                    )
                if (attempt.rejection == null) settledPlan = attempt
                else rejection = attempt.rejection
            }
        }
    }
    return settledPlan ?: PlannedPlacement(emptyList(), rejection)
}

private fun settledTimelineFreeChildPlacement(
    scene: Scene,
    spec: NodeDraftSpec,
    geometry: NodeGeometry?,
    schedule: ScheduleStatus?,
    collisionSize: NodeGeometry,
    rootId: String,
    projection: TimelineCanvasProjection,
    outcome: InsertOutcome.Settled,
    direction: TimelineDirection,
    today: LocalDate,
): PlannedPlacement {
    val relOrigin = projection.relativePoint(rootId, outcome.origin)
    val relMoved =
        TimelineLayout.worldToRelativeLayout(
            scene.nodes,
            scene.hiddenNodes,
            projection,
            outcome.moved,
        )
    if (
        relOrigin == null ||
            relMoved == null ||
            !LocalCollisionSolver.validPoint(relOrigin, collisionSize)
    ) {
        return PlannedPlacement(emptyList(), "自由子事件位置超出允许范围")
    }
    val builtNode = buildAddNode(spec, relOrigin, geometry, null, schedule)
    return when {
        !verifyPostProjectedInsert(scene, builtNode, relMoved, direction, today) ->
            PlannedPlacement(emptyList(), "子事件重排后与其他卡片重叠")
        else -> {
            val add = GraphAction.AddFreeChild(builtNode)
            val edits =
                if (relMoved.isEmpty()) listOf(add) else listOf(add, GraphAction.Layout(relMoved))
            PlannedPlacement(edits, null)
        }
    }
}

internal fun verifyPostProjectedInsert(
    scene: Scene,
    insertedAdd: GraphAction.AddNode,
    movedRelative: List<LayoutNode>,
    direction: TimelineDirection,
    today: LocalDate,
): Boolean {
    val before =
        TimelineTrackAxis.project(
            nodes = scene.nodes,
            tracks = scene.tracks,
            direction = direction,
            hiddenNodes = scene.hiddenNodes,
            today = today,
        )
    val insertedNode =
        NodeInfo(
            id = insertedAdd.id,
            module = insertedAdd.module,
            parent = insertedAdd.parent,
            point = insertedAdd.point,
            pinned = false,
            collapsed = false,
            hiddenEntrance = false,
            event = insertedAdd.event,
            segment = null,
            order = insertedAdd.order,
            hiddenDescendants = 0,
            subcanvas = null,
            geometry = insertedAdd.geometry,
            track = insertedAdd.track,
            derivedTrack = null,
            schedule = insertedAdd.schedule,
        )
    val candidateNodes = applyRelativeEdits(scene.nodes, movedRelative) + insertedNode
    val touched = movedRelative.mapTo(HashSet()) { it.id }.apply { add(insertedNode.id) }
    val check =
        verifyPostProjectionState(
            basePoints = before.points,
            candidateNodes = candidateNodes,
            tracks = scene.tracks,
            direction = direction,
            hiddenNodes = scene.hiddenNodes,
            touchedIds = touched,
            resizing = null,
            today = today,
        )
    return check.allValid && check.overlap == null
}
