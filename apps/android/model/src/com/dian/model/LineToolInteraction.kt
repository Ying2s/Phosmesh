package com.dian.model

import kotlin.math.hypot
import kotlinx.coroutines.flow.update

fun WorkspaceController.selectLineMode(mode: LineMode) {
    if (mutable.value.activeTool != CanvasTool.LINK || mutable.value.busy) return
    cancelCanvasAction()
    mutable.update {
        it.copy(selectedNode = null, interaction = it.interaction.copy(lines = LineTools(mode)))
    }
}

fun WorkspaceController.lineToolTap(
    hits: List<CanvasHit>,
    point: LayoutPoint,
    positions: Map<String, LayoutPoint>,
    tolerance: Double,
): Boolean {
    val screen = mutable.value
    val mode = screen.interaction.lines.mode
    if (screen.activeTool != CanvasTool.LINK || mode == LineMode.CONNECT) return false
    val scene = screen.scene
    if (scene != null && screen.canEditLines()) {
        handleLineTap(scene, mode, hits, LineTap(scene.token, point, positions, tolerance))
    }
    return true
}

private fun WorkspaceController.handleLineTap(
    scene: Scene,
    mode: LineMode,
    hits: List<CanvasHit>,
    tap: LineTap,
) {
    if (hits.any { it.kind == HitKind.NODE }) return
    val kind = if (mode == LineMode.CURVE) HitKind.RELATION else HitKind.FREE
    val candidates = hits.filter { it.kind == kind }
    when {
        candidates.size > 1 ->
            mutable.update {
                it.copy(
                    interaction =
                        it.interaction.copy(
                            candidates = candidates,
                            lines = it.interaction.lines.copy(choice = tap),
                        )
                )
            }
        candidates.size == 1 -> tapLine(scene, candidates.single(), tap)
        mode == LineMode.FREE && hits.isEmpty() -> addFreeEndpoint(scene, tap.point)
        mode == LineMode.CURVE -> setLineSelection(null)
    }
}

internal fun WorkspaceController.chooseLineCandidate(hit: CanvasHit) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    val tap = screen.interaction.lines.choice ?: return
    if (tap.token == scene.token && hit in screen.interaction.candidates && screen.canEditLines()) {
        tapLine(scene, hit, tap)
    } else {
        dismissLineCandidates()
    }
}

internal fun WorkspaceController.dismissLineCandidates() {
    mutable.update {
        it.copy(
            interaction =
                it.interaction.copy(
                    candidates = emptyList(),
                    lines = it.interaction.lines.copy(choice = null),
                )
        )
    }
}

private fun WorkspaceController.tapLine(scene: Scene, hit: CanvasHit, tap: LineTap) {
    setLineSelection(hit)
    if (hit.kind == HitKind.RELATION) insertControlPoint(scene, hit, tap)
}

private fun WorkspaceController.insertControlPoint(scene: Scene, hit: CanvasHit, tap: LineTap) {
    val canvas = scene.canvas
    val link = scene.relations.find { it.id == hit.relation }
    if (canvas == null || link == null) return
    val existing =
        scene.lineHandlePositions(hit, tap.positions).entries.firstOrNull { (_, point) ->
            hypot(point.x - tap.point.x, point.y - tap.point.y) <= tap.tolerance
        }
    if (existing != null) {
        selectLineHandle(existing.key)
    } else {
        placeControlPoint(scene, canvas, link, hit, tap)
    }
}

private fun WorkspaceController.placeControlPoint(
    scene: Scene,
    canvas: String,
    link: NamedLink,
    hit: CanvasHit,
    tap: LineTap,
) {
    val (points, index) =
        scene.curveInsertion(link, tap)
            ?: run {
                val message =
                    if (link.curvePoints.size >= CURVE_POINT_LIMIT) "每条关联线最多 16 个控制点"
                    else "两端重合时不能编辑曲线"
                mutable.update { it.copy(notice = message) }
                return
            }
    val control = LineHandle.Curve(link.id, index)
    if (points == link.curvePoints) selectLineHandle(control)
    else proposeLine(scene, CanvasLineEdit.SetCurve(canvas, link.id, points), hit, control)
}

private fun WorkspaceController.addFreeEndpoint(scene: Scene, point: LayoutPoint) {
    val canvas = scene.canvas ?: return
    val start = mutable.value.interaction.lines.freeStart
    if (!point.validLinePoint() || point == start) {
        mutable.update { it.copy(notice = "自由线需要两个不同且有效的端点") }
        return
    }
    if (start == null) {
        setLineSelection(null, start = point)
    } else {
        val line = FreeLineInfo(newIdentity(), start, point)
        setLineSelection(null)
        proposeLine(scene, CanvasLineEdit.AddFree(canvas, line), line.hit())
    }
}

fun WorkspaceController.selectLineHandle(handle: LineHandle) {
    val screen = mutable.value
    val edge = screen.interaction.edge ?: return
    if (handle is LineHandle.Curve && edge.relation == handle.edge && screen.editingCurve) {
        setLineSelection(edge, control = handle)
    }
}

internal fun WorkspaceScreen.canEditLines(): Boolean =
    !busy && !dirty && !reconciliationBlocked && !recycleOverlay && review == null
