package com.dian.model

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * One-shot geometry-aware mindmap auto-arrangement. Skips pinned obstacles and ends with an exact
 * rounded-box collision cleanup pass so the final proposal commits as a single layout edit.
 */
object AutoArrange {
    const val DEFAULT_ARRANGE_GAP = 32.0

    fun arrange(
        nodes: List<CollisionBox>,
        edges: List<LayoutEdge>,
        gap: Double = DEFAULT_ARRANGE_GAP,
        shouldContinue: () -> Boolean = { true },
    ): CollisionOutcome {
        val (springs, earlyOutcome) = validateArrangeInputs(nodes, edges, shouldContinue)
        if (earlyOutcome != null) return earlyOutcome
        val simulated = relaxPositions(nodes, springs, gap, shouldContinue)
        return if (simulated == null) CollisionOutcome.Rejected("自动整理已取消")
        else LocalCollisionSolver.solveArrangeAll(nodes, simulated, gap)
    }

    private fun validateArrangeInputs(
        nodes: List<CollisionBox>,
        edges: List<LayoutEdge>,
        shouldContinue: () -> Boolean,
    ): Pair<List<Pair<Int, Int>>, CollisionOutcome?> {
        val indexById = HashMap<String, Int>(nodes.size)
        val duplicates = nodes.withIndex().any { (idx, box) -> indexById.put(box.id, idx) != null }
        val springs = edges.mapNotNull { edge ->
            val a = indexById[edge.from]
            val b = indexById[edge.to]
            if (a != null && b != null) a to b else null
        }
        val outcome =
            when {
                !shouldContinue() -> CollisionOutcome.Rejected("自动整理已取消")
                nodes.isEmpty() -> CollisionOutcome.Settled(emptyList())
                nodes.size > LocalCollisionSolver.MAX_NODES ->
                    CollisionOutcome.Rejected("节点数超出自动整理上限（4096）")
                duplicates -> CollisionOutcome.Rejected("节点标识重复")
                springs.size != edges.size -> CollisionOutcome.Rejected("连线端点不存在")
                nodes.none { !it.pinned } -> CollisionOutcome.Settled(emptyList())
                else -> null
            }
        return springs to outcome
    }

    private fun relaxPositions(
        nodes: List<CollisionBox>,
        springs: List<Pair<Int, Int>>,
        gap: Double,
        shouldContinue: () -> Boolean,
    ): List<CollisionBox>? {
        val bodies = nodes.mapIndexed { idx, box -> Body(idx, box) }
        val degrees = IntArray(nodes.size)
        for ((a, b) in springs) {
            degrees[a]++
            degrees[b]++
        }
        val totalSteps = if (nodes.size > LARGE_GRAPH_THRESHOLD) FAST_STEPS else STANDARD_STEPS
        val springSteps = totalSteps / SPRING_PHASE_DIVISOR
        val neighborIds = ArrayList<Int>(NEIGHBOR_CAPACITY)
        var step = 0
        var settled = false
        while (step < totalSteps && !settled) {
            if (!shouldContinue()) return null
            val overlapsOnly = step >= springSteps
            val fx = DoubleArray(bodies.size)
            val fy = DoubleArray(bodies.size)
            val hadOverlap = accumulateRepulsion(bodies, gap, fx, fy, neighborIds, overlapsOnly)
            if (!overlapsOnly) accumulateSprings(bodies, springs, degrees, gap, fx, fy)
            val quiet = stepAndCheckQuiet(bodies, fx, fy, overlapsOnly)
            settled = overlapsOnly && !hadOverlap && quiet
            step++
        }
        return bodies.mapIndexed { idx, body -> nodes[idx].copy(origin = body.origin()) }
    }

    private fun accumulateRepulsion(
        bodies: List<Body>,
        gap: Double,
        fx: DoubleArray,
        fy: DoubleArray,
        neighborIds: MutableList<Int>,
        overlapsOnly: Boolean,
    ): Boolean {
        val grid = SpatialGrid(bodies.size, cellSize = REPULSION_RANGE, margin = REPULSION_RANGE)
        val shapes = bodies.map(Body::shape)
        shapes.forEachIndexed { idx, shape -> grid.insert(idx, shape) }
        val targetGap = gap + if (overlapsOnly) FINAL_OVERLAP_PAD else SPRING_REPULSION_PAD
        val gain = if (overlapsOnly) OVERLAP_SETTLE_GAIN else SEPARATION_GAIN
        var hadOverlap = false
        for (i in shapes.indices) {
            val shape = shapes[i]
            grid.query(shape, neighborIds)
            for (k in neighborIds.indices) {
                val j = neighborIds[k]
                if (j <= i) continue
                val angle = (i + 1) * GOLDEN_ANGLE + (j + 1) * DIR_STEP
                val sep = shape.separationFromAngle(shapes[j], targetGap, angle)
                if (sep != null) {
                    hadOverlap = true
                    val pairGain = if (bodies[i].pinned || bodies[j].pinned) gain * 2.0 else gain
                    fx[i] += sep.x * pairGain
                    fy[i] += sep.y * pairGain
                    fx[j] -= sep.x * pairGain
                    fy[j] -= sep.y * pairGain
                } else if (!overlapsOnly) {
                    val dx = bodies[i].cx - bodies[j].cx
                    val dy = bodies[i].cy - bodies[j].cy
                    val dist = max(hypot(dx, dy), 1.0)
                    if (dist < REPULSION_RANGE) {
                        val force = REPULSION / (dist * dist)
                        val rx = dx / dist * force
                        val ry = dy / dist * force
                        fx[i] += rx
                        fy[i] += ry
                        fx[j] -= rx
                        fy[j] -= ry
                    }
                }
            }
        }
        return hadOverlap
    }

