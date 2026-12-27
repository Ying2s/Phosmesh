package com.dian.model

import java.time.LocalDate

/** Result of evaluating a drag gesture on a vertical or horizontal multitrack timeline canvas. */
sealed interface TimelineDragOutcome {
    data object Unchanged : TimelineDragOutcome

    data class Blocked(val reason: String) : TimelineDragOutcome

    data class Rejected(val reason: String) : TimelineDragOutcome

    data class MoveFreeChild(val point: LayoutPoint) : TimelineDragOutcome

    data class MoveFreeChildren(val moved: List<LayoutNode>) : TimelineDragOutcome

    data class Reorder(
        val event: EventFields,
        val occurrences: List<String>,
        val track: String? = null,
    ) : TimelineDragOutcome
}

/**
 * Projects timeline nodes along vertical/horizontal tracks ordered strictly by Rust's checked
 * `(date, order, id)` view, anchoring free-child clusters to their main event root and keeping
 * collapsed descendants in track safe belts and in axial spacing when they overlap the main belt.
 */
object TimelineLayout {
    const val VERTICAL_GAP = 28.0
    const val SEGMENT_EXTRA_GAP = 24.0
    const val TRACK_HEADER_WIDTH = TimelineClusterHelper.TRACK_HEADER_WIDTH
    const val TRACK_HEADER_HEIGHT = TimelineClusterHelper.TRACK_HEADER_HEIGHT

    fun timelinePoints(
        nodes: List<NodeInfo>,
        resizing: Pair<String, NodeGeometry>? = null,
        tracks: List<TrackInfo> = emptyList(),
        direction: TimelineDirection? = null,
        hiddenNodes: List<NodeInfo> = emptyList(),
        trackPositions: Map<String, Double> = emptyMap(),
        today: LocalDate = LocalDate.now(),
    ): Map<String, LayoutPoint> =
        when {
            nodes.isEmpty() -> emptyMap()
            direction == null -> projectLegacyVertical(nodes, resizing)
            else ->
                TimelineTrackAxis.project(
                        nodes = nodes,
                        tracks = tracks,
                        direction = direction,
                        hiddenNodes = hiddenNodes,
                        resizing = resizing,
                        trackPositions = trackPositions,
                        today = today,
                    )
                    .points
        }

    fun trackSafeBelts(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo> = emptyList(),
        resizing: Pair<String, NodeGeometry>? = null,
    ): Map<String, Pair<Double, Double>> =
        TimelineClusterHelper.trackSafeBelts(nodes, tracks, direction, hiddenNodes, resizing)

    fun nextTrackPosition(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo> = emptyList(),
    ): Double {
        if (tracks.isEmpty()) return 0.0
        val belts = trackSafeBelts(nodes, tracks, direction, hiddenNodes)
        val maxEnd = tracks.maxOf { it.position + belts.getValue(it.id).second }
        val stepPos = tracks.maxOf { it.position } + TimelineClusterHelper.DEFAULT_TRACK_STEP
        val beltPos =
            maxEnd +
                LocalCollisionSolver.DEFAULT_GAP +
                TimelineClusterHelper.DEFAULT_TRACK_HALF_BELT
        return maxOf(stepPos, beltPos)
    }

    fun resolveTrackDrag(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        trackId: String,
        targetPosition: Double,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo> = emptyList(),
        gap: Double = LocalCollisionSolver.DEFAULT_GAP,
        today: LocalDate = LocalDate.now(),
    ): TrackDragOutcome =
        TimelineClusterHelper.resolveTrackDrag(
            nodes = nodes,
            tracks = tracks,
            trackId = trackId,
            targetPosition = targetPosition,
            direction = direction,
            hiddenNodes = hiddenNodes,
            gap = gap,
            today = today,
        )

    fun trackHeaderOrigin(position: Double, direction: TimelineDirection): LayoutPoint =
        TimelineClusterHelper.trackHeaderOrigin(position, direction)

