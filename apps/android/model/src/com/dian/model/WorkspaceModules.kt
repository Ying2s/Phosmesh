package com.dian.model

import kotlinx.coroutines.flow.update

fun WorkspaceController.reference(
    module: String,
    parent: String?,
    event: EventFields?,
    order: String,
    track: String? = null,
    schedule: ScheduleStatus? = null,
) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿")
    drafts.clear()
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val canvas = scene.canvas ?: throw WorkspaceFailure(FailureKind.INPUT, "请先进入画布")
    val placement =
        planNodeEdits(scene, NodeDraftSpec(module, canvas, parent, event, order, track, schedule))
    if (placement.rejection != null) {
        mutable.update { it.copy(notice = placement.rejection) }
        return@work
    }
    if (committed(request(WorkspaceCommand.Graph(false, placement.edits)))) {
        load(canvas)
        mutable.update { it.copy(editor = null, draft = null, occurrence = null) }
    }
}

fun WorkspaceController.drag(id: String, point: LayoutPoint) = work {
    val scene = mutable.value.scene ?: return@work
    val node = scene.nodes.find { it.id == id } ?: return@work
    val narrative = scene.canvases.find { it.id == scene.canvas }?.narrative
    if (node.pinned) {
        val label = if (narrative == Narrative.TIMELINE) "节点已锁定拖动" else "节点已固定，无法拖动"
        mutable.update { it.copy(notice = label) }
        return@work
    }
    val action =
        if (narrative == Narrative.TIMELINE) resolveTimelineAction(scene, id, point)
        else resolveMindmapDragAction(scene, id, point)
    if (action != null && committed(request(WorkspaceCommand.Graph(false, listOf(action))))) {
        load(scene.canvas)
    }
}

private fun WorkspaceController.resolveTimelineAction(
    scene: Scene,
    id: String,
    point: LayoutPoint,
): GraphAction? {
    val direction = scene.canvases.find { it.id == scene.canvas }?.direction
    return when (
        val outcome =
            TimelineLayout.resolveDrag(
                nodes = scene.nodes,
                nodeId = id,
                targetOrigin = point,
                tracks = scene.tracks,
                direction = direction,
                hiddenNodes = scene.hiddenNodes,
                today = todayProvider(),
            )
    ) {
        TimelineDragOutcome.Unchanged -> null
        is TimelineDragOutcome.Blocked -> {
            mutable.update { it.copy(notice = outcome.reason) }
            null
        }
        is TimelineDragOutcome.Rejected -> {
            mutable.update { it.copy(notice = outcome.reason) }
            null
        }
        is TimelineDragOutcome.MoveFreeChild ->
            GraphAction.Layout(listOf(LayoutNode(id, outcome.point, false)))
        is TimelineDragOutcome.MoveFreeChildren -> GraphAction.Layout(outcome.moved)
        is TimelineDragOutcome.Reorder ->
            GraphAction.ReorderTimelineGroup(
                requireNotNull(scene.canvas),
                outcome.event,
                outcome.occurrences,
                outcome.track,
            )
    }
}

private fun WorkspaceController.resolveMindmapDragAction(
    scene: Scene,
    id: String,
    point: LayoutPoint,
): GraphAction? {
    layout.stop()
    return when (
        val outcome =
            LocalCollisionSolver.solveDrag(LocalCollisionSolver.toBoxes(scene.nodes), id, point)
                .let {
                    if (it is CollisionOutcome.Settled) scene.followCollapsed(it.moved) else it
                }
    ) {
        is CollisionOutcome.Settled ->
            if (outcome.moved.isEmpty()) null else GraphAction.Layout(outcome.moved)
        is CollisionOutcome.Rejected -> {
            mutable.update { it.copy(notice = outcome.reason) }
            null
        }
    }
}

internal data class NodeDraftSpec(
    val module: String,
    val canvas: String,
    val parent: String?,
    val event: EventFields?,
    val order: String,
    val track: String? = null,
    val schedule: ScheduleStatus? = null,
    val newTrack: TrackSpec? = null,
    val dropPoint: LayoutPoint? = null,
    val preferredGeometry: NodeGeometry? = null,
)

internal data class PlannedPlacement(
    val edits: List<GraphAction>,
    val rejection: String?,
)

