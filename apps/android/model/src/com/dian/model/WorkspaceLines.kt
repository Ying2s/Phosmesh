package com.dian.model

import kotlinx.coroutines.flow.update

fun WorkspaceController.deleteCurvePoint() {
    val screen = mutable.value
    val scene = screen.scene?.takeIf { screen.canEditLines() } ?: return
    val canvas = scene.canvas
    val control = screen.interaction.lines.control
    val link = control?.let { selected ->
        scene.relations.find { it.id == selected.edge && selected.index in it.curvePoints.indices }
    }
    if (control != null && canvas != null && link != null) {
        val points = link.curvePoints.filterIndexed { index, _ -> index != control.index }
        proposeLine(
            scene,
            CanvasLineEdit.SetCurve(canvas, link.id, points),
            screen.interaction.edge,
        )
    }
}

fun WorkspaceController.deleteFreeLine(hit: CanvasHit) {
    val screen = mutable.value
    val scene = screen.scene
    val canvas = scene?.canvas
    val line = scene?.freeLines?.find { it.id == hit.relation }
    if (scene == null || canvas == null || line == null) return
    if (hit.kind == HitKind.FREE && screen.canEditLines()) {
        proposeLine(scene, CanvasLineEdit.RemoveFree(canvas, line.id), null)
    }
}

fun WorkspaceController.commitLineDrag(handle: LineHandle, edit: CanvasLineEdit, token: String) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    val edge = screen.interaction.edge ?: return
    val matching =
        when (handle) {
            is LineHandle.Curve -> screen.editingCurve && edge.relation == handle.edge
            is LineHandle.Free -> edge.kind == HitKind.FREE && edge.relation == handle.line
        }
    if (matching && scene.token == token && screen.canEditLines()) {
        proposeLine(scene, edit, edge, handle as? LineHandle.Curve)
    }
}

internal fun WorkspaceController.proposeLine(
    scene: Scene,
    edit: CanvasLineEdit,
    selection: CanvasHit?,
    control: LineHandle.Curve? = null,
) {
    val canvas = scene.canvas ?: return
    val proposal = LineProposal(scene.token, scene.workspace, canvas, edit, selection, control)
    val required = if (edit is CanvasLineEdit.SetAnchors) ANCHOR_GRAPH_SCHEMA else LINE_GRAPH_SCHEMA
    if (scene.graphSchema in required..SEMANTIC_GRAPH_SCHEMA) {
        work { applyLineProposal(proposal, upgrade = false) }
    } else {
        mutable.update {
            it.copy(
                interaction =
                    it.interaction.copy(lines = it.interaction.lines.copy(upgrade = proposal))
            )
        }
    }
}

fun WorkspaceController.cancelLineUpgrade() {
    mutable.update {
        it.copy(
            interaction = it.interaction.copy(lines = it.interaction.lines.copy(upgrade = null))
        )
    }
}

fun WorkspaceController.confirmLineUpgrade() {
    val proposal = mutable.value.interaction.lines.upgrade ?: return
    cancelLineUpgrade()
    work { applyLineProposal(proposal, upgrade = true) }
}

private suspend fun WorkspaceController.applyLineProposal(
    proposal: LineProposal,
    upgrade: Boolean,
) {
    val screen = mutable.value
    val baseline = checkedLineBaseline(screen, proposal)
    val scene = if (upgrade) upgradeGraphForLines(proposal, baseline) ?: return else baseline
    val action = WorkspaceCommand.Graph(false, listOf(GraphAction.Line(proposal.edit)))
    if (committed(request(action, scene.token))) {
        val loaded = fetchScene(WorkspaceCommand.Load(proposal.canvas))
        val refreshSearch =
            applyLoadedScene(loaded) { state, _ ->
                state.withLineSelection(proposal.selection, proposal.control)
            }
        if (refreshSearch) refreshTagSearch()
    }
}

private fun checkedLineBaseline(screen: WorkspaceScreen, proposal: LineProposal): Scene {
    val scene = screen.scene
    if (scene == null || scene.token != proposal.token || screen.reconciliationBlocked) {
        throw WorkspaceFailure(FailureKind.INPUT, "画布已变化，请重新选择线条")
    }
    if (screen.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或处理草稿")
    return scene
}

private suspend fun WorkspaceController.upgradeGraphForLines(
    proposal: LineProposal,
    baseline: Scene,
): Scene? {
    val anchors = proposal.edit is CanvasLineEdit.SetAnchors
    val required = if (anchors) ANCHOR_GRAPH_SCHEMA else LINE_GRAPH_SCHEMA
    val reply = request(WorkspaceCommand.UpgradeLines(proposal.canvas, anchors), baseline.token)
    if (reply !is WorkspaceReply.Loaded) {
        committed(reply)
        return null
    }
    val scene = reply.scene
    if (
        scene.workspace != proposal.workspace ||
            scene.canvas != proposal.canvas ||
            scene.graphSchema != required
    ) {
        throw WorkspaceFailure(FailureKind.PROTOCOL, "图谱升级没有返回受检的新画布")
    }
    applyLoadedScene(scene)
    return scene
}

internal fun WorkspaceController.setLineSelection(
    edge: CanvasHit?,
    control: LineHandle.Curve? = null,
    start: LayoutPoint? = null,
) {
    mutable.update { it.withLineSelection(edge, control, start) }
}

private fun WorkspaceScreen.withLineSelection(
    edge: CanvasHit?,
    control: LineHandle.Curve?,
    start: LayoutPoint? = null,
): WorkspaceScreen =
    copy(
        selectedNode = null,
        interaction =
            interaction.copy(
                edge = edge,
                candidates = emptyList(),
                lines = interaction.lines.copy(control = control, choice = null, freeStart = start),
            ),
    )
