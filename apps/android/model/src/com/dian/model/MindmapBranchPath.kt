package com.dian.model

import kotlin.math.abs
import kotlin.math.sign

private const val CURVE_SEGMENTS = 16

val Scene.isMindmap: Boolean
    get() = canvases.any { it.id == canvas && it.narrative == Narrative.MINDMAP }

/** The same outline-to-outline path is used for painting and picking a mindmap branch. */
fun mindmapBranchPath(parent: ShapeGeometry, child: ShapeGeometry): List<LayoutPoint> {
    val dx = child.center.x - parent.center.x
    val dy = child.center.y - parent.center.y
    val horizontal = abs(dx) >= abs(dy)
    val axis = if (horizontal) dx else dy
    val parentSpan = if (horizontal) parent.dimensions.width else parent.dimensions.height
    val childSpan = if (horizontal) child.dimensions.width else child.dimensions.height
    if (abs(axis) <= (parentSpan + childSpan) / 2.0) {
        return straightBranch(parent, child)
    }
    val start = branchAnchor(parent.center, parentSpan / 2.0 * axis.sign, horizontal)
    val end = branchAnchor(child.center, -childSpan / 2.0 * axis.sign, horizontal)
    // Both cubic handles sit midway along the primary axis, level with their respective anchors.
    return List(CURVE_SEGMENTS + 1) { i ->
        val t = i.toDouble() / CURVE_SEGMENTS
        val remaining = 1.0 - t
        val smooth = t * t * (3.0 - 2.0 * t)
        val along = t * t * t + 1.5 * t * remaining
        LayoutPoint(
            start.x + (end.x - start.x) * if (horizontal) along else smooth,
            start.y + (end.y - start.y) * if (horizontal) smooth else along,
        )
    }
}

private fun straightBranch(parent: ShapeGeometry, child: ShapeGeometry): List<LayoutPoint> {
    val start = parent.boundaryToward(child.center)
    val end = child.boundaryToward(parent.center)
    return if (start != null && end != null) listOf(start, end) else emptyList()
}

private fun branchAnchor(center: LayoutPoint, offset: Double, horizontal: Boolean): LayoutPoint =
    if (horizontal) center.copy(x = center.x + offset) else center.copy(y = center.y + offset)
