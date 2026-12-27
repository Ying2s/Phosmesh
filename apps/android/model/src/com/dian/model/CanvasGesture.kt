package com.dian.model

import kotlin.math.hypot
import kotlinx.coroutines.flow.update

data class TapRecord(
    val nodeId: String,
    val x: Float,
    val y: Float,
    val downTimeMs: Long,
    val upTimeMs: Long,
)

/** Detects rapid consecutive taps on the same node within timeout and spatial slop. */
class CanvasDoubleTapTracker {
    private var lastTap: TapRecord? = null

    fun reset() {
        lastTap = null
    }

    fun registerTap(tap: TapRecord, timeoutMs: Long, maxDistancePx: Float): Boolean {
        val previous = lastTap
        val matched =
            previous != null &&
                previous.nodeId == tap.nodeId &&
                tap.downTimeMs >= previous.upTimeMs &&
                tap.downTimeMs - previous.upTimeMs <= timeoutMs &&
                hypot(tap.x - previous.x, tap.y - previous.y) <= maxDistancePx
        lastTap = if (matched) null else tap
        return matched
    }
}

enum class GesturePhase {
    TAP,
    DRAG,
    TRANSFORM,
    CANCELLED,
}

/** Slop and cancellation are sticky until every pointer is released. */
class CanvasGesture(private val slop: Float) {
    init {
        require(slop.isFinite() && slop >= 0f)
    }

    var phase: GesturePhase = GesturePhase.TAP
        private set

    fun update(distance: Float, pointers: Int, consumed: Boolean): GesturePhase {
        require(distance.isFinite() && distance >= 0f && pointers >= 0)
        phase =
            when {
                consumed || phase == GesturePhase.CANCELLED -> GesturePhase.CANCELLED
                pointers > 1 || phase == GesturePhase.TRANSFORM -> GesturePhase.TRANSFORM
                distance > slop || phase == GesturePhase.DRAG -> GesturePhase.DRAG
                else -> GesturePhase.TAP
            }
        return phase
    }
}

/** End admission reads controller state directly, even before Compose can observe cancellation. */
class CanvasGestureBinding(scene: Scene, private val epoch: Long, private val tool: CanvasTool?) {
    private val workspace = scene.workspace
    private val canvas = scene.canvas
    private val token = scene.token

    private fun sameCanvasAction(current: WorkspaceScreen): Boolean {
        val scene = current.scene ?: return false
        val sameCanvas = scene.workspace == workspace && scene.canvas == canvas
        val sameAction = current.interaction.epoch == epoch && current.activeTool == tool
        return sameCanvas && sameAction
    }

    internal fun matches(current: WorkspaceScreen): Boolean =
        sameCanvasAction(current) && current.scene?.token == token

    fun accepts(current: WorkspaceScreen, phase: GesturePhase): Boolean {
        val creating = tool == CanvasTool.NEW || tool == CanvasTool.CHILD
        val currentView = current.scene?.token == token || (phase == GesturePhase.TAP && creating)
        val singleFinger = phase == GesturePhase.TAP || phase == GesturePhase.DRAG
        return sameCanvasAction(current) && currentView && singleFinger
    }
}

fun WorkspaceController.lockedNodeNotice() {
    mutable.update { it.copy(notice = "节点已锁定，请在「编辑」中解除固定后移动") }
}

fun WorkspaceController.canvasGesture(active: Boolean) = layout.gesture(active)

fun WorkspaceController.rejectCanvasGesture() {
    cancelCanvasAction()
    mutable.update { it.copy(error = WorkspaceFailure(FailureKind.INPUT, "手势坐标无效，已取消本次操作")) }
}
