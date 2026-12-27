package com.dian.model

import kotlinx.coroutines.flow.update

/** Only descendants hidden by a collapsed ancestor follow it. Pinned subtrees stay put. */
internal fun Scene.followCollapsed(moves: List<LayoutNode>): CollisionOutcome {
    val roots = nodes.filter { it.collapsed }.associateBy { it.id }
    val children = hiddenNodes.groupBy { it.parent }
    val result = moves.toMutableList()
    val seen = moves.mapTo(mutableSetOf()) { it.id }
    for (move in moves) {
        val root = roots[move.id] ?: continue
        val pending = ArrayDeque(children[root.id].orEmpty())
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (node.pinned) continue
            val point =
                LayoutPoint(
                    node.point.x + (move.point.x - root.point.x),
                    node.point.y + (move.point.y - root.point.y),
                )
            if (
                !seen.add(node.id) || !LocalCollisionSolver.validPoint(point, node.displayGeometry)
            ) {
                return CollisionOutcome.Rejected("折叠分支位置无效，已保留原布局")
            }
            result.add(LayoutNode(node.id, point, false))
            pending.addAll(children[node.id].orEmpty())
        }
    }
    return CollisionOutcome.Settled(result)
}

internal fun Scene.groupMove(
    ids: Set<String>,
    delta: LayoutPoint,
    reference: Boolean = false,
): CollisionOutcome {
    val selected = nodes.filter { it.id in ids }
    val mindmap = canvases.any { it.id == canvas && it.narrative == Narrative.MINDMAP }
    return if (!mindmap || selected.isEmpty() || selected.size != ids.size)
        CollisionOutcome.Rejected("选区已变化，请重新选择导图节点")
    else if (selected.any { (!reference && it.pinned) || it.id in unsupportedCoordinates })
        CollisionOutcome.Rejected("选区包含固定或位置无效的节点，请先取消选中")
    else if (reference && selected.any { it.module !in modules || it.module in missingModules })
        CollisionOutcome.Rejected("选区包含缺失模块，请先修复或取消选中")
    else placeGroup(ids, selected, delta, reference)
}

internal fun Scene.placeGroup(
    ids: Set<String>,
    selected: List<NodeInfo>,
    delta: LayoutPoint,
    reference: Boolean,
): CollisionOutcome {
    if (nodes.any { !LocalCollisionSolver.validPoint(it.point, it.displayGeometry) })
        return CollisionOutcome.Rejected("画布中存在无效坐标")
    val obstacles =
        LocalCollisionSolver.toBoxes(nodes.filterNot { !reference && it.id in ids }).map {
            it.shape()
        }
    val moved = LocalCollisionSolver.toBoxes(selected).map { it.shifted(delta.x, delta.y) }
    val blocked = moved.any { box ->
        if (!LocalCollisionSolver.validPoint(box.origin, box.geometry)) true
        else {
            val shape = box.shape()
            obstacles.any { shape.overlaps(it, LocalCollisionSolver.DEFAULT_GAP) }
        }
    }
    return if (blocked) CollisionOutcome.Rejected("间距不足或越界，请换位置")
    else {
        val targets = moved.map { LayoutNode(it.id, it.origin, false) }
        if (reference) CollisionOutcome.Settled(targets) else followCollapsed(targets)
    }
}

fun WorkspaceController.moveSelected(delta: LayoutPoint, token: String) {
    val current = mutable.value
    val ids = current.interaction.boxSelection.orEmpty()
    val editable =
        current.admitsBoxSelection() &&
            !current.dirty &&
            current.interaction.placement?.reference != true
    if (current.busy || !editable || ids.isEmpty()) return
    val binding =
        CanvasGestureBinding(current.scene ?: return, current.interaction.epoch, current.activeTool)
    work {
        val screen = mutable.value
        val scene = screen.scene ?: return@work
        if (
            !binding.matches(screen) ||
                scene.token != token ||
                screen.interaction.boxSelection != ids
        )
            return@work
        when (val outcome = scene.groupMove(ids, delta)) {
            is CollisionOutcome.Rejected -> mutable.update { it.copy(notice = outcome.reason) }
            is CollisionOutcome.Settled -> {
                val command =
                    WorkspaceCommand.Graph(false, listOf(GraphAction.Layout(outcome.moved)))
                if (committed(request(command, token))) load(scene.canvas)
            }
        }
    }
}

