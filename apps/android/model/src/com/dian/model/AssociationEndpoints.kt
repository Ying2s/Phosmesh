package com.dian.model

import kotlin.math.hypot

class AssociationEndpoints
internal constructor(
    val selection: SelectedAssociation,
    val start: LayoutPoint,
    val end: LayoutPoint,
) {
    fun hit(point: LayoutPoint, radius: Double): LineEnd? {
        val first = hypot(point.x - start.x, point.y - start.y) <= radius
        val last = hypot(point.x - end.x, point.y - end.y) <= radius
        return when {
            first == last -> null
            first -> LineEnd.START
            else -> LineEnd.END
        }
    }
}

fun WorkspaceScreen.associationEndpoints(
    points: Map<String, LayoutPoint>,
    preview: CanvasLineEdit.SetAnchors? = null,
): AssociationEndpoints? {
    val selection =
        selectedAssociation()?.takeIf { canEditLines() || preview?.edge == it.hit.relation }
            ?: return null
    val current = requireNotNull(scene)
    return AssociationRoutes(current.routeShapes(points), current.relations)
        .path(selection.link.withAnchorPreview(preview))
        ?.let {
            AssociationEndpoints(selection, it.vertices.first(), it.vertices.last())
        }
}

class ReconnectTargets(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    hit: CanvasHit,
    end: LineEnd,
) {
    private val shapes =
        scene.nodes.mapNotNull { node ->
            points[node.id]
                ?.takeUnless { node.id in scene.unsupportedCoordinates }
                ?.let {
                    node.id to ShapeGeometry(it, node.displayGeometry)
                }
        }
    private val original = if (end == LineEnd.START) hit.from else hit.to
    private val excluded = buildSet {
        add(hit.from)
        add(hit.to)
        for (link in scene.relations) {
            val edge = link.edge
            if (end == LineEnd.START && edge.to == hit.to) add(edge.from)
            if (end == LineEnd.END && edge.from == hit.from) add(edge.to)
        }
    }

    fun anchorAt(point: LayoutPoint, tolerance: Double): AnchorDrop? {
        val shape = shapes.singleOrNull { it.second.contains(point, 0.5) }
        return shape?.takeIf { it.first == original }?.second?.anchorDrop(point, tolerance)
    }

    // Count all overlapping nodes before rejecting illegal targets.
    fun at(point: LayoutPoint): Pair<String, ShapeGeometry>? =
        shapes.singleOrNull { it.second.contains(point) }?.takeUnless { it.first in excluded }
}
