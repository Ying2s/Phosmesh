package com.dian.model

import kotlin.math.abs
import kotlin.math.hypot

/** Node geometry input for collision resolution; all coordinates are top-left canvas origins. */
data class CollisionBox(
    val id: String,
    val origin: LayoutPoint,
    val geometry: NodeGeometry,
    val pinned: Boolean,
) {
    fun shape(): ShapeGeometry = ShapeGeometry(origin, geometry)

    fun shifted(dx: Double, dy: Double): CollisionBox =
        copy(origin = LayoutPoint(origin.x + dx, origin.y + dy))
}

/** Outcome for local collision resolution on drag, resize, anchored insert, or auto-arrange. */
sealed interface CollisionOutcome {
    data class Settled(val moved: List<LayoutNode>) : CollisionOutcome

    data class Rejected(val reason: String) : CollisionOutcome
}

/** Outcome for inserting a new node on a mindmap before commit. */
sealed interface InsertOutcome {
    data class Settled(val origin: LayoutPoint, val moved: List<LayoutNode>) : InsertOutcome

    data class Rejected(val reason: String) : InsertOutcome
}

/**
 * Spatial-grid + exact rounded-box local collision solver.
 *
 * Only nodes reached by an active chain move; untouched legacy overlaps and pinned nodes stay
 * exact. Impossible pinned obstacles, non-finite/out-of-bounds coordinates, or graphs exceeding
 * 4096 nodes fail cleanly without partial writes.
 */
object LocalCollisionSolver {
    const val DEFAULT_GAP = 16.0
    const val MAX_NODES = 4096
    const val MAX_COORDINATE = 1_000_000.0

    fun toBoxes(
        nodes: List<NodeInfo>,
        positions: Map<String, LayoutPoint> = emptyMap(),
    ): List<CollisionBox> = nodes.map {
        CollisionBox(
            id = it.id,
            origin = positions[it.id] ?: it.point,
            geometry = it.displayGeometry,
            pinned = it.pinned,
        )
    }

    fun solveDrag(
        nodes: List<CollisionBox>,
        targetId: String,
        targetOrigin: LayoutPoint,
        gap: Double = DEFAULT_GAP,
    ): CollisionOutcome {
        val targetIndex = nodes.indexOfFirst { it.id == targetId }
        val error =
            validateScene(nodes, gap)
                ?: when {
                    targetIndex < 0 -> "未找到要移动的节点"
                    nodes[targetIndex].pinned -> "节点已固定，无法拖动"
                    !validPoint(targetOrigin, nodes[targetIndex].geometry) -> "节点位置超出允许范围"
                    else -> null
                }
        return if (error != null) {
            CollisionOutcome.Rejected(error)
        } else {
            val working = nodes.toMutableList()
            working[targetIndex] = working[targetIndex].copy(origin = targetOrigin)
            resolve(nodes, working, gap, null, targetIndex, listOf(targetIndex))
        }
    }

    fun solveResize(
        nodes: List<CollisionBox>,
        targetId: String,
        newGeometry: NodeGeometry,
        gap: Double = DEFAULT_GAP,
    ): CollisionOutcome {
        val targetIndex = nodes.indexOfFirst { it.id == targetId }
        val error = resizeValidationError(nodes, targetIndex, newGeometry, gap)
        return if (error != null) {
            CollisionOutcome.Rejected(error)
        } else {
            val resized = resizedCollisionBox(nodes[targetIndex], newGeometry)
            val hitsPinned = nodes.any {
                it.id != targetId && it.pinned && resized.shape().overlaps(it.shape(), gap)
            }
            if (hitsPinned) {
                CollisionOutcome.Rejected("该尺寸会与固定节点重叠")
            } else {
                val working = nodes.toMutableList().apply { set(targetIndex, resized) }
                resolve(
                    nodes,
                    working,
                    gap,
                    targetIndex,
                    targetIndex,
                    listOf(targetIndex),
                    setOf(targetId),
                )
            }
        }
    }

