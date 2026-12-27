package com.dian.model

import java.time.LocalDate
import kotlin.math.abs

/** Result of evaluating a perpendicular track drag on a multitrack timeline. */
sealed interface TrackDragOutcome {
    data object Unchanged : TrackDragOutcome

    data class Rejected(val reason: String) : TrackDragOutcome

    data class Moved(val tracks: List<Pair<String, Double>>) : TrackDragOutcome
}

internal data class ClusterBounds(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double,
)

internal object TimelineClusterHelper {
    const val TRACK_HEADER_WIDTH = 148.0
    const val TRACK_HEADER_HEIGHT = 36.0
    const val TRACK_HEADER_GAP = 24.0
    const val DEFAULT_TRACK_HALF_BELT = 80.0
    const val DEFAULT_TRACK_STEP = 240.0
    private const val TRACK_HIT_MARGIN = 24.0

    fun clusterRootId(nodeId: String, byId: Map<String, NodeInfo>): String? {
        val seen = HashSet<String>()
        var current: NodeInfo? = byId[nodeId]
        while (current != null && seen.add(current.id)) {
            val parentId = current.parent ?: return current.id
            current = byId[parentId]
        }
        return null
    }

    fun groupByClusterRoot(allNodes: Map<String, NodeInfo>): Map<String, List<NodeInfo>> {
        val grouped = LinkedHashMap<String, MutableList<NodeInfo>>()
        allNodes.values.forEach { node ->
            if (node.parent != null) {
                val rootId = clusterRootId(node.id, allNodes)
                if (rootId != null) grouped.getOrPut(rootId) { ArrayList() }.add(node)
            }
        }
        return grouped
    }

    fun clusterBounds(
        root: NodeInfo,
        descendants: List<NodeInfo>,
        resizing: Pair<String, NodeGeometry>?,
    ): ClusterBounds {
        val rootSize = if (resizing?.first == root.id) resizing.second else root.displayGeometry
        var minX = 0.0
        var minY = 0.0
        var maxX = rootSize.width
        var maxY = rootSize.height
        descendants.forEach { desc ->
            val old = desc.displayGeometry
            val size = if (resizing?.first == desc.id) resizing.second else old
            val x0 = desc.point.x + (old.width - size.width) / 2.0
            val y0 = desc.point.y + (old.height - size.height) / 2.0
            minX = minOf(minX, x0)
            minY = minOf(minY, y0)
            maxX = maxOf(maxX, x0 + size.width)
            maxY = maxOf(maxY, y0 + size.height)
        }
        return ClusterBounds(minX, minY, maxX, maxY)
    }

    fun trackSafeBelts(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo>,
        resizing: Pair<String, NodeGeometry>?,
    ): Map<String, Pair<Double, Double>> {
        val allById = buildAllNodes(nodes, hiddenNodes)
        val childrenByRoot = groupByClusterRoot(allById)
        val belts = LinkedHashMap<String, Pair<Double, Double>>(tracks.size)
        tracks.forEach { track ->
            belts[track.id] = Double.POSITIVE_INFINITY to Double.NEGATIVE_INFINITY
        }
        nodes
            .filter { it.parent == null }
            .forEach { root ->
                val trackId = root.derivedTrack ?: root.track ?: return@forEach
                val rootSize =
                    if (resizing?.first == root.id) resizing.second else root.displayGeometry
                val bounds = clusterBounds(root, childrenByRoot[root.id].orEmpty(), resizing)
                val (low, high) =
                    if (direction == TimelineDirection.HORIZONTAL) {
                        (bounds.minY - rootSize.height / 2.0) to
                            (bounds.maxY - rootSize.height / 2.0)
                    } else {
                        (bounds.minX - rootSize.width / 2.0) to (bounds.maxX - rootSize.width / 2.0)
                    }
                val prev = belts[trackId] ?: (Double.POSITIVE_INFINITY to Double.NEGATIVE_INFINITY)
                belts[trackId] = minOf(prev.first, low) to maxOf(prev.second, high)
            }
        return belts.mapValues { (_, pair) ->
            if (pair.first.isInfinite()) -DEFAULT_TRACK_HALF_BELT to DEFAULT_TRACK_HALF_BELT
            else pair
        }
    }

    fun resolveTrackDrag(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        trackId: String,
        targetPosition: Double,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo>,
        gap: Double,
        today: LocalDate = LocalDate.now(),
    ): TrackDragOutcome =
        TimelineTrackCollision.resolveTrackDrag2d(
            nodes = nodes,
            tracks = tracks,
            trackId = trackId,
            targetPosition = targetPosition,
            direction = direction,
            hiddenNodes = hiddenNodes,
            gap = gap,
            today = today,
        )

