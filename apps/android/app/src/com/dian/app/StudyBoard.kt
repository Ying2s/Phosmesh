package com.dian.app

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import com.dian.model.LayoutPoint
import com.dian.model.ShapeGeometry
import com.dian.model.StudyCardParent
import com.dian.model.WorkspaceScreen

internal class StudyBoard(
    private val coordinates: LayoutCoordinates,
    private val viewport: BoardViewport,
    private val parentAt: (LayoutPoint) -> String?,
) {
    fun contains(root: Offset): Boolean =
        coordinates.isAttached && coordinates.boundsInRoot().contains(root)

    fun excerptDrop(root: Offset): StudyCardDropTarget? {
        if (!contains(root)) return null
        val point = viewport.unproject(root - coordinates.positionInRoot())
        val parent = parentAt(point)
        return if (parent == null) StudyCardDropTarget(point = point)
        else StudyCardDropTarget(parent = StudyCardParent.Drop(parent))
    }
}

internal fun Modifier.studyDropBoard(
    reader: StudyReader,
    viewport: BoardViewport,
    parentAt: (LayoutPoint) -> String?,
): Modifier = onGloballyPositioned { reader.board = StudyBoard(it, viewport, parentAt) }

internal fun excerptParentAt(
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    point: LayoutPoint,
): String? {
    val scene = screen.scene ?: return null
    val resizing = viewport.resizing
    return scene.nodes
        .asReversed()
        .asSequence()
        .filter { node ->
            val origin = points[node.id] ?: return@filter false
            val size = resizing?.takeIf { it.first == node.id }?.second ?: node.dimensions
            node.id !in scene.unsupportedCoordinates && ShapeGeometry(origin, size).contains(point)
        }
        .maxByOrNull { viewport.nodeZOrder(it.id, screen.selectedNode) }
        ?.id
}