    fun solveInsert(
        nodes: List<CollisionBox>,
        candidateOrigin: LayoutPoint,
        candidateGeometry: NodeGeometry,
        gap: Double = DEFAULT_GAP,
    ): InsertOutcome {
        val error =
            validateScene(nodes, gap, extraNodes = 1)
                ?: if (!validPoint(candidateOrigin, candidateGeometry)) "新节点位置超出允许范围" else null
        return if (error != null) {
            InsertOutcome.Rejected(error)
        } else {
            val sentinel =
                CollisionBox(INSERT_SENTINEL, candidateOrigin, candidateGeometry, pinned = false)
            val baseline = nodes + sentinel
            val working = baseline.toMutableList()
            val sentinelIndex = working.lastIndex
            when (
                val outcome =
                    resolve(
                        baseline,
                        working,
                        gap,
                        null,
                        sentinelIndex,
                        listOf(sentinelIndex),
                        setOf(INSERT_SENTINEL),
                    )
            ) {
                is CollisionOutcome.Settled -> {
                    val settled = working[sentinelIndex].origin
                    val dist = hypot(settled.x - candidateOrigin.x, settled.y - candidateOrigin.y)
                    if (dist > MAX_INSERT_SHIFT) {
                        InsertOutcome.Rejected("固定节点阻塞了该新建位置")
                    } else {
                        InsertOutcome.Settled(settled, outcome.moved)
                    }
                }
                is CollisionOutcome.Rejected -> InsertOutcome.Rejected(outcome.reason)
            }
        }
    }

    fun solveAnchoredInsert(
        nodes: List<CollisionBox>,
        candidateOrigin: LayoutPoint,
        candidateGeometry: NodeGeometry,
        gap: Double = DEFAULT_GAP,
    ): CollisionOutcome {
        val sentinel =
            CollisionBox(INSERT_SENTINEL, candidateOrigin, candidateGeometry, pinned = true)
        val anchorShape = sentinel.shape()
        val error =
            validateScene(nodes, gap, extraNodes = 1)
                ?: when {
                    !validPoint(candidateOrigin, candidateGeometry) -> "新节点位置超出允许范围"
                    nodes.any { it.pinned && anchorShape.overlaps(it.shape(), gap) } ->
                        "固定节点阻塞了该新建位置"
                    else -> null
                }
        return if (error != null) {
            CollisionOutcome.Rejected(error)
        } else {
            val baseline = nodes + sentinel
            val working = baseline.toMutableList()
            resolve(
                baseline,
                working,
                gap,
                working.lastIndex,
                working.lastIndex,
                listOf(working.lastIndex),
                setOf(INSERT_SENTINEL),
            )
        }
    }

    /**
     * Resolves overlaps around an immovable obstacle already present in [nodes] (e.g., a resized
     * timeline main event), pushing only unlocked nodes and rejecting pinned collisions.
     */
    fun solveFixedObstacle(
        nodes: List<CollisionBox>,
        anchorId: String,
        gap: Double = DEFAULT_GAP,
    ): CollisionOutcome {
        val anchorIndex = nodes.indexOfFirst { it.id == anchorId }
        val sceneError = validateScene(nodes, gap)
        val error =
            sceneError
                ?: when {
                    anchorIndex < 0 -> "未找到要调整大小的节点"
                    nodes.any {
                        it.id != anchorId &&
                            it.pinned &&
                            nodes[anchorIndex].shape().overlaps(it.shape(), gap)
                    } -> "该尺寸会与固定节点重叠"
                    else -> null
                }
        return if (error != null) {
            CollisionOutcome.Rejected(error)
        } else {
            resolve(
                nodes,
                nodes.toMutableList(),
                gap,
                anchorIndex,
                anchorIndex,
                listOf(anchorIndex),
                setOf(anchorId),
            )
        }
    }

    fun solveArrangeAll(
        baseline: List<CollisionBox>,
        proposed: List<CollisionBox>,
        gap: Double = DEFAULT_GAP,
    ): CollisionOutcome {
        val error =
            when {
                baseline.size != proposed.size -> "节点列表不一致"
                else -> validateScene(proposed, gap)
            }
        return if (error != null) {
            CollisionOutcome.Rejected(error)
        } else {
            val active = proposed.indices.filter { !proposed[it].pinned }
            resolve(baseline, proposed.toMutableList(), gap, null, null, active)
        }
    }

    private fun resolve(
        baseline: List<CollisionBox>,
        working: MutableList<CollisionBox>,
        gap: Double,
        fixedAnchor: Int?,
        preferredIndex: Int?,
        initialActive: List<Int>,
        excludedIds: Set<String> = emptySet(),
    ): CollisionOutcome =
        if (working.isEmpty()) {
            CollisionOutcome.Settled(emptyList())
        } else {
            val failure =
                ChainSolver(working, fixedAnchor, preferredIndex, gap).solve(initialActive)
            if (failure != null) {
                CollisionOutcome.Rejected(failure)
            } else {
                val moved = working.mapIndexedNotNull { index, box ->
                    if (box.id in excludedIds || box.origin == baseline[index].origin) null
                    else LayoutNode(box.id, box.origin, box.pinned)
                }
                CollisionOutcome.Settled(moved)
            }
        }