    private fun accumulateSprings(
        bodies: List<Body>,
        springs: List<Pair<Int, Int>>,
        degrees: IntArray,
        gap: Double,
        fx: DoubleArray,
        fy: DoubleArray,
    ) {
        for ((a, b) in springs) {
            val ba = bodies[a]
            val bb = bodies[b]
            val dx = bb.cx - ba.cx
            val dy = bb.cy - ba.cy
            val dist = max(hypot(dx, dy), 1.0)
            val baseRest =
                (ba.radius + bb.radius + gap + SPRING_MARGIN).coerceAtLeast(MIN_SPRING_REST)
            val hubDegree = max(degrees[a], degrees[b])
            val hubScale =
                if (hubDegree > HUB_DEGREE_THRESHOLD) sqrt(hubDegree / HUB_DEGREE_DIVISOR) else 1.0
            val maxRest = baseRest * hubScale
            val displacement =
                when {
                    dist < baseRest -> dist - baseRest
                    dist > maxRest -> dist - maxRest
                    else -> 0.0
                }
            val force = displacement * SPRING_STRENGTH
            val sx = dx / dist * force
            val sy = dy / dist * force
            fx[a] += sx
            fy[a] += sy
            fx[b] -= sx
            fy[b] -= sy
        }
    }

    private fun stepAndCheckQuiet(
        bodies: List<Body>,
        fx: DoubleArray,
        fy: DoubleArray,
        overlapsOnly: Boolean,
    ): Boolean {
        var maxMove = 0.0
        val stepCap = if (overlapsOnly) OVERLAP_MAX_STEP else MAX_STEP
        for (body in bodies) {
            if (body.pinned) continue
            val stepX: Double
            val stepY: Double
            if (overlapsOnly) {
                body.vx = 0.0
                body.vy = 0.0
                stepX = fx[body.index].coerceIn(-stepCap, stepCap)
                stepY = fy[body.index].coerceIn(-stepCap, stepCap)
            } else {
                body.vx =
                    ((body.vx + fx[body.index] - body.cx * CENTER_PULL) * DAMPING).coerceIn(
                        -MAX_STEP,
                        MAX_STEP,
                    )
                body.vy =
                    ((body.vy + fy[body.index] - body.cy * CENTER_PULL) * DAMPING).coerceIn(
                        -MAX_STEP,
                        MAX_STEP,
                    )
                stepX = body.vx
                stepY = body.vy
            }
            body.cx =
                (body.cx + stepX).coerceIn(
                    -LocalCollisionSolver.MAX_COORDINATE,
                    LocalCollisionSolver.MAX_COORDINATE,
                )
            body.cy =
                (body.cy + stepY).coerceIn(
                    -LocalCollisionSolver.MAX_COORDINATE,
                    LocalCollisionSolver.MAX_COORDINATE,
                )
            maxMove = max(maxMove, hypot(stepX, stepY))
        }
        return maxMove < QUIET_MOVE
    }

    private class Body(
        val index: Int,
        val geometry: NodeGeometry,
        var cx: Double,
        var cy: Double,
        val pinned: Boolean,
    ) {
        constructor(
            index: Int,
            box: CollisionBox,
        ) : this(
            index,
            box.geometry,
            box.origin.x + box.geometry.width / 2.0,
            box.origin.y + box.geometry.height / 2.0,
            box.pinned,
        )

        var vx = 0.0
        var vy = 0.0
        val radius: Double = max(geometry.width, geometry.height) / 2.0

        fun origin(): LayoutPoint =
            LayoutPoint(cx - geometry.width / 2.0, cy - geometry.height / 2.0)

        fun shape(): ShapeGeometry = ShapeGeometry(origin(), geometry)
    }

    private const val LARGE_GRAPH_THRESHOLD = 400
    private const val NEIGHBOR_CAPACITY = 32
    private const val STANDARD_STEPS = 270
    private const val FAST_STEPS = 120
    private const val SPRING_PHASE_DIVISOR = 3
    private const val REPULSION_RANGE = 320.0
    private const val REPULSION = 1800.0
    private const val SEPARATION_GAIN = 0.35
    private const val OVERLAP_SETTLE_GAIN = 0.5
    private const val SPRING_REPULSION_PAD = 12.0
    private const val FINAL_OVERLAP_PAD = 6.0
    private const val SPRING_MARGIN = 64.0
    private const val MIN_SPRING_REST = 220.0
    private const val SPRING_STRENGTH = 0.04
    private const val CENTER_PULL = 0.0005
    private const val DAMPING = 0.72
    private const val MAX_STEP = 28.0
    private const val OVERLAP_MAX_STEP = 48.0
    private const val QUIET_MOVE = 0.25
    private const val GOLDEN_ANGLE = 2.399963229728653
    private const val DIR_STEP = 0.731
    private const val HUB_DEGREE_THRESHOLD = 6
    private const val HUB_DEGREE_DIVISOR = 5.0
}
