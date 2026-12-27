package com.dian.model

import kotlin.math.hypot

private const val COORDINATE_LIMIT = 1_000_000.0
private const val CURVE_ENDPOINT_INSET = 0.0001

internal class AssociationFrame(private val from: LayoutPoint, to: LayoutPoint) {
    private val dx = to.x - from.x
    private val dy = to.y - from.y
    private val length = hypot(dx, dy)

    fun project(point: AssociationCurvePoint): LayoutPoint =
        LayoutPoint(
            from.x + dx * point.ratio - dy / length * point.perpendicularOffset,
            from.y + dy * point.ratio + dx / length * point.perpendicularOffset,
        )

    fun toLocal(point: LayoutPoint): AssociationCurvePoint? {
        if (length == 0.0 || !point.x.isFinite() || !point.y.isFinite()) return null
        val x = point.x - from.x
        val y = point.y - from.y
        return AssociationCurvePoint(
            (x * dx + y * dy) / (length * length),
            ((y * dx - x * dy) / length).coerceIn(-COORDINATE_LIMIT, COORDINATE_LIMIT),
        )
    }
}

private fun Scene.lineShape(id: String, positions: Map<String, LayoutPoint>): ShapeGeometry? {
    val node =
        nodes.find { it.id == id }?.takeUnless { id in unsupportedCoordinates } ?: return null
    return ShapeGeometry(positions[id] ?: node.point, node.displayGeometry)
}

private fun Scene.associationShapes(
    link: NamedLink,
    positions: Map<String, LayoutPoint>,
): Pair<ShapeGeometry, ShapeGeometry>? {
    val from = lineShape(link.edge.from, positions)
    val to = lineShape(link.edge.to, positions)
    return if (from != null && to != null && from.center != to.center) from to to else null
}

fun Scene.lineHandlePositions(
    selected: CanvasHit?,
    positions: Map<String, LayoutPoint>,
    preview: CanvasLineEdit? = null,
): Map<LineHandle, LayoutPoint> {
    val id = selected?.relation ?: return emptyMap()
    return when (selected.kind) {
        HitKind.RELATION -> curveHandlePositions(id, positions, preview)
        HitKind.FREE ->
            freeLines
                .find { it.id == id }
                ?.withPreview(preview)
                ?.let { line ->
                    mapOf<LineHandle, LayoutPoint>(
                        LineHandle.Free(id, LineEnd.START) to line.start,
                        LineHandle.Free(id, LineEnd.END) to line.end,
                    )
                }
                .orEmpty()
        else -> emptyMap()
    }
}

private fun Scene.curveHandlePositions(
    id: String,
    positions: Map<String, LayoutPoint>,
    preview: CanvasLineEdit?,
): Map<LineHandle, LayoutPoint> {
    val link = relations.find { it.id == id }
    val shapes = link?.let { associationShapes(it, positions) }
    if (link == null || shapes == null) return emptyMap()
    val frame = AssociationFrame(shapes.first.center, shapes.second.center)
    val controls =
        (preview as? CanvasLineEdit.SetCurve)?.takeIf { it.edge == id }?.points ?: link.curvePoints
    return controls
        .mapIndexed { index, point ->
            LineHandle.Curve(id, index) to frame.project(point)
        }
        .toMap()
}

fun FreeLineInfo.withPreview(edit: CanvasLineEdit?): FreeLineInfo {
    val move = (edit as? CanvasLineEdit.MoveFree)?.takeIf { it.id == id } ?: return this
    return when (move.end) {
        LineEnd.START -> copy(start = move.point)
        LineEnd.END -> copy(end = move.point)
    }
}

internal fun Scene.curveInsertion(
    link: NamedLink,
    tap: LineTap,
): Pair<List<AssociationCurvePoint>, Int>? {
    val local =
        associationShapes(link, tap.positions)?.let { (from, to) ->
            val path = AssociationRoutes(routeShapes(tap.positions), relations).path(link)
            path?.let {
                AssociationFrame(from.center, to.center).toLocal(it.nearestPoint(tap.point))
            }
        } ?: return null
    val ratio = local.ratio.coerceIn(CURVE_ENDPOINT_INSET, 1.0 - CURVE_ENDPOINT_INSET)
    val index =
        link.curvePoints.indexOfFirst { it.ratio >= ratio }.takeIf { it >= 0 }
            ?: link.curvePoints.size
    val existing = link.curvePoints.getOrNull(index)
    return when {
        existing?.ratio == ratio -> link.curvePoints to index
        link.curvePoints.size >= CURVE_POINT_LIMIT -> null
        else -> {
            val points =
                link.curvePoints.toMutableList().apply { add(index, local.copy(ratio = ratio)) }
            points to index
        }
    }
}

fun Scene.lineDragEdit(
    handle: LineHandle,
    target: LayoutPoint,
    positions: Map<String, LayoutPoint>,
): CanvasLineEdit? {
    val canvas = canvas ?: return null
    return when (handle) {
        is LineHandle.Curve -> moveCurvePoint(canvas, handle, target, positions)
        is LineHandle.Free -> moveFreeEndpoint(canvas, handle, target)
    }
}

private fun Scene.moveCurvePoint(
    canvas: String,
    handle: LineHandle.Curve,
    target: LayoutPoint,
    positions: Map<String, LayoutPoint>,
): CanvasLineEdit? {
    val link = relations.find { it.id == handle.edge }
    val previous = link?.curvePoints?.getOrNull(handle.index)
    val local =
        link
            ?.let { associationShapes(it, positions) }
            ?.let { (from, to) ->
                AssociationFrame(from.center, to.center).toLocal(target)
            }
    if (link == null || previous == null || local == null) return null
    val low = Math.nextUp(link.curvePoints.getOrNull(handle.index - 1)?.ratio ?: 0.0)
    val high = Math.nextDown(link.curvePoints.getOrNull(handle.index + 1)?.ratio ?: 1.0)
    val point = local.copy(ratio = local.ratio.coerceIn(low, high))
    return if (point == previous) null
    else
        CanvasLineEdit.SetCurve(
            canvas,
            link.id,
            link.curvePoints.toMutableList().apply { set(handle.index, point) },
        )
}

internal fun LayoutPoint.validLinePoint(): Boolean =
    x.isFinite() &&
        y.isFinite() &&
        x in -COORDINATE_LIMIT..COORDINATE_LIMIT &&
        y in -COORDINATE_LIMIT..COORDINATE_LIMIT

private fun Scene.moveFreeEndpoint(
    canvas: String,
    handle: LineHandle.Free,
    target: LayoutPoint,
): CanvasLineEdit? {
    val line = freeLines.find { it.id == handle.line } ?: return null
    return if (target.validLinePoint() && target != line.start && target != line.end)
        CanvasLineEdit.MoveFree(canvas, line.id, handle.end, target)
    else null
}
