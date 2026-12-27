package com.dian.model

import kotlinx.coroutines.flow.update

internal fun WorkspaceScreen.previousFor(next: Scene): String? {
    val before = scene?.takeIf { it.workspace == next.workspace } ?: return null
    return listOfNotNull(before.canvas, previousCanvasId).firstOrNull { id ->
        id != next.canvas && next.canvases.any { it.id == id }
    }
}

val WorkspaceScreen.previousCanvas: CanvasInfo?
    get() = scene?.canvases?.singleOrNull { it.id == previousCanvasId }

fun WorkspaceController.switchPreviousCanvas(token: String) {
    val screen = mutable.value
    val target = screen.previousCanvas ?: return
    if (screen.busy || screen.scene?.token != token) return
    val editing = screen.dirty || screen.reconciliationBlocked || screen.review != null
    val placing =
        screen.interaction.placement != null ||
            screen.pendingPoints.isNotEmpty() ||
            screen.creatingPoint != null
    if (editing || placing || screen.recycleOverlay) {
        mutable.update { it.copy(notice = "请先完成当前操作，再切换画布") }
    } else navigate(target.id)
}

/** Navigate on the exact displayed Rust snapshot. No graph edit until the user confirms. */
fun WorkspaceController.referenceSelectionTo(token: String, destination: String) {
    val screen = mutable.value
    val scene = screen.scene?.takeIf { it.token == token } ?: return
    val ids = screen.interaction.boxSelection.orEmpty()
    if (screen.busy || !screen.canPlaceGroup() || ids.isEmpty()) return
    val problem = screen.referenceProblem(scene, destination, ids)
    if (problem != null) {
        mutable.update { it.copy(notice = problem) }
    } else startReference(screen, scene, destination, ids)
}

private fun WorkspaceController.startReference(
    screen: WorkspaceScreen,
    scene: Scene,
    destination: String,
    ids: Set<String>,
) {
    val token = scene.token
    val selected = scene.nodes.filter { it.id in ids }
    work {
        val current = mutable.value
        if (
            current.scene?.token != token ||
                !current.canPlaceGroup() ||
                current.interaction != screen.interaction
        )
            return@work
        val target = fetchScene(WorkspaceCommand.Navigate(destination), token)
        if (
            target.canvas != destination ||
                target.workspace != scene.workspace ||
                target.graphSchema != scene.graphSchema
        )
            throw WorkspaceFailure(FailureKind.PROTOCOL, "目标画布不匹配，请重新打开工作区")
        val placement =
            GroupPlacement(
                target.token,
                selected.selectionCenter(),
                reference = true,
                sourceNodes = selected,
            )
        applyLoadedScene(target) { next, _ ->
            next.copy(
                interaction = next.interaction.copy(boxSelection = ids, placement = placement)
            )
        }
    }
}

fun WorkspaceScreen.isCanvasViewing(canvasId: String): Boolean =
    scene?.copy(canvas = canvasId)?.viewKey in viewingKeys

private fun WorkspaceScreen.referenceProblem(
    source: Scene,
    target: String,
    ids: Set<String>,
): String? {
    val selected = source.nodes.filter { it.id in ids }
    val destination = source.canvases.singleOrNull { it.id == target }
    return when {
        !source.supportsSharedRelations -> "请先升级共享关系格式，以保留内部关系"
        !source.isMindmap || destination?.narrative != Narrative.MINDMAP ->
            "跨画布引用需要两张导图，时间线还需指定轨道和日期"
        target == source.canvas -> "请使用本画布引用"
        isCanvasViewing(target) -> "请先退出目标画布的查看模式"
        selected.size != ids.size || ids.size > MAX_REFERENCE_POINTS -> "选区已变化或超出引用上限"
        selected.any {
            it.id in source.unsupportedCoordinates ||
                it.module !in source.modules ||
                it.module in source.missingModules
        } -> "选区包含无效位置或缺失模块"
        else -> null
    }
}

private const val MAX_REFERENCE_POINTS = 4096

internal fun List<NodeInfo>.selectionCenter() =
    LayoutPoint(
        (minOf { it.point.x } + maxOf { it.point.x + it.displayGeometry.width }) / 2,
        (minOf { it.point.y } + maxOf { it.point.y + it.displayGeometry.height }) / 2,
    )

internal fun Scene.placementOutcome(
    placement: GroupPlacement,
    ids: Set<String>,
    delta: LayoutPoint,
): CollisionOutcome =
    if (placement.sourceNodes.isEmpty()) groupMove(ids, delta, placement.reference)
    else if (
        !supportsSharedRelations || !isMindmap || placement.sourceNodes.map { it.id }.toSet() != ids
    )
        CollisionOutcome.Rejected("引用选区已变化，请重新选择")
    else placeGroup(ids, placement.sourceNodes, delta, true)