internal fun planNodeEdits(
    scene: Scene,
    spec: NodeDraftSpec,
    occurrenceId: String = newIdentity(),
): PlannedPlacement {
    val geometry = resolveInitialGeometry(scene, spec)
    val initialPoint = spec.dropPoint ?: resolveInitialOrigin(scene, spec.parent)
    val narrative = scene.canvases.find { it.id == spec.canvas }?.narrative
    val multitrack = (scene.graphSchema ?: 1) >= MULTITRACK_GRAPH_SCHEMA
    val schedule = if (multitrack) spec.schedule ?: ScheduleStatus.NORMAL else null
    return when {
        narrative == Narrative.MINDMAP ->
            planMindmapEdits(scene, spec, initialPoint, geometry, schedule)
        !multitrack ->
            PlannedPlacement(
                listOf(buildAddNode(spec, initialPoint, geometry, null, null, occurrenceId)),
                null,
            )
        spec.parent != null -> planTimelineFreeChildEdits(scene, spec, geometry, schedule)
        spec.newTrack != null ->
            PlannedPlacement(
                listOf(
                    GraphAction.CreateTrackWithEvent(
                        TrackInfo(
                            spec.newTrack.id,
                            spec.canvas,
                            spec.newTrack.name,
                            spec.newTrack.color,
                            spec.newTrack.position,
                        ),
                        buildAddNode(
                            spec,
                            initialPoint,
                            geometry,
                            spec.newTrack.id,
                            schedule,
                            occurrenceId,
                        ),
                    )
                ),
                null,
            )
        spec.track != null ->
            PlannedPlacement(
                listOf(
                    buildAddNode(spec, initialPoint, geometry, spec.track, schedule, occurrenceId)
                ),
                null,
            )
        else -> PlannedPlacement(emptyList(), "多轨时间线主事件必须选择或创建轨道")
    }
}

private fun planMindmapEdits(
    scene: Scene,
    spec: NodeDraftSpec,
    initialPoint: LayoutPoint,
    geometry: NodeGeometry?,
    schedule: ScheduleStatus?,
): PlannedPlacement {
    val collisionSize =
        geometry ?: NodeGeometry(NodeShape.ROUNDED_RECTANGLE, LEGACY_WIDTH, LEGACY_HEIGHT)
    return when (
        val outcome =
            LocalCollisionSolver.solveInsert(
                LocalCollisionSolver.toBoxes(scene.nodes),
                initialPoint,
                collisionSize,
            )
    ) {
        is InsertOutcome.Settled -> {
            val add = buildAddNode(spec, outcome.origin, geometry, null, schedule)
            val edits =
                if (outcome.moved.isEmpty()) listOf(add)
                else listOf(add, GraphAction.Layout(outcome.moved))
            PlannedPlacement(edits, null)
        }
        is InsertOutcome.Rejected -> PlannedPlacement(emptyList(), outcome.reason)
    }
}

private fun resolveInitialGeometry(scene: Scene, spec: NodeDraftSpec): NodeGeometry? =
    if ((scene.graphSchema ?: 1) >= GEOMETRY_GRAPH_SCHEMA) {
        spec.preferredGeometry
            ?: NodeGeometry(
                spec.parent?.let { id -> scene.nodes.find { it.id == id }?.geometry?.shape }
                    ?: NodeShape.CIRCLE,
                DEFAULT_NODE_SIZE,
                DEFAULT_NODE_SIZE,
            )
    } else {
        null
    }

private fun resolveInitialOrigin(scene: Scene, parent: String?): LayoutPoint {
    val parentNode = parent?.let { id -> scene.nodes.find { it.id == id } }
    return if (parentNode != null) {
        LayoutPoint(
            parentNode.point.x + parentNode.displayGeometry.width + PARENT_ADD_GAP,
            parentNode.point.y,
        )
    } else {
        LayoutPoint(0.0, 0.0)
    }
}

internal fun buildAddNode(
    spec: NodeDraftSpec,
    origin: LayoutPoint,
    geometry: NodeGeometry?,
    track: String?,
    schedule: ScheduleStatus?,
    id: String = newIdentity(),
): GraphAction.AddNode =
    GraphAction.AddNode(
        id,
        spec.module,
        spec.canvas,
        spec.parent,
        origin,
        spec.event,
        spec.order,
        geometry,
        track,
        schedule,
    )

private const val DEFAULT_NODE_SIZE = 160.0
private const val LEGACY_WIDTH = 140.0
private const val LEGACY_HEIGHT = 76.0
internal const val PARENT_ADD_GAP = 40.0
private const val GEOMETRY_GRAPH_SCHEMA = 2
const val MULTITRACK_GRAPH_SCHEMA = 3
