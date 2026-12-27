package com.dian.model

import java.time.LocalDate
import kotlin.math.abs

private const val POSITION_EPSILON = 1e-6
private const val RELAX_ITER_MULTIPLIER = 4
private const val RELAX_BASE_ITERS = 32

private data class ForbiddenInterval(val low: Double, val high: Double)

private data class ForbiddenViolation(
    val leftIdx: Int,
    val rightIdx: Int,
    val interval: ForbiddenInterval,
)

private data class TrackCardBox(
    val axialMin: Double,
    val axialMax: Double,
    val perpMinRel: Double,
    val perpMaxRel: Double,
)

private data class TrackCollider(
    val track: TrackInfo,
    val mainBelt: TrackMainBelt,
    val cards: List<TrackCardBox>,
)

/**
 * Resolves multitrack drag collision using exact 2D card boxes (including collapsed descendants) so
 * staggered-date free children allow adjacent tracks to move closer while axially overlapping cards
 * or main lanes push safely within coordinate bounds.
 */
internal object TimelineTrackCollision {
    fun resolveTrackDrag2d(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        trackId: String,
        targetPosition: Double,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo>,
        gap: Double,
        today: LocalDate,
    ): TrackDragOutcome {
        val validationError = validateInput(tracks, trackId, targetPosition, gap)
        return if (validationError != null) {
            TrackDragOutcome.Rejected(validationError)
        } else {
            val projection =
                TimelineTrackAxis.project(
                    nodes,
                    tracks,
                    direction,
                    hiddenNodes,
                    null,
                    emptyMap(),
                    today,
                )
            val colliders = buildColliders(tracks, nodes, hiddenNodes, direction, projection)
            val draggedCollider = colliders.first { it.track.id == trackId }
            if (!withinBounds(draggedCollider, targetPosition)) {
                TrackDragOutcome.Rejected("轨道位置超出允许范围")
            } else {
                solveTrackLayoutOutcome(colliders, trackId, targetPosition, direction, gap)
            }
        }
    }

    private fun solveTrackLayoutOutcome(
        colliders: List<TrackCollider>,
        trackId: String,
        targetPosition: Double,
        direction: TimelineDirection,
        gap: Double,
    ): TrackDragOutcome {
        val ordered = colliders.sortedWith { left, right ->
            trackPositionOrder.compare(left.track, right.track)
        }
        val k = ordered.indexOfFirst { it.track.id == trackId }
        val nextPositions = DoubleArray(ordered.size) { ordered[it].track.position }
        nextPositions[k] = targetPosition
        val converged = solveTrackRelaxation(ordered, k, nextPositions, direction, gap)

        val outOfBounds =
            ordered.indices.any { idx -> !withinBounds(ordered[idx], nextPositions[idx]) }
        val changed =
            ordered.indices.mapNotNull { idx ->
                val next = nextPositions[idx]
                if (abs(next - ordered[idx].track.position) > POSITION_EPSILON) {
                    ordered[idx].track.id to next
                } else {
                    null
                }
            }
        return when {
            !converged || outOfBounds -> TrackDragOutcome.Rejected("轨道或节点位置超出允许范围")
            changed.isEmpty() -> TrackDragOutcome.Unchanged
            else -> TrackDragOutcome.Moved(changed)
        }
    }

    private fun validateInput(
        tracks: List<TrackInfo>,
        trackId: String,
        targetPosition: Double,
        gap: Double,
    ): String? =
        when {
            !gap.isFinite() || gap < 0.0 -> "轨道安全间距无效"
            tracks.none { it.id == trackId } -> "未找到要拖动的轨道"
            !withinCoordinateLimit(targetPosition) -> "轨道位置超出允许范围"
            tracks.any { !withinCoordinateLimit(it.position) } -> "存在无效轨道位置"
            else -> null
        }

    private fun buildColliders(
        tracks: List<TrackInfo>,
        nodes: List<NodeInfo>,
        hiddenNodes: List<NodeInfo>,
        direction: TimelineDirection,
        projection: TimelineCanvasProjection,
    ): List<TrackCollider> {
        val allById = TimelineClusterHelper.buildAllNodes(nodes, hiddenNodes)
        val cardsByTrack = HashMap<String, MutableList<TrackCardBox>>(tracks.size)
        tracks.forEach { cardsByTrack[it.id] = ArrayList() }
        val rootTrackById =
            nodes.filter { it.parent == null }.associate { it.id to (it.derivedTrack ?: it.track) }
        val trackPosById = tracks.associate { it.id to it.position }

        allById.values.forEach { node ->
            val rootId = TimelineClusterHelper.clusterRootId(node.id, allById)
            val trackId = rootId?.let { rootTrackById[it] } ?: node.derivedTrack ?: node.track
            val trackPos = trackId?.let { trackPosById[it] } ?: return@forEach
            val origin = projection.allPoints[node.id] ?: return@forEach
            val geom = node.displayGeometry
            val box =
                if (direction == TimelineDirection.HORIZONTAL) {
                    TrackCardBox(
                        axialMin = origin.x,
                        axialMax = origin.x + geom.width,
                        perpMinRel = origin.y - trackPos,
                        perpMaxRel = origin.y + geom.height - trackPos,
                    )
                } else {
                    TrackCardBox(
                        axialMin = origin.y,
                        axialMax = origin.y + geom.height,
                        perpMinRel = origin.x - trackPos,
                        perpMaxRel = origin.x + geom.width - trackPos,
                    )
                }
            cardsByTrack[trackId]?.add(box)
        }
        return tracks.map { track ->
            val mainBelt =
                projection.tracks[track.id]?.mainBelt
                    ?: TrackMainBelt(
                        -TimelineClusterHelper.DEFAULT_TRACK_HALF_BELT,
                        TimelineClusterHelper.DEFAULT_TRACK_HALF_BELT,
                    )
            TrackCollider(track, mainBelt, cardsByTrack[track.id].orEmpty())
        }
    }

