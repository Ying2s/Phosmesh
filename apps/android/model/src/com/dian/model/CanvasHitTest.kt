package com.dian.model

import kotlin.math.hypot

fun Scene.canvasHits(
    point: LayoutPoint,
    points: Map<String, LayoutPoint>,
    tolerance: Double,
): List<CanvasHit> {
    require(tolerance.isFinite() && tolerance >= 0.0)
    val shapes = routeShapes(points)
    val hits =
        shapes.filterValues { it.contains(point) }.keys.map { CanvasHit(HitKind.NODE, it, it) }
    val edges =
        parents.map { CanvasHit(HitKind.PARENT, it.from, it.to) } +
            timechain.map { CanvasHit(HitKind.TIME, it.from, it.to) }
    val mindmap = isMindmap
    val structuralHits = edges.filter { edge ->
        val from = shapes[edge.from]
        val to = shapes[edge.to]
        from != null &&
            to != null &&
            if (mindmap && edge.kind == HitKind.PARENT) {
                mindmapBranchPath(from, to).zipWithNext().any { (a, b) ->
                    segmentDistance(point, a, b) <= tolerance
                }
            } else {
                val a = from.boundaryToward(to.center)
                val b = to.boundaryToward(from.center)
                a != null && b != null && segmentDistance(point, a, b) <= tolerance
            }
    }
    val routes = AssociationRoutes(shapes, relations)
    val associationHits = relations.mapNotNull { link ->
        val path = routes.path(link)
        if (path?.hits(point, tolerance) == true)
            CanvasHit(HitKind.RELATION, link.edge.from, link.edge.to, link.id)
        else null
    }
    val freeHits =
        if (hits.isEmpty()) {
            freeLines.mapNotNull { line ->
                if (segmentDistance(point, line.start, line.end) <= tolerance) line.hit() else null
            }
        } else emptyList()
    return hits + structuralHits + associationHits + freeHits
}

internal fun segmentFraction(point: LayoutPoint, a: LayoutPoint, b: LayoutPoint): Double {
    val x = b.x - a.x
    val y = b.y - a.y
    val length = x * x + y * y
    return if (length == 0.0) 0.0
    else (((point.x - a.x) * x + (point.y - a.y) * y) / length).coerceIn(0.0, 1.0)
}

fun segmentDistance(point: LayoutPoint, a: LayoutPoint, b: LayoutPoint): Double {
    val t = segmentFraction(point, a, b)
    return hypot(point.x - a.x - (b.x - a.x) * t, point.y - a.y - (b.y - a.y) * t)
}
