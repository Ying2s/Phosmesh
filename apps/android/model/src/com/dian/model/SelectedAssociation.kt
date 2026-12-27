package com.dian.model

import kotlinx.coroutines.flow.update

class SelectedAssociation
internal constructor(
    internal val binding: CanvasGestureBinding,
    internal val link: NamedLink,
    val hit: CanvasHit,
) {
    val anchored
        get() = link.anchors.manual

    val curved
        get() = link.curvePoints.isNotEmpty()
}

fun WorkspaceScreen.selectedAssociation(): SelectedAssociation? {
    val current = scene ?: return null
    val hit = interaction.edge
    val link =
        if (canSelectAssociation() && hit?.kind == HitKind.RELATION)
            current.relations.singleOrNull {
                it.id == hit.relation && it.edge.from == hit.from && it.edge.to == hit.to
            }
        else null
    return if (link == null || hit == null) null
    else
        SelectedAssociation(CanvasGestureBinding(current, interaction.epoch, activeTool), link, hit)
}

private fun WorkspaceScreen.canSelectAssociation(): Boolean {
    val browsing = !viewing && editor == null && interaction.boxSelection == null
    val available = browsing && !recycleOverlay && review == null
    val linking =
        activeTool == CanvasTool.LINK &&
            interaction.lines.mode == LineMode.CONNECT &&
            interaction.linkStart == null
    return available && (activeTool == null || linking)
}

internal fun SelectedAssociation.matches(screen: WorkspaceScreen): Boolean =
    binding.matches(screen) && screen.selectedAssociation()?.link == link

fun WorkspaceController.editAssociationCurve(selection: SelectedAssociation) {
    mutable.update { screen ->
        if (!screen.canEditLines() || !selection.matches(screen)) screen
        else
            screen.copy(
                selectedNode = null,
                activeTool = CanvasTool.LINK,
                interaction =
                    CanvasInteraction(
                        epoch = screen.interaction.epoch + 1,
                        style = screen.interaction.style,
                        edge = selection.hit,
                        lines = LineTools(LineMode.CURVE),
                    ),
            )
    }
}

fun WorkspaceController.straightenAssociation(selection: SelectedAssociation) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    val canvas = scene.canvas ?: return
    if (selection.curved && screen.canEditLines() && selection.matches(screen)) {
        proposeLine(
            scene,
            CanvasLineEdit.SetCurve(canvas, selection.link.id, emptyList()),
            selection.hit,
        )
    }
}

internal fun NamedLink.endpointEdits(canvas: String, target: LayoutEdge): List<GraphAction> =
    buildList {
        add(GraphAction.RemoveRelation(id))
        add(GraphAction.Relation(id, target.from, target.to))
        val kept = anchors.afterChange(edge, target)
        if (kept.manual) add(GraphAction.Line(CanvasLineEdit.SetAnchors(canvas, id, kept)))
        if (curvePoints.isNotEmpty()) {
            // Both axes of the local frame reverse when the endpoints swap.
            val controls =
                if (target.from != edge.to) curvePoints
                else
                    curvePoints.asReversed().map {
                        AssociationCurvePoint(1.0 - it.ratio, -it.perpendicularOffset)
                    }
            add(GraphAction.Line(CanvasLineEdit.SetCurve(canvas, id, controls)))
        }
    }

fun WorkspaceController.reverseAssociation(selection: SelectedAssociation) =
    changeEndpoints(selection, LayoutEdge(selection.hit.to, selection.hit.from))

fun WorkspaceController.reconnectAssociation(
    selection: SelectedAssociation,
    changeStart: Boolean,
    node: String,
) {
    val hit = selection.hit
    if (node == hit.from || node == hit.to) return
    val target = if (changeStart) LayoutEdge(node, hit.to) else LayoutEdge(hit.from, node)
    changeEndpoints(selection, target)
}

private fun WorkspaceController.changeEndpoints(
    selection: SelectedAssociation,
    target: LayoutEdge,
) {
    if (!mutable.value.canEditLines() || !selection.matches(mutable.value)) return
    work {
        val screen = mutable.value
        val scene = screen.scene ?: return@work
        val canvas = scene.canvas ?: return@work
        if (!selection.matches(screen) || screen.dirty || screen.reconciliationBlocked) return@work
        val hit = selection.hit
        if (!scene.nodes.any { it.id == target.from } || !scene.nodes.any { it.id == target.to })
            return@work
        if (scene.relations.any { it.edge == target }) {
            val reason = target.duplicateReason(hit)
            mutable.update { it.copy(notice = "$reason，原连线保持不变") }
            return@work
        }
        val edits = selection.link.changeEdits(scene, canvas, target)
        val command = WorkspaceCommand.Graph(false, edits)
        if (committed(request(command, scene.token))) {
            load(canvas)
            val saved =
                mutable.value.scene?.relations?.any {
                    it.id == hit.relation && it.edge == target
                }
            if (saved == true) setLineSelection(hit.copy(from = target.from, to = target.to))
        }
    }
}

private fun LayoutEdge.duplicateReason(hit: CanvasHit) = if (from == hit.to) "已有反向关联" else "已有同向关联"

private fun NamedLink.changeEdits(scene: Scene, canvas: String, target: LayoutEdge) =
    if (scene.supportsSharedRelations)
        listOf(GraphAction.ReconnectRelation(GraphAction.Relation(id, target.from, target.to)))
    else endpointEdits(canvas, target)