    private fun buildForbiddenIntervals(
        left: TrackCollider,
        right: TrackCollider,
        direction: TimelineDirection,
        gap: Double,
    ): List<ForbiddenInterval> {
        val headerSpan =
            if (direction == TimelineDirection.HORIZONTAL) TimelineClusterHelper.TRACK_HEADER_HEIGHT
            else TimelineClusterHelper.TRACK_HEADER_WIDTH
        val mainSep = maxOf(left.mainBelt.high - right.mainBelt.low + gap, headerSpan + gap)
        val raw = ArrayList<ForbiddenInterval>()
        raw.add(ForbiddenInterval(Double.NEGATIVE_INFINITY, mainSep))
        for (a in left.cards) {
            for (b in right.cards) {
                val axialOverlap = a.axialMax + gap > b.axialMin && b.axialMax + gap > a.axialMin
                if (axialOverlap) {
                    val low = a.perpMinRel - b.perpMaxRel - gap
                    val high = a.perpMaxRel - b.perpMinRel + gap
                    if (low < high) raw.add(ForbiddenInterval(low, high))
                }
            }
        }
        val sorted = raw.sortedWith(compareBy(ForbiddenInterval::low, ForbiddenInterval::high))
        val merged = ArrayList<ForbiddenInterval>(sorted.size)
        for (interval in sorted) {
            val prev = merged.lastOrNull()
            if (prev == null || interval.low > prev.high + POSITION_EPSILON) {
                merged.add(interval)
            } else {
                merged[merged.lastIndex] =
                    ForbiddenInterval(prev.low, maxOf(prev.high, interval.high))
            }
        }
        return merged
    }

    private fun solveTrackRelaxation(
        ordered: List<TrackCollider>,
        dragIdx: Int,
        positions: DoubleArray,
        direction: TimelineDirection,
        gap: Double,
    ): Boolean {
        val count = ordered.size
        val table =
            Array(count) { i ->
                Array(count) { j ->
                    if (i < j) buildForbiddenIntervals(ordered[i], ordered[j], direction, gap)
                    else emptyList()
                }
            }
        val moved = BooleanArray(count)
        moved[dragIdx] = true
        val maxIters = count * count * RELAX_ITER_MULTIPLIER + RELAX_BASE_ITERS
        var iter = 0
        var done = false
        while (iter < maxIters && !done) {
            val violation = findActiveViolation(count, positions, moved, table)
            if (violation == null) {
                done = true
            } else {
                applyViolationPush(violation, dragIdx, positions, moved)
                iter++
            }
        }
        return findActiveViolation(count, positions, moved, table) == null
    }

    private fun findActiveViolation(
        count: Int,
        positions: DoubleArray,
        moved: BooleanArray,
        table: Array<Array<List<ForbiddenInterval>>>,
    ): ForbiddenViolation? {
        for (i in 0 until count) {
            for (j in i + 1 until count) {
                if (!moved[i] && !moved[j]) continue
                val d = positions[j] - positions[i]
                for (interval in table[i][j]) {
                    if (
                        d > interval.low + POSITION_EPSILON && d < interval.high - POSITION_EPSILON
                    ) {
                        return ForbiddenViolation(i, j, interval)
                    }
                }
            }
        }
        return null
    }

    private fun applyViolationPush(
        violation: ForbiddenViolation,
        dragIdx: Int,
        positions: DoubleArray,
        moved: BooleanArray,
    ) {
        val i = violation.leftIdx
        val j = violation.rightIdx
        val moveRight =
            when {
                i == dragIdx -> true
                j == dragIdx -> false
                moved[i] && !moved[j] -> true
                moved[j] && !moved[i] -> false
                else -> abs(j - dragIdx) >= abs(i - dragIdx)
            }
        val interval = violation.interval
        if (moveRight) {
            val upperExit = positions[i] + interval.high
            val lowerExit = if (interval.low.isFinite()) positions[i] + interval.low else upperExit
            val pickLower =
                abs(lowerExit - positions[j]) < abs(upperExit - positions[j]) - POSITION_EPSILON
            positions[j] = if (pickLower) lowerExit else upperExit
            moved[j] = true
        } else {
            val lowerExit = positions[j] - interval.high
            val upperExit = if (interval.low.isFinite()) positions[j] - interval.low else lowerExit
            val pickUpper =
                abs(upperExit - positions[i]) < abs(lowerExit - positions[i]) - POSITION_EPSILON
            positions[i] = if (pickUpper) upperExit else lowerExit
            moved[i] = true
        }
    }

    private fun withinBounds(collider: TrackCollider, position: Double): Boolean {
        val laneOk =
            withinCoordinateLimit(position) &&
                withinCoordinateLimit(position + collider.mainBelt.low) &&
                withinCoordinateLimit(position + collider.mainBelt.high)
        val cardsOk =
            collider.cards.all { card ->
                withinCoordinateLimit(position + card.perpMinRel) &&
                    withinCoordinateLimit(position + card.perpMaxRel)
            }
        return laneOk && cardsOk
    }
}
