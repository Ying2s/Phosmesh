package com.dian.app

import androidx.compose.ui.geometry.Offset
import com.dian.model.CanvasTool
import com.dian.model.LayoutPoint
import com.dian.model.NodeGeometry
import com.dian.model.NodeInfo
import com.dian.model.NodeShape
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.resizeNode

/** Resize and body drag share the board recognizer, so a second finger cancels either preview. */
internal class BoardResize
private constructor(private val node: NodeInfo, private val horizontal: Boolean) {
    private var size = node.dimensions

    fun move(delta: Offset, viewport: BoardViewport, screen: WorkspaceScreen? = null) {
        val movement = (if (horizontal) delta.x else delta.y) / viewport.density / viewport.zoom * 2
        val value =
            ((if (horizontal) size.width else size.height) + movement).coerceIn(MIN_SIZE, MAX_SIZE)
        size =
            when {
                size.shape == NodeShape.CIRCLE -> NodeGeometry(size.shape, value, value)
                horizontal -> size.copy(width = value)
                else -> size.copy(height = value)
            }
        viewport.resizing = node.id to size
        val scene = screen?.scene
        val canvas = scene?.canvases?.find { it.id == scene.canvas }
        if (scene != null && canvas != null) {
            viewport.updateResizeCollision(
                scene.nodes,
                canvas.narrative,
                node.id,
                size,
                scene.tracks,
                canvas.direction,
                scene.hiddenNodes,
            )
        }
    }

    fun finish(controller: WorkspaceController): Boolean {
        val changed = size != node.dimensions
        if (changed) controller.resizeNode(node.id, size)
        return changed
    }

    companion object {
        fun hit(
            screen: WorkspaceScreen,
            points: Map<String, LayoutPoint>,
            point: LayoutPoint,
        ): BoardResize? {
            val node = screen.scene?.nodes?.find { it.id == screen.selectedNode }
            val origin = node?.let { points[it.id] }
            if (screen.activeTool != CanvasTool.RESIZE || node?.geometry == null || origin == null)
                return null
            val x = point.x - origin.x
            val y = point.y - origin.y
            val size = node.dimensions
            val right =
                x in (size.width - HANDLE_SIZE)..size.width &&
                    kotlin.math.abs(y - size.height / 2) <= HANDLE_SIZE / 2
            val bottom =
                y in (size.height - HANDLE_SIZE)..size.height &&
                    kotlin.math.abs(x - size.width / 2) <= HANDLE_SIZE / 2
            return if (right || bottom) BoardResize(node, right) else null
        }
    }
}

private const val HANDLE_SIZE = 48.0
private const val MIN_SIZE = 96.0
private const val MAX_SIZE = 480.0