    fun buildAllNodes(nodes: List<NodeInfo>, hiddenNodes: List<NodeInfo>): Map<String, NodeInfo> {
        val map = LinkedHashMap<String, NodeInfo>(nodes.size + hiddenNodes.size)
        hiddenNodes.forEach { map[it.id] = it }
        nodes.forEach { map[it.id] = it }
        return map
    }

    fun trackHeaderOrigin(position: Double, direction: TimelineDirection): LayoutPoint =
        if (direction == TimelineDirection.HORIZONTAL) {
            LayoutPoint(
                -TRACK_HEADER_GAP - TRACK_HEADER_WIDTH,
                position - TRACK_HEADER_HEIGHT / 2.0,
            )
        } else {
            LayoutPoint(
                position - TRACK_HEADER_WIDTH / 2.0,
                -TRACK_HEADER_GAP - TRACK_HEADER_HEIGHT,
            )
        }

    fun trackAtPerp(
        perpCoord: Double,
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
    ): TrackInfo? {
        if (tracks.isEmpty()) return null
        val mainBelts = computeMainBelts(nodes, tracks, direction, null)
        val axisStrip =
            if (direction == TimelineDirection.HORIZONTAL) {
                TimelineTrackAxis.AXIS_STRIP_HORIZONTAL_HEIGHT
            } else {
                TimelineTrackAxis.AXIS_STRIP_VERTICAL_WIDTH
            }
        val sorted = tracks.sortedWith(trackPositionOrder)
        val matches = sorted.filterIndexed { idx, track ->
            val belt = mainBelts.getValue(track.id)
            val rawLow = track.position + belt.low - axisStrip - TRACK_HIT_MARGIN
            val rawHigh = track.position + belt.high + TRACK_HIT_MARGIN
            val leftBoundary =
                if (idx > 0) {
                    val prev = sorted[idx - 1]
                    val prevHigh = prev.position + mainBelts.getValue(prev.id).high
                    (prevHigh + (track.position + belt.low)) / 2.0
                } else {
                    Double.NEGATIVE_INFINITY
                }
            val rightBoundary =
                if (idx < sorted.lastIndex) {
                    val next = sorted[idx + 1]
                    val nextLow = next.position + mainBelts.getValue(next.id).low
                    ((track.position + belt.high) + nextLow) / 2.0
                } else {
                    Double.POSITIVE_INFINITY
                }
            val low = maxOf(rawLow, leftBoundary)
            val high = minOf(rawHigh, rightBoundary)
            val withinHigh =
                if (idx < sorted.lastIndex && rawHigh > rightBoundary) perpCoord < high
                else perpCoord <= high
            perpCoord >= low && withinHigh
        }
        return matches.minByOrNull { abs(perpCoord - it.position) }
    }
}

internal fun withinCoordinateLimit(value: Double): Boolean =
    value.isFinite() && abs(value) <= LocalCollisionSolver.MAX_COORDINATE

internal fun freeChildCandidates(
    parentOrigin: LayoutPoint,
    parentSize: NodeGeometry,
    childSize: NodeGeometry,
    gap: Double,
): List<LayoutPoint> {
    val rightX = parentOrigin.x + parentSize.width + gap
    val leftX = parentOrigin.x - childSize.width - gap
    val belowY = parentOrigin.y + parentSize.height + gap
    val aboveY = parentOrigin.y - childSize.height - gap
    val stepX = childSize.width + gap
    val stepY = childSize.height + gap
    return listOf(
        LayoutPoint(rightX, parentOrigin.y),
        LayoutPoint(leftX, parentOrigin.y),
        LayoutPoint(parentOrigin.x, belowY),
        LayoutPoint(parentOrigin.x, aboveY),
        LayoutPoint(rightX, belowY),
        LayoutPoint(leftX, belowY),
        LayoutPoint(rightX + stepX, parentOrigin.y),
        LayoutPoint(leftX - stepX, parentOrigin.y),
        LayoutPoint(parentOrigin.x, belowY + stepY),
    )
}

internal fun childCenterCandidates(
    origin: LayoutPoint,
    dimensions: NodeGeometry,
    gap: Double,
    step: Double,
    slots: Int,
): List<LayoutPoint> {
    val halfNode = step / 2.0 - gap / 2.0
    val rightX = origin.x + dimensions.width + gap + halfNode
    val leftX = origin.x - gap - halfNode
    val centerX = origin.x + dimensions.width / 2.0
    val centerY = origin.y + dimensions.height / 2.0
    val belowY = origin.y + dimensions.height + gap + halfNode
    val aboveY = origin.y - gap - halfNode
    return buildList {
        add(LayoutPoint(rightX, centerY))
        add(LayoutPoint(leftX, centerY))
        add(LayoutPoint(centerX, belowY))
        add(LayoutPoint(centerX, aboveY))
        for (slot in 1 until slots) {
            add(LayoutPoint(rightX, centerY + slot * step))
            add(LayoutPoint(leftX, centerY + slot * step))
        }
    }
}