    private fun validateScene(
        nodes: List<CollisionBox>,
        gap: Double,
        extraNodes: Int = 0,
    ): String? =
        when {
            !gap.isFinite() || gap < 0.0 -> "避让间距无效"
            nodes.size + extraNodes > MAX_NODES -> "节点数超出局部避让上限（4096）"
            nodes.map { it.id }.toSet().size != nodes.size -> "节点标识重复"
            nodes.any { !validPoint(it.origin, it.geometry) } -> "存在无效节点坐标"
            else -> null
        }

    internal fun validPoint(origin: LayoutPoint, geometry: NodeGeometry): Boolean =
        origin.x.isFinite() &&
            origin.y.isFinite() &&
            abs(origin.x) <= MAX_COORDINATE &&
            abs(origin.y) <= MAX_COORDINATE &&
            (origin.x + geometry.width).isFinite() &&
            (origin.y + geometry.height).isFinite()

    private const val INSERT_SENTINEL = "__insert_candidate__"
    private const val MAX_INSERT_SHIFT = 240.0
}

internal fun resizeValidationError(
    nodes: List<CollisionBox>,
    targetIndex: Int,
    newGeometry: NodeGeometry,
    gap: Double,
): String? {
    val sceneError =
        when {
            !gap.isFinite() || gap < 0.0 -> "避让间距无效"
            nodes.size > LocalCollisionSolver.MAX_NODES -> "节点数超出局部避让上限（4096）"
            nodes.map { it.id }.toSet().size != nodes.size -> "节点标识重复"
            nodes.any { !LocalCollisionSolver.validPoint(it.origin, it.geometry) } -> "存在无效节点坐标"
            else -> null
        }
    return when {
        sceneError != null -> sceneError
        targetIndex < 0 -> "未找到要调整大小的节点"
        !LocalCollisionSolver.validPoint(
            resizedCollisionBox(nodes[targetIndex], newGeometry).origin,
            newGeometry,
        ) -> "调整后的尺寸或位置超出允许范围"
        else -> null
    }
}

internal fun resizedCollisionBox(target: CollisionBox, newGeometry: NodeGeometry): CollisionBox =
    target.copy(
        origin =
            LayoutPoint(
                target.origin.x + (target.geometry.width - newGeometry.width) / 2.0,
                target.origin.y + (target.geometry.height - newGeometry.height) / 2.0,
            ),
        geometry = newGeometry,
    )

