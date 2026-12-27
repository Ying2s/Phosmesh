package com.dian.model

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.hypot

data class TrackMainBelt(val low: Double, val high: Double)

sealed interface TimelineAxisItem {
    val start: Double
    val end: Double

    data class DateGroup(
        val day: String,
        val parsedDay: LocalDate?,
        override val start: Double,
        override val end: Double,
        val anchor: Double,
        val isToday: Boolean,
        val occurrenceIds: List<String>,
    ) : TimelineAxisItem

    data class TodayAnchor(
        val day: LocalDate,
        override val start: Double,
        override val end: Double,
        val center: Double,
    ) : TimelineAxisItem

    data class FutureDayTick(
        val day: LocalDate,
        override val start: Double,
        override val end: Double,
        val center: Double,
    ) : TimelineAxisItem

    data class CollapsedFutureGap(
        val startDay: LocalDate,
        val endDay: LocalDate,
        val emptyDays: Long,
        override val start: Double,
        override val end: Double,
        val center: Double,
    ) : TimelineAxisItem
}

data class TrackAxisProjection(
    val trackId: String,
    val position: Double,
    val mainBelt: TrackMainBelt,
    val axialStart: Double,
    val axialEnd: Double,
    val todayAxial: Double,
    val todayCenter: LayoutPoint,
    val items: List<TimelineAxisItem>,
)

class TimelineCanvasProjection
internal constructor(
    val direction: TimelineDirection,
    val today: LocalDate,
    val points: Map<String, LayoutPoint>,
    val allPoints: Map<String, LayoutPoint>,
    val tracks: Map<String, TrackAxisProjection>,
    private val axialMappings: Map<String, TimelineAxialMapping>,
) {
    internal fun relativePoint(rootId: String, target: LayoutPoint): LayoutPoint? {
        val root = points[rootId] ?: return null
        val mapping = axialMappings[rootId]
        val dx = target.x - root.x
        val dy = target.y - root.y
        return when {
            mapping == null -> LayoutPoint(dx, dy)
            direction == TimelineDirection.HORIZONTAL ->
                LayoutPoint(mapping.unproject(target.x) - mapping.unproject(root.x), dy)
            else -> LayoutPoint(dx, mapping.unproject(target.y) - mapping.unproject(root.y))
        }
    }
}

/**
 * Single-source-of-truth per-track projection for multitrack timelines. Cards, built-in track date
 * axes, drag collision, hit-testing, and "回今天" focusing all consume these coordinates.
 */
object TimelineTrackAxis {
    const val FUTURE_DAY_STEP = 56.0
    const val FUTURE_COLLAPSE_THRESHOLD_DAYS = 60L
    const val COLLAPSED_GAP_EXTENT = 76.0
    const val TODAY_ANCHOR_EXTENT = 48.0
    const val FUTURE_GAP_EDGE_PAD = 14.0
    const val AXIS_STRIP_VERTICAL_WIDTH = 64.0
    const val AXIS_STRIP_HORIZONTAL_HEIGHT = 38.0
    const val MAX_TRACK_AXIAL_SPAN = 400_000.0

    fun trackMainBelts(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
        resizing: Pair<String, NodeGeometry>? = null,
    ): Map<String, TrackMainBelt> = computeMainBelts(nodes, tracks, direction, resizing)

    fun project(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo>,
        direction: TimelineDirection,
        hiddenNodes: List<NodeInfo> = emptyList(),
        resizing: Pair<String, NodeGeometry>? = null,
        trackPositions: Map<String, Double> = emptyMap(),
        today: LocalDate = LocalDate.now(),
    ): TimelineCanvasProjection =
        buildMultitrackProjection(
            nodes = nodes,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            resizing = resizing,
            trackPositions = trackPositions,
            today = today,
        )

    fun resolveTodayFocusPoint(
        projection: TimelineCanvasProjection,
        selectedNodeId: String?,
        activeStyleTrackId: String?,
        tracks: List<TrackInfo>,
        nodes: List<NodeInfo>,
    ): LayoutPoint? {
        val selectedTrack = selectedNodeId?.let { id ->
            nodes.find { it.id == id }?.let { it.derivedTrack ?: it.track }
        }
        val firstTrack = tracks.sortedWith(trackPositionOrder).firstOrNull()?.id
        val candidateTrack =
            listOfNotNull(selectedTrack, activeStyleTrackId, firstTrack).firstOrNull {
                it in projection.tracks
            } ?: projection.tracks.keys.firstOrNull()
        return candidateTrack?.let { projection.tracks[it]?.todayCenter }
    }

    fun computeMidnightPanCorrection(
        before: TimelineCanvasProjection,
        after: TimelineCanvasProjection,
        viewportCenterWorld: LayoutPoint,
        visibleNodeIds: Set<String>,
    ): LayoutPoint {
        val nodeDelta =
            closestSharedPointDelta(
                before.points,
                after.points,
                viewportCenterWorld,
                visibleNodeIds,
            )
        if (nodeDelta != null) return nodeDelta

        val beforeAnchors = axisAnchorMap(before)
        val afterAnchors = axisAnchorMap(after)
        return closestSharedPointDelta(
            beforeAnchors,
            afterAnchors,
            viewportCenterWorld,
            beforeAnchors.keys,
        ) ?: LayoutPoint(0.0, 0.0)
    }
}

internal fun closestSharedPointDelta(
    before: Map<String, LayoutPoint>,
    after: Map<String, LayoutPoint>,
    target: LayoutPoint,
    allowedKeys: Set<String>,
): LayoutPoint? {
    var bestKey: String? = null
    var bestDist = Double.POSITIVE_INFINITY
    for (key in allowedKeys) {
        val b = before[key]
        if (b != null && key in after) {
            val dist = hypot(b.x - target.x, b.y - target.y)
            if (dist < bestDist) {
                bestDist = dist
                bestKey = key
            }
        }
    }
    return bestKey?.let { key ->
        val b = before.getValue(key)
        val a = after.getValue(key)
        LayoutPoint(a.x - b.x, a.y - b.y)
    }
}

internal fun axisAnchorMap(projection: TimelineCanvasProjection): Map<String, LayoutPoint> {
    val map = LinkedHashMap<String, LayoutPoint>()
    projection.tracks.values.forEach { track ->
        track.items.forEach { item ->
            val axial =
                when (item) {
                    is TimelineAxisItem.DateGroup -> item.anchor
                    is TimelineAxisItem.TodayAnchor -> item.center
                    is TimelineAxisItem.FutureDayTick -> item.center
                    is TimelineAxisItem.CollapsedFutureGap -> item.center
                }
            val key =
                when (item) {
                    is TimelineAxisItem.DateGroup -> "${track.trackId}|day|${item.day}"
                    is TimelineAxisItem.TodayAnchor -> "${track.trackId}|today|${item.day}"
                    is TimelineAxisItem.FutureDayTick -> "${track.trackId}|future|${item.day}"
                    is TimelineAxisItem.CollapsedFutureGap ->
                        "${track.trackId}|gap|${item.startDay}"
                }
            map[key] =
                if (projection.direction == TimelineDirection.HORIZONTAL) {
                    LayoutPoint(axial, track.position)
                } else {
                    LayoutPoint(track.position, axial)
                }
        }
        val extraKey = "${track.trackId}|today_center|${abs(track.todayAxial)}"
        map[extraKey] = track.todayCenter
    }
    return map
}