    fun trackAtPoint(
        point: LayoutPoint,
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
    ): TrackInfo? {
        val perp = if (direction == TimelineDirection.HORIZONTAL) point.y else point.x
        return TimelineClusterHelper.trackAtPerp(perp, nodes, tracks, direction)
    }

    fun clusterRootId(
        nodeId: String,
        nodes: List<NodeInfo>,
        hiddenNodes: List<NodeInfo> = emptyList(),
    ): String? =
        TimelineClusterHelper.clusterRootId(
            nodeId,
            TimelineClusterHelper.buildAllNodes(nodes, hiddenNodes),
        )

    fun projectedBoardPoints(
        scene: Scene,
        today: LocalDate = LocalDate.now(),
    ): Map<String, LayoutPoint> {
        val canvas = scene.canvases.find { it.id == scene.canvas }
        return if (canvas?.narrative == Narrative.TIMELINE) {
            timelinePoints(
                nodes = scene.nodes,
                resizing = null,
                tracks = scene.tracks,
                direction = canvas.direction,
                hiddenNodes = scene.hiddenNodes,
                today = today,
            )
        } else {
            scene.nodes.associate { it.id to it.point }
        }
    }

    internal fun worldToRelativeLayout(
        nodes: List<NodeInfo>,
        hiddenNodes: List<NodeInfo>,
        projection: TimelineCanvasProjection,
        moved: List<LayoutNode>,
    ): List<LayoutNode>? {
        val allById = TimelineClusterHelper.buildAllNodes(nodes, hiddenNodes)
        val relative = moved.mapNotNull { item ->
            val node = allById[item.id]
            val rootId = TimelineClusterHelper.clusterRootId(item.id, allById)
            val relPoint = rootId?.let { projection.relativePoint(it, item.point) }
            if (
                node != null &&
                    relPoint != null &&
                    LocalCollisionSolver.validPoint(relPoint, node.displayGeometry)
            ) {
                LayoutNode(item.id, relPoint, item.pinned)
            } else {
                null
            }
        }
        return if (moved.isEmpty()) emptyList() else relative.takeIf { it.size == moved.size }
    }

    fun resolveDrag(
        nodes: List<NodeInfo>,
        nodeId: String,
        targetOrigin: LayoutPoint,
        tracks: List<TrackInfo> = emptyList(),
        direction: TimelineDirection? = null,
        hiddenNodes: List<NodeInfo> = emptyList(),
        today: LocalDate = LocalDate.now(),
    ): TimelineDragOutcome {
        val target = nodes.find { it.id == nodeId } ?: return TimelineDragOutcome.Unchanged
        return when {
            target.pinned -> TimelineDragOutcome.Blocked("节点已锁定拖动")
            direction != null && target.parent != null ->
                resolveFreeChildDrag(
                    nodes,
                    target,
                    targetOrigin,
                    tracks,
                    direction,
                    hiddenNodes,
                    today,
                )
            target.event == null -> TimelineDragOutcome.Rejected("请先为时间线事件设置日期")
            else ->
                evaluateGroupDrag(
                    nodes,
                    target,
                    targetOrigin,
                    tracks,
                    direction,
                    hiddenNodes,
                    today,
                )
        }
    }