private class ChainSolver(
    private val working: MutableList<CollisionBox>,
    private val fixedAnchor: Int?,
    private val preferredIndex: Int?,
    private val gap: Double,
) {
    private val active = BooleanArray(working.size)
    private val queued = BooleanArray(working.size)
    private val nextQueued = BooleanArray(working.size)
    private val pinPressed = BooleanArray(working.size)
    private val grid =
        SpatialGrid(working.size, margin = gap).apply {
            working.forEachIndexed { idx, box -> insert(idx, box.shape()) }
        }
    private val neighbors = ArrayList<Int>(INITIAL_NEIGHBOR_CAPACITY)
    private val wakeBuffer = ArrayList<Int>(INITIAL_NEIGHBOR_CAPACITY)
    private var pairChecks = 0

    fun solve(initialActive: List<Int>): String? {
        initialActive.forEach {
            active[it] = true
            queued[it] = true
        }
        var failure: String? = null
        var pass = 0
        var activeWork = true
        while (activeWork && pass < MAX_ITERATIONS && failure == null) {
            var anyMoved = false
            nextQueued.fill(false)
            for (i in working.indices) {
                if (queued[i] && failure == null) {
                    val step = relaxNeighbors(i, pass)
                    if (step.error != null) failure = step.error
                    else if (step == StepResult.MOVED) anyMoved = true
                }
            }
            nextQueued.copyInto(queued)
            activeWork = anyMoved
            pass++
        }
        return failure ?: verifySettled()
    }

    private fun relaxNeighbors(i: Int, pass: Int): StepResult {
        var result = StepResult.QUIET
        grid.query(working[i].shape(), neighbors)
        var k = 0
        while (
            k < neighbors.size &&
                result != StepResult.BUDGET_EXCEEDED &&
                result != StepResult.INVALID_BOUNDS
        ) {
            val j = neighbors[k]
            val candidate = j != i && !(isFixed(i) && isFixed(j))
            if (candidate) {
                result = processPair(i, j, pass, result)
            }
            k++
        }
        return result
    }

    private fun processPair(i: Int, j: Int, pass: Int, current: StepResult): StepResult {
        pairChecks++
        return if (pairChecks > MAX_PAIR_CHECKS) {
            StepResult.BUDGET_EXCEEDED
        } else {
            val angle = (i + 1) * GOLDEN_ANGLE + (j + 1) * DIR_OFFSET_STEP
            val sep = working[i].shape().separationFromAngle(working[j].shape(), gap, angle)
            when {
                sep == null -> current
                !applyPairPush(i, j, sep, pass) -> StepResult.INVALID_BOUNDS
                else -> StepResult.MOVED
            }
        }
    }

    private fun applyPairPush(i: Int, j: Int, sep: LayoutPoint, pass: Int): Boolean {
        val (weightI, weightJ) = pairWeights(i, j, pass)
        var valid = true
        if (weightI > 0.0) {
            valid = shift(i, sep.x * weightI, sep.y * weightI)
        }
        if (valid && weightJ > 0.0) {
            if (!active[j] && !working[j].pinned) {
                active[j] = true
                nextQueued[j] = true
            }
            valid = shift(j, -sep.x * weightJ, -sep.y * weightJ)
        }
        if (working[j].pinned) pinPressed[i] = true
        if (working[i].pinned) pinPressed[j] = true
        return valid
    }

    private fun pairWeights(i: Int, j: Int, pass: Int): Pair<Double, Double> =
        when {
            isFixed(i) -> 0.0 to 1.0
            isFixed(j) -> 1.0 to 0.0
            else -> movableWeights(i, j, pass)
        }

    private fun movableWeights(i: Int, j: Int, pass: Int): Pair<Double, Double> =
        when {
            pass < PREFER_PASSES && i == preferredIndex && !pinPressed[j] -> 0.0 to 1.0
            pass < PREFER_PASSES && j == preferredIndex && !pinPressed[i] -> 1.0 to 0.0
            !active[j] -> 0.0 to 1.0
            pinPressed[i] != pinPressed[j] ->
                if (pinPressed[i]) PIN_YIELD_WEIGHT to PIN_PUSH_WEIGHT
                else PIN_PUSH_WEIGHT to PIN_YIELD_WEIGHT
            else -> EQUAL_SPLIT_WEIGHT to EQUAL_SPLIT_WEIGHT
        }

    private fun verifySettled(): String? {
        var error: String? = null
        var i = 0
        while (i < working.size && error == null) {
            if (active[i]) {
                val box = working[i]
                error =
                    if (!LocalCollisionSolver.validPoint(box.origin, box.geometry)) {
                        "局部避让位置超出允许坐标范围"
                    } else {
                        checkNodeOverlaps(i, box)
                    }
            }
            i++
        }
        return error
    }

    private fun checkNodeOverlaps(i: Int, box: CollisionBox): String? {
        grid.query(box.shape(), neighbors)
        val collides = neighbors.any { j ->
            j != i &&
                !(box.pinned && working[j].pinned) &&
                box.shape().overlaps(working[j].shape(), gap)
        }
        return if (collides) "局部避让无法在不重叠的情况下放置节点" else null
    }

    private fun isFixed(index: Int): Boolean = working[index].pinned || index == fixedAnchor

    private fun shift(index: Int, dx: Double, dy: Double): Boolean {
        val next = working[index].shifted(dx, dy)
        val ok =
            next.origin.x.isFinite() &&
                next.origin.y.isFinite() &&
                abs(next.origin.x) <= MAX_BOUND_TRANSIENT &&
                abs(next.origin.y) <= MAX_BOUND_TRANSIENT
        if (ok) {
            working[index] = next
            grid.update(index, next.shape())
            nextQueued[index] = true
            grid.query(next.shape(), wakeBuffer)
            wakeBuffer.forEach { neighbor ->
                if (active[neighbor]) nextQueued[neighbor] = true
            }
        }
        return ok
    }

    private enum class StepResult(val error: String? = null) {
        QUIET,
        MOVED,
        BUDGET_EXCEEDED("局部避让超出节点或步数预算"),
        INVALID_BOUNDS("局部避让位置超出允许坐标范围"),
    }

    private companion object {
        const val INITIAL_NEIGHBOR_CAPACITY = 32
        const val MAX_ITERATIONS = 256
        const val MAX_PAIR_CHECKS = 800_000
        const val PREFER_PASSES = 2
        const val MAX_BOUND_TRANSIENT = 2_000_000.0
        const val GOLDEN_ANGLE = 2.399963229728653
        const val DIR_OFFSET_STEP = 0.731
        const val PIN_YIELD_WEIGHT = 0.25
        const val PIN_PUSH_WEIGHT = 0.75
        const val EQUAL_SPLIT_WEIGHT = 0.5
    }
}
