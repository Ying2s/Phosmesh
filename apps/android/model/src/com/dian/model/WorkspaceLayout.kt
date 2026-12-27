package com.dian.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coordinates one-shot explicit mindmap arrangement. Mindmaps open in free layout without any
 * automatic background simulation; only explicit arrange requests launch work, and any interaction,
 * edit, or lifecycle pause cancels pending arrangement cleanly before persisting.
 */
internal class WorkspaceLayout(
    private val owner: WorkspaceController,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
) {
    private var arrangeJob: Job? = null
    @Volatile private var epoch = 0L

    fun stop() {
        epoch++
        arrangeJob?.cancel()
        arrangeJob = null
        owner.mutable.update {
            if (it.layoutStatus == LayoutStatus.RUNNING) it.copy(layoutStatus = null) else it
        }
    }

    fun visible(value: Boolean) {
        if (!value) stop()
    }

    fun gesture(value: Boolean) {
        if (value) stop()
    }

    fun arrange() {
        val screen = owner.mutable.value
        val scene = eligibleScene(screen) ?: return
        if (scene.nodes.none { !it.pinned }) {
            owner.mutable.update { it.copy(notice = "所有节点已固定，无需自动整理") }
            return
        }
        stop()
        val generation = epoch
        owner.mutable.update {
            it.copy(layoutStatus = LayoutStatus.RUNNING, notice = null, error = null)
        }
        arrangeJob = scope.launch {
            try {
                val outcome = computeArrange(scene, generation)
                owner.actions.withLock {
                    withContext(NonCancellable) { persist(scene, generation, outcome) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: WorkspaceFailure) {
                owner.mutable.update { it.copy(error = failure, layoutStatus = null) }
            }
        }
    }

    private fun eligibleScene(screen: WorkspaceScreen): Scene? {
        val scene = screen.scene
        val canvas = scene?.canvases?.find { it.id == scene.canvas }
        return when {
            scene == null || canvas == null || screen.viewing -> null
            canvas.narrative != Narrative.MINDMAP -> {
                owner.mutable.update { it.copy(notice = "时间线由日期与顺序自动投影，无需自动整理") }
                null
            }
            screen.dirty ||
                screen.busy ||
                screen.reconciliationBlocked ||
                screen.review != null ||
                screen.recycleOverlay ||
                screen.editor != null -> {
                owner.mutable.update { it.copy(notice = "请先完成当前编辑或待处理确认后再自动整理") }
                null
            }
            else -> scene
        }
    }

    private suspend fun computeArrange(scene: Scene, generation: Long): CollisionOutcome =
        withContext(dispatcher) {
            AutoArrange.arrange(
                LocalCollisionSolver.toBoxes(scene.nodes),
                scene.parents + scene.relations.map { it.edge },
            ) {
                generation == epoch && owner.mutable.value.scene?.token == scene.token
            }
        }

    private suspend fun persist(scene: Scene, generation: Long, outcome: CollisionOutcome) {
        val current = owner.mutable.value
        val validSession =
            generation == epoch &&
                current.scene?.token == scene.token &&
                !current.dirty &&
                !current.reconciliationBlocked &&
                current.editor == null &&
                current.review == null &&
                !current.recycleOverlay
        if (!validSession) return
        when (outcome) {
            is CollisionOutcome.Rejected ->
                owner.mutable.update {
                    it.copy(
                        layoutStatus = LayoutStatus.BUDGET_EXHAUSTED,
                        notice = outcome.reason,
                    )
                }
            is CollisionOutcome.Settled -> commitMoved(scene, outcome.moved)
        }
    }

    private suspend fun commitMoved(scene: Scene, moved: List<LayoutNode>) {
        if (moved.isEmpty()) {
            owner.mutable.update {
                it.copy(
                    layoutStatus = LayoutStatus.SETTLED,
                    notice = "当前布局已无重叠",
                )
            }
            return
        }
        owner.mutable.update { it.copy(busy = true) }
        try {
            val reply =
                owner.request(
                    WorkspaceCommand.Graph(false, listOf(GraphAction.Layout(moved))),
                    scene.token,
                )
            if (reply is WorkspaceReply.Committed) {
                showCommittedLayout(scene.canvas, reply)
                owner.mutable.update {
                    it.copy(
                        layoutStatus = LayoutStatus.SETTLED,
                        notice = "已完成自动整理",
                    )
                }
            } else {
                owner.committed(reply)
                owner.mutable.update { it.copy(layoutStatus = null) }
            }
        } finally {
            owner.mutable.update { it.copy(busy = false) }
        }
    }

    private suspend fun showCommittedLayout(canvas: String?, receipt: WorkspaceReply.Committed) {
        if (receipt.replayed) {
            owner.load(canvas)
            return
        }
        val updated =
            try {
                owner.fetchScene(WorkspaceCommand.ShowCommittedLayout(receipt.operation))
            } catch (failure: WorkspaceFailure) {
                owner.mutable.update { it.copy(reconciliationBlocked = true) }
                throw failure
            }
        if (owner.applyLoadedScene(updated)) owner.refreshTagSearch()
    }
}
