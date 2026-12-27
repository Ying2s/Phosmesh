package com.dian.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private const val FULL_TURN = 360
private const val HALF_TURN = 180
private const val OUTLINE_PAD = 12.0
private const val ARC_STEP = 5.0

data class EdgeAnchors(val start: Int? = null, val end: Int? = null) {
    val manual
        get() = start != null || end != null

    val valid
        get() = listOfNotNull(start, end).all { it in 0 until FULL_TURN }

    internal fun afterChange(old: LayoutEdge, changed: LayoutEdge) =
        when {
            changed.from == old.to && changed.to == old.from -> EdgeAnchors(end, start)
            changed.from != old.from -> copy(start = null)
            else -> copy(end = null)
        }
}

data class AnchorDrop(val angle: Int, val point: LayoutPoint)

internal fun ShapeGeometry.anchorDrop(point: LayoutPoint, tolerance: Double): AnchorDrop? {
    val dx = point.x - center.x
    val dy = point.y - center.y
    val angle = (atan2(dy, dx) * HALF_TURN / PI).roundToInt().mod(FULL_TURN)
    val boundary = anchorAt(angle.toDouble())
    val band = minOf(tolerance, minOf(dimensions.width, dimensions.height) / 6)
    return if (hypot(point.x - boundary.x, point.y - boundary.y) <= band)
        AnchorDrop(angle, boundary)
    else null
}

private fun ShapeGeometry.anchorAt(degrees: Double): LayoutPoint {
    val radians = degrees * PI / HALF_TURN
    return requireNotNull(
        boundaryToward(LayoutPoint(center.x + cos(radians), center.y + sin(radians)))
    )
}

/** Lead a back-facing handle around its own outline before joining the main stroke. */
internal fun ShapeGeometry.anchorLead(angle: Int?, toward: LayoutPoint): List<LayoutPoint> {
    if (angle == null) return listOf(boundaryToward(toward) ?: center)
    val start = anchorAt(angle.toDouble())
    val probe =
        LayoutPoint(
            start.x + (toward.x - start.x) * PROBE_STEP,
            start.y + (toward.y - start.y) * PROBE_STEP,
        )
    return if (contains(probe)) outlineArc(start, angle, toward) else listOf(start)
}

private fun ShapeGeometry.outlineArc(
    start: LayoutPoint,
    angle: Int,
    toward: LayoutPoint,
): List<LayoutPoint> {
    val heading = atan2(toward.y - center.y, toward.x - center.x) * HALF_TURN / PI
    val turn = (heading - angle + HALF_TURN).mod(FULL_TURN.toDouble()) - HALF_TURN
    val steps = ceil(abs(turn) / ARC_STEP).toInt().coerceAtLeast(1)
    return buildList {
        add(start)
        for (i in 0..steps) {
            val p = anchorAt(angle + turn * i / steps)
            val dx = p.x - center.x
            val dy = p.y - center.y
            val scale = OUTLINE_PAD / hypot(dx, dy)
            add(LayoutPoint(p.x + dx * scale, p.y + dy * scale))
        }
    }
}

private const val PROBE_STEP = 0.0001

fun SelectedAssociation.anchorPreview(
    canvas: String,
    end: LineEnd,
    angle: Int,
): CanvasLineEdit.SetAnchors {
    val current = link.anchors
    val next = if (end == LineEnd.START) current.copy(start = angle) else current.copy(end = angle)
    return CanvasLineEdit.SetAnchors(canvas, link.id, next)
}

fun NamedLink.withAnchorPreview(edit: CanvasLineEdit?): NamedLink =
    if (edit is CanvasLineEdit.SetAnchors && edit.edge == id) copy(anchors = edit.anchors) else this

fun WorkspaceController.moveAssociationAnchor(
    selection: SelectedAssociation,
    edit: CanvasLineEdit.SetAnchors,
) {
    if (selection.link.id == edit.edge && mutable.value.scene?.canvas == edit.canvas)
        updateAnchors(selection, edit.anchors)
}

fun WorkspaceController.resetAssociationAnchors(selection: SelectedAssociation) =
    updateAnchors(selection, EdgeAnchors())

private fun WorkspaceController.updateAnchors(
    selection: SelectedAssociation,
    anchors: EdgeAnchors,
) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    val canvas = scene.canvas ?: return
    val changed = anchors.valid && anchors != selection.link.anchors
    if (changed && screen.canEditLines() && selection.matches(screen)) {
        proposeLine(
            scene,
            CanvasLineEdit.SetAnchors(canvas, selection.link.id, anchors),
            selection.hit,
        )
    }
}
