package com.dian.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.dian.model.LayoutPoint
import com.dian.model.Narrative
import com.dian.model.NodeGeometry
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineLayout
import com.dian.model.WorkspaceScreen
import java.time.LocalDate
import kotlin.math.roundToInt

private const val NODE_VIEWPORT_MARGIN_DP = 80f
private const val DEFAULT_Z_INDEX = 0f
private const val SELECTED_Z_INDEX = 1f
internal const val DRAG_Z_INDEX = 2f
private val DRAG_ELEVATION = 16.dp

@Composable
internal fun rememberBoardPoints(
    screen: WorkspaceScreen,
    narrative: Narrative,
    viewport: BoardViewport,
    today: LocalDate,
    projection: TimelineCanvasProjection?,
): Map<String, LayoutPoint> =
    remember(
        screen.scene,
        narrative,
        viewport,
        viewport.dragged,
        viewport.resizing,
        viewport.collisionPreview,
        viewport.settlePoints,
        viewport.trackPositionsPreview,
        today,
        projection,
    ) {
        boardPoints(screen, narrative, viewport, today, projection?.points)
    }

internal fun boardPoints(
    screen: WorkspaceScreen,
    narrative: Narrative,
    viewport: BoardViewport,
    today: LocalDate,
    timelinePoints: Map<String, LayoutPoint>? = null,
): Map<String, LayoutPoint> {
    val scene = screen.scene ?: return emptyMap()
    val resizing = viewport.resizing
    return if (narrative == Narrative.TIMELINE) {
        val projected =
            timelinePoints
                ?: TimelineLayout.timelinePoints(
                    nodes = scene.nodes,
                    resizing = resizing,
                    tracks = scene.tracks,
                    direction = scene.canvases.find { it.id == scene.canvas }?.direction,
                    hiddenNodes = scene.hiddenNodes,
                    trackPositions = viewport.trackPositionsPreview,
                    today = today,
                )
        viewport.previewTimelinePoints(projected)
    } else {
        scene.nodes.associate { node ->
            val position = viewport.pointOverride(node.id) ?: node.point
            node.id to resizedBoardOrigin(node, position, resizing)
        }
    }
}

private fun BoardViewport.previewTimelinePoints(
    projected: Map<String, LayoutPoint>
): Map<String, LayoutPoint> =
    if (dragged == null && settlePoints.isEmpty() && collisionPreview.isEmpty()) projected
    else projected.mapValues { (id, point) -> pointOverride(id) ?: point }

private fun BoardViewport.pointOverride(id: String): LayoutPoint? =
    dragged?.takeIf { it.first == id }?.second ?: settlePoints[id] ?: collisionPreview[id]

private fun resizedBoardOrigin(
    node: NodeInfo,
    position: LayoutPoint,
    resizing: Pair<String, NodeGeometry>?,
): LayoutPoint {
    val size = resizing?.takeIf { it.first == node.id }?.second ?: return position
    val old = node.dimensions
    return LayoutPoint(
        position.x + (old.width - size.width) / 2,
        position.y + (old.height - size.height) / 2,
    )
}

internal fun BoardViewport.nodeZOrder(id: String, selected: String?): Float =
    when {
        heldNodeId == id || settlingNodeId == id || id in draggedSelection -> DRAG_Z_INDEX
        id == selected -> SELECTED_Z_INDEX
        else -> DEFAULT_Z_INDEX
    }

@Composable
internal fun visibleBoardNodes(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    selectedNode: String?,
): List<NodeInfo> {
    val motion = LocalCanvasMotion.current
    val nodes by
        remember(
            scene.nodes,
            scene.unsupportedCoordinates,
            points,
            viewport,
            motion,
            selectedNode,
        ) {
            derivedStateOf(structuralEqualityPolicy()) {
                if (viewport.size == IntSize.Zero) emptyList()
                else {
                    val margin = NODE_VIEWPORT_MARGIN_DP * viewport.density
                    val topLeft = viewport.unproject(Offset(-margin, -margin))
                    val bottomRight =
                        viewport.unproject(
                            Offset(viewport.size.width + margin, viewport.size.height + margin)
                        )
                    val essential =
                        setOf(selectedNode, viewport.heldNodeId, viewport.settlingNodeId)
                    val resizing = viewport.resizing
                    scene.nodes.filter { node ->
                        node.id !in scene.unsupportedCoordinates &&
                            (node.id in essential ||
                                cardIntersectsViewport(
                                    node,
                                    points.getValue(node.id),
                                    resizing,
                                    motion,
                                    topLeft,
                                    bottomRight,
                                ))
                    }
                }
            }
        }
    return nodes
}