data class GroupPlacement(
    val token: String,
    val center: LayoutPoint,
    val delta: LayoutPoint? = null,
    val reference: Boolean = false,
    val rejection: String? = null,
    val sourceNodes: List<NodeInfo> = emptyList(),
)

fun WorkspaceController.prepareGroupMove() = preparePlacement(false)

fun WorkspaceController.prepareGroupReference() = preparePlacement(true)

internal fun WorkspaceScreen.canPlaceGroup() = admitsBoxSelection() && !dirty && activeTool == null

private fun WorkspaceController.preparePlacement(reference: Boolean) {
    mutable.update { screen ->
        val scene = screen.scene ?: return@update screen
        val ids = screen.interaction.boxSelection.orEmpty()
        val selected = scene.nodes.filter { it.id in ids }
        if (screen.busy || !screen.canPlaceGroup() || selected.isEmpty()) return@update screen
        if (!reference && selected.any { it.pinned })
            return@update screen.copy(notice = "请先取消选中固定节点")
        val center = selected.selectionCenter()
        screen.copy(
            interaction =
                screen.interaction.copy(
                    epoch = screen.interaction.epoch + 1,
                    placement = GroupPlacement(scene.token, center, reference = reference),
                ),
            notice = null,
        )
    }
}

fun WorkspaceController.cancelGroupMove() {
    mutable.update { screen ->
        screen.copy(
            interaction =
                screen.interaction.copy(
                    epoch = screen.interaction.epoch + 1,
                    placement = null,
                    boxSelection =
                        if (screen.interaction.placement?.sourceNodes.isNullOrEmpty())
                            screen.interaction.boxSelection
                        else null,
                ),
            notice = null,
        )
    }
}

internal fun WorkspaceController.handleSelectionTap(
    hits: List<CanvasHit>,
    screen: WorkspaceScreen,
    point: LayoutPoint,
) {
    val placement = screen.interaction.placement ?: return canvasBoxTap(hits, screen)
    val scene = screen.scene ?: return
    val delta = LayoutPoint(point.x - placement.center.x, point.y - placement.center.y)
    val outcome =
        scene.placementOutcome(placement, screen.interaction.boxSelection.orEmpty(), delta)
    val reason = (outcome as? CollisionOutcome.Rejected)?.reason
    mutable.update { current ->
        if (current != screen) current
        else
            current.copy(
                interaction =
                    current.interaction.copy(
                        placement =
                            placement.copy(
                                delta = delta.takeIf { reason == null },
                                rejection = reason,
                            )
                    ),
                notice = reason,
            )
    }
}

fun WorkspaceController.confirmGroupReference(placement: GroupPlacement) {
    val delta = placement.delta ?: return
    if (
        !placement.reference ||
            mutable.value.busy ||
            mutable.value.interaction.placement !== placement
    )
        return
    work {
        val screen = mutable.value
        val scene = screen.scene ?: return@work
        val canvas = scene.canvas ?: return@work
        if (
            !screen.canPlaceGroup() ||
                screen.interaction.placement !== placement ||
                scene.token != placement.token
        )
            return@work
        val ids = screen.interaction.boxSelection.orEmpty()
        when (val outcome = scene.placementOutcome(placement, ids, delta)) {
            is CollisionOutcome.Rejected -> mutable.update { it.copy(notice = outcome.reason) }
            is CollisionOutcome.Settled -> {
                val sources = scene.nodes.associateBy { it.id }
                val edits =
                    if (scene.supportsSharedRelations) {
                        val placements =
                            outcome.moved.associate { it.id to it.copy(id = newIdentity()) }
                        listOf(GraphAction.ReferenceGroup(canvas, placements))
                    } else
                        outcome.moved.map { target ->
                            val source = sources.getValue(target.id)
                            GraphAction.AddNode(
                                newIdentity(),
                                source.module,
                                canvas,
                                null,
                                target.point,
                                null,
                                geometry = source.geometry,
                            )
                        }
                if (committed(request(WorkspaceCommand.Graph(false, edits), placement.token)))
                    load(canvas)
            }
        }
    }
}
