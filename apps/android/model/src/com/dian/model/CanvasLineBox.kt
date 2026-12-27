package com.dian.model

import kotlin.math.abs

/** Only a deliberate choice in the candidate dialog may remove a crossed stroke. */
internal fun Scene.linesInBox(
    positions: Map<String, LayoutPoint>,
    first: LayoutPoint,
    last: LayoutPoint,
): List<CanvasHit> {
    val center = LayoutPoint((first.x + last.x) / 2, (first.y + last.y) / 2)
    val halfW = abs(first.x - last.x) / 2
    val halfH = abs(first.y - last.y) / 2
    fun crosses(a: LayoutPoint, b: LayoutPoint): Boolean {
        val dx = b.x - a.x
        val dy = b.y - a.y
        return abs((a.x + b.x) / 2 - center.x) <= halfW + abs(dx) / 2 &&
            abs((a.y + b.y) / 2 - center.y) <= halfH + abs(dy) / 2 &&
            abs(dx * (a.y - center.y) - dy * (a.x - center.x)) <= halfW * abs(dy) + halfH * abs(dx)
    }
    val routes = AssociationRoutes(routeShapes(positions), relations)
    return buildList {
        for (link in relations) {
            val vertices = routes.path(link)?.vertices ?: continue
            if ((1..vertices.lastIndex).any { crosses(vertices[it - 1], vertices[it]) }) {
                add(CanvasHit(HitKind.RELATION, link.edge.from, link.edge.to, link.id))
            }
        }
        for (line in freeLines) if (crosses(line.start, line.end)) add(line.hit())
    }
}
