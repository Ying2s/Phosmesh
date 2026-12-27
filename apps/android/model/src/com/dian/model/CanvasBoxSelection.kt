package com.dian.model

import kotlinx.coroutines.flow.update

internal fun WorkspaceScreen.admitsBoxSelection(): Boolean {
    val browsingCanvas =
        scene?.canvas != null && editor == null && !backupOpen && !searchOpen && !draftRecoveryOpen
    val blocked = viewing || reconciliationBlocked || recycleOverlay || review != null
    val selectable = activeTool == CanvasTool.DELETE || activeTool == null
    return browsingCanvas && selectable && !blocked
}

fun WorkspaceController.useBoxSelection(enabled: Boolean) {
    mutable.update { screen ->
        val canEnter = !screen.busy && screen.admitsBoxSelection()
        val wasEnabled = screen.interaction.boxSelection != null
        if (enabled == wasEnabled || (enabled && !canEnter)) return@update screen
        screen.copy(
            selectedNode = null,
            interaction =
                CanvasInteraction(
                    epoch = screen.interaction.epoch + 1,
                    style = screen.interaction.style,
                    boxSelection = if (enabled) emptySet() else null,
                ),
        )
    }
}

fun WorkspaceController.clearBoxSelection() {
    mutable.update { screen ->
        val interaction = screen.interaction
        if (interaction.boxSelection == null) return@update screen
        screen.copy(
            interaction =
                interaction.copy(
                    epoch = interaction.epoch + 1,
                    boxSelection = emptySet(),
                    placement = null,
                    candidates = emptyList(),
                )
        )
    }
}

fun WorkspaceController.dismissCanvasCandidates() {
    if (mutable.value.interaction.lines.choice != null) {
        dismissLineCandidates()
        return
    }
    if (mutable.value.interaction.boxSelection == null) cancelCanvasAction()
    else mutable.update { it.copy(interaction = it.interaction.copy(candidates = emptyList())) }
}

internal fun WorkspaceController.canvasBoxTap(hits: List<CanvasHit>, screen: WorkspaceScreen) {
    if (screen.busy || !screen.admitsBoxSelection()) return
    val candidates = hits.filter { it.kind == HitKind.NODE }
    when {
        candidates.isEmpty() && screen.activeTool == CanvasTool.DELETE && hits.isNotEmpty() ->
            mutable.update { it.copy(interaction = it.interaction.copy(candidates = hits)) }
        candidates.size > 1 ->
            mutable.update { it.copy(interaction = it.interaction.copy(candidates = candidates)) }
        candidates.size == 1 -> toggleBoxNode(candidates.single())
    }
}

internal fun WorkspaceController.toggleBoxNode(hit: CanvasHit) {
    mutable.update { screen ->
        val selection = screen.interaction.boxSelection ?: return@update screen
        val selecting = screen.admitsBoxSelection() && screen.interaction.placement == null
        if (!selecting || hit.kind != HitKind.NODE || screen.scene?.boxEligible(hit.from) != true)
            return@update screen
        val next = if (hit.from in selection) selection - hit.from else selection + hit.from
        screen.copy(
            interaction = screen.interaction.copy(boxSelection = next, candidates = emptyList())
        )
    }
}

fun WorkspaceController.selectInBox(
    binding: CanvasGestureBinding,
    positions: Map<String, LayoutPoint>,
    first: LayoutPoint,
    last: LayoutPoint,
) {
    val current = mutable.value
    if (binding.matches(current) && (!first.finite || !last.finite)) {
        rejectCanvasGesture()
        return
    }
    mutable.update { screen ->
        val scene = screen.scene ?: return@update screen
        val selecting =
            screen.interaction.boxSelection != null &&
                screen.interaction.placement == null &&
                screen.admitsBoxSelection()
        if (screen.busy || !selecting || !binding.accepts(screen, GesturePhase.DRAG))
            return@update screen
        val selection = scene.nodesInBox(positions, first, last)
        val lines =
            if (selection.isEmpty() && screen.activeTool == CanvasTool.DELETE)
                scene.linesInBox(positions, first, last)
            else emptyList()
        screen.copy(
            interaction = screen.interaction.copy(boxSelection = selection, candidates = lines)
        )
    }
}

private val LayoutPoint.finite: Boolean
    get() = x.isFinite() && y.isFinite()

fun WorkspaceController.previewSelectedRemoval() {
    val screen = mutable.value
    val scene = screen.scene
    val selection = screen.interaction.boxSelection
    if (screen.busy || scene == null || selection.isNullOrEmpty()) return
    val binding = CanvasGestureBinding(scene, screen.interaction.epoch, screen.activeTool)
    fun accepts(current: WorkspaceScreen): Boolean =
        current.admitsBoxSelection() &&
            binding.matches(current) &&
            current.interaction.boxSelection == selection

    if (!accepts(screen)) return
    work { submitBatchRemovalPreview(selection, scene.token, ::accepts) }
}

private suspend fun WorkspaceController.submitBatchRemovalPreview(
    selection: Set<String>,
    token: String,
    accepts: (WorkspaceScreen) -> Boolean,
) {
    if (!accepts(mutable.value)) return
    requireRecycleReady()
    val preview =
        requestRecyclePreview(RecycleAction.PreviewBatchRemoval(selection.toList()), token)
    if (
        preview.restoration ||
            !preview.impact.batch ||
            preview.impact.selectedTargets.toSet() != selection
    ) {
        throw WorkspaceFailure(FailureKind.PROTOCOL, "回收预览与当前框选范围不一致")
    }
    if (!accepts(mutable.value)) return
    if (preview.requiresConfirmation()) {
        mutable.update { if (accepts(it)) it.copy(recycleAction = preview) else it }
    } else {
        commitPreviewedRecycle(preview)
    }
}

internal fun Scene.nodesInBox(
    positions: Map<String, LayoutPoint>,
    first: LayoutPoint,
    last: LayoutPoint,
): Set<String> {
    val horizontal = minOf(first.x, last.x)..maxOf(first.x, last.x)
    val vertical = minOf(first.y, last.y)..maxOf(first.y, last.y)
    return nodes.mapNotNullTo(linkedSetOf()) { node ->
        if (node.id in unsupportedCoordinates) return@mapNotNullTo null
        val origin = positions[node.id] ?: return@mapNotNullTo null
        val center = ShapeGeometry(origin, node.displayGeometry).center
        node.id.takeIf { center.x in horizontal && center.y in vertical }
    }
}

private fun Scene.boxEligible(id: String): Boolean =
    id !in unsupportedCoordinates && nodes.any { it.id == id }
