package com.dian.app

import androidx.compose.ui.input.pointer.PointerInputChange
import com.dian.model.LayoutPoint
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.moveSelected

internal class BoardGroupDrag
private constructor(
    private val scene: Scene,
    private val anchor: String,
    private val origins: Map<String, LayoutPoint>,
    private val start: LayoutPoint,
) {
    private var delta: LayoutPoint? = null

    private val velocity = TrailingDragVelocity()

    fun pickUp(motion: BoardDragMotion, viewport: BoardViewport) {
        motion.finishImmediately()
        viewport.draggedSelection = origins.keys
        motion.onDragHeld(anchor)
    }

    fun preview(viewport: BoardViewport, change: PointerInputChange, alignment: BoardAlignment) {
        val pointer = change.position
        velocity.record(change.uptimeMillis, pointer - change.previousPosition)
        val speed = velocity.velocityPxPerSec(change.uptimeMillis).getDistance()
        val at = viewport.unproject(pointer)
        val shift =
            alignment.align(scene, origins.keys, LayoutPoint(at.x - start.x, at.y - start.y), speed)
        delta = shift
        viewport.collisionPreview = origins.mapValues { (_, p) ->
            LayoutPoint(p.x + shift.x, p.y + shift.y)
        }
    }

    fun finish(
        controller: WorkspaceController,
        motion: BoardDragMotion,
        viewport: BoardViewport,
        releaseTimeMs: Long,
    ): Boolean {
        val shift = delta
        if (
            shift == null ||
                viewport.collisionPreview.keys != origins.keys ||
                controller.state.value.interaction.boxSelection != origins.keys
        )
            return false
        val plan =
            DragSettlePlan.Group(
                anchor,
                scene.token,
                viewport.collisionPreview,
                computeOvershootVelocityWorld(
                    velocity.velocityPxPerSec(releaseTimeMs),
                    viewport.density,
                    viewport.zoom,
                ),
            )
        // Publish the entire release pose before clearing the gesture preview.
        motion.startSettle(plan)
        viewport.heldNodeId = null
        viewport.collisionPreview = emptyMap()
        controller.moveSelected(shift, scene.token)
        val current = controller.state.value
        motion.commitTracker.onDispatchReturned(current.busy, current.scene?.token)
        return true
    }

    companion object {
        fun begin(screen: WorkspaceScreen, hit: String?, start: LayoutPoint): BoardGroupDrag? {
            val scene =
                screen.scene?.takeIf {
                    screen.interaction.boxSelection != null && screen.interaction.placement == null
                } ?: return null
            val selection = screen.interaction.boxSelection.orEmpty()
            val mindmap =
                scene.canvases.any { it.id == scene.canvas && it.narrative == Narrative.MINDMAP }
            val selected = hit != null && hit in selection
            val allowed = screen.activeTool == null && selected && mindmap
            val targets = scene.nodes.filter { it.id in selection && !it.pinned }
            return if (allowed && targets.size == selection.size)
                BoardGroupDrag(
                    scene,
                    requireNotNull(hit),
                    targets.associate { it.id to it.point },
                    start,
                )
            else null
        }
    }
}
