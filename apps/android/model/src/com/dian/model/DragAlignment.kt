package com.dian.model

import kotlin.math.abs

private const val SNAP_DP = 5.0
private const val NEAR_DP = 144.0
private const val SLOW_DP_S = 100.0
private const val FAST_DP_S = 800.0

data class AlignmentGuide(val from: LayoutPoint, val to: LayoutPoint)

data class AlignedDrag(val delta: LayoutPoint, val guides: List<AlignmentGuide>)

private data class Span(val start: Double, val end: Double) {
    val center = (start + end) / 2

    fun shifted(delta: Double) = Span(start + delta, end + delta)

    fun near(other: Span, limit: Double) = start <= other.end + limit && end >= other.start - limit
}

private data class Bounds(val x: Span, val y: Span)

private class AxisMatch(private val source: Span, private val cross: Span, tolerance: Double) {
    private var best = tolerance
    var correction = 0.0
        private set

    var guide: AlignmentGuide? = null
        private set

    fun consider(target: Span, extent: Span, vertical: Boolean) {
        compare(source.center, target.center, extent, vertical)
        compare(source.start, target.start, extent, vertical)
        compare(source.end, target.end, extent, vertical)
    }

    private fun compare(a: Double, b: Double, extent: Span, vertical: Boolean) {
        if (abs(b - a) >= best) return
        correction = b - a
        best = abs(correction)
        fun point(value: Double) = if (vertical) LayoutPoint(b, value) else LayoutPoint(value, b)
        guide =
            AlignmentGuide(
                point(minOf(cross.start, extent.start)),
                point(maxOf(cross.end, extent.end)),
            )
    }
}

/** One immutable baseline per gesture. A correction is never added to the next raw sample. */
class DragAlignment
private constructor(
    private val group: Bounds,
    private val neighbors: List<Bounds>,
) {
    fun resolve(raw: LayoutPoint, zoom: Double, speedDp: Double): AlignedDrag {
        val strength = ((FAST_DP_S - speedDp) / (FAST_DP_S - SLOW_DP_S)).coerceIn(0.0, 1.0)
        val tolerance = SNAP_DP * strength / zoom
        val x = group.x.shifted(raw.x)
        val y = group.y.shifted(raw.y)
        val horizontal = AxisMatch(x, y, tolerance)
        val vertical = AxisMatch(y, x, tolerance)
        val range = NEAR_DP / zoom
        for (other in neighbors) {
            if (!x.near(other.x, range) || !y.near(other.y, range)) continue
            horizontal.consider(other.x, other.y, true)
            vertical.consider(other.y, other.x, false)
        }
        val delta = LayoutPoint(raw.x + horizontal.correction, raw.y + vertical.correction)
        val blocked =
            delta != raw &&
                neighbors.any { other ->
                    x.near(other.x, LocalCollisionSolver.DEFAULT_GAP + tolerance) &&
                        y.near(other.y, LocalCollisionSolver.DEFAULT_GAP + tolerance) &&
                        intersects(delta, other)
                }
        return if (blocked) AlignedDrag(raw, emptyList())
        else AlignedDrag(delta, listOfNotNull(horizontal.guide, vertical.guide))
    }

    private fun intersects(delta: LayoutPoint, other: Bounds): Boolean {
        val gap = LocalCollisionSolver.DEFAULT_GAP
        return group.x.shifted(delta.x).near(other.x, gap) &&
            group.y.shifted(delta.y).near(other.y, gap)
    }

    companion object {
        fun begin(scene: Scene, ids: Set<String>): DragAlignment? {
            val moving = scene.nodes.filter { it.id in ids }
            val mindmap =
                scene.canvases.any { it.id == scene.canvas && it.narrative == Narrative.MINDMAP }
            val valid = moving.isNotEmpty() && moving.size == ids.size && moving.none { it.pinned }
            if (!mindmap || !valid || ids.any { it in scene.unsupportedCoordinates }) return null
            val bounds =
                Bounds(
                    Span(
                        moving.minOf { it.point.x },
                        moving.maxOf { it.point.x + it.displayGeometry.width },
                    ),
                    Span(
                        moving.minOf { it.point.y },
                        moving.maxOf { it.point.y + it.displayGeometry.height },
                    ),
                )
            val neighbors =
                scene.nodes.mapNotNull { node ->
                    if (node.id in ids || node.id in scene.unsupportedCoordinates) null
                    else
                        Bounds(
                            Span(node.point.x, node.point.x + node.displayGeometry.width),
                            Span(node.point.y, node.point.y + node.displayGeometry.height),
                        )
                }
            return DragAlignment(bounds, neighbors)
        }
    }
}