    fun previewFreeChildDrag(
        nodes: List<NodeInfo>,
        nodeId: String,
        targetOrigin: LayoutPoint,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo> = emptyList(),
        today: LocalDate = LocalDate.now(),
    ): Map<String, LayoutPoint> =
        com.dian.model.previewFreeChildDrag(
            nodes = nodes,
            nodeId = nodeId,
            targetOrigin = targetOrigin,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
}

internal fun projectLegacyVertical(
    nodes: List<NodeInfo>,
    resizing: Pair<String, NodeGeometry>?,
): Map<String, LayoutPoint> {
    val points = LinkedHashMap<String, LayoutPoint>(nodes.size)
    var cursorY = 0.0
    var previousSegment: String? = null
    nodes.forEachIndexed { index, node ->
        val size = if (resizing?.first == node.id) resizing.second else node.displayGeometry
        if (index > 0) {
            val segmentBreak =
                if (node.segment != null && node.segment != previousSegment) {
                    TimelineLayout.SEGMENT_EXTRA_GAP
                } else {
                    0.0
                }
            cursorY += TimelineLayout.VERTICAL_GAP + segmentBreak
        }
        points[node.id] = LayoutPoint(-size.width / 2.0, cursorY)
        cursorY += size.height
        previousSegment = node.segment
    }
    return points
}

internal fun resolveFreeChildDrag(
    nodes: List<NodeInfo>,
    target: NodeInfo,
    targetOrigin: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate = LocalDate.now(),
): TimelineDragOutcome =
    resolvePostProjectedFreeChildDrag(
            nodes = nodes,
            target = target,
            targetOrigin = targetOrigin,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
        .first

internal fun previewFreeChildDrag(
    nodes: List<NodeInfo>,
    nodeId: String,
    targetOrigin: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate = LocalDate.now(),
): Map<String, LayoutPoint> {
    val target = nodes.find { it.id == nodeId }
    val movable = target != null && !target.pinned && target.parent != null
    return if (!movable) {
        emptyMap()
    } else {
        resolvePostProjectedFreeChildDrag(
                nodes = nodes,
                target = checkNotNull(target),
                targetOrigin = targetOrigin,
                tracks = tracks,
                direction = direction,
                hiddenNodes = hiddenNodes,
                today = today,
            )
            .second
            .orEmpty()
    }
}

internal fun evaluateGroupDrag(
    nodes: List<NodeInfo>,
    target: NodeInfo,
    targetOrigin: LayoutPoint,
    tracks: List<TrackInfo>,
    direction: TimelineDirection?,
    hiddenNodes: List<NodeInfo>,
    today: LocalDate = LocalDate.now(),
): TimelineDragOutcome {
    val targetTrack = if (direction == null) null else target.derivedTrack ?: target.track
    val scoped =
        if (direction == null) nodes
        else nodes.filter { it.parent == null && (it.derivedTrack ?: it.track) == targetTrack }
    val points =
        TimelineLayout.timelinePoints(
            nodes = nodes,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    val horizontal = direction == TimelineDirection.HORIZONTAL
    val dropCenter =
        if (horizontal) targetOrigin.x + target.displayGeometry.width / 2.0
        else targetOrigin.y + target.displayGeometry.height / 2.0
    val centerById = scoped.associate {
        val origin = points.getValue(it.id)
        val coord =
            if (horizontal) origin.x + it.displayGeometry.width / 2.0
            else origin.y + it.displayGeometry.height / 2.0
        it.id to coord
    }
    val targetIndex = scoped.indexOfFirst { it.id == target.id }
    val event = requireNotNull(target.event)
    val crossed =
        (0 until targetIndex).any { idx ->
            scoped[idx].event != event && dropCenter < centerById.getValue(scoped[idx].id)
        } ||
            (targetIndex + 1 until scoped.size).any { idx ->
                scoped[idx].event != event && dropCenter > centerById.getValue(scoped[idx].id)
            }
    return if (crossed) {
        TimelineDragOutcome.Rejected("时间线仅支持同一日期时间组内拖动排序；修改日期或时间请使用事件选择器")
    } else {
        val group = scoped.filter { it.event == event }
        val reordered = reorderGroup(group, target.id, dropCenter, centerById)
        if (reordered == group.map { it.id }) TimelineDragOutcome.Unchanged
        else TimelineDragOutcome.Reorder(event, reordered, targetTrack)
    }
}

private fun reorderGroup(
    group: List<NodeInfo>,
    movingId: String,
    dropCenter: Double,
    centerById: Map<String, Double>,
): List<String> {
    val remaining = group.filter { it.id != movingId }
    val insertion = remaining.indexOfFirst { dropCenter < centerById.getValue(it.id) }
    val slot = if (insertion < 0) remaining.size else insertion
    return remaining.map { it.id }.toMutableList().apply { add(slot, movingId) }
}