private fun cardIntersectsViewport(
    node: NodeInfo,
    point: LayoutPoint,
    resizing: Pair<String, NodeGeometry>?,
    motion: CanvasMotionCoordinator,
    topLeft: LayoutPoint,
    bottomRight: LayoutPoint,
): Boolean {
    val shift = motion.extras.activeNodeMotions[node.id]
    val x = point.x + (shift?.offsetWorldX ?: 0f)
    val y = point.y + (shift?.offsetWorldY ?: 0f)
    val dimensions = if (resizing?.first == node.id) resizing.second else node.dimensions
    return x <= bottomRight.x &&
        y <= bottomRight.y &&
        x + dimensions.width >= topLeft.x &&
        y + dimensions.height >= topLeft.y
}

internal class NodeMotionState(motion: CanvasMotionCoordinator, id: String) {
    val pop by derivedStateOf(structuralEqualityPolicy()) { motion.activePopIns[id] }
    val extra by derivedStateOf(structuralEqualityPolicy()) { motion.extras.activeNodeMotions[id] }
    val pulse by derivedStateOf(structuralEqualityPolicy()) { motion.extras.jumpPulses[id] }
    val hasPulse by derivedStateOf(structuralEqualityPolicy()) { pulse != null }
    val hasTransform by
        derivedStateOf(structuralEqualityPolicy()) {
            val visual = extra
            pop != null ||
                (visual != null &&
                    (visual.scaleX != 1f || visual.scaleY != 1f || visual.alpha != 1f))
        }
}

internal fun Modifier.projectNode(
    viewport: BoardViewport,
    point: LayoutPoint,
    motion: NodeMotionState,
): Modifier = layout { measurable, constraints ->
    val card = measurable.measure(constraints)
    layout(card.width, card.height) {
        val shift = motion.extra
        val origin =
            if (shift == null) point
            else LayoutPoint(point.x + shift.offsetWorldX, point.y + shift.offsetWorldY)
        val projected = viewport.project(origin)
        card.placeRelativeWithLayer(projected.x.roundToInt(), projected.y.roundToInt()) {
            val zoom = viewport.zoom
            scaleX = zoom
            scaleY = zoom
            transformOrigin = TransformOrigin(0f, 0f)
        }
    }
}

internal fun Modifier.animateNode(
    viewport: BoardViewport,
    shape: Shape,
    motion: NodeMotionState,
    isElevated: Boolean,
    restingElevation: Dp,
): Modifier =
    if (isElevated || motion.hasTransform)
        graphicsLayer {
            val pickup = if (isElevated) viewport.pickupScale else 1f
            val pop = motion.pop
            val extra = motion.extra
            scaleX = pickup * (pop?.scaleX ?: extra?.scaleX ?: 1f)
            scaleY = pickup * (pop?.scaleY ?: extra?.scaleY ?: 1f)
            alpha = pop?.alpha ?: extra?.alpha ?: 1f
            if (isElevated) {
                val lift = ((pickup - 1f) / (DRAG_PICKUP_SCALE - 1f)).coerceIn(0f, 1f)
                this.shape = shape
                shadowElevation = lerp(restingElevation, DRAG_ELEVATION, lift).toPx()
            }
        }
    else this

internal fun DrawScope.lineIntersectsBoard(line: Pair<Offset, Offset>, margin: Float): Boolean {
    val (a, b) = line
    return maxOf(a.x, b.x) >= -margin &&
        minOf(a.x, b.x) <= size.width + margin &&
        maxOf(a.y, b.y) >= -margin &&
        minOf(a.y, b.y) <= size.height + margin
}
