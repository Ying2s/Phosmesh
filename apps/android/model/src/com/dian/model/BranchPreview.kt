package com.dian.model

import kotlinx.coroutines.flow.update

data class BranchPreview(
    val token: String,
    val root: String,
    val revealed: List<NodeInfo>,
    val moved: List<LayoutNode>,
)

private const val MAX_CHECKS = 150_000
private const val RINGS = 12
private const val STEP = 32.0

/** Existing nodes and previously placed branches are immutable obstacles. */
private class BranchSpace(existing: List<NodeInfo>) {
    private val obstacles =
        existing.map { ShapeGeometry(it.point, it.displayGeometry) }.toMutableList()
    private var remaining = MAX_CHECKS
    val placed = mutableListOf<NodeInfo>()

    fun place(branches: List<List<NodeInfo>>): Boolean {
        val nodes = branches.flatten()
        if (!tryPlace(nodes.filter { it.pinned }, LayoutPoint(0.0, 0.0))) return false
        return branches.all { branch ->
            val free = branch.filterNot { it.pinned }
            placeTogether(free) || free.all { placeTogether(listOf(it)) }
        }
    }

    private fun placeTogether(group: List<NodeInfo>): Boolean {
        if (tryPlace(group, LayoutPoint(0.0, 0.0))) return true
        return (1..RINGS).any { ring ->
            val step = STEP * ring
            offsets.any { direction ->
                remaining >= 0 &&
                    tryPlace(group, LayoutPoint(direction.x * step, direction.y * step))
            }
        }
    }

    private fun tryPlace(group: List<NodeInfo>, shift: LayoutPoint): Boolean {
        val trial = mutableListOf<ShapeGeometry>()
        for (node in group) {
            val point = LayoutPoint(node.point.x + shift.x, node.point.y + shift.y)
            val shape = fit(node, point, trial) ?: return false
            trial.add(shape)
        }
        obstacles.addAll(trial)
        group.forEachIndexed { index, node -> placed.add(node.copy(point = trial[index].origin)) }
        return true
    }

    private fun fit(
        node: NodeInfo,
        point: LayoutPoint,
        trial: List<ShapeGeometry>,
    ): ShapeGeometry? {
        if (!LocalCollisionSolver.validPoint(point, node.displayGeometry)) return null
        val shape = ShapeGeometry(point, node.displayGeometry)
        return shape.takeUnless { blocked(it, obstacles) || blocked(it, trial) }
    }

    private fun blocked(shape: ShapeGeometry, others: List<ShapeGeometry>): Boolean = others.any {
        --remaining < 0 || shape.overlaps(it, LocalCollisionSolver.DEFAULT_GAP)
    }

    companion object {
        private val offsets =
            listOf(
                LayoutPoint(1.0, 0.0),
                LayoutPoint(0.0, 1.0),
                LayoutPoint(0.0, -1.0),
                LayoutPoint(-1.0, 0.0),
                LayoutPoint(1.0, 1.0),
                LayoutPoint(1.0, -1.0),
                LayoutPoint(-1.0, 1.0),
                LayoutPoint(-1.0, -1.0),
            )
    }
}

internal fun Scene.planExpansion(root: NodeInfo): BranchPreview? {
    val children = hiddenNodes.groupBy { it.parent }
    val seen = mutableSetOf<String>()
    val branches =
        children[root.id]
            .orEmpty()
            .sortedWith { a, b -> a.id.compareTo(b.id) }
            .map { child ->
                val pending = ArrayDeque(listOf(child to true))
                val visible = mutableListOf<NodeInfo>()
                while (pending.isNotEmpty()) {
                    val (node, show) = pending.removeFirst()
                    if (!seen.add(node.id)) return null
                    if (show) visible.add(node)
                    for (next in children[node.id].orEmpty()) pending.addLast(
                        next to (show && !node.collapsed)
                    )
                }
                visible
            }
    val space = BranchSpace(nodes)
    return if (seen.size == root.hiddenDescendants && space.place(branches)) {
        val old = hiddenNodes.associateBy { it.id }
        val moves =
            space.placed
                .filter { it.point != old.getValue(it.id).point }
                .map { LayoutNode(it.id, it.point, false) }
        BranchPreview(token, root.id, space.placed, moves)
    } else null
}

fun WorkspaceController.toggleBranch(node: NodeInfo, inView: (NodeInfo) -> Boolean = { true }) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    val blocked = screen.viewing || screen.busy || screen.dirty
    if (blocked || screen.reconciliationBlocked || node !in scene.nodes) return
    if (node.collapsed && scene.isMindmap) expandBranch(node, inView)
    else graph(listOf(GraphAction.Collapse(node.id, !node.collapsed)))
}

private fun WorkspaceController.expandBranch(node: NodeInfo, inView: (NodeInfo) -> Boolean) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    val previous =
        screen.interaction.branch?.takeIf { it.root == node.id && it.token == scene.token }
    val plan = previous ?: scene.planExpansion(node)
    when {
        plan == null ->
            mutable.update {
                it.copy(
                    interaction = it.interaction.copy(branch = null, branchBlocked = true),
                    notice = "无法安全展开，原布局已保留。请将分支移至空旷处再试。",
                )
            }
        previous == null && (plan.moved.isNotEmpty() || !plan.revealed.all(inView)) -> {
            mutable.update {
                it.copy(
                    selectedNode = null,
                    interaction = it.interaction.copy(branch = plan, branchBlocked = false),
                    notice = null,
                )
            }
            if (screen.editor != null) closeEditor()
        }
        else -> commitExpansion(scene, plan)
    }
}

private fun WorkspaceController.commitExpansion(scene: Scene, plan: BranchPreview) {
    val edits = buildList {
        add(GraphAction.Collapse(plan.root, false))
        if (plan.moved.isNotEmpty()) add(GraphAction.Layout(plan.moved))
    }
    mutable.update {
        it.copy(interaction = it.interaction.copy(branch = null, branchBlocked = false))
    }
    work {
        val current = mutable.value
        if (current.scene != scene || current.reconciliationBlocked || current.dirty) {
            throw WorkspaceFailure(FailureKind.INPUT, "画布已变化，请重新展开")
        }
        if (committed(request(WorkspaceCommand.Graph(false, edits), plan.token))) load(scene.canvas)
    }
}
